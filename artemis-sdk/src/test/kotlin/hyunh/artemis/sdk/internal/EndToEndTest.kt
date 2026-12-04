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
 * 실제 SDK 서버([ArtemisServer])와 실제 Host 연결 루프([ConnectionController] + [TcpConnector])를
 * 루프백 TCP로 붙인다. 기기와 adb만 가짜다.
 *
 * 가짜 adb([FakeAdbForward])는 실측한 adb forward의 동작을 따른다. PC 쪽 포트는 SDK가 없어도 접속을
 * 받아 주고, 기기 쪽 소켓에 닿지 못하면 곧바로 끊는다.
 */
class EndToEndTest {
    private val device = Device("emulator-5554", DeviceState.Online)
    private val forward = FakeAdbForward()
    private val connector = TcpConnector()
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var app: RunningApp? = null

    /** Host의 네트워크 화면이 보는 목록. */
    private val network = NetworkStore(publishInterval = 10.milliseconds)

    /** 앱 쪽 HTTP. 공개 API 그대로 인터셉터를 붙인다. */
    private val web = MockWebServer().apply { start() }
    private val okHttp = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()

    private val controller = ConnectionController(
        adb = object : Adb {
            override suspend fun devices() = listOf(device)
            override suspend fun listeningSockets(serial: String) = listOf(SocketName(testAppInfo.packageName, 0).value)
            override suspend fun forward(serial: String, socketName: String) = forward.port
            override suspend fun removeForward(serial: String, port: Int) = Unit
            override suspend fun removeForwards(serial: String, socketName: String) = Unit
        },
        connector = connector,
        hostVersion = "0.1.0",
        settings = ConnectionSettings(retryInterval = 50.milliseconds, sessionTimings = testTimings),
        codec = ProtobufMessageCodec,
        listener = network,
    )

    /** Host가 거친 상태. StateFlow는 빠르게 지나간 값을 건너뛸 수 있어, 순서만 느슨하게 확인한다. */
    private val history: MutableList<ConnectionState> = Collections.synchronizedList(mutableListOf())

    /** 기기에서 SDK를 탑재한 앱이 떠 있는 상태. */
    private inner class RunningApp : AutoCloseable {
        private val binder = LoopbackBinder()
        // 공개 인터셉터가 보는 것과 같은 SDK 전역 수집기를 쓴다. 앱에서와 같은 경로다.
        private val server = ArtemisServer(binder, { testAppInfo }, ProtobufMessageCodec, RecordingLog(), Artemis.collector, testTimings)

        init {
            server.start()
            forward.devicePort = binder.port
        }

        /** 앱 프로세스가 죽는다. 기기 쪽 소켓과 진행 중인 세션이 함께 사라진다. */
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

    /** Host가 연결됨을 보고, SDK도 수집을 시작할 때까지 기다린다. 둘은 핸드셰이크 직후 거의 동시에 일어난다. */
    private fun awaitCollecting() {
        awaitState { it is ConnectionState.Connected }
        assertTrue(eventually { Artemis.collector.current != null }, "SDK가 수집을 시작하지 않았다")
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
    fun `FR-NET-07 FR-NET-06 앱의 OkHttp 요청이 민감 헤더가 가려진 채 Host 목록에 요청과 응답 한 행으로 나타난다`() {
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
        ).execute().use { assertEquals("""{"ok":true}""", it.body.string(), "앱이 받는 응답은 그대로다") }
        assertEquals("Bearer secret", web.takeRequest().headers["Authorization"], "서버에는 원래 헤더가 간다")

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
    fun `FR-NET-05 응답을 받지 못한 요청은 실패 사유와 함께 Host 목록에 나타난다`() {
        startApp()
        startHost()
        awaitCollecting()
        // 아무도 듣지 않는 포트. 접속이 거부된다.
        val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        assertFailsWith<java.io.IOException> {
            okHttp.newCall(Request.Builder().url("http://127.0.0.1:$closedPort/").build()).execute()
        }

        val entry = awaitEntries { entries -> entries.any { it.outcome is Outcome.Failed } }.single()
        val failure = assertIs<Outcome.Failed>(entry.outcome)
        assertTrue(failure.reason.isNotBlank())
    }

    @Test
    fun `FR-CON-07 Host와 연결되지 않은 동안의 요청은 연결된 뒤에도 Host 목록에 나타나지 않는다`() {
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
    fun `FR-CON-11 FR-GUI-02 실제 SDK와 Host가 붙으면 Host가 기기와 앱 정보를 받아 연결됨이 된다`() {
        startApp()
        startHost()

        val connected = awaitState { it is ConnectionState.Connected } as ConnectionState.Connected
        assertEquals(device, connected.device)
        assertEquals(testAppInfo, connected.app)
    }

    @Test
    fun `FR-CON-10 heartbeat가 오가는 동안 연결이 유지된다`() {
        startApp()
        startHost()
        awaitState { it is ConnectionState.Connected }

        // SDK의 무수신 한도(1초)와 Host의 Pong 대기(0.5초)를 여러 번 넘길 만큼 기다린다.
        Thread.sleep(3_000)
        assertTrue(controller.state.value is ConnectionState.Connected, "끊겼다: ${controller.state.value}")
    }

    @Test
    fun `FR-CON-09 SDK가 없으면 접속이 돼도 연결됨이 아니라 앱 미실행으로 판정한다`() {
        startHost()

        awaitState { it == ConnectionState.Waiting(ConnectionProblem.AppNotRunning) }
        assertTrue(history.none { it is ConnectionState.Connected })
        assertTrue(forward.acceptedConnections > 0, "Host가 포워드한 포트에 접속하지 않았다")
    }

    @Test
    fun `FR-CON-04 FR-CON-05 앱이 죽으면 끊김과 재연결 중을 거쳐 앱이 다시 뜰 때 자동으로 연결된다`() {
        startApp()
        startHost()
        awaitState { it is ConnectionState.Connected }

        killApp()
        // 앱이 없는 동안: 마지막 앱 정보를 유지한 채 재연결 중이며, 원인은 앱 미실행이다.
        val reconnecting = awaitState {
            it is ConnectionState.Reconnecting && it.problem == ConnectionProblem.AppNotRunning
        } as ConnectionState.Reconnecting
        assertEquals(testAppInfo, reconnecting.app)
        assertTrue(
            history.any { it is ConnectionState.Disconnected && it.problem == ConnectionProblem.ConnectionClosed } ||
                history.any { it is ConnectionState.Reconnecting && it.problem == ConnectionProblem.ConnectionClosed },
            "연결을 잃은 원인(상대가 닫음)이 상태에 드러나지 않았다: $history",
        )

        history.clear()
        startApp()
        awaitState { it is ConnectionState.Connected }
    }

    @Test
    fun `FR-CON-10 FR-CON-06 연결이 응답 없이 멈추면 Host는 끊김으로 판정하고 SDK가 멈춘 세션을 정리하면 다시 연결된다`() {
        startApp()
        startHost()
        awaitState { it is ConnectionState.Connected }

        // 케이블 정체나 프로세스 정지처럼, 연결은 열린 채 바이트만 흐르지 않는다.
        forward.stallOpenConnections()

        awaitState { it !is ConnectionState.Connected }
        // Host는 Pong 대기 시간 안에 끊김을 판정한다. 그동안 SDK는 멈춘 세션을 아직 들고 있으므로
        // 새 접속은 받자마자 닫힌다(세션은 하나만). SDK가 무수신 한도로 세션을 정리하면 다시 연결된다.
        awaitState { it is ConnectionState.Connected }
        assertTrue(
            history.any {
                (it is ConnectionState.Disconnected && it.problem == ConnectionProblem.HeartbeatTimeout) ||
                    (it is ConnectionState.Reconnecting && it.problem == ConnectionProblem.HeartbeatTimeout)
            },
            "끊김 원인이 heartbeat 타임아웃으로 드러나지 않았다: $history",
        )
    }
}

/**
 * `adb forward tcp:<port> localabstract:<소켓 이름>`을 흉내 낸다.
 *
 * PC 쪽 포트는 늘 열려 있다. 접속이 오면 [devicePort]가 있을 때 그쪽으로 바이트를 넘기고,
 * 없으면(앱이 실행 중이 아니면) 받자마자 닫는다.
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

    /** 지금 열린 연결들에서 바이트가 더 흐르지 않게 한다. 소켓은 열린 채로 둔다. 이후 연결은 정상이다. */
    fun stallOpenConnections() {
        synchronized(pipes) { pipes.forEach { it.stalled = true } }
    }

    override fun close() {
        runCatching { listener.close() }
        synchronized(pipes) { pipes.forEach { it.close() } }
    }

    /** 두 소켓을 양방향으로 잇는다. 한쪽이 끝나면 양쪽을 닫는다. */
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
                    if (stalled) continue // 받은 바이트를 버려 상대에게 아무것도 닿지 않게 한다.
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
