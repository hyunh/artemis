package hyunh.artemis.sdk.internal

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.FrameReader
import hyunh.artemis.core.FrameWriter
import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArtemisServerTest {
    private val log = RecordingLog()
    private val binder = LoopbackBinder()
    private val hosts = mutableListOf<AutoCloseable>()
    private var server: ArtemisServer? = null

    /** SDK 스레드에서 앱의 기본 핸들러까지 빠져나간 예외. 앱이었다면 크래시다. */
    private val uncaught: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @BeforeTest
    fun setUp() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
    }

    @AfterTest
    fun tearDown() {
        server?.close()
        binder.close()
        hosts.forEach { runCatching { it.close() } }
        val drained = eventually { liveThreadNames("artemis-").isEmpty() }
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        assertTrue(drained, "SDK 스레드가 남았다: ${liveThreadNames("artemis-")}")
        assertEquals(emptyList(), uncaught.toList(), "앱으로 빠져나간 예외")
    }

    private fun startServer(
        binder: EndpointBinder = this.binder,
        appInfo: () -> AppInfo = { testAppInfo },
        codec: MessageCodec = ProtobufMessageCodec,
    ): Thread? = ArtemisServer(binder, appInfo, codec, log, EventCollector(), testTimings).also { server = it }.start()

    private fun connectHost() = TestHost(binder.port).also { hosts += it }

    private fun connectRaw() = Socket(InetAddress.getLoopbackAddress(), binder.port).also {
        it.soTimeout = 5_000
        hosts += it
    }

    /** 이전 세션이 정리될 때까지 재접속하며 연결을 시도한다. Host의 재연결과 같은 동작이다. */
    private fun connectUntilAccepted(): Pair<TestHost, AppInfo> {
        repeat(50) {
            val host = connectHost()
            val connected = CompletableDeferred<AppInfo>()
            val end = host.startSession { connected.complete(it) }
            val info = host.run { select { connected.onAwait { it }; end.onAwait { null } } }
            if (info != null) return host to info
            host.close()
            Thread.sleep(20)
        }
        error("세션이 끝난 뒤에도 접속을 받지 않았다")
    }

    // --- 연결 ---

    @Test
    fun `FR-CON-11 접속한 Host가 핸드셰이크로 앱 정보를 받는다`() {
        startServer()
        val host = connectHost()
        val received = CompletableDeferred<AppInfo>()
        val end = host.startSession { received.complete(it) }

        assertEquals(testAppInfo, host.run { received.await() })
        host.transport.close()
        assertEquals(SessionEnd.Closed, host.run { end.await() })
    }

    @Test
    fun `FR-CON-03 버전이 다른 Host에도 실제 소켓으로 자기 버전을 알린 뒤 연결을 닫는다`() {
        // SDK는 버전이 맞지 않아도 AppHello를 보낸 직후 세션을 끝내고 소켓을 닫는다. 닫는 순간 아직
        // 소켓에 쓰이지 않은 AppHello가 버려지면 Host는 버전 불일치 대신 "앱 미실행"을 보게 된다.
        startServer()
        repeat(20) {
            // 세션은 하나만 열리므로 이전 시도의 세션이 정리된 뒤 접속한다.
            assertTrue(eventually { liveThreadNames("artemis-session").isEmpty() }, "이전 세션이 끝나지 않았다")
            val host = connectHost()
            val reply = host.run {
                FrameWriter(host.transport.output).write(
                    ProtobufMessageCodec.encode(Message.HostHello(ArtemisProtocol.VERSION + 1, "future-host")),
                )
                FrameReader(host.transport.input).read()?.let(ProtobufMessageCodec::decode)
            }
            val hello = assertIs<Message.AppHello>(reply, "${it + 1}번째 시도에서 AppHello를 받지 못했다")
            assertEquals(ArtemisProtocol.VERSION, hello.protocolVersion)
            host.close()
        }
    }

    @Test
    fun `NFR-SEC-06 adb가 아닌 UID의 접속은 즉시 닫고 계속 접속을 받는다`() {
        startServer()
        binder.peerUid = 10_123
        assertEquals(-1, connectRaw().getInputStream().read(), "다른 앱의 접속이 닫히지 않았다")

        binder.peerUid = ADB_SHELL_UID
        val host = connectHost()
        val received = CompletableDeferred<AppInfo>()
        host.startSession { received.complete(it) }
        assertEquals(testAppInfo, host.run { received.await() })
    }

    @Test
    fun `NFR-SEC-06 접속자 UID를 확인할 수 없으면 거부한다`() {
        startServer()
        binder.peerUidError = IOException("getsockopt failed")
        assertEquals(-1, connectRaw().getInputStream().read())
    }

    @Test
    fun `FR-CON-06 세션 중에 온 접속은 즉시 닫고 기존 세션은 유지한다`() {
        startServer()
        val first = connectHost()
        val connected = CompletableDeferred<AppInfo>()
        val firstEnd = first.startSession { connected.complete(it) }
        first.run { connected.await() }

        assertEquals(-1, connectRaw().getInputStream().read(), "두 번째 접속이 닫히지 않았다")

        // heartbeat가 몇 번 오가는 동안 첫 세션이 그대로 살아 있어야 한다.
        first.run { delay(testTimings.pingInterval * 5) }
        assertFalse(firstEnd.isCompleted, "기존 세션이 끝났다: ${runCatching { firstEnd.getCompleted() }}")
    }

    @Test
    fun `FR-CON-05 세션이 끝나면 다음 접속을 받는다`() {
        startServer()
        val (first, _) = connectUntilAccepted()
        first.close()

        val (_, info) = connectUntilAccepted()
        assertEquals(testAppInfo, info)
    }

    // --- 비용과 비간섭 ---

    @Test
    fun `NFR-PERF-06 연결 대기 중에는 accept에 블록된 스레드 하나만 있다`() {
        assertNotNull(startServer())
        Thread.sleep(200) // 바인드를 마치고 accept()에 들어갈 시간
        assertEquals(listOf("artemis-accept"), liveThreadNames("artemis-"))
        assertEquals(emptyList(), log.warnings.toList())
    }

    @Test
    fun `NFR-PERF-06 응답이 끊긴 Host와의 세션이 끝나면 세션 스레드가 모두 정리된다`() {
        startServer()
        val host = connectHost()
        host.run {
            val writer = FrameWriter(host.transport.output)
            val reader = FrameReader(host.transport.input)
            writer.write(ProtobufMessageCodec.encode(Message.HostHello(ArtemisProtocol.VERSION, "silent-host")))
            assertIs<Message.AppHello>(ProtobufMessageCodec.decode(assertNotNull(reader.read())))
            // 이후 Ping을 보내지 않는다. SDK는 idleTimeout 뒤 연결을 닫아야 한다.
            assertNull(reader.read(), "SDK가 연결을 닫지 않았다")
        }

        assertTrue(
            eventually { liveThreadNames("artemis-") == listOf("artemis-accept") },
            "남은 스레드: ${liveThreadNames("artemis-")}",
        )
    }

    @Test
    fun `NFR-ISO-05 세션을 돌려도 앱과 공유하는 코루틴 스레드를 쓰지 않는다`() {
        startServer()
        val host = connectHost()
        val connected = CompletableDeferred<AppInfo>()
        val end = host.startSession { connected.complete(it) }
        host.run {
            connected.await()
            delay(testTimings.pingInterval * 5) // heartbeat가 몇 번 오가게 둔다
        }
        host.transport.close()
        host.run { end.await() }
        assertTrue(eventually { liveThreadNames("artemis-") == listOf("artemis-accept") })

        val shared = liveThreadNames("DefaultDispatcher") + liveThreadNames("kotlinx.coroutines.DefaultExecutor")
        assertEquals(emptyList(), shared)
    }

    // --- 실패 격리 ---

    @Test
    fun `NFR-REL-01 소켓을 바인드하지 못하면 예외 없이 조용히 비활성화한다`() {
        val failure = IOException("Address already in use")
        val thread = assertNotNull(startServer(binder = { throw failure }))

        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertTrue(log.warnings.any { it.second === failure }, "실패가 기록되지 않았다: ${log.warnings}")
    }

    @Test
    fun `NFR-REL-01 앱 정보를 읽지 못하면 소켓을 열지 않고 비활성화한다`() {
        var bound = false
        val thread = assertNotNull(
            startServer(
                binder = { bound = true; binder.bind() },
                appInfo = { throw SecurityException("PackageManager 실패") },
            ),
        )

        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertFalse(bound)
    }

    @Test
    fun `NFR-REL-01 accept가 실패하면 소켓을 닫고 비활성화한다`() {
        var closed = false
        val failing = EndpointBinder {
            object : ServerEndpoint {
                override fun accept(): PeerConnection = throw IllegalStateException("accept 실패")
                override fun close() {
                    closed = true
                }
            }
        }
        val thread = assertNotNull(startServer(binder = failing))

        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertTrue(closed)
    }

    @Test
    fun `NFR-REL-01 세션 안의 예외는 그 세션만 끝내고 다음 접속을 받는다`() {
        val codec = object : MessageCodec by ProtobufMessageCodec {
            @Volatile var failing = true
            override fun encode(message: Message): ByteArray =
                if (failing) throw IllegalStateException("직렬화 실패") else ProtobufMessageCodec.encode(message)
        }
        startServer(codec = codec)

        // AppHello를 직렬화하다 실패하므로 Host는 응답 전에 연결이 끊긴다.
        assertEquals(SessionEnd.AppNotRunning, connectHost().runSession())

        codec.failing = false
        val (_, info) = connectUntilAccepted()
        assertEquals(testAppInfo, info)
    }

    @Test
    fun `NFR-REL-01 SDK 진입 지점의 예외와 에러는 호출한 쪽으로 나가지 않는다`() {
        runSafely(log, "테스트") { throw IllegalStateException("예외") }
        runSafely(log, "테스트") { throw StackOverflowError("에러") }
        assertEquals(2, log.warnings.size)
    }

    @Test
    fun `NFR-REL-01 SDK 스레드의 예외는 앱의 기본 핸들러로 가지 않는다`() {
        val thread = artemisThread("artemis-test", log) { throw IllegalStateException("스레드 본문 실패") }
        thread.start()
        thread.join(5_000)

        assertEquals(1, log.warnings.size)
        // uncaught 목록이 비어 있는지는 tearDown에서 확인한다.
    }

}
