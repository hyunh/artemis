package hyunh.artemis.sdk.internal

import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionController
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionSettings
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.connection.TcpConnector
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.NetworkStore
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.sdk.Artemis
import hyunh.artemis.sdk.ArtemisInterceptor
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Connects the real SDK server ([ArtemisServer]) and the real Host connection loop ([ConnectionController] +
 * [TcpConnector]) over loopback TCP. Only the device and adb are fake.
 *
 * The fake adb ([FakeAdbForward]) follows the measured behavior of adb forward: the PC-side port accepts connections
 * even without the SDK, and disconnects right away if it cannot reach the device-side socket.
 */
class EndToEndTest {
    private val device = Device("emulator-5554", DeviceState.Online)
    private val forward = FakeAdbForward()
    private val connector = TcpConnector()
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var app: RunningApp? = null

    /** The list the Host's network screen sees. */
    private val network = NetworkStore(publishInterval = 10.milliseconds)

    /** App-side HTTP. Attaches the interceptor through the public API as is. */
    private val web = MockWebServer().apply { start() }
    private val okHttp = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()

    private val controller = ConnectionController(
        adb = object : Adb {
            override suspend fun devices() = listOf(device)
            override suspend fun listeningSockets(serial: String) = listOf(SocketName(testAppInfo.packageName, 0).value)
            override suspend fun forward(serial: String, socketName: String) = forward.port
            override suspend fun removeForward(serial: String, port: Int) = Unit
            override suspend fun removeForwards(serial: String, socketName: String) = Unit

            override suspend fun restartApp(serial: String, packageName: String, userId: Int) = Unit
        },
        connector = connector,
        hostVersion = "0.1.0",
        settings = ConnectionSettings(retryInterval = 50.milliseconds, sessionTimings = testTimings),
        codec = ProtobufMessageCodec,
        listener = network,
    )

    /** States the Host went through. StateFlow can skip values that pass quickly, so only the order is loosely checked. */
    private val history: MutableList<ConnectionState> = Collections.synchronizedList(mutableListOf())

    /**
     * A copy of [history] taken under its lock. The collector keeps appending from another thread, and iterating the
     * synchronized list directly (`any`, `none`) is not synchronized, so it can throw ConcurrentModificationException.
     */
    private fun historySnapshot(): List<ConnectionState> = synchronized(history) { history.toList() }

    /** An SDK-enabled app running on the device. */
    private inner class RunningApp : AutoCloseable {
        private val binder = LoopbackBinder()
        // Uses the same global SDK collector the public interceptor sees. Same path as in an app.
        private val server = ArtemisServer(binder, { testAppInfo }, ProtobufMessageCodec, RecordingLog(), Artemis.collector, testTimings)

        init {
            server.start()
            forward.devicePort = binder.port
        }

        /** The app process dies. The device-side socket and the ongoing session disappear with it. */
        override fun close() {
            forward.devicePort = null
            server.close()
            binder.close()
        }
    }

    private fun startApp() {
        app = RunningApp()
    }

    private fun killApp() {
        app?.close()
        app = null
    }

    private fun startHost() {
        hostScope.launch { controller.state.collect { history += it } }
        hostScope.launch { network.run() }
        hostScope.launch { controller.run() }
    }

    /** Waits until the Host sees Connected and the SDK starts capturing. Both happen almost together right after the
     * handshake. */
    private fun awaitCollecting() {
        awaitState { it is ConnectionState.Connected }
        assertTrue(eventually { Artemis.collector.current != null }, "SDK did not start capturing")
    }

    private fun awaitEntries(timeout: Duration = 5.seconds, predicate: (List<NetworkEntry>) -> Boolean): List<NetworkEntry> =
        runBlocking { withTimeout(timeout) { network.entries.first(predicate) } }

    private fun awaitState(timeout: Duration = 5.seconds, predicate: (ConnectionState) -> Boolean): ConnectionState =
        runBlocking { withTimeout(timeout) { controller.state.first(predicate) } }

    @AfterTest
    fun tearDown() {
        hostScope.cancel()
        connector.close()
        killApp()
        forward.close()
        web.close()
    }

    @Test
    fun `FR-NET-07 FR-NET-06 an app OkHttp request appears in the Host list as one request and response row with sensitive headers masked`() {
        startApp()
        startHost()
        awaitCollecting()
        web.enqueue(
            MockResponse.Builder().code(201).addHeader("Set-Cookie", "session=secret").addHeader("Content-Type", "application/json")
                .body("""{"ok":true}""").build(),
        )

        val requestJson = """{"name":"artemis"}"""
        okHttp.newCall(
            Request.Builder().url(web.url("/items")).header("Authorization", "Bearer secret")
                .post(requestJson.toRequestBody("application/json".toMediaType())).build(),
        ).execute().use { assertEquals("""{"ok":true}""", it.body.string(), "the response the app receives is unchanged") }
        assertEquals("Bearer secret", web.takeRequest().headers["Authorization"], "the server receives the original header")

        val entry = awaitEntries { entries -> entries.any { it.outcome is Outcome.Completed } }.single()
        assertEquals("POST", entry.method)
        assertEquals(web.url("/items").toString(), entry.url)
        val authorization = entry.requestHeaders.single { it.name.equals("Authorization", ignoreCase = true) }
        assertEquals("<masked>", authorization.value)
        assertTrue(authorization.masked)
        assertContentEquals(requestJson.encodeToByteArray(), entry.requestBody?.data)

        val response = assertIs<Outcome.Completed>(entry.outcome)
        assertEquals(201, response.statusCode)
        val cookie = response.headers.single { it.name.equals("Set-Cookie", ignoreCase = true) }
        assertEquals("<masked>", cookie.value)
        assertContentEquals("""{"ok":true}""".encodeToByteArray(), response.body?.data)
    }

    @Test
    fun `FR-NET-05 a request without a response appears in the Host list with the failure reason`() {
        startApp()
        startHost()
        awaitCollecting()
        // A port nobody listens on. The connection is refused.
        val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        assertFailsWith<java.io.IOException> {
            okHttp.newCall(Request.Builder().url("http://127.0.0.1:$closedPort/").build()).execute()
        }

        val entry = awaitEntries { entries -> entries.any { it.outcome is Outcome.Failed } }.single()
        val failure = assertIs<Outcome.Failed>(entry.outcome)
        assertTrue(failure.reason.isNotBlank())
    }

    @Test
    fun `FR-CON-07 requests made while not connected to the Host do not appear in the Host list after connecting`() {
        startApp()
        web.enqueue(MockResponse.Builder().body("before").build())
        web.enqueue(MockResponse.Builder().body("after").build())

        okHttp.newCall(Request.Builder().url(web.url("/before")).build()).execute().use { it.body.string() }
        startHost()
        awaitCollecting()
        okHttp.newCall(Request.Builder().url(web.url("/after")).build()).execute().use { it.body.string() }

        val entries = awaitEntries { entries -> entries.any { it.outcome is Outcome.Completed } }
        assertEquals(listOf(web.url("/after").toString()), entries.map { it.url })
    }

    @Test
    fun `FR-CON-11 FR-GUI-02 when the real SDK and Host connect the Host receives device and app info and becomes Connected`() {
        startApp()
        startHost()

        val connected = awaitState { it is ConnectionState.Connected } as ConnectionState.Connected
        assertEquals(device, connected.device)
        assertEquals(testAppInfo, connected.app)
    }

    @Test
    fun `FR-CON-10 the connection stays up while heartbeats go back and forth`() {
        startApp()
        startHost()
        awaitState { it is ConnectionState.Connected }

        // Wait long enough to exceed the SDK's idle limit (1s) and the Host's Pong wait (0.5s) several times.
        Thread.sleep(3_000)
        assertTrue(controller.state.value is ConnectionState.Connected, "disconnected: ${controller.state.value}")
    }

    @Test
    fun `FR-CON-09 without the SDK a successful connect is judged app not running rather than Connected`() {
        startHost()

        awaitState { it == ConnectionState.Waiting(ConnectionProblem.AppNotRunning) }
        assertTrue(historySnapshot().none { it is ConnectionState.Connected })
        assertTrue(forward.acceptedConnections > 0, "Host did not connect to the forwarded port")
    }

    @Test
    fun `FR-CON-04 FR-CON-05 when the app dies the Host goes through disconnected and reconnecting and connects automatically when the app returns`() {
        startApp()
        startHost()
        awaitState { it is ConnectionState.Connected }

        killApp()
        // While the app is gone: reconnecting with the last app info kept, and the cause is app not running.
        val reconnecting = awaitState {
            it is ConnectionState.Reconnecting && it.problem == ConnectionProblem.AppNotRunning
        } as ConnectionState.Reconnecting
        assertEquals(testAppInfo, reconnecting.app)
        assertTrue(
            historySnapshot().any { it is ConnectionState.Disconnected && it.problem == ConnectionProblem.ConnectionClosed } ||
                historySnapshot().any { it is ConnectionState.Reconnecting && it.problem == ConnectionProblem.ConnectionClosed },
            "the cause of the lost connection (peer closed) is not reflected in the state: ${historySnapshot()}",
        )

        history.clear()
        startApp()
        awaitState { it is ConnectionState.Connected }
    }

    @Test
    fun `FR-CON-10 FR-CON-06 when the connection stalls the Host judges it disconnected and reconnects once the SDK cleans up the stalled session`() {
        startApp()
        startHost()
        awaitState { it is ConnectionState.Connected }

        // Like a congested cable or a stopped process: the connection stays open but no bytes flow.
        forward.stallOpenConnections()

        awaitState { it !is ConnectionState.Connected }
        // The Host judges the disconnect within the Pong wait time. Meanwhile the SDK still holds the stalled session,
        // so new connections are closed as soon as they are accepted (one session only). Once the SDK cleans up the
        // session at its idle limit, it reconnects.
        awaitState { it is ConnectionState.Connected }
        assertTrue(
            historySnapshot().any {
                (it is ConnectionState.Disconnected && it.problem == ConnectionProblem.HeartbeatTimeout) ||
                    (it is ConnectionState.Reconnecting && it.problem == ConnectionProblem.HeartbeatTimeout)
            },
            "the disconnect cause is not reflected as a heartbeat timeout: ${historySnapshot()}",
        )
    }
}

/**
 * Mimics `adb forward tcp:<port> localabstract:<socket name>`.
 *
 * The PC-side port is always open. On a connection, it forwards bytes to [devicePort] if there is one; otherwise
 * (the app is not running) it closes the connection as soon as it is accepted.
 */
private class FakeAdbForward : AutoCloseable {
    private val listener = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = listener.localPort

    @Volatile var devicePort: Int? = null

    @Volatile var acceptedConnections = 0
        private set

    private val pipes: MutableList<Pipe> = Collections.synchronizedList(mutableListOf())

    init {
        thread(name = "fake-adb-forward", isDaemon = true) {
            while (!listener.isClosed) {
                val pc = runCatching { listener.accept() }.getOrNull() ?: break
                acceptedConnections++
                val target = devicePort
                val deviceSide = target?.let { runCatching { Socket(InetAddress.getLoopbackAddress(), it) }.getOrNull() }
                if (deviceSide == null) {
                    runCatching { pc.close() }
                } else {
                    pipes += Pipe(pc, deviceSide)
                }
            }
        }
    }

    /** Stops bytes from flowing on the currently open connections. The sockets stay open. Later connections are normal. */
    fun stallOpenConnections() {
        synchronized(pipes) { pipes.forEach { it.stalled = true } }
    }

    override fun close() {
        runCatching { listener.close() }
        synchronized(pipes) { pipes.forEach { it.close() } }
    }

    /** Bridges two sockets in both directions. When one side ends, both are closed. */
    private class Pipe(private val a: Socket, private val b: Socket) {
        @Volatile var stalled = false

        init {
            pump(a.getInputStream(), b.getOutputStream())
            pump(b.getInputStream(), a.getOutputStream())
        }

        private fun pump(from: InputStream, to: OutputStream) = thread(name = "fake-adb-pipe", isDaemon = true) {
            val buffer = ByteArray(8192)
            try {
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    if (stalled) continue // Drop received bytes so nothing reaches the peer.
                    to.write(buffer, 0, n)
                    to.flush()
                }
            } catch (_: Exception) {
            } finally {
                if (!stalled) close()
            }
        }

        fun close() {
            runCatching { a.close() }
            runCatching { b.close() }
        }
    }
}
