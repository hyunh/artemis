package hyunh.artemis.sdk.internal

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.HostSession
import hyunh.artemis.core.Message
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.core.SessionTimings
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val testAppInfo = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")

/** Time constants shortened so tests can wait for them. */
internal val testTimings = SessionTimings(
    handshakeTimeout = 1.seconds,
    pingInterval = 100.milliseconds,
    pongTimeout = 500.milliseconds,
    idleTimeout = 1.seconds,
)

internal const val ADB_SHELL_UID = 2000

/** A pair of sockets connected to each other over loopback TCP. */
internal fun socketPair(): Pair<Socket, Socket> = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
    val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
    client to server.accept()
}

/** [ArtemisLog] that collects logged messages. */
internal class RecordingLog : ArtemisLog {
    val warnings: MutableList<Pair<String, Throwable?>> = Collections.synchronizedList(mutableListOf())

    override fun info(message: String) = Unit

    override fun warn(message: String, error: Throwable?) {
        warnings += message to error
    }
}

/** [PeerConnection] implemented with a `java.net` socket. Blocking I/O and close behave like a real socket. */
internal class SocketConnection(
    private val socket: Socket,
    private val uid: Int,
    private val uidError: Exception? = null,
) : PeerConnection {
    override fun peerUid(): Int = uidError?.let { throw it } ?: uid
    override val input: InputStream get() = socket.getInputStream()
    override val output: OutputStream get() = socket.getOutputStream()

    override fun close() {
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
    }
}

/**
 * SDK socket replaced by loopback TCP. Opens and accepts real sockets without a device.
 * The peer UID is the value of [peerUid] at the moment the connection is accepted.
 */
internal class LoopbackBinder : EndpointBinder {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    @Volatile var peerUid: Int = ADB_SHELL_UID

    /** If not null, this exception is thrown when reading the peer UID. */
    @Volatile var peerUidError: Exception? = null

    override fun bind(): ServerEndpoint = object : ServerEndpoint {
        override fun accept(): PeerConnection = SocketConnection(server.accept(), peerUid, peerUidError)
        override fun close() {
            runCatching { server.close() }
        }
    }

    fun close() {
        runCatching { server.close() }
    }
}

/**
 * The test side acting as the Host. It uses only its own threads and dispatcher, so it does not taint the tests that
 * check whether the SDK uses global threads.
 */
internal class TestHost(port: Int) : AutoCloseable {
    private val socket = Socket(InetAddress.getLoopbackAddress(), port)
    val transport = StreamTransport(SocketConnection(socket, uid = -1), "test-host", RecordingLog()).also { it.start() }
    private val executor = ScheduledThreadPoolExecutor(1) { Thread(it, "test-host-dispatcher").apply { isDaemon = true } }
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val closed = AtomicBoolean(false)

    fun <T> run(timeout: Duration = 5.seconds, block: suspend CoroutineScope.() -> T): T =
        runBlocking(dispatcher) { withTimeout(timeout) { block() } }

    /**
     * Runs the Host session in the background.
     *
     * @param outgoing requests to send to the SDK
     */
    fun startSession(
        onMessage: suspend (Message) -> Unit = {},
        outgoing: ReceiveChannel<Message>? = null,
        onConnected: suspend (AppInfo) -> Unit = {},
    ): Deferred<SessionEnd> = scope.async {
        HostSession(transport, ProtobufMessageCodec, "test-host", testTimings, outgoing).run(onMessage, onConnected)
    }

    /** Runs the Host session to completion. */
    fun runSession(onConnected: suspend (AppInfo) -> Unit = {}): SessionEnd = run { startSession(onConnected = onConnected).await() }

    /**
     * Closes the executor after all coroutines finish. In the other order, resumption on the closed executor is
     * rejected, and kotlinx-coroutines hands that resumption to `Dispatchers.IO`, starting a global thread.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        transport.close()
        runCatching { run { scope.coroutineContext.job.cancelAndJoin() } }
        executor.shutdown()
    }
}

/**
 * Runs [block] on a test-only dispatcher. Timeouts in a plain runBlocking use kotlinx-coroutines' shared timer
 * thread, which would taint the tests that check whether the SDK uses global threads.
 */
internal fun <T> runIsolated(timeout: Duration = 5.seconds, block: suspend CoroutineScope.() -> T): T {
    val executor = ScheduledThreadPoolExecutor(1) { Thread(it, "test-dispatcher").apply { isDaemon = true } }
    try {
        return runBlocking(executor.asCoroutineDispatcher()) { withTimeout(timeout) { block() } }
    } finally {
        executor.shutdownNow()
    }
}

/** Live threads whose names start with [prefix]. */
internal fun liveThreadNames(prefix: String): List<String> =
    Thread.getAllStackTraces().keys
        .filter { it.isAlive && it.name.startsWith(prefix) }
        // Coroutine debug mode (-ea in tests) appends " @coroutine#N" to the name of a thread inside runBlocking.
        .map { it.name.substringBefore(" @") }
        .sorted()

/** Waits until [condition] is true. If it does not become true in time, returns the last result. */
internal fun eventually(timeout: Duration = 5.seconds, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + timeout.inWholeNanoseconds
    while (System.nanoTime() < deadline) {
        if (condition()) return true
        Thread.sleep(10)
    }
    return condition()
}
