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
    fun `FR-SDK-02 configuring the no-op does nothing`() {
        var ran = false
        Artemis.configure { ran = true }
        assertFalse(ran, "the no-op does not run the configuration block")
    }

    @Test
    fun `FR-SDK-02 the no-op reports itself as disabled`() {
        assertFalse(Artemis.isEnabled)
    }

    @Test
    fun `FR-SDK-02 the no-op interceptor passes requests and responses through unchanged`() {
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
