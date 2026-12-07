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

/** Runs the interceptor compiled against the minimum version (4.x) on the latest OkHttp (5.x). */
class ArtemisInterceptorTest {
    private val server = MockWebServer().apply { start() }
    private val events = CopyOnWriteArrayList<Message>()
    private val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()

    /** Sets up a connected Host. Captured events go to [sink]. */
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

    /** Sends the request and returns the response body read to the end. */
    private fun call(request: Request, client: OkHttpClient = this.client): String =
        client.newCall(request).execute().use { it.body.string() }

    private val sentRequest: Message.NetworkRequest get() = events.filterIsInstance<Message.NetworkRequest>().single()
    private val sentResponse: Message.NetworkResponse get() = events.filterIsInstance<Message.NetworkResponse>().single()
    private val sentFailure: Message.NetworkFailure get() = events.filterIsInstance<Message.NetworkFailure>().single()

    private fun List<HttpHeader>.named(name: String) = filter { it.name.equals(name, ignoreCase = true) }

    private fun HttpBody?.text() = this!!.data.decodeToString()

    /** A body counting how many times `writeTo` was called. */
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

    // --- When capture happens ---

    @Test
    fun `FR-CON-07 NFR-PERF-06 while not connected to the Host requests and responses pass through unchanged without recording`() {
        enqueue(code = 201) { addHeader("X-Reply", "1") }
        val body = CountingBody("payload")

        val response = client.newCall(request().header("Authorization", "secret").post(body).build()).execute()

        response.use {
            assertEquals(201, it.code)
            assertEquals("1", it.header("X-Reply"))
            assertEquals("hello", it.body.string())
        }
        assertEquals(1, body.writes, "read the request body again although not capturing")
        assertEquals("secret", server.takeRequest().headers["Authorization"], "the app's actual request header is not masked")
        connect()
        assertTrue(events.isEmpty())
    }

    @Test
    fun `FR-CON-07 a request started before connecting is not recorded even if a connection happens midway`() {
        enqueue()
        val response = client.newCall(request().build()).execute()
        connect()

        response.use { it.body.string() }

        assertTrue(events.isEmpty(), "$events")
    }

    @Test
    fun `FR-CON-07 if the session changes mid-request the response event does not go to the new session`() {
        enqueue()
        val old = CopyOnWriteArrayList<Message>()
        connect { old += it }
        val response = client.newCall(request().build()).execute()

        connect()
        response.use { it.body.string() }

        assertTrue(events.isEmpty(), "the new session received an unpaired response: $events")
        assertEquals(2, old.size, "goes to the sink of the session that started the request (an ended session's sink discards it)")
    }

    @Test
    fun `FR-SDK-03 with the network setting off nothing is captured even while connected`() {
        connect()
        Artemis.configure { network = false }
        enqueue()

        assertEquals("hello", call(request().build()))

        assertTrue(events.isEmpty())
    }

    // --- Event contents ---

    @Test
    fun `FR-NET-01 FR-NET-02 the request URL method headers time and body are captured`() {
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
    fun `FR-NET-02 Content-Type and Content-Length that OkHttp derives from the body are captured too`() {
        connect()
        enqueue()

        call(request().post("abc".toRequestBody("text/plain".toMediaType())).build())

        val wire = server.takeRequest().headers
        assertEquals(wire["Content-Type"], sentRequest.headers.named("Content-Type").single().value)
        assertEquals(wire["Content-Length"], sentRequest.headers.named("Content-Length").single().value)
    }

    @Test
    fun `FR-NET-02 a request without a body has no body and an empty body is distinguished by length 0`() {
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
    fun `FR-NET-02 the request event goes out before the server receives the request`() {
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
    fun `FR-NET-03 the response status code headers body size and duration are captured under the same id`() {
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
    fun `FR-NET-01 each request has a different id`() {
        connect()
        repeat(2) {
            enqueue()
            call(request().build())
        }

        val ids = events.filterIsInstance<Message.NetworkRequest>().map { it.id }
        assertNotEquals(ids[0], ids[1])
    }

    @Test
    fun `FR-NET-03 NFR-PERF-01 the response event goes out after the app has read the whole body`() {
        connect()
        enqueue()

        client.newCall(request().build()).execute().use {
            assertEquals(1, events.size, "the body was taken before the app read it: $events")
            it.body.string()
            assertEquals(2, events.size)
        }
        assertEquals(2, events.size, "there is one end event")
    }

    @Test
    fun `FR-NET-03 when the app closes the body without reading it is sent as truncated with the known size`() {
        connect()
        enqueue("x".repeat(100_000))

        client.newCall(request().build()).execute().close()

        val body = sentResponse.body!!
        assertEquals(100_000, body.totalSize)
        assertTrue(body.truncated)
        assertTrue(body.data.size < 100_000)
    }

    @Test
    fun `FR-NET-03 a response without a declared length records the size read to the end`() {
        connect()
        server.enqueue(MockResponse.Builder().chunkedBody("chunked body", 3).build())

        assertEquals("chunked body", call(request().build()))

        assertEquals(HttpBody("chunked body".encodeToByteArray(), 12, truncated = false), sentResponse.body)
    }

    @Test
    fun `FR-NET-03 a gzip response captures the decompressed body as the app receives it`() {
        connect()
        val compressed = Buffer().also { buffer -> GzipSink(buffer).buffer().use { it.writeUtf8("compressed text") } }
        server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(compressed).build())

        assertEquals("compressed text", call(request().build()))

        assertEquals("compressed text", sentResponse.body.text())
        assertEquals(15, sentResponse.body!!.totalSize)
    }

    @Test
    fun `FR-NET-03 a response without a body is sent right away even if the app does not close it`() {
        connect()
        enqueue("", code = 200)
        enqueue("", code = 204)
        enqueue("", code = 304)

        val responses = List(3) { client.newCall(request().build()).execute() }
        val sent = events.filterIsInstance<Message.NetworkResponse>()
        responses.forEach { it.close() }

        assertEquals(listOf(200, 204, 304), sent.map { it.statusCode })
        assertEquals(HttpBody(ByteArray(0), 0, truncated = false), sent[0].body, "zero-length body")
        assertNull(sent[1].body)
        assertNull(sent[2].body)
        assertEquals(3, events.filterIsInstance<Message.NetworkResponse>().size, "not sent again on close")
    }

    @Test
    fun `FR-NET-03 a HEAD response is sent right away without a body`() {
        connect()
        server.enqueue(MockResponse.Builder().addHeader("Content-Length", "10").build())

        client.newCall(request().head().build()).execute().use {
            assertNull(sentResponse.body)
        }
    }

    // --- Failures ---

    @Test
    fun `FR-NET-05 a request that failed to connect is recorded with the failure reason`() {
        connect()
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        assertFailsWith<IOException> { call(Request.Builder().url("http://127.0.0.1:$port/").build()) }

        assertEquals(sentRequest.id, sentFailure.id)
        assertTrue("ConnectException" in sentFailure.reason, sentFailure.reason)
        assertTrue(sentFailure.durationMs >= 0)
    }

    @Test
    fun `FR-NET-05 a response timeout is recorded`() {
        connect()
        enqueue { onResponseStart(SocketEffect.Stall) }
        val impatient = client.newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build()

        assertFailsWith<SocketTimeoutException> { call(request().build(), impatient) }

        assertTrue("SocketTimeoutException" in sentFailure.reason, sentFailure.reason)
        assertTrue(sentFailure.durationMs >= 100, "${sentFailure.durationMs}")
    }

    @Test
    fun `FR-NET-05 NFR-REL-01 the app receives the original exception unchanged`() {
        connect()
        listOf(IOException("original exception"), IllegalStateException("bug in another interceptor")).forEach { original ->
            events.clear()
            val failing = client.newBuilder().addInterceptor(Interceptor { throw original }).build()

            val thrown = assertFailsWith<Exception> { call(request().build(), failing) }

            assertSame(original, thrown)
            assertTrue(original.message!! in sentFailure.reason, sentFailure.reason)
        }
    }

    @Test
    fun `FR-NET-05 a disconnect while receiving the response body is recorded as a failure with the status code`() {
        connect()
        enqueue("x".repeat(100_000)) { onResponseBody(SocketEffect.ShutdownConnection) }

        client.newCall(request().build()).execute().use { response ->
            assertFailsWith<IOException> { response.body.string() }
        }

        assertEquals(2, events.size, "$events")
        assertTrue("HTTP 200" in sentFailure.reason, sentFailure.reason)
    }

    // --- Masking ---

    @Test
    fun `NFR-SEC-03 FR-NET-06 NFR-SEC-05 sensitive request and response headers are masked without configuration`() {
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
            assertEquals(listOf("session=server-secret", "second=other-secret"), it.headers("Set-Cookie"), "headers the app receives")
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
        assertEquals("Bearer app-secret", server.takeRequest().headers["Authorization"], "the app's actual request header")
        assertFalse("secret" in events.toString(), "a masked value remained in the events")
    }

    @Test
    fun `FR-NET-06 FR-SDK-03 masked headers added and removed by the user are applied`() {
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
    fun `FR-NET-06 when added after another application interceptor the headers it adds are visible and masked`() {
        connect()
        val withAuth = OkHttpClient.Builder()
            .addInterceptor(Interceptor { it.proceed(it.request().newBuilder().header("Authorization", "t").build()) })
            .addInterceptor(ArtemisInterceptor())
            .build()
        enqueue()

        call(request().build(), withAuth)

        assertTrue(sentRequest.headers.named("Authorization").single().masked)
    }

    // --- Body limit ---

    @Test
    fun `FR-NET-04 request and response bodies over the limit send only their beginning and are marked truncated`() {
        connect()
        Artemis.configure { maxBodyBytes = 10 }
        val requestText = "r".repeat(50_000)
        val responseText = "s".repeat(60_000)
        enqueue(responseText)

        val received = call(request().post(requestText.toRequestBody("text/plain".toMediaType())).build())

        assertEquals(responseText, received, "the app receives everything")
        assertEquals(requestText, server.takeRequest().body!!.utf8(), "the server receives everything")
        assertEquals(HttpBody("r".repeat(10).encodeToByteArray(), 50_000, truncated = true), sentRequest.body)
        assertEquals(HttpBody("s".repeat(10).encodeToByteArray(), 60_000, truncated = true), sentResponse.body)
    }

    @Test
    fun `FR-NET-04 a body of unknown length is also truncated at the limit`() {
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
    fun `FR-NET-04 a body equal to the limit is not truncated and a limit of 0 sends only the size`() {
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
    fun `FR-NET-04 a single body is captured up to 4MiB even with a larger configured limit`() {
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

    // --- Non-interference ---

    @Test
    fun `NFR-REL-01 the body the app receives equals the original bytes even when read in pieces or peeked`() {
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
        assertContentEquals(original.copyOf(1_000), sentResponse.body!!.data, "peeked bytes are not captured twice")
        assertEquals(original.size.toLong(), sentResponse.body!!.totalSize)
    }

    @Test
    fun `NFR-REL-01 the app writeTo is called only once even for a request body that is not one-shot`() {
        // If writeTo were called again to make a separate copy, bodies that do not implement isOneShot (InputStream-based,
        // upload progress wrappers, etc.) would send the real request with an empty body or advance progress twice.
        connect()
        enqueue()
        val body = CountingBody("payload")

        call(request().post(body).build())

        assertEquals(1, body.writes, "Artemis read the app's body separately")
        assertEquals("payload", server.takeRequest().body!!.utf8())
        assertEquals(HttpBody("payload".encodeToByteArray(), 7, truncated = false), sentRequest.body)
    }

    @Test
    fun `NFR-REL-01 FR-NET-02 a one-shot body is written only once and the sent bytes are captured as is`() {
        connect()
        enqueue()
        val body = CountingBody("only once", oneShot = true)

        call(request().post(body).build())

        assertEquals(1, body.writes)
        assertEquals("only once", server.takeRequest().body!!.utf8())
        assertEquals(HttpBody("only once".encodeToByteArray(), 9, truncated = false), sentRequest.body)
    }

    @Test
    fun `NFR-REL-01 FR-NET-05 when writing the body fails the app gets that exception and the Host gets a truncated request and a failure`() {
        connect()
        enqueue()
        val body = CountingBody("payload", onWrite = { throw IOException("file read failed") })

        val thrown = assertFailsWith<IOException> { call(request().post(body).build()) }

        assertEquals("file read failed", thrown.message, "the app receives the same exception as without Artemis")
        assertTrue(sentRequest.body!!.truncated)
        assertTrue(sentFailure.reason.contains("file read failed"), sentFailure.reason)
        assertEquals(listOf(sentRequest.id, sentFailure.id), events.map { (it as? Message.NetworkRequest)?.id ?: (it as Message.NetworkFailure).id })
    }

    @Test
    fun `FR-NET-04 NFR-PERF-01 binary bodies such as images are not captured and only their size is sent`() {
        connect()
        val image = Random(1).nextBytes(10_000)
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "image/png").body(Buffer().write(image)).build())
        val upload = Random(2).nextBytes(5_000)

        val received = client.newCall(
            request().post(upload.toRequestBody("application/octet-stream".toMediaType())).build(),
        ).execute().use { it.body.bytes() }

        assertContentEquals(image, received, "the app receives the body unchanged")
        assertEquals(HttpBody(ByteArray(0), 10_000, truncated = true), sentResponse.body)
        assertEquals(HttpBody(ByteArray(0), 5_000, truncated = true), sentRequest.body)
    }

    @Test
    fun `FR-NET-03 the Host row does not stay in progress even when the response cannot be wrapped`() {
        connect()
        enqueue("hello")
        // Behind Artemis, replace the response body with one that throws when asked for its size. Artemis fails to wrap
        // the response.
        val broken = Interceptor { chain ->
            val response = chain.proceed(chain.request())
            val original = response.body
            response.newBuilder().body(object : okhttp3.ResponseBody() {
                override fun contentType() = original.contentType()
                override fun contentLength(): Long = throw IllegalStateException("injected failure")
                override fun source() = original.source()
            }).build()
        }
        val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).addInterceptor(broken).build()

        val text = client.newCall(request().build()).execute().use { it.body.source().readUtf8() }

        assertEquals("hello", text, "the app receives the original response")
        assertEquals(200, sentResponse.statusCode)
        assertNull(sentResponse.body)
    }

    @Test
    fun `NFR-REL-01 a WebSocket opens as usual and exchanges messages and only the upgrade response is sent without a body`() {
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
    fun `NFR-REL-01 the app requests responses and exceptions are unchanged even when forwarding events fails`() {
        listOf<Throwable>(IllegalStateException("buffer failure"), OutOfMemoryError("test")).forEach { failure ->
            connect { throw failure }
            enqueue()
            assertEquals("hello", call(request().post("p".toRequestBody()).build()))

            // The request event succeeds and only the end event fails
            connect { if (it !is Message.NetworkRequest) throw failure }
            enqueue()
            assertEquals("hello", call(request().build()))
            enqueue("", code = 204)
            assertEquals("", call(request().build()))

            val original = IOException("original exception")
            val failing = client.newBuilder().addInterceptor(Interceptor { throw original }).build()
            assertSame(original, assertFailsWith<IOException> { call(request().build(), failing) })
        }
    }
}
