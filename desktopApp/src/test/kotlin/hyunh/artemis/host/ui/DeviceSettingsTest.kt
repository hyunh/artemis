package hyunh.artemis.host.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.Insets
import hyunh.artemis.host.layout.SettingsReport
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceSettingsTest {
    private val untouched = DeviceSettings(
        fontScale = 1f,
        boldText = false,
        widthPx = 1080,
        heightPx = 2400,
        widthDp = 411,
        heightDp = 914,
        smallestWidthDp = 411,
        densityDpi = 420,
        defaultDensityDpi = 420,
        darkMode = false,
        locale = "en-US",
        rtl = false,
        statusBar = Insets(0, 126, 0, 0),
        navigationBar = Insets(0, 0, 0, 63),
        cutout = Insets(0, 0, 0, 0),
    )
    private val changed = untouched.copy(fontScale = 1.3f, boldText = true, densityDpi = 480, darkMode = true, locale = "ar-EG", rtl = true)

    private fun DeviceSettings.setting(name: String) = settings(this).values.flatten().single { it.name == name }

    @Test
    fun `FR-LAY-12 settings the user changed are marked at a glance and those that are off are left out`() {
        assertEquals(
            listOf("Text 1x", "411 × 914 dp", "420 dpi", "Light", "en-US").map { SettingHighlight(it) },
            EnglishStrings.highlights(untouched),
        )
        val highlights = EnglishStrings.highlights(changed)
        assertEquals(listOf("Text 1.3x", "Bold text", "411 × 914 dp", "480 dpi", "Dark", "ar-EG", "RTL"), highlights.map { it.text })
        assertEquals(listOf("Text 1.3x", "Bold text", "480 dpi"), highlights.filter { it.changed }.map { it.text })
    }

    @Test
    fun `FR-LAY-12 changed settings show the value the device ships with`() {
        assertEquals("1", changed.setting("fontScale").default)
        assertEquals("420", changed.setting("densityDpi").default)
        assertEquals(null, untouched.setting("fontScale").default)
        assertEquals(null, untouched.setting("densityDpi").default)
        assertEquals(null, changed.copy(defaultDensityDpi = null).setting("densityDpi").default, "unknown default")
    }

    @Test
    fun `FR-LAY-12 system bars show the sides they take up in dp`() {
        assertEquals("top 48", untouched.setting("statusBar (dp)").value)
        assertEquals("bottom 24", untouched.setting("navigationBar (dp)").value)
        assertEquals("0", untouched.setting("cutout (dp)").value)
        assertEquals("left 48, right 24", untouched.copy(cutout = Insets(126, 0, 63, 0)).setting("cutout (dp)").value)
    }

    @Test
    fun `FR-LAY-12 a setting the Android version lacks shows as absent`() {
        assertEquals(ABSENT, untouched.copy(boldText = null).setting("boldText").value)
        val bars = untouched.copy(statusBar = null, navigationBar = null, cutout = null)
        for (name in listOf("statusBar (dp)", "navigationBar (dp)", "cutout (dp)")) assertEquals(ABSENT, bars.setting(name).value, name)
    }

    @Test
    fun `FR-LAY-12 scales have two decimal places at most`() {
        assertEquals(listOf("1", "1.3", "2.63", "0.85", "10"), listOf(1f, 1.3f, 2.625f, 0.85f, 10f).map(::factor))
    }

    @Test
    fun `FR-LAY-12 the bar draws in both themes, folded, expanded, in a narrow window and for an older SDK`() {
        val reports = listOf(SettingsReport.Captured(changed), SettingsReport.NeedsNewerSdk("1.0.0-alpha04", "1.0.0-alpha02"))
        for (report in reports) for (dark in listOf(false, true)) for (expanded in listOf(false, true)) for (width in listOf(150, 800, 2000)) {
            ImageComposeScene(width = width, height = 500).use { scene ->
                scene.setContent { HostTheme(dark) { DeviceSettingsBar(report, expanded) {} } }
                scene.render()
            }
        }
    }
}
