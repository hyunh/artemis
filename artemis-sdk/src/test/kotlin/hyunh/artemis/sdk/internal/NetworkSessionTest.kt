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

/** 실제 OkHttp 요청 → 인터셉터 → SDK 서버 → Host 세션까지 잇는다. */
class NetworkSessionTest {
    private val web = MockWebServer().apply { start() }
    private val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()
    private val binder = LoopbackBinder()
    private val log = RecordingLog()
    private var server: ArtemisServer? = null
    private val hosts = mutableListOf<TestHost>()

    /** 이벤트를 직렬화한 스레드 이름. */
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
        assertTrue(eventually { liveThreadNames("artemis-").isEmpty() }, "SDK 스레드가 남았다: ${liveThreadNames("artemis-")}")
    }

    private fun startServer() {
        server = ArtemisServer(binder, { testAppInfo }, codec, log, Artemis.collector, testTimings).also { it.start() }
    }

    private class ConnectedHost(val host: TestHost, val received: Channel<Message>) {
        fun next(): Message = host.run { received.receive() }
    }

    /** Host를 연결하고, SDK가 수집을 켤 때까지 기다린다. 이전 세션이 정리 중이면 다시 접속한다. */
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
        error("연결하지 못했다")
    }

    private fun get(path: String): String {
        web.enqueue(MockResponse.Builder().body("reply to $path").build())
        val request = Request.Builder().url(web.url(path)).header("Authorization", "secret")
            .post("ask".toRequestBody()).build()
        return client.newCall(request).execute().use { it.body.string() }
    }

    @Test
    fun `FR-NET-01 FR-NET-06 연결된 Host가 요청과 응답 이벤트를 받고 민감 헤더는 가려져 온다`() {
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
    fun `NFR-PERF-01 NFR-PERF-02 직렬화는 요청을 보낸 스레드가 아니라 세션 스레드에서 한다`() {
        startServer()
        val connected = connectHost()

        get("/a")
        repeat(2) { connected.next() }

        assertEquals(setOf("artemis-session"), encodeThreads.toSet())
    }

    @Test
    fun `NFR-ISO-05 이벤트를 보내도 앱과 공유하는 코루틴 스레드를 쓰지 않는다`() {
        startServer()
        val connected = connectHost()

        repeat(20) { get("/$it") }
        repeat(40) { connected.next() }

        val shared = liveThreadNames("DefaultDispatcher") + liveThreadNames("kotlinx.coroutines.DefaultExecutor")
        assertEquals(emptyList(), shared)
    }

    @Test
    fun `FR-CON-07 끊긴 동안의 요청은 재연결한 Host에 전달되지 않는다`() {
        startServer()
        val first = connectHost()
        assertNotNull(Artemis.collector.current)
        first.host.close()
        assertTrue(eventually { Artemis.collector.current == null }, "세션이 끝났는데 계속 수집한다")
        assertNull(Artemis.collector.current)

        assertEquals("reply to /offline", get("/offline"))

        val second = connectHost()
        get("/online")
        assertEquals(web.url("/online").toString(), (second.next() as Message.NetworkRequest).url)
    }
}
