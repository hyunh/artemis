package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayoutValuesTest {
    @Test
    fun `FR-LAY-06 a solid background is shown as a hex color including alpha`() {
        assertEquals("#FF336699", colorString(0xFF336699.toInt()))
        assertEquals("#00000000", colorString(0))
        assertEquals("#80FFFFFF", colorString(0x80FFFFFF.toInt()))
    }

    @Test
    fun `FR-LAY-06 the three visibility values are distinguished`() {
        assertEquals(Visibility.Visible, visibilityOf(0))
        assertEquals(Visibility.Invisible, visibilityOf(4))
        assertEquals(Visibility.Gone, visibilityOf(8))
    }

    @Test
    fun `FR-LAY-06 the simple class name drops only the package`() {
        assertEquals("TextView", simpleName("android.widget.TextView"))
        assertEquals("Outer\$Inner", simpleName("com.example.Outer\$Inner"))
        assertEquals("NoPackage", simpleName("NoPackage"))
    }

    @Test
    fun `FR-LAY-08 window-relative float coordinates are rounded and translated to screen coordinates`() {
        assertEquals(Rect(10 + 100, 21 + 200, 50 + 100, 80 + 200), screenRect(10.4f, 20.5f, 49.6f, 80f, 100, 200))
    }

    @Test
    fun `FR-LAY-08 semantics values become readable strings and are truncated when long`() {
        assertEquals("true", describeValue(Unit))
        assertEquals("null", describeValue(null))
        assertEquals("a, b", describeValue(listOf("a", "b")))
        assertEquals("ToggleableState.On", describeValue("ToggleableState.On"))
        val long = "x".repeat(MAX_TEXT_LENGTH + 10)
        assertEquals("x".repeat(MAX_TEXT_LENGTH) + "…", describeValue(long))
    }

    @Test
    fun `FR-LAY-01 the window title is the activity name for an activity window and Dialog for a dialog`() {
        val pkg = "com.example"
        assertEquals("MainActivity", windowTitle("MainActivity", true, pkg, pkg, 1))
        // A dialog's window title is often empty or the package name.
        assertEquals("Dialog (MainActivity)", windowTitle("MainActivity", false, pkg, pkg, WINDOW_TYPE_APPLICATION))
        assertEquals("Dialog", windowTitle(null, false, "", pkg, WINDOW_TYPE_APPLICATION))
        assertEquals("Window", windowTitle(null, false, null, pkg, 2005))
    }

    @Test
    fun `FR-LAY-01 qualified class names and hashes in window titles are tidied for readability`() {
        val pkg = "com.example"
        // A dialog inherits the full name of the activity that showed it as its title. Shown as Dialog to avoid confusion
        // with the activity window.
        assertEquals("Dialog (MainActivity)", windowTitle("MainActivity", false, "com.example.MainActivity", pkg, WINDOW_TYPE_APPLICATION))
        assertEquals("PopupWindow", windowTitle("MainActivity", false, "PopupWindow:1a2b", pkg, 1000))
        assertEquals("MainActivity", windowTitle(null, false, "com.example/com.example.MainActivity", pkg, 1))
        assertEquals("Toast", windowTitle(null, false, "Toast", pkg, 2005))
        // Left as is when it has dots but is not a class name.
        assertEquals("v1.2 notes", windowTitle(null, false, "v1.2 notes", pkg, 1000))
    }

    @Test
    fun `FR-LAY-02 the composite image covers from the screen origin to the far edge of the farthest window`() {
        val activity = Rect(0, 0, 1440, 3120)
        val dialog = Rect(37, 1207, 1403, 1871)
        assertEquals(1440 to 3120, compositeSize(listOf(activity, dialog), 1f))
        assertEquals(720 to 1560, compositeSize(listOf(activity, dialog), 0.5f))
        assertEquals(1 to 1, compositeSize(emptyList(), 1f))
    }

    @Test
    fun `FR-LAY-02 a surface with shadow margins is drawn shifted up and left by the margin`() {
        val dialog = Rect(100, 200, 1100, 800)
        assertEquals(76 to 176, imageOrigin(dialog, 1048, 648, 1f))
        assertEquals(100 to 200, imageOrigin(dialog, 1000, 600, 1f))
        // A window drawn at half resolution has half coordinates too.
        assertEquals(50 to 100, imageOrigin(dialog, 500, 300, 0.5f))
    }

    @Test
    fun `FR-LAY-02 the window area is cropped to the composite image and is absent when nothing remains`() {
        assertEquals(Rect(37, 1207, 1403, 1871), cropRect(Rect(37, 1207, 1403, 1871), 1f, 1440, 3120))
        assertEquals(Rect(50, 100, 550, 400), cropRect(Rect(100, 200, 1100, 800), 0.5f, 720, 1560))
        assertEquals(Rect(0, 3000, 1440, 3120), cropRect(Rect(-20, 3000, 1500, 3300), 1f, 1440, 3120))
        assertNull(cropRect(Rect(1500, 0, 1600, 100), 1f, 1440, 3120))
    }

    @Test
    fun `FR-LAY-02 the dim amount behind a dialog becomes a black alpha`() {
        assertEquals(0, dimAlpha(0f))
        assertEquals(153, dimAlpha(0.6f))
        assertEquals(255, dimAlpha(2f))
        assertEquals(0, dimAlpha(Float.NaN))
    }

    @Test
    fun `FR-LAY-01 windows are ordered bottom up by lower type first and then by earlier addition`() {
        val windows = listOf("popup" to 1000, "activity" to 1, "dialog" to 2, "second activity" to 1)
        assertEquals(listOf("activity", "second activity", "dialog", "popup"), bottomToTop(windows) { it.second }.map { it.first })
    }

    @Test
    fun `FR-LAY-02 the screenshot method is chosen by API level`() {
        assertEquals(ScreenshotMethod.PixelCopyView, screenshotMethod(37, isActivityWindow = false))
        assertEquals(ScreenshotMethod.PixelCopyView, screenshotMethod(34, isActivityWindow = true))
        assertEquals(ScreenshotMethod.PixelCopyWindow, screenshotMethod(33, isActivityWindow = true))
        assertEquals(ScreenshotMethod.None, screenshotMethod(33, isActivityWindow = false))
        assertEquals(ScreenshotMethod.PixelCopyWindow, screenshotMethod(26, isActivityWindow = true))
        assertEquals(ScreenshotMethod.SoftwareHalf, screenshotMethod(25, isActivityWindow = false))
        assertEquals(ScreenshotMethod.SoftwareHalf, screenshotMethod(24, isActivityWindow = true))
    }

    @Test
    fun `FR-LAY-02 missing screenshots and half resolution are reported as notes`() {
        assertEquals(emptyList(), screenshotNotes(37, emptyList(), emptyList()))

        val api30 = screenshotNotes(30, unsupported = listOf("Dialog"), failed = emptyList())
        assertEquals(1, api30.size)
        assertTrue("Dialog" in api30.single() && "only activity windows" in api30.single())

        val api24 = screenshotNotes(24, unsupported = emptyList(), failed = listOf("MainActivity"))
        assertTrue(api24.any { "half resolution" in it })
        assertTrue(api24.any { "MainActivity" in it && "screenshot failed" in it })
    }

    @Test
    fun `FR-LAY-02 a window surface with shadow margins is cropped by the same margin on every side`() {
        assertEquals(24 to 24, surfaceInset(1048, 648, 1000, 600))
        assertNull(surfaceInset(1000, 600, 1000, 600))
        assertNull(surfaceInset(900, 600, 1000, 600))
    }

    @Test
    fun `NFR-PERF-03 reaching the node limit stops adding nodes and records that fact`() {
        val budget = NodeBudget(max = 2)
        assertTrue(budget.take())
        assertTrue(budget.take())
        assertNull(budget.note())
        assertFalse(budget.take())
        assertEquals(2, budget.used)
        assertTrue(budget.note()!!.contains("cut at 2"))
    }

    @Test
    fun `FR-LAY-12 dark mode is read from the night bits of the UI mode`() {
        assertTrue(isNightMode(0x21)) // UI_MODE_TYPE_NORMAL | UI_MODE_NIGHT_YES
        assertFalse(isNightMode(0x11)) // UI_MODE_NIGHT_NO
        assertFalse(isNightMode(0x01)) // UI_MODE_NIGHT_UNDEFINED
    }

    @Test
    fun `FR-LAY-12 bold text is on when the font weight is raised and off when it is undefined`() {
        assertTrue(boldTextOf(300))
        assertFalse(boldTextOf(0))
        assertFalse(boldTextOf(Int.MAX_VALUE))
    }
}
