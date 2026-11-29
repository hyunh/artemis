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
 * 앱 프로세스 안에서 `127.0.0.1`로 뜨는 HTTP 서버. 모든 네트워크 시나리오가 이 서버로 요청을 보내므로
 * 기기에 외부 인터넷이 없어도 결과가 같다.
 *
 * 경로마다 정해진 응답을 돌려준다. 네트워크 접근이므로 메인 스레드가 아닌 곳에서 [start]한다.
 */
class LocalServer {
    private val server = MockWebServer()

    /** 아무도 듣지 않는 포트. 연결 거부를 일으키는 데 쓴다. */
    val closedPort: Int = ServerSocket(0, 1, LOOPBACK).use { it.localPort }

    fun start() {
        server.dispatcher = Routes
        server.start(LOOPBACK, 0)
    }

    /**
     * 요청 URL. 호스트를 IP로 적는다. `server.url()`은 주소의 호스트 이름을 쓰는데, 기기에 따라 IPv6 루프백의
     * `ip6-localhost`가 되어 평문 허용 목록(127.0.0.1)에 걸리지 않는다.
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

        /** SDK의 바디 상한 기본값(4MiB)을 넘겨 잘림을 일으키는 크기. */
        const val LARGE_BODY_BYTES = 5 * 1_048_576

        /** 앱의 읽기 타임아웃보다 길게 응답을 미룬다. */
        const val SLOW_DELAY_SECONDS = 5L

        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
