package hyunh.artemis.host.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.WindowCapture
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.geometry.Rect as ViewRect

/**
 * 화면 픽셀 좌표와 패널 좌표를 오간다. 패널 좌표 = 화면 좌표 × [scale] + 오프셋.
 *
 * 계산은 모두 실수로 한다. SDK가 터무니없는 좌표를 보내도 정수 넘침이 없다.
 */
data class Viewport(val scale: Float, val offsetX: Float, val offsetY: Float) {
    fun toView(x: Float, y: Float): Offset = Offset(x * scale + offsetX, y * scale + offsetY)

    fun toView(rect: Rect): ViewRect =
        ViewRect(toView(rect.left.toFloat(), rect.top.toFloat()), toView(rect.right.toFloat(), rect.bottom.toFloat()))

    fun toView(area: ScreenArea): ViewRect = ViewRect(toView(area.left, area.top), toView(area.right, area.bottom))

    /** 패널의 한 점이 가리키는 화면 픽셀. 그 픽셀 안의 어느 점이든 같은 픽셀이 된다. */
    fun toScreen(point: Offset): Pair<Int, Int> =
        toPixel((point.x - offsetX) / scale) to toPixel((point.y - offsetY) / scale)

    companion object {
        /** [content]가 [view] 안에 비율을 지켜 가운데 놓이도록 맞춘다. 어느 한쪽이 비어 있으면 배율 1이다. */
        fun fit(content: ScreenArea, view: Size): Viewport {
            val width = content.right - content.left
            val height = content.bottom - content.top
            val scale = if (width > 0f && height > 0f && view.width > 0f && view.height > 0f) {
                min(view.width / width, view.height / height)
            } else {
                1f
            }
            val safeScale = if (scale.isFinite() && scale > 0f) scale else 1f
            return Viewport(
                scale = safeScale,
                offsetX = (view.width - width * safeScale) / 2f - content.left * safeScale,
                offsetY = (view.height - height * safeScale) / 2f - content.top * safeScale,
            )
        }
    }
}

/** 화면 픽셀 좌표의 사각형. 실수라 넘침 없이 합치고 늘릴 수 있다. */
data class ScreenArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun union(other: ScreenArea) =
        ScreenArea(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    companion object {
        fun of(rect: Rect) = ScreenArea(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())
    }
}

/**
 * 스크린샷이 덮는 화면 영역. 창의 왼쪽 위에서 시작하고, 크기는 스크린샷 크기를 [Screenshot.scale]로 나눈
 * 것이다. 절반 해상도(0.5)로 찍었으면 두 배로 늘려 그린다. 배율이 0 이하이거나 수가 아니면 1로 보고, 터무니없는
 * 배율은 0.01~100으로 자른다.
 */
fun WindowCapture.screenshotArea(shot: Screenshot): ScreenArea {
    val scale = shot.scale.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.01f, 100f) ?: 1f
    val left = bounds.left.toFloat()
    val top = bounds.top.toFloat()
    return ScreenArea(left, top, left + shot.width.coerceAtLeast(0) / scale, top + shot.height.coerceAtLeast(0) / scale)
}

/** 모든 창과 스크린샷을 덮는 영역. 창이 없으면 `null`. */
fun contentArea(windows: List<WindowCapture>): ScreenArea? = windows
    .flatMap { window -> listOfNotNull(ScreenArea.of(window.bounds), window.screenshot?.let(window::screenshotArea)) }
    .reduceOrNull(ScreenArea::union)

/**
 * 하이라이트로 그릴 패널 영역. 축소해 보이면 아주 작은 노드(2×2px 등)의 하이라이트가 점보다 작아 보이지 않으므로,
 * [minSize]보다 짧은 변은 가운데를 지킨 채 [minSize]로 늘린다. 그보다 긴 변은 그대로 둔다.
 */
fun highlightArea(rect: ViewRect, minSize: Float): ViewRect {
    val (left, right) = widened(rect.left, rect.right, minSize)
    val (top, bottom) = widened(rect.top, rect.bottom, minSize)
    return ViewRect(left, top, right, bottom)
}

private fun widened(start: Float, end: Float, minSize: Float): Pair<Float, Float> {
    if (end - start >= minSize) return start to end
    val center = (start + end) / 2f
    return center - minSize / 2f to center + minSize / 2f
}

private fun toPixel(value: Float): Int = when {
    value.isNaN() -> 0
    value >= Int.MAX_VALUE.toFloat() -> Int.MAX_VALUE
    value <= Int.MIN_VALUE.toFloat() -> Int.MIN_VALUE
    else -> floor(value).toInt()
}
