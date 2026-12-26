package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SdkFeatureTest {
    private fun app(features: Set<String>) = AppInfo("com.example.app", "1", 1, "1.0.0-alpha02", features)

    @Test
    fun `NFR-COMPAT-04 an SDK that sends a feature list has exactly the features it lists`() {
        val app = app(setOf(SdkFeature.LayoutCapture.wireName, "from.a.newer.sdk"))
        assertTrue(app.supports(SdkFeature.LayoutCapture))
        assertFalse(app.supports(SdkFeature.Database))
    }

    @Test
    fun `NFR-COMPAT-04 an SDK that sends no feature list has the first release's features`() {
        SdkFeature.entries.filter { it.since == "1.0.0-alpha01" }.forEach { assertTrue(app(emptySet()).supports(it), "$it") }
    }

    @Test
    fun `NFR-COMPAT-04 feature names are unique`() {
        assertEquals(SdkFeature.entries.size, SdkFeature.allWireNames.size)
    }
}
