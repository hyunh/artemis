package hyunh.artemis.core

import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Timing contract for layout capture, shared by the SDK and the Host.
 *
 * If the Host gives up before the SDK does, it discards a capture the SDK sent successfully within its time limit, and
 * a new request made in the meantime is rejected because the SDK is still capturing. So the Host's wait is kept longer
 * than the SDK's limit.
 */
object LayoutCaptureTimeouts {
    /** Maximum time the SDK spends on one capture. Beyond it, the SDK replies with a failure. */
    val CAPTURE: Duration = 10.seconds

    /**
     * How long the Host waits for a reply after sending a request: the SDK's limit plus headroom to transmit the reply.
     */
    val RESPONSE: Duration = CAPTURE + 3.seconds

    /**
     * Upper limit of [LiveOptions.maxWaitMs], the time the SDK waits for the screen to change before replying
     * [Message.LayoutUnchanged].
     */
    val LIVE_MAX_WAIT: Duration = 5.seconds

    /**
     * Upper limit of [LiveOptions.minIntervalMs] and [LiveOptions.settleMs]. A change seen just before
     * [LIVE_MAX_WAIT] runs out may still delay the capture by this much.
     */
    val LIVE_MAX_DELAY: Duration = 2.seconds

    /** How long the Host waits for a reply to an auto-refresh request: the longest wait for a change, then a capture. */
    val LIVE_RESPONSE: Duration = LIVE_MAX_WAIT + LIVE_MAX_DELAY + RESPONSE
}

/**
 * Options of an auto-refresh request ([Message.LayoutCaptureRequest.live]).
 *
 * The SDK captures once the screen differs from [afterFrame]: when drawing has paused for [settleMs], or when
 * [minIntervalMs] has passed since the change was first seen (so a screen that keeps changing is still followed).
 *
 * @property afterFrame [Message.LayoutCapture.frame] of the last capture the Host has. 0 captures right away
 * @property maxWaitMs If the screen does not change within this time, the SDK replies [Message.LayoutUnchanged]
 * @property screenshotScale Scale of the screenshot relative to screen pixels; 0 sends no screenshot
 */
data class LiveOptions(
    val afterFrame: Long,
    val minIntervalMs: Int = DEFAULT_MIN_INTERVAL_MS,
    val settleMs: Int = DEFAULT_SETTLE_MS,
    val maxWaitMs: Int = LayoutCaptureTimeouts.LIVE_MAX_WAIT.inWholeMilliseconds.toInt(),
    val screenshotScale: Float = DEFAULT_SCREENSHOT_SCALE,
) {
    companion object {
        /**
         * A change that ends sooner (a scroll, a screen transition) is captured once, after it settles. Only a screen
         * that keeps changing (a spinner, continuous scrolling) is captured while it moves, every this often. A
         * screenshot taken while the screen moves delays the app's frames even at half resolution, while one taken
         * after it settles did not.
         */
        const val DEFAULT_MIN_INTERVAL_MS = 2_000

        const val DEFAULT_SETTLE_MS = 300

        /**
         * Half resolution. A full-resolution screen copy delays the app's frames while the screen is moving, while
         * half resolution did not.
         */
        const val DEFAULT_SCREENSHOT_SCALE = 0.5f
    }
}

/** A rectangle on the screen, in screen pixels. */
data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
}

/** Left, top, right and bottom insets, in pixels. */
data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        val ZERO = Insets(0, 0, 0, 0)
    }
}

/**
 * Capture of a single window.
 *
 * @property title For example, the activity class name or "Dialog"
 * @property screenshot `null` if it could not be taken
 * @property nodes Parents come before their children
 * @property composables Composable nodes ([NodeKind.Composable]) of the compositions drawn in this window, when the
 *   Composition tree was read. Parents come before their children, and ids do not overlap with [nodes]. The roots of a
 *   composition have the View that draws it (in [nodes]) as their parent. Only Composables that cover an area on screen
 *   are included
 */
data class WindowCapture(
    val title: String,
    val bounds: Rect,
    val screenshot: Screenshot?,
    val nodes: List<LayoutNode>,
    val composables: List<LayoutNode> = emptyList(),
)

/**
 * Screenshot of a window.
 *
 * @property scale Scale relative to screen pixels; 0.5 if taken at half resolution
 */
class Screenshot(val jpeg: ByteArray, val width: Int, val height: Int, val scale: Float) {
    // ByteArray compares by reference, not content, so implement these by hand instead of using a data class.
    override fun equals(other: Any?): Boolean =
        other is Screenshot && jpeg.contentEquals(other.jpeg) && width == other.width && height == other.height && scale == other.scale

    override fun hashCode(): Int = ((jpeg.contentHashCode() * 31 + width) * 31 + height) * 31 + scale.hashCode()

    override fun toString(): String = "Screenshot(${width}x$height, ${jpeg.size} bytes, scale=$scale)"
}

/**
 * A single node of the tree. The tree is represented as a flat list plus [parentId].
 *
 * @property id Unique within a capture. 0 is never used
 * @property parentId 0 if this is the root of the window
 * @property name The simple class name for a View; the role or "Node" for Compose; the function name for a Composable
 * @property view Attributes when [kind] is [NodeKind.View]
 * @property semantics Attributes when [kind] is [NodeKind.Compose]
 * @property key Stays the same across captures while the same View or Compose node exists, unlike [id]. 0 if the SDK
 *   does not provide one
 * @property composable Attributes when [kind] is [NodeKind.Composable]
 */
data class LayoutNode(
    val id: Int,
    val parentId: Int,
    val kind: NodeKind,
    val name: String,
    val bounds: Rect,
    val view: ViewAttributes? = null,
    val semantics: SemanticsAttributes? = null,
    val key: Long = NO_KEY,
    val composable: ComposableAttributes? = null,
) {
    companion object {
        const val NO_PARENT = 0

        const val NO_KEY = 0L
    }
}

/** [Compose] is a Compose semantics node; [Composable] is a Composable call in the Composition tree. */
enum class NodeKind { View, Compose, Composable }

/**
 * A Composable call.
 *
 * @property file File name (without a path) where the Composable is called, or `null` if unknown
 * @property line 1-based line of the call, or 0 if unknown
 * @property library Whether the call is made inside a Compose library rather than in app code
 * @property semanticsNodeId Id of the semantics node ([WindowCapture.nodes]) of the layout this Composable draws, or
 *   [LayoutNode.NO_PARENT] (0) if none
 */
data class ComposableAttributes(
    val file: String? = null,
    val line: Int = 0,
    val library: Boolean = false,
    val semanticsNodeId: Int = 0,
)

/**
 * Whether a capture carries the Composition tree. Compose only records a screen's composition if recording was on when
 * that screen was created.
 */
enum class CompositionStatus {
    /** An SDK without Composition tree support. */
    Unspecified,

    /** Recording is off, so the Composition tree was not read. */
    Off,

    /** Every Compose View on screen was recorded. */
    Recorded,

    /** Some Compose Views on screen were created before recording was turned on and have no Composition tree. */
    Partial,

    /** No Compose View on screen was recorded. */
    NotRecorded,

    /** Nothing on screen is drawn by Compose. */
    NoCompose,
}

/**
 * Attributes of a View.
 *
 * @property resourceId Resource id name, or `null` if none
 * @property margin `null` unless the layout params are `MarginLayoutParams`
 * @property background "#AARRGGBB" for a solid color, otherwise the Drawable class name; `null` if none
 */
data class ViewAttributes(
    val className: String,
    val resourceId: String?,
    val padding: Insets,
    val margin: Insets?,
    val visibility: Visibility,
    val alpha: Float,
    val background: String?,
)

enum class Visibility { Visible, Invisible, Gone }

/**
 * Semantics of a Compose node.
 *
 * @property properties Semantics properties not covered above (name to value)
 */
data class SemanticsAttributes(
    val text: List<String> = emptyList(),
    val contentDescription: String? = null,
    val testTag: String? = null,
    val role: String? = null,
    val properties: List<Pair<String, String>> = emptyList(),
)

/**
 * The device settings a captured screen was drawn with. There is one set for a capture, whatever its windows and nodes.
 *
 * @property fontScale the text size the user set, 1 being the default
 * @property boldText `null` when the Android version has no such setting
 * @property widthPx the app window's width in pixels
 * @property widthDp the screen width the app's resources see, in dp
 * @property smallestWidthDp the smaller of the screen's width and height the app's resources see, in dp
 * @property defaultDensityDpi the density the device ships with, or `null` if unknown
 * @property locale the app's first locale as a language tag, such as `en-US`
 * @property statusBar where the status bar covers the window, in pixels, or `null` if unknown
 */
data class DeviceSettings(
    val fontScale: Float,
    val boldText: Boolean?,
    val widthPx: Int,
    val heightPx: Int,
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int,
    val densityDpi: Int,
    val defaultDensityDpi: Int?,
    val darkMode: Boolean,
    val locale: String,
    val rtl: Boolean,
    val statusBar: Insets?,
    val navigationBar: Insets?,
    val cutout: Insets?,
) {
    val density: Float get() = densityDpi / 160f

    val landscape: Boolean get() = widthPx > heightPx

    /** Whether the user made text larger or smaller. */
    val fontScaled: Boolean get() = abs(fontScale - 1f) > 0.001f

    /** Whether the user made everything on the display larger or smaller. */
    val displayScaled: Boolean get() = defaultDensityDpi != null && defaultDensityDpi != densityDpi
}
