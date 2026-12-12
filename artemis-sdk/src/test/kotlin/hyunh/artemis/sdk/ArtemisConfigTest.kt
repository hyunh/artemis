package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.Settings
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArtemisConfigTest {
    private val current: Settings get() = Artemis.settings.current

    @AfterTest
    fun reset() {
        Artemis.settings.current = Settings()
    }

    @Test
    fun `NFR-SEC-03 FR-NET-06 without configuration the four sensitive headers are masked regardless of case`() {
        listOf("Authorization", "Cookie", "Set-Cookie", "Proxy-Authorization", "AUTHORIZATION", "set-cookie").forEach {
            assertTrue(current.isMasked(it), "$it is not masked by default")
        }
        assertFalse(current.isMasked("Content-Type"))
    }

    @Test
    fun `FR-NET-06 FR-SDK-03 masked headers can be added and default ones removed`() {
        Artemis.configure {
            maskHeader("X-Api-Key")
            unmaskHeader("COOKIE")
        }
        assertTrue(current.isMasked("x-api-key"))
        assertFalse(current.isMasked("Cookie"))
        assertTrue(current.isMasked("Authorization"), "default headers not removed must remain masked")
    }

    @Test
    fun `FR-SDK-03 network and layout are turned on and off separately`() {
        assertTrue(current.network && current.layout, "both are on by default")
        Artemis.configure { layout = false }
        assertFalse(current.layout)
        assertTrue(current.network, "turning layout off leaves network unchanged")
        Artemis.configure { network = false; layout = true }
        assertTrue(current.layout)
        assertFalse(current.network)
    }

    @Test
    fun `FR-SDK-03 storage reading is on by default and can be turned off on its own`() {
        assertTrue(current.storage, "on by default")
        Artemis.configure { storage = false }
        assertFalse(current.storage)
        assertTrue(current.network && current.layout, "turning storage off leaves the other features unchanged")
    }

    @Test
    fun `FR-SDK-03 settings accumulate and calling again changes them on top of the previous ones`() {
        Artemis.configure { maxBodyBytes = 1_000 }
        Artemis.configure { network = false }
        assertEquals(1_000, current.maxBodyBytes)
        assertFalse(current.network)
    }

    @Test
    fun `FR-NET-04 the body limit has a default and negative values count as 0`() {
        assertEquals(Settings.DEFAULT_MAX_BODY_BYTES, current.maxBodyBytes)
        Artemis.configure { maxBodyBytes = -1 }
        assertEquals(0, current.maxBodyBytes)
    }

    @Test
    fun `FR-SDK-03 settings are unchanged when the configuration block throws`() {
        Artemis.configure { maxBodyBytes = 1_000 }
        assertFailsWith<IllegalStateException> {
            Artemis.configure {
                maxBodyBytes = 5
                error("app code failure")
            }
        }
        assertEquals(1_000, current.maxBodyBytes)
    }

    @Test
    fun `FR-SDK-02 the working SDK reports itself as enabled`() {
        // The release no-op returns false from the same property. The app uses it to tell whether Artemis works in this build.
        assertTrue(Artemis.isEnabled)
    }

    @Test
    fun `NFR-SEC-05 a masked header value is a fixed string unrelated to the original value`() {
        // To avoid revealing traits such as the original length, the replacement must not depend on the input.
        assertEquals("<masked>", Settings.MASKED_VALUE)
    }
}
