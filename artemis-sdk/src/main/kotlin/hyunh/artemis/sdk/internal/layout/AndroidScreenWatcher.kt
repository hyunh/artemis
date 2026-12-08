package hyunh.artemis.sdk.internal.layout

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import hyunh.artemis.core.LiveOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Watches the real screen for auto-refresh requests.
 *
 * While a request waits, a short task runs on the main thread every [POLL_MS] and reads the visible windows and the
 * time each was last drawn ([frameMarker]); [ChangeWatch] decides from those. Nothing is attached to the app's Views,
 * and nothing runs while no request waits. `Choreographer` callbacks are not used because they request frames and would
 * wake an idle screen.
 */
internal class AndroidScreenWatcher(private val clock: () -> Long = SystemClock::uptimeMillis) : ScreenWatcher {
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    override suspend fun awaitChange(options: LiveOptions): Long? = suspendCancellableCoroutine { continuation ->
        val watch = ChangeWatch(options, clock())
        val tick = object : Runnable {
            override fun run() {
                if (!continuation.isActive) return
                // Runs on the app's main thread, so nothing may escape.
                val decision = try {
                    watch.observe(clock(), currentFrame())
                } catch (t: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(t)
                    return
                }
                when (decision) {
                    ChangeWatch.Decision.Wait -> handler.postDelayed(this, POLL_MS)
                    is ChangeWatch.Decision.Capture -> continuation.resume(decision.frame)
                    ChangeWatch.Decision.Unchanged -> continuation.resume(null)
                }
            }
        }
        handler.post(tick)
        continuation.invokeOnCancellation { handler.removeCallbacks(tick) }
    }

    /** Called on the main thread. */
    private fun currentFrame(): Long =
        frameMarker(windowRoots().filter(::isVisibleWindow).map { System.identityHashCode(it) to it.drawingTime })

    private companion object {
        const val POLL_MS = 50L
    }
}
