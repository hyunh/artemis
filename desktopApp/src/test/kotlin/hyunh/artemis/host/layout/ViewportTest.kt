package hyunh.artemis.host.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.ui.geometry.Rect as ViewRect

class ViewportTest {
    private fun shot(width: Int, height: Int, scale: Float) = Screenshot(ByteArray(0), width, height, scale)

    @Test
    fun `FR-LAY-03 fits the screen centered in the panel keeping aspect ratio and converts coordinates both ways`() {
        // A 1000×2000 screen in a 500×500 panel: 0.25× to fit the height, centered horizontally.
        val viewport = Viewport.fit(ScreenArea.of(Rect(0, 0, 1000, 2000)), Size(500f, 500f))
        assertEquals(0.25f, viewport.scale)
        assertEquals(Offset(125f, 0f), viewport.toView(0f, 0f))
        assertEquals(Offset(375f, 500f), viewport.toView(1000f, 2000f))
        assertEquals(400 to 800, viewport.toScreen(viewport.toView(400f, 800f)))
        // Any point inside one screen pixel maps to the same pixel.
        assertEquals(400 to 800, viewport.toScreen(viewport.toView(400.9f, 800.9f)))
    }

    @Test
    fun `FR-LAY-03 fits even when the screen does not start at 0`() {
        val viewport = Viewport.fit(ScreenArea(-100f, 50f, 100f, 250f), Size(400f, 400f))
        assertEquals(2f, viewport.scale)
        assertEquals(Offset(0f, 0f), viewport.toView(-100f, 50f))
        assertEquals(-100 to 50, viewport.toScreen(Offset(0f, 0f)))
    }

    @Test
    fun `FR-LAY-02 a half-resolution screenshot is drawn doubled to the window size`() {
        val window = window("Main", Rect(0, 100, 1080, 2500))
        assertEquals(ScreenArea(0f, 100f, 1080f, 2500f), window.screenshotArea(shot(540, 1200, 0.5f)))
        assertEquals(ScreenArea(0f, 100f, 540f, 1300f), window.screenshotArea(shot(540, 1200, 1f)))
    }

    @Test
    fun `FR-LAY-02 a window with shadow margins takes its area from the screenshot size`() {
        val dialog = window("Dialog", Rect(100, 800, 980, 1600))
        val area = contentArea(listOf(window("Main", SCREEN), dialog.copy(screenshot = shot(1000, 900, 1f))))
        assertEquals(ScreenArea(0f, 0f, 1100f, 2400f), area)
    }

    @Test
    fun `NFR-REL-05 absurd scales or sizes yield finite values without throwing`() {
        val window = window("Main", Rect(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 1e-30f)) {
            val area = window.screenshotArea(shot(1080, 2400, scale))
            assertTrue(area.right.isFinite() && area.bottom.isFinite(), "scale=$scale: $area")
        }
        val viewport = Viewport.fit(ScreenArea.of(window.bounds), Size(800f, 600f))
        assertTrue(viewport.scale > 0f && viewport.offsetX.isFinite() && viewport.offsetY.isFinite())
        viewport.toScreen(Offset(400f, 300f))

        // A screen or panel of size 0.
        assertEquals(1f, Viewport.fit(ScreenArea(5f, 5f, 5f, 5f), Size(800f, 600f)).scale)
        assertEquals(1f, Viewport.fit(ScreenArea.of(SCREEN), Size.Zero).scale)
        assertEquals(null, contentArea(emptyList()))
    }

    @Test
    fun `FR-LAY-03 the highlight of a tiny node grows to the minimum size around its center`() {
        // A 2×2px node shown at 0.25× is 0.5px.
        val tiny = Viewport(0.25f, 0f, 0f).toView(Rect(400, 800, 402, 802))
        assertEquals(ViewRect(96.25f, 196.25f, 104.25f, 204.25f), highlightArea(tiny, 8f))
        // If only one side is short, only that side grows.
        assertEquals(ViewRect(10f, 16f, 110f, 24f), highlightArea(ViewRect(10f, 19f, 110f, 21f), 8f))
        // Large enough stays as is.
        assertEquals(ViewRect(0f, 0f, 50f, 50f), highlightArea(ViewRect(0f, 0f, 50f, 50f), 8f))
    }
}
