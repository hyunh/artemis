package hyunh.artemis.sdk

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NoopTest {
    @Test
    fun `FR-SDK-02 no-op의 설정은 아무 일도 하지 않는다`() {
        var ran = false
        Artemis.configure { ran = true }
        assertFalse(ran, "no-op은 설정 블록을 실행하지 않는다")
    }

    @Test
    fun `FR-SDK-02 no-op은 꺼져 있다고 알린다`() {
        assertFalse(Artemis.isEnabled)
    }

    @Test
    fun `FR-SDK-02 no-op 인터셉터는 요청과 응답을 그대로 통과시킨다`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val client = OkHttpClient.Builder().addInterceptor(ArtemisInterceptor()).build()

            client.newCall(Request.Builder().url(server.url("/")).build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("ok", it.body.string())
            }
        }
    }
}
