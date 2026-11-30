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

/** 테스트가 기다릴 수 있게 짧게 줄인 시간 상수. */
internal val testTimings = SessionTimings(
    handshakeTimeout = 1.seconds,
    pingInterval = 100.milliseconds,
    pongTimeout = 500.milliseconds,
    idleTimeout = 1.seconds,
)

internal const val ADB_SHELL_UID = 2000

/** 루프백 TCP로 서로 연결된 소켓 한 쌍. */
internal fun socketPair(): Pair<Socket, Socket> = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
    val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
    client to server.accept()
}

/** 남은 로그를 모아 두는 [ArtemisLog]. */
internal class RecordingLog : ArtemisLog {
    val warnings: MutableList<Pair<String, Throwable?>> = Collections.synchronizedList(mutableListOf())

    override fun info(message: String) = Unit

    override fun warn(message: String, error: Throwable?) {
        warnings += message to error
    }
}

/** [PeerConnection]을 `java.net` 소켓으로 구현한다. 블로킹 I/O와 close 동작이 실제 소켓과 같다. */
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
 * 루프백 TCP로 대신하는 SDK 소켓. 기기 없이 실제 소켓을 열고 받는다.
 * 접속자 UID는 접속을 받는 순간의 [peerUid] 값으로 정해진다.
 */
internal class LoopbackBinder : EndpointBinder {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort

    @Volatile var peerUid: Int = ADB_SHELL_UID

    /** null이 아니면 접속자 UID를 읽을 때 이 예외를 던진다. */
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
 * Host 역할을 하는 테스트 쪽. 자신의 스레드와 dispatcher만 써서, SDK가 전역 스레드를 쓰는지 검사하는
 * 테스트를 오염시키지 않는다.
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
     * Host 세션을 뒤에서 돌린다.
     *
     * @param outgoing SDK로 보낼 요청
     */
    fun startSession(
        onMessage: suspend (Message) -> Unit = {},
        outgoing: ReceiveChannel<Message>? = null,
        onConnected: suspend (AppInfo) -> Unit = {},
    ): Deferred<SessionEnd> = scope.async {
        HostSession(transport, ProtobufMessageCodec, "test-host", testTimings, outgoing).run(onMessage, onConnected)
    }

    /** Host 세션을 끝까지 돌린다. */
    fun runSession(onConnected: suspend (AppInfo) -> Unit = {}): SessionEnd = run { startSession(onConnected = onConnected).await() }

    /**
     * 코루틴을 모두 끝낸 뒤 executor를 닫는다. 순서를 바꾸면 닫힌 executor로 재개가 거부되고,
     * kotlinx-coroutines가 그 재개를 `Dispatchers.IO`로 넘겨 전역 스레드를 띄운다.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        transport.close()
        runCatching { run { scope.coroutineContext.job.cancelAndJoin() } }
        executor.shutdown()
    }
}

/**
 * 테스트 전용 dispatcher에서 [block]을 돌린다. 인자 없는 runBlocking의 타임아웃은 kotlinx-coroutines의
 * 공유 타이머 스레드를 쓰므로, SDK가 전역 스레드를 쓰는지 검사하는 테스트를 오염시킨다.
 */
internal fun <T> runIsolated(timeout: Duration = 5.seconds, block: suspend CoroutineScope.() -> T): T {
    val executor = ScheduledThreadPoolExecutor(1) { Thread(it, "test-dispatcher").apply { isDaemon = true } }
    try {
        return runBlocking(executor.asCoroutineDispatcher()) { withTimeout(timeout) { block() } }
    } finally {
        executor.shutdownNow()
    }
}

/** 살아 있는 스레드 중 이름이 [prefix]로 시작하는 것. */
internal fun liveThreadNames(prefix: String): List<String> =
    Thread.getAllStackTraces().keys
        .filter { it.isAlive && it.name.startsWith(prefix) }
        // 코루틴 디버그 모드(테스트의 -ea)는 runBlocking 중인 스레드 이름 뒤에 " @coroutine#N"을 붙인다.
        .map { it.name.substringBefore(" @") }
        .sorted()

/** [condition]이 참이 될 때까지 기다린다. 시간 안에 참이 되지 않으면 마지막 결과를 돌려준다. */
internal fun eventually(timeout: Duration = 5.seconds, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + timeout.inWholeNanoseconds
    while (System.nanoTime() < deadline) {
        if (condition()) return true
        Thread.sleep(10)
    }
    return condition()
}
