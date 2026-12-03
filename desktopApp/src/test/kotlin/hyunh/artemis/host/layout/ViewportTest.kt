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
    fun `FR-LAY-03 화면을 패널에 비율을 지켜 가운데 맞추고 좌표를 오간다`() {
        // 1000×2000 화면을 500×500 패널에: 높이에 맞춰 0.25배, 가로는 가운데.
        val viewport = Viewport.fit(ScreenArea.of(Rect(0, 0, 1000, 2000)), Size(500f, 500f))
        assertEquals(0.25f, viewport.scale)
        assertEquals(Offset(125f, 0f), viewport.toView(0f, 0f))
        assertEquals(Offset(375f, 500f), viewport.toView(1000f, 2000f))
        assertEquals(400 to 800, viewport.toScreen(viewport.toView(400f, 800f)))
        // 한 화면 픽셀 안의 어느 점이든 같은 픽셀이다.
        assertEquals(400 to 800, viewport.toScreen(viewport.toView(400.9f, 800.9f)))
    }

    @Test
    fun `FR-LAY-03 화면이 0에서 시작하지 않아도 맞춘다`() {
        val viewport = Viewport.fit(ScreenArea(-100f, 50f, 100f, 250f), Size(400f, 400f))
        assertEquals(2f, viewport.scale)
        assertEquals(Offset(0f, 0f), viewport.toView(-100f, 50f))
        assertEquals(-100 to 50, viewport.toScreen(Offset(0f, 0f)))
    }

    @Test
    fun `FR-LAY-02 절반 해상도 스크린샷은 창 크기만큼 두 배로 늘려 그린다`() {
        val window = window("Main", Rect(0, 100, 1080, 2500))
        assertEquals(ScreenArea(0f, 100f, 1080f, 2500f), window.screenshotArea(shot(540, 1200, 0.5f)))
        assertEquals(ScreenArea(0f, 100f, 540f, 1300f), window.screenshotArea(shot(540, 1200, 1f)))
    }

    @Test
    fun `FR-LAY-02 그림자 여백이 있는 창도 스크린샷 크기대로 영역을 잡는다`() {
        val dialog = window("Dialog", Rect(100, 800, 980, 1600))
        val area = contentArea(listOf(window("Main", SCREEN), dialog.copy(screenshot = shot(1000, 900, 1f))))
        assertEquals(ScreenArea(0f, 0f, 1100f, 2400f), area)
    }

    @Test
    fun `NFR-REL-05 배율이나 크기가 터무니없어도 예외 없이 유한한 값을 낸다`() {
        val window = window("Main", Rect(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 1e-30f)) {
            val area = window.screenshotArea(shot(1080, 2400, scale))
            assertTrue(area.right.isFinite() && area.bottom.isFinite(), "scale=$scale: $area")
        }
        val viewport = Viewport.fit(ScreenArea.of(window.bounds), Size(800f, 600f))
        assertTrue(viewport.scale > 0f && viewport.offsetX.isFinite() && viewport.offsetY.isFinite())
        viewport.toScreen(Offset(400f, 300f))

        // 크기가 0인 화면이나 패널.
        assertEquals(1f, Viewport.fit(ScreenArea(5f, 5f, 5f, 5f), Size(800f, 600f)).scale)
        assertEquals(1f, Viewport.fit(ScreenArea.of(SCREEN), Size.Zero).scale)
        assertEquals(null, contentArea(emptyList()))
    }

    @Test
    fun `FR-LAY-03 아주 작은 노드의 하이라이트는 가운데를 지키며 최소 크기로 늘린다`() {
        // 2×2px 노드를 0.25배로 보이면 0.5px이다.
        val tiny = Viewport(0.25f, 0f, 0f).toView(Rect(400, 800, 402, 802))
        assertEquals(ViewRect(96.25f, 196.25f, 104.25f, 204.25f), highlightArea(tiny, 8f))
        // 한쪽 변만 짧으면 그 변만 늘린다.
        assertEquals(ViewRect(10f, 16f, 110f, 24f), highlightArea(ViewRect(10f, 19f, 110f, 21f), 8f))
        // 충분히 크면 그대로다.
        assertEquals(ViewRect(0f, 0f, 50f, 50f), highlightArea(ViewRect(0f, 0f, 50f, 50f), 8f))
    }
}
