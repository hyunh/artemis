package hyunh.artemis.sdk.internal

import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec
import hyunh.artemis.proto.ProtobufMessageCodec
import hyunh.artemis.sdk.Artemis
import hyunh.artemis.sdk.ArtemisInterceptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Connects a real OkHttp request → interceptor → SDK server → Host session. */
class NetworkSessionTest {
    private val web = MockWebServer().apply { start() }
    private val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()
    private val binder = LoopbackBinder()
    private val log = RecordingLog()
    private var server: ArtemisServer? = null
    private val hosts = mutableListOf<TestHost>()

    /** Name of the thread that serialized the event. */
    private val encodeThreads = Collections.synchronizedSet(mutableSetOf<String>())

    private val codec = object : MessageCodec by ProtobufMessageCodec {
        override fun encode(message: Message): ByteArray {
            if (message is Message.NetworkRequest || message is Message.NetworkResponse) {
                encodeThreads += Thread.currentThread().name.substringBefore(" @")
            }
            return ProtobufMessageCodec.encode(message)
        }
    }

    @AfterTest
    fun tearDown() {
        server?.close()
        binder.close()
        hosts.forEach { it.close() }
        web.close()
        assertTrue(eventually { liveThreadNames("artemis-").isEmpty() }, "SDK threads left: ${liveThreadNames("artemis-")}")
    }

    private fun startServer() {
        server = ArtemisServer(binder, { testAppInfo }, codec, log, Artemis.collector, testTimings).also { it.start() }
    }

    private class ConnectedHost(val host: TestHost, val received: Channel<Message>) {
        fun next(): Message = host.run { received.receive() }
    }

    /** Connects a Host and waits until the SDK turns capture on. Reconnects if the previous session is still being cleaned up. */
    private fun connectHost(): ConnectedHost {
        repeat(50) {
            assertTrue(eventually { liveThreadNames("artemis-session").isEmpty() })
            val host = TestHost(binder.port).also { hosts += it }
            val received = Channel<Message>(Channel.UNLIMITED)
            val connected = CompletableDeferred<Unit>()
            host.startSession(onMessage = { received.send(it) }) { connected.complete(Unit) }
            host.run { connected.await() }
            if (eventually { Artemis.collector.current != null }) return ConnectedHost(host, received)
            host.close()
        }
        error("could not connect")
    }

    private fun get(path: String): String {
        web.enqueue(MockResponse.Builder().body("reply to $path").build())
        val request = Request.Builder().url(web.url(path)).header("Authorization", "secret")
            .post("ask".toRequestBody()).build()
        return client.newCall(request).execute().use { it.body.string() }
    }

    @Test
    fun `FR-NET-01 FR-NET-06 the connected Host receives request and response events with sensitive headers masked`() {
        startServer()
        val connected = connectHost()

        assertEquals("reply to /a", get("/a"))

        val request = connected.next() as Message.NetworkRequest
        val response = connected.next() as Message.NetworkResponse
        assertEquals(request.id, response.id)
        assertEquals(web.url("/a").toString(), request.url)
        assertEquals("ask", request.body!!.data.decodeToString())
        assertEquals("reply to /a", response.body!!.data.decodeToString())
        assertEquals("<masked>", request.headers.single { it.name == "Authorization" }.value)
    }

    @Test
    fun `NFR-PERF-01 NFR-PERF-02 serialization runs on the session thread, not the thread that sent the request`() {
        startServer()
        val connected = connectHost()

        get("/a")
        repeat(2) { connected.next() }

        assertEquals(setOf("artemis-session"), encodeThreads.toSet())
    }

    @Test
    fun `NFR-ISO-05 sending events does not use coroutine threads shared with the app`() {
        startServer()
        val connected = connectHost()

        repeat(20) { get("/$it") }
        repeat(40) { connected.next() }

        val shared = liveThreadNames("DefaultDispatcher") + liveThreadNames("kotlinx.coroutines.DefaultExecutor")
        assertEquals(emptyList(), shared)
    }

    @Test
    fun `FR-CON-07 requests made while disconnected are not delivered to the reconnected Host`() {
        startServer()
        val first = connectHost()
        assertNotNull(Artemis.collector.current)
        first.host.close()
        assertTrue(eventually { Artemis.collector.current == null }, "still capturing after the session ended")
        assertNull(Artemis.collector.current)

        assertEquals("reply to /offline", get("/offline"))

        val second = connectHost()
        get("/online")
        assertEquals(web.url("/online").toString(), (second.next() as Message.NetworkRequest).url)
    }
}
