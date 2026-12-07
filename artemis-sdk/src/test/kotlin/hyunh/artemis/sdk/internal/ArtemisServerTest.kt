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

    /** Exceptions that escaped SDK threads to the app's default handler. In an app, these would be crashes. */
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
        assertTrue(drained, "SDK threads left: ${liveThreadNames("artemis-")}")
        assertEquals(emptyList(), uncaught.toList(), "exceptions that escaped to the app")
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

    /** Keeps reconnecting until the previous session is cleaned up. Same behavior as the Host's reconnection. */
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
        error("connections were not accepted even after the session ended")
    }

    // --- Connection ---

    @Test
    fun `FR-CON-11 a connected Host receives app info through the handshake`() {
        startServer()
        val host = connectHost()
        val received = CompletableDeferred<AppInfo>()
        val end = host.startSession { received.complete(it) }

        assertEquals(testAppInfo, host.run { received.await() })
        host.transport.close()
        assertEquals(SessionEnd.Closed, host.run { end.await() })
    }

    @Test
    fun `FR-CON-03 a Host with a different version is told the SDK version over the real socket before the connection closes`() {
        // Even on a version mismatch, the SDK ends the session and closes the socket right after sending AppHello. If
        // an AppHello not yet written to the socket were discarded on close, the Host would see "app not running"
        // instead of a version mismatch.
        startServer()
        repeat(20) {
            // Only one session opens at a time, so connect after the previous attempt's session is cleaned up.
            assertTrue(eventually { liveThreadNames("artemis-session").isEmpty() }, "previous session did not end")
            val host = connectHost()
            val reply = host.run {
                FrameWriter(host.transport.output).write(
                    ProtobufMessageCodec.encode(Message.HostHello(ArtemisProtocol.VERSION + 1, "future-host")),
                )
                FrameReader(host.transport.input).read()?.let(ProtobufMessageCodec::decode)
            }
            val hello = assertIs<Message.AppHello>(reply, "no AppHello on attempt ${it + 1}")
            assertEquals(ArtemisProtocol.VERSION, hello.protocolVersion)
            host.close()
        }
    }

    @Test
    fun `NFR-SEC-06 connections from non-adb UIDs are closed immediately and connections keep being accepted`() {
        startServer()
        binder.peerUid = 10_123
        assertEquals(-1, connectRaw().getInputStream().read(), "connection from another app was not closed")

        binder.peerUid = ADB_SHELL_UID
        val host = connectHost()
        val received = CompletableDeferred<AppInfo>()
        host.startSession { received.complete(it) }
        assertEquals(testAppInfo, host.run { received.await() })
    }

    @Test
    fun `NFR-SEC-06 a connection is rejected when the peer UID cannot be determined`() {
        startServer()
        binder.peerUidError = IOException("getsockopt failed")
        assertEquals(-1, connectRaw().getInputStream().read())
    }

    @Test
    fun `FR-CON-06 a connection arriving during a session is closed immediately and the existing session is kept`() {
        startServer()
        val first = connectHost()
        val connected = CompletableDeferred<AppInfo>()
        val firstEnd = first.startSession { connected.complete(it) }
        first.run { connected.await() }

        assertEquals(-1, connectRaw().getInputStream().read(), "second connection was not closed")

        // The first session must stay alive while a few heartbeats go back and forth.
        first.run { delay(testTimings.pingInterval * 5) }
        assertFalse(firstEnd.isCompleted, "existing session ended: ${runCatching { firstEnd.getCompleted() }}")
    }

    @Test
    fun `FR-CON-05 the next connection is accepted after a session ends`() {
        startServer()
        val (first, _) = connectUntilAccepted()
        first.close()

        val (_, info) = connectUntilAccepted()
        assertEquals(testAppInfo, info)
    }

    // --- Cost and non-interference ---

    @Test
    fun `NFR-PERF-06 while waiting for a connection there is only one thread blocked in accept`() {
        assertNotNull(startServer())
        Thread.sleep(200) // Time to finish binding and enter accept()
        assertEquals(listOf("artemis-accept"), liveThreadNames("artemis-"))
        assertEquals(emptyList(), log.warnings.toList())
    }

    @Test
    fun `NFR-PERF-06 when a session with an unresponsive Host ends all session threads are cleaned up`() {
        startServer()
        val host = connectHost()
        host.run {
            val writer = FrameWriter(host.transport.output)
            val reader = FrameReader(host.transport.input)
            writer.write(ProtobufMessageCodec.encode(Message.HostHello(ArtemisProtocol.VERSION, "silent-host")))
            assertIs<Message.AppHello>(ProtobufMessageCodec.decode(assertNotNull(reader.read())))
            // No more Pings are sent. The SDK must close the connection after idleTimeout.
            assertNull(reader.read(), "SDK did not close the connection")
        }

        assertTrue(
            eventually { liveThreadNames("artemis-") == listOf("artemis-accept") },
            "threads left: ${liveThreadNames("artemis-")}",
        )
    }

    @Test
    fun `NFR-ISO-05 running a session does not use coroutine threads shared with the app`() {
        startServer()
        val host = connectHost()
        val connected = CompletableDeferred<AppInfo>()
        val end = host.startSession { connected.complete(it) }
        host.run {
            connected.await()
            delay(testTimings.pingInterval * 5) // Let a few heartbeats go back and forth
        }
        host.transport.close()
        host.run { end.await() }
        assertTrue(eventually { liveThreadNames("artemis-") == listOf("artemis-accept") })

        val shared = liveThreadNames("DefaultDispatcher") + liveThreadNames("kotlinx.coroutines.DefaultExecutor")
        assertEquals(emptyList(), shared)
    }

    // --- Failure isolation ---

    @Test
    fun `NFR-REL-01 failing to bind the socket quietly disables without an exception`() {
        val failure = IOException("Address already in use")
        val thread = assertNotNull(startServer(binder = { throw failure }))

        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertTrue(log.warnings.any { it.second === failure }, "failure was not logged: ${log.warnings}")
    }

    @Test
    fun `NFR-REL-01 failing to read app info disables without opening the socket`() {
        var bound = false
        val thread = assertNotNull(
            startServer(
                binder = { bound = true; binder.bind() },
                appInfo = { throw SecurityException("PackageManager failed") },
            ),
        )

        thread.join(5_000)
        assertFalse(thread.isAlive)
        assertFalse(bound)
    }

    @Test
    fun `NFR-REL-01 a failing accept closes the socket and disables`() {
        var closed = false
        val failing = EndpointBinder {
            object : ServerEndpoint {
                override fun accept(): PeerConnection = throw IllegalStateException("accept failed")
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
    fun `NFR-REL-01 an exception in a session ends only that session and the next connection is accepted`() {
        val codec = object : MessageCodec by ProtobufMessageCodec {
            @Volatile var failing = true
            override fun encode(message: Message): ByteArray =
                if (failing) throw IllegalStateException("serialization failed") else ProtobufMessageCodec.encode(message)
        }
        startServer(codec = codec)

        // Serializing AppHello fails, so the Host is disconnected before any reply.
        assertEquals(SessionEnd.AppNotRunning, connectHost().runSession())

        codec.failing = false
        val (_, info) = connectUntilAccepted()
        assertEquals(testAppInfo, info)
    }

    @Test
    fun `NFR-REL-01 exceptions and errors at SDK entry points do not reach the caller`() {
        runSafely(log, "test") { throw IllegalStateException("exception") }
        runSafely(log, "test") { throw StackOverflowError("error") }
        assertEquals(2, log.warnings.size)
    }

    @Test
    fun `NFR-REL-01 exceptions on SDK threads do not reach the app default handler`() {
        val thread = artemisThread("artemis-test", log) { throw IllegalStateException("thread body failed") }
        thread.start()
        thread.join(5_000)

        assertEquals(1, log.warnings.size)
        // tearDown checks that the uncaught list is empty.
    }

}
