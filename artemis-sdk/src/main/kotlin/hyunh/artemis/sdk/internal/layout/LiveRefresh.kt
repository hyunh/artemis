package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.LayoutCaptureTimeouts
import hyunh.artemis.core.LiveOptions

/*
 * Rules for auto-refresh requests: when to capture, how the screen state is marked, and node keys. Uses no Android
 * types, so it is tested without a device.
 */

/** Frame marker when no window is visible. Nothing can be captured, so it never counts as a change. */
internal const val NO_WINDOWS: Long = Long.MIN_VALUE

/**
 * Marker of the screen state: which windows are visible and when each was last drawn. Any frame drawn by any window, or
 * a window appearing or disappearing, changes it. Never 0 (0 means "no capture yet" in [LiveOptions.afterFrame]).
 *
 * @param windows identity hash and last drawing time of each visible window root, bottom to top
 */
internal fun frameMarker(windows: List<Pair<Int, Long>>): Long {
    if (windows.isEmpty()) return NO_WINDOWS
    var hash = 1125899906842597L
    for ((identity, drawingTime) in windows) {
        hash = 31 * hash + identity
        hash = 31 * hash + drawingTime
    }
    return if (hash == 0L || hash == NO_WINDOWS) 1L else hash
}

/** [options] with values out of range brought into range, so a corrupt or careless request cannot stall the SDK. */
internal fun sanitized(options: LiveOptions): LiveOptions {
    val maxDelay = LayoutCaptureTimeouts.LIVE_MAX_DELAY.inWholeMilliseconds.toInt()
    val maxWait = LayoutCaptureTimeouts.LIVE_MAX_WAIT.inWholeMilliseconds.toInt()
    val scale = options.screenshotScale
    return options.copy(
        minIntervalMs = options.minIntervalMs.coerceIn(0, maxDelay),
        settleMs = options.settleMs.coerceIn(0, maxDelay),
        maxWaitMs = options.maxWaitMs.coerceIn(0, maxWait),
        screenshotScale = if (scale.isNaN()) LiveOptions.DEFAULT_SCREENSHOT_SCALE else scale.coerceIn(0f, 1f),
    )
}

/**
 * Decides when an auto-refresh request captures, from frame markers seen over time. Used from one thread.
 *
 * - [LiveOptions.afterFrame] 0: captures at the first visible frame
 * - Once the frame differs from [LiveOptions.afterFrame]: captures when drawing has paused for
 *   [LiveOptions.settleMs] (the final state after a change), or when [LiveOptions.minIntervalMs] has passed since the
 *   change was first seen (so a screen that keeps changing is still followed)
 * - No change within [LiveOptions.maxWaitMs]: unchanged
 * - No visible window ([NO_WINDOWS]): nothing to capture, so it waits as if unchanged
 *
 * @param startedAt time the request started, on the same clock as [observe]
 */
internal class ChangeWatch(private val options: LiveOptions, private val startedAt: Long) {
    sealed interface Decision {
        data object Wait : Decision

        data class Capture(val frame: Long) : Decision

        data object Unchanged : Decision
    }

    private var seen = options.afterFrame
    private var lastChangeAt = startedAt
    private var firstChangeAt = -1L

    fun observe(now: Long, frame: Long): Decision {
        if (frame == NO_WINDOWS) {
            seen = options.afterFrame
            firstChangeAt = -1L
            return if (now - startedAt >= options.maxWaitMs) Decision.Unchanged else Decision.Wait
        }
        if (options.afterFrame == 0L) return Decision.Capture(frame)
        if (frame != seen) {
            seen = frame
            lastChangeAt = now
            if (firstChangeAt < 0) firstChangeAt = now
        }
        if (seen != options.afterFrame) {
            if (now - lastChangeAt >= options.settleMs || now - firstChangeAt >= options.minIntervalMs) return Decision.Capture(seen)
            return Decision.Wait
        }
        return if (now - startedAt >= options.maxWaitMs) Decision.Unchanged else Decision.Wait
    }
}

/*
 * Node keys. Unlike node ids, which are numbered per capture, a key stays the same across captures while the same View
 * or Compose node exists, so the Host can keep the user's selection when the screen refreshes. Views get a sequence
 * number that stays with the View object; a Compose node is identified by its owner View's number and its semantics
 * id. Bit 32 tells the two apart, so they never collide, and the number starts at 1, so no key is 0.
 */

internal fun viewNodeKey(viewNumber: Int): Long = viewNumber.toLong() shl 33

internal fun semanticsNodeKey(ownerNumber: Int, semanticsId: Int): Long =
    (ownerNumber.toLong() shl 33) or (1L shl 32) or (semanticsId.toLong() and 0xFFFFFFFFL)

/**
 * Whether auto-refresh can carry screenshots at this API level. Below 34 the screenshot paths were never checked on a
 * device, and on 24-25 the screenshot holds the main thread.
 */
internal fun liveScreenshotsAvailable(sdkInt: Int): Boolean = sdkInt >= 34

/** Note sent with an auto-refresh capture that carries no screenshots because of the API level. */
internal fun liveScreenshotNote(sdkInt: Int): String =
    "API $sdkInt: auto-refresh updates the tree only. Use Capture to get a screenshot"

/** Size of a [width] × [height] image at [scale], at least 1 × 1. */
internal fun scaledSize(width: Int, height: Int, scale: Float): Pair<Int, Int> =
    maxOf(1, Math.round(width * scale)) to maxOf(1, Math.round(height * scale))
