package hyunh.artemis.sdk

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** 하한 버전(4.x)으로 컴파일한 인터셉터를 최신 OkHttp(5.x)에서 돌린다. */
class ArtemisInterceptorTest {
    private val server = MockWebServer().apply { start() }

    @AfterTest
    fun tearDown() = server.close()

    @Test
    fun `FR-CON-07 Host와 연결되지 않은 동안에는 요청과 응답을 바꾸지 않고 그대로 통과시킨다`() {
        server.enqueue(MockResponse.Builder().code(201).addHeader("X-Reply", "1").body("hello").build())
        val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()

        val response = client.newCall(
            Request.Builder().url(server.url("/path")).header("Authorization", "secret").build(),
        ).execute()

        response.use {
            assertEquals(201, it.code)
            assertEquals("1", it.header("X-Reply"))
            assertEquals("hello", it.body.string())
        }
        val recorded = server.takeRequest()
        assertEquals("/path", recorded.url.encodedPath)
        assertEquals("secret", recorded.headers["Authorization"], "앱의 실제 요청 헤더는 가리지 않는다")
    }
}
