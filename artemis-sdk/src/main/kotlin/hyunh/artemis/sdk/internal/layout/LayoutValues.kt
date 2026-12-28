package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Rules by which layout capture turns Android values into values sent to the Host. Uses no Android types, so it is
 * tested without a device.
 */

/** Maximum length of one string attribute. Keeps long text from bloating the capture message. */
internal const val MAX_TEXT_LENGTH = 500

/** Limit on the number of nodes (View and Compose combined) in one capture. Bounds main thread time and message size. */
internal const val MAX_NODES = 5_000

/** A `0xAARRGGBB` color as `#AARRGGBB`. */
internal fun colorString(argb: Int): String = "#%08X".format(argb)

/** A `View.getVisibility()` value. Unknown values count as visible. */
internal fun visibilityOf(value: Int): Visibility = when (value) {
    VIEW_INVISIBLE -> Visibility.Invisible
    VIEW_GONE -> Visibility.Gone
    else -> Visibility.Visible
}

private const val VIEW_INVISIBLE = 4
private const val VIEW_GONE = 8

/** `Configuration.uiMode` says night mode is on. */
internal fun isNightMode(uiMode: Int): Boolean = uiMode and UI_MODE_NIGHT_MASK == UI_MODE_NIGHT_YES

private const val UI_MODE_NIGHT_MASK = 0x30
private const val UI_MODE_NIGHT_YES = 0x20

/**
 * `Configuration.fontWeightAdjustment` (API 31) is raised by the bold text setting. It is `Int.MAX_VALUE` when
 * undefined.
 */
internal fun boldTextOf(fontWeightAdjustment: Int): Boolean = fontWeightAdjustment != Int.MAX_VALUE && fontWeightAdjustment > 0

/** The class name without its package. Nested classes stay as `Outer$Inner`. */
internal fun simpleName(className: String): String = className.substringAfterLast('.')

/** Float coordinates relative to a reference point, as integer screen coordinates by adding the reference point's
 * screen position ([offsetX], [offsetY]). */
internal fun screenRect(left: Float, top: Float, right: Float, bottom: Float, offsetX: Int, offsetY: Int): Rect =
    Rect(left.roundToInt() + offsetX, top.roundToInt() + offsetY, right.roundToInt() + offsetX, bottom.roundToInt() + offsetY)

/** If too long, truncates and appends `…`. */
internal fun String.clipped(max: Int = MAX_TEXT_LENGTH): String = if (length <= max) this else take(max) + "…"

/**
 * A semantics property value as a human-readable string. Marker properties without a value (`Heading`, `Disabled`,
 * etc. have the value `Unit`) are shown as `true`. Lists are joined with commas.
 */
internal fun describeValue(value: Any?): String = when (value) {
    null -> "null"
    Unit -> "true"
    is Collection<*> -> value.joinToString(", ") { describeValue(it) }
    else -> value.toString()
}.clipped()

/**
 * Window title.
 *
 * A window's `LayoutParams.title` is often hard to read, so it is tidied. Component names (`package/class`) and fully
 * qualified class names are shortened to simple names, and a trailing hash as in `PopupWindow:1a2b` is removed. Dialog
 * windows often inherit the name of the activity that showed them as their title, so in that case the title is shown
 * as "Dialog (activity)" to avoid confusion with the activity window.
 *
 * @param activityName simple class name of the activity the window belongs to
 * @param isActivityWindow whether it is that activity's own window (not a dialog or popup)
 * @param layoutTitle the window's `WindowManager.LayoutParams.title`
 */
internal fun windowTitle(activityName: String?, isActivityWindow: Boolean, layoutTitle: String?, packageName: String, type: Int): String {
    if (isActivityWindow && activityName != null) return activityName
    val title = layoutTitle?.trim()
        ?.takeIf { it.isNotEmpty() && it != packageName }
        ?.substringAfterLast('/')
        ?.let { if (QUALIFIED_CLASS_NAME.matches(it)) simpleName(it) else it.replace(HASH_SUFFIX, "") }
        ?.takeIf { it.isNotEmpty() && it != activityName }
    return when {
        title != null -> title.clipped(100)
        type == WINDOW_TYPE_APPLICATION -> if (activityName != null) "Dialog ($activityName)" else "Dialog"
        else -> "Window"
    }
}

/** A fully qualified class name such as `com.example.MainActivity`. Has at least one dot and no whitespace. */
private val QUALIFIED_CLASS_NAME = Regex("""[A-Za-z_][\w$]*(\.[A-Za-z_][\w$]*)+""")

/** An object hash appended to a window title, like `:1a2b` in `PopupWindow:1a2b`. */
private val HASH_SUFFIX = Regex(""":[0-9a-fA-F]+$""")

/** `WindowManager.LayoutParams.TYPE_APPLICATION`. Used by dialogs. */
internal const val WINDOW_TYPE_APPLICATION = 2

/**
 * Windows in bottom-to-top order. A lower window type (`LayoutParams.type`) is lower; on ties, the window added first
 * is lower. The framework's actual z-order cannot be read, so this approximates it. The order activity < dialog <
 * popup < system window holds.
 */
internal fun <T> bottomToTop(windows: List<T>, type: (T) -> Int): List<T> = windows.sortedBy(type)

/** How to take a screenshot of one window. */
internal enum class ScreenshotMethod {
    /** API 34+. PixelCopy per window. Does not use the main thread. */
    PixelCopyView,

    /** API 26-33. PixelCopy of the activity's Window. Works only for the activity's own window. */
    PixelCopyWindow,

    /** API 24-25. Software draw at half resolution on the main thread. */
    SoftwareHalf,

    /** This window cannot be captured. */
    None,
}

internal fun screenshotMethod(sdkInt: Int, isActivityWindow: Boolean): ScreenshotMethod = when {
    sdkInt >= 34 -> ScreenshotMethod.PixelCopyView
    sdkInt >= 26 -> if (isActivityWindow) ScreenshotMethod.PixelCopyWindow else ScreenshotMethod.None
    else -> ScreenshotMethod.SoftwareHalf
}

/** Scale for software draw. Drawn at half size to reduce main thread time. */
internal const val SOFTWARE_SCALE = 0.5f

/**
 * The capture notes that come from screenshots.
 *
 * @param unsupported titles of windows that cannot be captured at this API level
 * @param failed titles of windows whose capture was attempted but failed
 */
internal fun screenshotNotes(sdkInt: Int, unsupported: List<String>, failed: List<String>): List<String> = buildList {
    if (sdkInt < 26) {
        add("API $sdkInt: screenshots are taken at half resolution with software drawing. SurfaceView and TextureView content may be missing")
    }
    if (unsupported.isNotEmpty()) {
        add("Windows without a screenshot: ${unsupported.joinToString(", ")} (only activity windows can be taken on API $sdkInt)")
    }
    if (failed.isNotEmpty()) {
        add("Windows whose screenshot failed: ${failed.joinToString(", ")}")
    }
}

/**
 * How much to cut from the left and top of a window surface image to keep only the window area. For windows with a
 * shadow (dialogs, etc.) the surface is larger than the window by the same amount on every side. If the sizes are equal
 * or the image is smaller, nothing is cut (`null`).
 */
internal fun surfaceInset(imageWidth: Int, imageHeight: Int, windowWidth: Int, windowHeight: Int): Pair<Int, Int>? {
    if (imageWidth < windowWidth || imageHeight < windowHeight) return null
    if (imageWidth == windowWidth && imageHeight == windowHeight) return null
    return (imageWidth - windowWidth) / 2 to (imageHeight - windowHeight) / 2
}

/*
 * Screenshot compositing. Surface images captured per window are drawn onto one screen-sized image starting from the
 * bottom window, and then each window's own area is cropped and sent. Transparent and translucent parts of upper
 * windows (around dialogs, the scrim behind bottom sheets, shadows) and the dimming behind dialogs are captured already
 * blended with the windows below, so when the Host stacks the windows the result matches the device screen. JPEG has no
 * transparency, so sending windows separately would paint transparent parts black.
 *
 * All coordinates are "screen coordinates × scale" (scale 0.5 at half resolution).
 */

/** Size of the composite image holding all windows: from the screen origin to the far edge of the farthest window. */
internal fun compositeSize(windows: List<Rect>, scale: Float): Pair<Int, Int> {
    val right = windows.maxOfOrNull { it.right } ?: 0
    val bottom = windows.maxOfOrNull { it.bottom } ?: 0
    return max(1, (right * scale).roundToInt()) to max(1, (bottom * scale).roundToInt())
}

/**
 * Where (top-left) to draw a window surface image on the composite image. A surface with shadow margins is larger
 * than the window on every side, so it is shifted up and left by that much so the shadow is drawn over the windows
 * below.
 */
internal fun imageOrigin(window: Rect, imageWidth: Int, imageHeight: Int, scale: Float): Pair<Int, Int> {
    val left = (window.left * scale).roundToInt()
    val top = (window.top * scale).roundToInt()
    val inset = surfaceInset(imageWidth, imageHeight, (window.width * scale).roundToInt(), (window.height * scale).roundToInt())
    return if (inset == null) left to top else (left - inset.first) to (top - inset.second)
}

/** The area of one window in the composite image. Parts outside the image are cut; `null` if nothing remains. */
internal fun cropRect(window: Rect, scale: Float, imageWidth: Int, imageHeight: Int): Rect? {
    val left = (window.left * scale).roundToInt().coerceIn(0, imageWidth)
    val top = (window.top * scale).roundToInt().coerceIn(0, imageHeight)
    val right = (window.right * scale).roundToInt().coerceIn(0, imageWidth)
    val bottom = (window.bottom * scale).roundToInt().coerceIn(0, imageHeight)
    return Rect(left, top, right, bottom).takeIf { it.width > 0 && it.height > 0 }
}

/** The dim amount behind a dialog (0-1) as the alpha (0-255) of the black overlay used when compositing. */
internal fun dimAlpha(dimAmount: Float): Int =
    if (dimAmount.isNaN()) 0 else (dimAmount.coerceIn(0f, 1f) * 255).roundToInt()

/** Counter for the node limit. The main thread traversal calls [take] once per node. */
internal class NodeBudget(private val max: Int = MAX_NODES) {
    var used = 0
        private set

    /** Whether the limit was reached and nodes had to be left out. */
    var exhausted = false
        private set

    /** `true` if one more node may be included. */
    fun take(): Boolean {
        if (used >= max) {
            exhausted = true
            return false
        }
        used++
        return true
    }

    fun note(): String? = if (exhausted) "Too many nodes: cut at ${max}. The remaining nodes are left out" else null
}
