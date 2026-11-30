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
    fun `FR-LAY-06 단색 배경은 투명도를 포함한 16진 색으로 나타낸다`() {
        assertEquals("#FF336699", colorString(0xFF336699.toInt()))
        assertEquals("#00000000", colorString(0))
        assertEquals("#80FFFFFF", colorString(0x80FFFFFF.toInt()))
    }

    @Test
    fun `FR-LAY-06 visibility 세 가지를 구분한다`() {
        assertEquals(Visibility.Visible, visibilityOf(0))
        assertEquals(Visibility.Invisible, visibilityOf(4))
        assertEquals(Visibility.Gone, visibilityOf(8))
    }

    @Test
    fun `FR-LAY-06 클래스 단순 이름은 패키지만 뺀다`() {
        assertEquals("TextView", simpleName("android.widget.TextView"))
        assertEquals("Outer\$Inner", simpleName("com.example.Outer\$Inner"))
        assertEquals("NoPackage", simpleName("NoPackage"))
    }

    @Test
    fun `FR-LAY-08 창 기준 실수 좌표를 반올림해 화면 기준으로 옮긴다`() {
        assertEquals(Rect(10 + 100, 21 + 200, 50 + 100, 80 + 200), screenRect(10.4f, 20.5f, 49.6f, 80f, 100, 200))
    }

    @Test
    fun `FR-LAY-08 semantics 값은 읽을 수 있는 문자열로 바꾸고 길면 자른다`() {
        assertEquals("true", describeValue(Unit))
        assertEquals("null", describeValue(null))
        assertEquals("a, b", describeValue(listOf("a", "b")))
        assertEquals("ToggleableState.On", describeValue("ToggleableState.On"))
        val long = "x".repeat(MAX_TEXT_LENGTH + 10)
        assertEquals("x".repeat(MAX_TEXT_LENGTH) + "…", describeValue(long))
    }

    @Test
    fun `FR-LAY-01 창 제목은 액티비티 창이면 액티비티 이름, 다이얼로그면 Dialog다`() {
        val pkg = "com.example"
        assertEquals("MainActivity", windowTitle("MainActivity", true, pkg, pkg, 1))
        // 다이얼로그의 창 제목은 흔히 비어 있거나 패키지명이다.
        assertEquals("Dialog (MainActivity)", windowTitle("MainActivity", false, pkg, pkg, WINDOW_TYPE_APPLICATION))
        assertEquals("Dialog", windowTitle(null, false, "", pkg, WINDOW_TYPE_APPLICATION))
        assertEquals("PopupWindow:1a2b", windowTitle("MainActivity", false, "PopupWindow:1a2b", pkg, 1000))
        assertEquals("com.example.MainActivity", windowTitle(null, false, "com.example/com.example.MainActivity", pkg, 1))
        assertEquals("Window", windowTitle(null, false, null, pkg, 2005))
    }

    @Test
    fun `FR-LAY-01 창은 종류가 낮은 것부터, 같으면 먼저 추가된 것부터 아래에 둔다`() {
        val windows = listOf("popup" to 1000, "activity" to 1, "dialog" to 2, "second activity" to 1)
        assertEquals(listOf("activity", "second activity", "dialog", "popup"), bottomToTop(windows) { it.second }.map { it.first })
    }

    @Test
    fun `FR-LAY-02 스크린샷은 API 레벨에 따라 방식을 고른다`() {
        assertEquals(ScreenshotMethod.PixelCopyView, screenshotMethod(37, isActivityWindow = false))
        assertEquals(ScreenshotMethod.PixelCopyView, screenshotMethod(34, isActivityWindow = true))
        assertEquals(ScreenshotMethod.PixelCopyWindow, screenshotMethod(33, isActivityWindow = true))
        assertEquals(ScreenshotMethod.None, screenshotMethod(33, isActivityWindow = false))
        assertEquals(ScreenshotMethod.PixelCopyWindow, screenshotMethod(26, isActivityWindow = true))
        assertEquals(ScreenshotMethod.SoftwareHalf, screenshotMethod(25, isActivityWindow = false))
        assertEquals(ScreenshotMethod.SoftwareHalf, screenshotMethod(24, isActivityWindow = true))
    }

    @Test
    fun `FR-LAY-02 빠진 스크린샷과 절반 해상도는 참고 사항으로 알린다`() {
        assertEquals(emptyList(), screenshotNotes(37, emptyList(), emptyList()))

        val api30 = screenshotNotes(30, unsupported = listOf("Dialog"), failed = emptyList())
        assertEquals(1, api30.size)
        assertTrue("Dialog" in api30.single() && "액티비티 창만" in api30.single())

        val api24 = screenshotNotes(24, unsupported = emptyList(), failed = listOf("MainActivity"))
        assertTrue(api24.any { "절반 해상도" in it })
        assertTrue(api24.any { "MainActivity" in it && "찍지 못한" in it })
    }

    @Test
    fun `FR-LAY-02 그림자 여백이 있는 창 표면은 사방의 같은 여백만큼 잘라 낸다`() {
        assertEquals(24 to 24, surfaceInset(1048, 648, 1000, 600))
        assertNull(surfaceInset(1000, 600, 1000, 600))
        assertNull(surfaceInset(900, 600, 1000, 600))
    }

    @Test
    fun `NFR-PERF-03 노드 수 상한에 닿으면 더 담지 않고 그 사실을 남긴다`() {
        val budget = NodeBudget(max = 2)
        assertTrue(budget.take())
        assertTrue(budget.take())
        assertNull(budget.note())
        assertFalse(budget.take())
        assertEquals(2, budget.used)
        assertTrue(budget.note()!!.contains("2개"))
    }
}
