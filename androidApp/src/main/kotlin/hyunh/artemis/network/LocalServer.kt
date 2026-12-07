package hyunh.artemis.network

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okio.Buffer
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * HTTP server listening on `127.0.0.1` inside the app process. Every network scenario sends its requests here, so the
 * results are the same even if the device has no internet access.
 *
 * Returns a fixed response per path. It is network access, so [start] it off the main thread.
 */
class LocalServer {
    private val server = MockWebServer()

    /** A port nobody listens on. Used to cause a connection refusal. */
    val closedPort: Int = ServerSocket(0, 1, LOOPBACK).use { it.localPort }

    fun start() {
        server.dispatcher = Routes
        server.start(LOOPBACK, 0)
    }

    /**
     * Request URL, with the host written as an IP. `server.url()` uses the address's host name, which on some devices
     * becomes the IPv6 loopback `ip6-localhost` and does not match the cleartext allow list (127.0.0.1).
     */
    fun url(path: String): String = "http://$HOST:${server.port}$path"

    fun close() = server.close()

    private object Routes : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            return when {
                path == "/echo" -> json(
                    """{"method":"${request.method}","receivedBytes":${request.body?.size ?: 0},"items":[1,2,3]}""",
                )
                path.startsWith("/status/") -> status(path.removePrefix("/status/").toIntOrNull() ?: 400)
                path == "/json" -> json(
                    """{"user":{"id":42,"name":"Artemis","roles":["admin","dev"]},"active":true,"score":9.5,"tags":[]}""",
                )
                path == "/text" -> MockResponse.Builder()
                    .addHeader("Content-Type", "text/plain; charset=utf-8")
                    .body("Plain text response.\nSecond line.")
                    .build()
                path == "/binary" -> MockResponse.Builder()
                    .addHeader("Content-Type", "image/png")
                    .body(Buffer().write(PNG_SIGNATURE).write(Random(1).nextBytes(1_024)))
                    .build()
                path == "/empty" -> MockResponse.Builder().code(204).build()
                path == "/large" -> MockResponse.Builder()
                    .addHeader("Content-Type", "text/plain")
                    .body("0123456789abcdef".repeat(LARGE_BODY_BYTES / 16))
                    .build()
                path == "/slow" -> MockResponse.Builder().headersDelay(SLOW_DELAY_SECONDS, TimeUnit.SECONDS).body("late").build()
                path == "/headers" -> MockResponse.Builder()
                    .headers(
                        headersOf(
                            "Set-Cookie", "session=server-secret; HttpOnly",
                            "X-Api-Key", "response-api-key",
                            "X-Custom", "visible",
                            "Content-Type", "application/json",
                        ),
                    )
                    .body("""{"headers":"returned"}""")
                    .build()
                else -> status(404)
            }
        }

        private fun json(body: String) = MockResponse.Builder()
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

        private fun status(code: Int) = MockResponse.Builder().code(code).apply {
            if (code in 300..399) addHeader("Location", "/echo")
            addHeader("Content-Type", "text/plain")
            body("status $code")
        }.build()
    }

    companion object {
        const val HOST = "127.0.0.1"
        private val LOOPBACK: InetAddress = InetAddress.getByName(HOST)

        /** A size over the SDK's default body limit (4MiB) that causes truncation. */
        const val LARGE_BODY_BYTES = 5 * 1_048_576

        /** Delays the response for longer than the app's read timeout. */
        const val SLOW_DELAY_SECONDS = 5L

        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
