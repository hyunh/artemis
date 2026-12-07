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
 * Converts between screen pixel coordinates and panel coordinates. Panel coordinate = screen coordinate × [scale] +
 * offset.
 *
 * All math is done in floating point, so absurd coordinates from the SDK cannot overflow an integer.
 */
data class Viewport(val scale: Float, val offsetX: Float, val offsetY: Float) {
    fun toView(x: Float, y: Float): Offset = Offset(x * scale + offsetX, y * scale + offsetY)

    fun toView(rect: Rect): ViewRect =
        ViewRect(toView(rect.left.toFloat(), rect.top.toFloat()), toView(rect.right.toFloat(), rect.bottom.toFloat()))

    fun toView(area: ScreenArea): ViewRect = ViewRect(toView(area.left, area.top), toView(area.right, area.bottom))

    /** The screen pixel a panel point falls on. Any point inside that pixel maps to the same pixel. */
    fun toScreen(point: Offset): Pair<Int, Int> =
        toPixel((point.x - offsetX) / scale) to toPixel((point.y - offsetY) / scale)

    companion object {
        /** Fits [content] centered inside [view], keeping its aspect ratio. If either is empty, the scale is 1. */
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

/** A rectangle in screen pixel coordinates. Floating point, so it can be merged and grown without overflow. */
data class ScreenArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun union(other: ScreenArea) =
        ScreenArea(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    companion object {
        fun of(rect: Rect) = ScreenArea(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())
    }
}

/**
 * The screen area the screenshot covers. It starts at the window's top-left, and its size is the screenshot size
 * divided by [Screenshot.scale]. A screenshot taken at half resolution (0.5) is drawn stretched to twice its size. A
 * scale of zero or less, or one that is not a number, is treated as 1, and absurd scales are clamped to 0.01–100.
 */
fun WindowCapture.screenshotArea(shot: Screenshot): ScreenArea {
    val scale = shot.scale.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.01f, 100f) ?: 1f
    val left = bounds.left.toFloat()
    val top = bounds.top.toFloat()
    return ScreenArea(left, top, left + shot.width.coerceAtLeast(0) / scale, top + shot.height.coerceAtLeast(0) / scale)
}

/** The area covering all windows and screenshots. `null` if there are no windows. */
fun contentArea(windows: List<WindowCapture>): ScreenArea? = windows
    .flatMap { window -> listOfNotNull(ScreenArea.of(window.bounds), window.screenshot?.let(window::screenshotArea)) }
    .reduceOrNull(ScreenArea::union)

/**
 * The panel area to draw as a highlight. When zoomed out, the highlight of a tiny node (2×2px, etc.) is smaller than a
 * dot and cannot be seen, so a side shorter than [minSize] is grown to [minSize] around its center. Longer sides are
 * left as is.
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
