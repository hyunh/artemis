package hyunh.artemis.sdk

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Message
import hyunh.artemis.sdk.internal.EventSink
import hyunh.artemis.sdk.internal.NetworkCapture
import hyunh.artemis.sdk.internal.Settings
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 하한 버전(4.x)으로 컴파일한 인터셉터를 최신 OkHttp(5.x)에서 돌린다. */
class ArtemisInterceptorTest {
    private val server = MockWebServer().apply { start() }
    private val events = CopyOnWriteArrayList<Message>()
    private val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()

    /** Host가 연결된 상태를 만든다. 수집한 이벤트는 [sink]로 간다. */
    private fun connect(sink: EventSink = EventSink { events += it }) = Artemis.collector.attach(sink)

    @AfterTest
    fun tearDown() {
        Artemis.collector.current?.let(Artemis.collector::detach)
        Artemis.settings.current = Settings()
        server.close()
    }

    private fun request(path: String = "/path") = Request.Builder().url(server.url(path))

    private fun enqueue(body: String = "hello", code: Int = 200, block: MockResponse.Builder.() -> Unit = {}) =
        server.enqueue(MockResponse.Builder().code(code).body(body).apply(block).build())

    /** 요청을 보내고 응답 바디를 끝까지 읽어 돌려준다. */
    private fun call(request: Request, client: OkHttpClient = this.client): String =
        client.newCall(request).execute().use { it.body.string() }

    private val sentRequest: Message.NetworkRequest get() = events.filterIsInstance<Message.NetworkRequest>().single()
    private val sentResponse: Message.NetworkResponse get() = events.filterIsInstance<Message.NetworkResponse>().single()
    private val sentFailure: Message.NetworkFailure get() = events.filterIsInstance<Message.NetworkFailure>().single()

    private fun List<HttpHeader>.named(name: String) = filter { it.name.equals(name, ignoreCase = true) }

    private fun HttpBody?.text() = this!!.data.decodeToString()

    /** `writeTo`가 불린 횟수를 세는 바디. */
    private class CountingBody(
        private val content: String,
        private val oneShot: Boolean = false,
        private val onWrite: (attempt: Int) -> Unit = {},
    ) : RequestBody() {
        var writes = 0
            private set

        override fun contentType(): MediaType = "text/plain".toMediaType()

        override fun isOneShot() = oneShot

        override fun writeTo(sink: BufferedSink) {
            onWrite(++writes)
            sink.writeUtf8(content)
        }
    }

    // --- 수집 시점 ---

    @Test
    fun `FR-CON-07 NFR-PERF-06 Host와 연결되지 않은 동안에는 기록 없이 요청과 응답을 그대로 통과시킨다`() {
        enqueue(code = 201) { addHeader("X-Reply", "1") }
        val body = CountingBody("payload")

        val response = client.newCall(request().header("Authorization", "secret").post(body).build()).execute()

        response.use {
            assertEquals(201, it.code)
            assertEquals("1", it.header("X-Reply"))
            assertEquals("hello", it.body.string())
        }
        assertEquals(1, body.writes, "수집하지 않는데 요청 바디를 한 번 더 읽었다")
        assertEquals("secret", server.takeRequest().headers["Authorization"], "앱의 실제 요청 헤더는 가리지 않는다")
        connect()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `FR-CON-07 연결 전에 시작한 요청은 도중에 연결되어도 기록하지 않는다`() {
        enqueue()
        val response = client.newCall(request().build()).execute()
        connect()

        response.use { it.body.string() }

        assertTrue(events.isEmpty(), "$events")
    }

    @Test
    fun `FR-CON-07 요청 도중에 세션이 바뀌면 응답 이벤트는 새 세션으로 가지 않는다`() {
        enqueue()
        val old = CopyOnWriteArrayList<Message>()
        connect { old += it }
        val response = client.newCall(request().build()).execute()

        connect()
        response.use { it.body.string() }

        assertTrue(events.isEmpty(), "새 세션이 짝 없는 응답을 받았다: $events")
        assertEquals(2, old.size, "요청을 시작한 세션의 sink로 간다 (끝난 세션의 sink는 버린다)")
    }

    @Test
    fun `FR-SDK-03 network 설정을 끄면 연결 중에도 수집하지 않는다`() {
        connect()
        Artemis.configure { network = false }
        enqueue()

        assertEquals("hello", call(request().build()))

        assertTrue(events.isEmpty())
    }

    // --- 이벤트 내용 ---

    @Test
    fun `FR-NET-01 FR-NET-02 요청의 URL 메서드 헤더 시각 바디를 담는다`() {
        connect()
        enqueue()
        val before = System.currentTimeMillis()

        call(
            request("/items?q=1").header("X-Trace", "abc")
                .put("""{"a":1}""".toRequestBody("application/json".toMediaType())).build(),
        )

        val sent = sentRequest
        assertEquals("PUT", sent.method)
        assertEquals(server.url("/items?q=1").toString(), sent.url)
        assertTrue(sent.startTimeMs in before..System.currentTimeMillis())
        assertEquals("abc", sent.headers.named("X-Trace").single().value)
        assertEquals("""{"a":1}""", sent.body.text())
        assertEquals(7, sent.body!!.totalSize)
        assertFalse(sent.body!!.truncated)
    }

    @Test
    fun `FR-NET-02 OkHttp가 바디를 보고 붙이는 Content-Type과 Content-Length도 담는다`() {
        connect()
        enqueue()

        call(request().post("abc".toRequestBody("text/plain".toMediaType())).build())

        val wire = server.takeRequest().headers
        assertEquals(wire["Content-Type"], sentRequest.headers.named("Content-Type").single().value)
        assertEquals(wire["Content-Length"], sentRequest.headers.named("Content-Length").single().value)
    }

    @Test
    fun `FR-NET-02 바디가 없는 요청은 바디를 비우고 빈 바디는 길이 0으로 구분한다`() {
        connect()
        enqueue()
        call(request().build())
        assertNull(sentRequest.body)

        events.clear()
        enqueue()
        call(request().post(ByteArray(0).toRequestBody()).build())
        assertEquals(HttpBody(ByteArray(0), 0, truncated = false), sentRequest.body)
    }

    @Test
    fun `FR-NET-02 요청 이벤트는 서버가 요청을 받기 전에 나간다`() {
        connect()
        var atArrival = emptyList<Message>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                atArrival = events.toList()
                return MockResponse.Builder().body("ok").build()
            }
        }

        call(request().build())

        assertTrue(atArrival.single() is Message.NetworkRequest, "$atArrival")
    }

    @Test
    fun `FR-NET-03 응답의 상태 코드 헤더 바디 크기 소요 시간을 같은 id로 담는다`() {
        connect()
        enqueue("not found", code = 404) {
            addHeader("Content-Type", "text/plain")
            headersDelay(50, TimeUnit.MILLISECONDS)
        }

        call(request().build())

        val response = sentResponse
        assertEquals(sentRequest.id, response.id)
        assertEquals(404, response.statusCode)
        assertEquals("text/plain", response.headers.named("Content-Type").single().value)
        assertEquals("not found", response.body.text())
        assertEquals(9, response.body!!.totalSize)
        assertFalse(response.body!!.truncated)
        assertTrue(response.durationMs >= 50, "${response.durationMs}")
    }

    @Test
    fun `FR-NET-01 요청마다 id가 다르다`() {
        connect()
        repeat(2) {
            enqueue()
            call(request().build())
        }

        val ids = events.filterIsInstance<Message.NetworkRequest>().map { it.id }
        assertNotEquals(ids[0], ids[1])
    }

    @Test
    fun `FR-NET-03 NFR-PERF-01 응답 이벤트는 앱이 바디를 다 읽은 뒤에 나간다`() {
        connect()
        enqueue()

        client.newCall(request().build()).execute().use {
            assertEquals(1, events.size, "앱이 읽기 전에 바디를 먼저 받아 갔다: $events")
            it.body.string()
            assertEquals(2, events.size)
        }
        assertEquals(2, events.size, "끝 이벤트는 하나다")
    }

    @Test
    fun `FR-NET-03 앱이 바디를 읽지 않고 닫으면 알려진 크기와 함께 잘린 것으로 보낸다`() {
        connect()
        enqueue("x".repeat(100_000))

        client.newCall(request().build()).execute().close()

        val body = sentResponse.body!!
        assertEquals(100_000, body.totalSize)
        assertTrue(body.truncated)
        assertTrue(body.data.size < 100_000)
    }

    @Test
    fun `FR-NET-03 길이를 알리지 않는 응답은 다 읽은 크기를 담는다`() {
        connect()
        server.enqueue(MockResponse.Builder().chunkedBody("chunked body", 3).build())

        assertEquals("chunked body", call(request().build()))

        assertEquals(HttpBody("chunked body".encodeToByteArray(), 12, truncated = false), sentResponse.body)
    }

    @Test
    fun `FR-NET-03 gzip 응답은 앱이 받는 것과 같이 압축이 풀린 바디를 담는다`() {
        connect()
        val compressed = Buffer().also { buffer -> GzipSink(buffer).buffer().use { it.writeUtf8("compressed text") } }
        server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(compressed).build())

        assertEquals("compressed text", call(request().build()))

        assertEquals("compressed text", sentResponse.body.text())
        assertEquals(15, sentResponse.body!!.totalSize)
    }

    @Test
    fun `FR-NET-03 바디가 없는 응답은 앱이 닫지 않아도 바로 보낸다`() {
        connect()
        enqueue("", code = 200)
        enqueue("", code = 204)
        enqueue("", code = 304)

        val responses = List(3) { client.newCall(request().build()).execute() }
        val sent = events.filterIsInstance<Message.NetworkResponse>()
        responses.forEach { it.close() }

        assertEquals(listOf(200, 204, 304), sent.map { it.statusCode })
        assertEquals(HttpBody(ByteArray(0), 0, truncated = false), sent[0].body, "길이 0인 바디")
        assertNull(sent[1].body)
        assertNull(sent[2].body)
        assertEquals(3, events.filterIsInstance<Message.NetworkResponse>().size, "닫을 때 또 보내지 않는다")
    }

    @Test
    fun `FR-NET-03 HEAD 응답은 바디 없이 바로 보낸다`() {
        connect()
        server.enqueue(MockResponse.Builder().addHeader("Content-Length", "10").build())

        client.newCall(request().head().build()).execute().use {
            assertNull(sentResponse.body)
        }
    }

    // --- 실패 ---

    @Test
    fun `FR-NET-05 연결하지 못한 요청을 실패 사유와 함께 기록한다`() {
        connect()
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        assertFailsWith<IOException> { call(Request.Builder().url("http://127.0.0.1:$port/").build()) }

        assertEquals(sentRequest.id, sentFailure.id)
        assertTrue("ConnectException" in sentFailure.reason, sentFailure.reason)
        assertTrue(sentFailure.durationMs >= 0)
    }

    @Test
    fun `FR-NET-05 응답 타임아웃을 기록한다`() {
        connect()
        enqueue { onResponseStart(SocketEffect.Stall) }
        val impatient = client.newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build()

        assertFailsWith<SocketTimeoutException> { call(request().build(), impatient) }

        assertTrue("SocketTimeoutException" in sentFailure.reason, sentFailure.reason)
        assertTrue(sentFailure.durationMs >= 100, "${sentFailure.durationMs}")
    }

    @Test
    fun `FR-NET-05 NFR-REL-01 앱은 원래 예외를 그대로 받는다`() {
        connect()
        listOf(IOException("원래 예외"), IllegalStateException("다른 인터셉터의 버그")).forEach { original ->
            events.clear()
            val failing = client.newBuilder().addInterceptor(Interceptor { throw original }).build()

            val thrown = assertFailsWith<Exception> { call(request().build(), failing) }

            assertSame(original, thrown)
            assertTrue(original.message!! in sentFailure.reason, sentFailure.reason)
        }
    }

    @Test
    fun `FR-NET-05 응답 바디를 받다가 끊기면 상태 코드를 적은 실패로 기록한다`() {
        connect()
        enqueue("x".repeat(100_000)) { onResponseBody(SocketEffect.ShutdownConnection) }

        client.newCall(request().build()).execute().use { response ->
            assertFailsWith<IOException> { response.body.string() }
        }

        assertEquals(2, events.size, "$events")
        assertTrue("HTTP 200" in sentFailure.reason, sentFailure.reason)
    }

    // --- 마스킹 ---

    @Test
    fun `NFR-SEC-03 FR-NET-06 NFR-SEC-05 설정하지 않아도 요청과 응답의 민감 헤더를 가려 보낸다`() {
        connect()
        enqueue {
            addHeader("Set-Cookie", "session=server-secret")
            addHeader("Set-Cookie", "second=other-secret")
            addHeader("X-Plain", "visible")
        }

        val response = client.newCall(
            request().header("authorization", "Bearer app-secret").header("Cookie", "c=1")
                .header("Proxy-Authorization", "p").header("X-Plain", "visible").build(),
        ).execute()

        response.use {
            assertEquals(listOf("session=server-secret", "second=other-secret"), it.headers("Set-Cookie"), "앱이 받는 헤더")
            it.body.string()
        }
        listOf("Authorization", "Cookie", "Proxy-Authorization").forEach { name ->
            assertEquals(HttpHeader(name, "<masked>", masked = true).value, sentRequest.headers.named(name).single().value)
            assertTrue(sentRequest.headers.named(name).single().masked)
        }
        assertEquals(List(2) { "<masked>" }, sentResponse.headers.named("Set-Cookie").map { it.value })
        assertTrue(sentResponse.headers.named("Set-Cookie").all { it.masked })
        assertEquals(HttpHeader("X-Plain", "visible"), sentRequest.headers.named("X-Plain").single())
        assertEquals(HttpHeader("X-Plain", "visible"), sentResponse.headers.named("X-Plain").single())
        assertEquals("Bearer app-secret", server.takeRequest().headers["Authorization"], "앱의 실제 요청 헤더")
        assertFalse("secret" in events.toString(), "가린 값이 이벤트에 남았다")
    }

    @Test
    fun `FR-NET-06 FR-SDK-03 사용자가 추가하고 해제한 마스킹 대상이 반영된다`() {
        connect()
        Artemis.configure {
            maskHeader("X-Api-Key")
            unmaskHeader("Cookie")
        }
        enqueue { addHeader("x-api-key", "from-server") }

        call(request().header("X-API-KEY", "key").header("Cookie", "c=1").build())

        assertTrue(sentRequest.headers.named("X-Api-Key").single().masked)
        assertEquals(HttpHeader("Cookie", "c=1"), sentRequest.headers.named("Cookie").single())
        assertTrue(sentResponse.headers.named("x-api-key").single().masked)
    }

    @Test
    fun `FR-NET-06 다른 application 인터셉터 뒤에 추가하면 그 인터셉터가 붙인 헤더도 가려서 보인다`() {
        connect()
        val withAuth = OkHttpClient.Builder()
            .addInterceptor(Interceptor { it.proceed(it.request().newBuilder().header("Authorization", "t").build()) })
            .addInterceptor(ArtemisInterceptor())
            .build()
        enqueue()

        call(request().build(), withAuth)

        assertTrue(sentRequest.headers.named("Authorization").single().masked)
    }

    // --- 바디 상한 ---

    @Test
    fun `FR-NET-04 상한을 넘은 요청과 응답 바디는 앞부분만 보내고 잘렸다고 표시한다`() {
        connect()
        Artemis.configure { maxBodyBytes = 10 }
        val requestText = "r".repeat(50_000)
        val responseText = "s".repeat(60_000)
        enqueue(responseText)

        val received = call(request().post(requestText.toRequestBody("text/plain".toMediaType())).build())

        assertEquals(responseText, received, "앱은 전체를 받는다")
        assertEquals(requestText, server.takeRequest().body!!.utf8(), "서버는 전체를 받는다")
        assertEquals(HttpBody("r".repeat(10).encodeToByteArray(), 50_000, truncated = true), sentRequest.body)
        assertEquals(HttpBody("s".repeat(10).encodeToByteArray(), 60_000, truncated = true), sentResponse.body)
    }

    @Test
    fun `FR-NET-04 길이를 모르는 바디도 상한에서 자른다`() {
        connect()
        Artemis.configure { maxBodyBytes = 10 }
        server.enqueue(MockResponse.Builder().chunkedBody("y".repeat(100), 7).build())
        val streaming = object : RequestBody() {
            override fun contentType(): MediaType? = null
            override fun writeTo(sink: BufferedSink) {
                repeat(100) { sink.writeUtf8("z") }
            }
        }

        call(request().post(streaming).build())

        assertEquals(HttpBody("z".repeat(10).encodeToByteArray(), HttpBody.UNKNOWN_SIZE, truncated = true), sentRequest.body)
        assertEquals(HttpBody("y".repeat(10).encodeToByteArray(), 100, truncated = true), sentResponse.body)
        assertEquals("z".repeat(100), server.takeRequest().body!!.utf8())
    }

    @Test
    fun `FR-NET-04 상한과 크기가 같으면 잘리지 않고 상한이 0이면 크기만 보낸다`() {
        connect()
        Artemis.configure { maxBodyBytes = 5 }
        enqueue("12345")
        call(request().post("abcde".toRequestBody()).build())
        assertEquals(HttpBody("abcde".encodeToByteArray(), 5, truncated = false), sentRequest.body)
        assertEquals(HttpBody("12345".encodeToByteArray(), 5, truncated = false), sentResponse.body)

        events.clear()
        Artemis.configure { maxBodyBytes = 0 }
        enqueue("12345")
        val body = CountingBody("abcde")
        assertEquals("12345", call(request().post(body).build()))
        assertEquals(HttpBody(ByteArray(0), -1, truncated = true), sentRequest.body)
        assertEquals(1, body.writes)
        assertEquals(HttpBody(ByteArray(0), 5, truncated = true), sentResponse.body)
    }

    @Test
    fun `FR-NET-04 설정한 상한이 커도 바디 하나는 4MiB까지만 담는다`() {
        connect()
        Artemis.configure { maxBodyBytes = Long.MAX_VALUE }
        val size = NetworkCapture.MAX_CAPTURED_BODY_BYTES.toInt() + 1
        enqueue("a".repeat(size))

        assertEquals(size, call(request().post(ByteArray(size).toRequestBody()).build()).length)

        listOf(sentRequest.body!!, sentResponse.body!!).forEach {
            assertEquals(NetworkCapture.MAX_CAPTURED_BODY_BYTES.toInt(), it.data.size)
            assertEquals(size.toLong(), it.totalSize)
            assertTrue(it.truncated)
        }
    }

    // --- 비간섭 ---

    @Test
    fun `NFR-REL-01 앱이 받는 바디는 조금씩 읽거나 미리 엿봐도 원래 바이트와 같다`() {
        connect()
        Artemis.configure { maxBodyBytes = 1_000 }
        val original = Random(1).nextBytes(100_000)
        server.enqueue(MockResponse.Builder().body(Buffer().write(original)).build())

        val received = Buffer()
        client.newCall(request().build()).execute().use { response ->
            assertEquals(original.size.toLong(), response.body.contentLength())
            assertContentEquals(original.copyOf(20_000), response.peekBody(20_000).bytes())
            val source = response.body.source()
            while (source.read(received, 333) != -1L) continue
        }

        assertContentEquals(original, received.readByteArray())
        assertContentEquals(original.copyOf(1_000), sentResponse.body!!.data, "엿본 바이트를 두 번 담지 않는다")
        assertEquals(original.size.toLong(), sentResponse.body!!.totalSize)
    }

    @Test
    fun `NFR-REL-01 one-shot이 아닌 요청 바디도 앱의 writeTo를 한 번만 부른다`() {
        // 사본을 따로 만들려고 writeTo를 한 번 더 부르면, isOneShot을 구현하지 않은 바디(InputStream 기반,
        // 업로드 진행률 래퍼 등)는 실제 요청이 빈 바디로 나가거나 진행률이 두 번 오른다.
        connect()
        enqueue()
        val body = CountingBody("payload")

        call(request().post(body).build())

        assertEquals(1, body.writes, "앱의 바디를 Artemis가 따로 읽었다")
        assertEquals("payload", server.takeRequest().body!!.utf8())
        assertEquals(HttpBody("payload".encodeToByteArray(), 7, truncated = false), sentRequest.body)
    }

    @Test
    fun `NFR-REL-01 FR-NET-02 one-shot 바디도 한 번만 쓰고 보낸 바이트를 그대로 담는다`() {
        connect()
        enqueue()
        val body = CountingBody("only once", oneShot = true)

        call(request().post(body).build())

        assertEquals(1, body.writes)
        assertEquals("only once", server.takeRequest().body!!.utf8())
        assertEquals(HttpBody("only once".encodeToByteArray(), 9, truncated = false), sentRequest.body)
    }

    @Test
    fun `NFR-REL-01 FR-NET-05 바디를 쓰다 실패하면 앱은 그 예외를 받고 Host에는 잘린 요청과 실패가 간다`() {
        connect()
        enqueue()
        val body = CountingBody("payload", onWrite = { throw IOException("파일 읽기 실패") })

        val thrown = assertFailsWith<IOException> { call(request().post(body).build()) }

        assertEquals("파일 읽기 실패", thrown.message, "앱은 Artemis가 없을 때와 같은 예외를 받는다")
        assertTrue(sentRequest.body!!.truncated)
        assertTrue(sentFailure.reason.contains("파일 읽기 실패"), sentFailure.reason)
        assertEquals(listOf(sentRequest.id, sentFailure.id), events.map { (it as? Message.NetworkRequest)?.id ?: (it as Message.NetworkFailure).id })
    }

    @Test
    fun `FR-NET-04 NFR-PERF-01 이미지 같은 바이너리 바디는 담지 않고 크기만 보낸다`() {
        connect()
        val image = Random(1).nextBytes(10_000)
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "image/png").body(Buffer().write(image)).build())
        val upload = Random(2).nextBytes(5_000)

        val received = client.newCall(
            request().post(upload.toRequestBody("application/octet-stream".toMediaType())).build(),
        ).execute().use { it.body.bytes() }

        assertContentEquals(image, received, "앱은 바디를 그대로 받는다")
        assertEquals(HttpBody(ByteArray(0), 10_000, truncated = true), sentResponse.body)
        assertEquals(HttpBody(ByteArray(0), 5_000, truncated = true), sentRequest.body)
    }

    @Test
    fun `FR-NET-03 응답을 감싸지 못해도 Host의 행이 진행 중으로 남지 않는다`() {
        connect()
        enqueue("hello")
        // Artemis 뒤에서 응답 바디를 바꿔, 크기를 물으면 예외를 던지게 한다. Artemis가 응답을 감싸는 데 실패한다.
        val broken = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            val original = response.body
            response.newBuilder().body(object : okhttp3.ResponseBody() {
                override fun contentType() = original.contentType()
                override fun contentLength(): Long = throw IllegalStateException("주입한 실패")
                override fun source() = original.source()
            }).build()
        }
        val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).addInterceptor(broken).build()

        val text = client.newCall(request().build()).execute().use { it.body.source().readUtf8() }

        assertEquals("hello", text, "앱은 원래 응답을 받는다")
        assertEquals(200, sentResponse.statusCode)
        assertNull(sentResponse.body)
    }

    @Test
    fun `NFR-REL-01 WebSocket은 그대로 열려 메시지가 오가고 업그레이드 응답만 바디 없이 보낸다`() {
        connect()
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        webSocket.send("echo $text")
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                },
            ).build(),
        )
        val received = CompletableFuture<String>()
        val socket = client.newWebSocket(
            request().build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    received.complete(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    received.completeExceptionally(t)
                }
            },
        )
        socket.send("ping")

        assertEquals("echo ping", received.get(5, TimeUnit.SECONDS))
        socket.close(1000, null)
        assertEquals(101, sentResponse.statusCode)
        assertNull(sentResponse.body)
    }

    @Test
    fun `NFR-REL-01 이벤트를 넘기는 데 실패해도 앱의 요청 응답 예외는 그대로다`() {
        listOf<Throwable>(IllegalStateException("버퍼 실패"), OutOfMemoryError("시험")).forEach { failure ->
            connect { throw failure }
            enqueue()
            assertEquals("hello", call(request().post("p".toRequestBody()).build()))

            // 요청 이벤트는 성공하고 끝 이벤트에서만 실패하는 경우
            connect { if (it !is Message.NetworkRequest) throw failure }
            enqueue()
            assertEquals("hello", call(request().build()))
            enqueue("", code = 204)
            assertEquals("", call(request().build()))

            val original = IOException("원래 예외")
            val failing = client.newBuilder().addInterceptor(Interceptor { throw original }).build()
            assertSame(original, assertFailsWith<IOException> { call(request().build(), failing) })
        }
    }
}
