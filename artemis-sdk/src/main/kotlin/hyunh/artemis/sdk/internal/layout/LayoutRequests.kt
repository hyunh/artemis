package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.LayoutCaptureTimeouts
import hyunh.artemis.core.LiveOptions
import hyunh.artemis.core.Message
import hyunh.artemis.core.WindowCapture
import hyunh.artemis.sdk.internal.ArtemisLog
import hyunh.artemis.sdk.internal.EventSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Captures the current screen. */
internal fun interface LayoutCapturer {
    /**
     * Throws on failure. The exception message becomes the failure reason shown in the Host.
     * When cancelled, it must stop waiting and end right away.
     */
    suspend fun capture(options: CaptureOptions): CapturedLayout

    companion object {
        /** Environment where capture is impossible (tests, etc.). Answers every request with a failure. */
        val Unsupported = LayoutCapturer { throw LayoutCaptureException("Layout capture is not available in this environment") }
    }
}

/**
 * How to capture.
 *
 * @property screenshotScale scale of the screenshots relative to screen pixels; 0 takes none
 * @property live whether this capture answers an auto-refresh request
 */
internal data class CaptureOptions(val screenshotScale: Float = 1f, val live: Boolean = false) {
    companion object {
        /** A capture the user asked for: full resolution. */
        val Manual = CaptureOptions()
    }
}

/** Watches the screen for auto-refresh requests. */
internal fun interface ScreenWatcher {
    /**
     * Waits until the screen differs from [LiveOptions.afterFrame] in the way [ChangeWatch] describes. Returns the frame
     * marker to capture at, or `null` if the screen did not change within [LiveOptions.maxWaitMs]. When cancelled, it
     * stops watching right away.
     */
    suspend fun awaitChange(options: LiveOptions): Long?

    companion object {
        /**
         * For environments that cannot watch the screen (tests, etc.). The first request captures right away; after that
         * the screen never counts as changed.
         */
        val Static = ScreenWatcher { options ->
            if (options.afterFrame == 0L) {
                1L
            } else {
                delay(options.maxWaitMs.milliseconds)
                null
            }
        }
    }
}

/** Result of one capture. [LayoutRequests] adds the request id and time. */
internal class CapturedLayout(
    val density: Float,
    val windows: List<WindowCapture>,
    val notes: List<String> = emptyList(),
    val composition: CompositionStatus = CompositionStatus.Off,
    val settings: DeviceSettings? = null,
)

/** A failure whose reason can be shown in the Host as is. */
internal class LayoutCaptureException(message: String) : Exception(message)

/**
 * Handles one session's layout capture requests.
 *
 * - [submit] is called from the coroutine where the session reads Host messages. It only hands the request over and
 *   returns right away
 * - The coroutine running [run] handles requests one at a time. A request arriving while another is handled is not made
 *   to wait but answered with a failure right away, so requests do not pile up and the Host sees a reason instead of a
 *   delayed reply. The exception is an auto-refresh request being handled: a new request takes over one that is still
 *   waiting for a change (the old one is answered with [Message.LayoutUnchanged]), and waits behind one that is already
 *   capturing (captures are short)
 * - An auto-refresh request ([Message.LayoutCaptureRequest.live]) first waits with [watcher] for the screen to change,
 *   and is answered with [Message.LayoutUnchanged] if it does not change in time
 * - Results and failures all go to [sink] (the session's event buffer). The buffer discards results after the session
 *   ends
 * - No exception from a capture escapes; each becomes a [Message.LayoutCaptureFailed]
 */
internal class LayoutRequests(
    private val capturer: LayoutCapturer,
    private val sink: EventSink,
    private val log: ArtemisLog,
    /** Where captures run. Waiting for requests happens where [run] was called. */
    private val workContext: CoroutineContext = EmptyCoroutineContext,
    private val timeout: Duration = CAPTURE_TIMEOUT,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Whether capture is allowed. Checked on every request. When off, no capture happens and the reply is [DISABLED]. */
    private val enabled: () -> Boolean = { true },
    private val watcher: ScreenWatcher = ScreenWatcher.Static,
) {
    private val lock = Any()

    /** Requests accepted and not yet answered: the one being handled and at most one behind it. */
    private var accepted = 0

    /** The request being handled, once [run] has taken it. */
    private var current: Handling? = null

    private val pending = Channel<Message.LayoutCaptureRequest>(Channel.UNLIMITED)

    private class Handling(val live: Boolean) {
        /** Completed by a newer request taking over, or by this request starting to capture; whichever comes first. */
        val claim = CompletableDeferred<Claim>()
    }

    private enum class Claim { TakenOver, Capturing }

    /** One message from the Host. Ignored unless it is a layout capture request. Never throws. */
    fun submit(message: Message) {
        if (message !is Message.LayoutCaptureRequest) return
        try {
            if (!enabled()) {
                sink.offer(Message.LayoutCaptureFailed(message.requestId, DISABLED))
                return
            }
            val accept = synchronized(lock) {
                val handling = current
                val ok = when {
                    accepted == 0 -> true
                    // Behind an auto-refresh request: take over if it is still waiting, otherwise wait for its capture.
                    accepted == 1 && handling != null && handling.live -> {
                        handling.claim.complete(Claim.TakenOver)
                        true
                    }
                    else -> false
                }
                if (ok) accepted++
                ok
            }
            if (accept) {
                pending.trySend(message)
            } else {
                sink.offer(Message.LayoutCaptureFailed(message.requestId, BUSY))
            }
        } catch (t: Throwable) {
            runCatching { log.warn("Failed to accept a layout capture request", t) }
        }
    }

    /** Handles requests in turn. Does not return until cancelled. */
    suspend fun run() {
        for (request in pending) {
            val handling = Handling(live = request.live != null)
            synchronized(lock) { current = handling }
            val reply = try {
                val live = request.live
                if (live == null) {
                    captureOnce(request.requestId, CaptureOptions.Manual, frame = 0)
                } else {
                    handleLive(request.requestId, sanitized(live), handling)
                }
            } finally {
                // Freed before replying: the Host may send its next request as soon as it sees the reply.
                synchronized(lock) {
                    current = null
                    accepted--
                }
            }
            sink.offer(reply)
        }
    }

    private suspend fun handleLive(requestId: Long, options: LiveOptions, handling: Handling): Message {
        val frame = try {
            awaitChange(options, handling)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            return failure(requestId, e)
        } catch (t: Throwable) {
            return failure(requestId, t)
        }
        if (frame == null || !handling.claim.complete(Claim.Capturing)) return Message.LayoutUnchanged(requestId)
        return captureOnce(requestId, CaptureOptions(options.screenshotScale, live = true), frame)
    }

    /** The frame to capture at, or `null` if the screen did not change or a newer request took over. */
    private suspend fun awaitChange(options: LiveOptions, handling: Handling): Long? = coroutineScope {
        // The watcher ends by itself within maxWaitMs plus the capture delay. The margin only catches a main thread that
        // stopped answering.
        val limit = options.maxWaitMs.milliseconds + LayoutCaptureTimeouts.LIVE_MAX_DELAY + WATCH_GRACE
        val watching = async(workContext) {
            withTimeoutOrNull(limit) { watcher.awaitChange(options) ?: NO_CHANGE }
                ?: throw LayoutCaptureException("Could not check for screen changes within ${limit.inWholeSeconds} seconds. The main thread did not respond")
        }
        val frame = select {
            watching.onAwait { it }
            handling.claim.onAwait { NO_CHANGE }
        }
        watching.cancel()
        frame.takeIf { it != NO_CHANGE }
    }

    private suspend fun captureOnce(requestId: Long, options: CaptureOptions, frame: Long): Message = try {
        val capturedAt = clock()
        val layout = withContext(workContext) { withTimeoutOrNull(timeout) { capturer.capture(options) } }
        if (layout == null) {
            Message.LayoutCaptureFailed(requestId, "The capture did not finish within ${timeout.inWholeSeconds} seconds")
        } else {
            Message.LayoutCapture(requestId, capturedAt, layout.density, layout.windows, layout.notes, frame, layout.composition, layout.settings)
        }
    } catch (e: CancellationException) {
        // If cancelled because the session ended, just end. If it leaked out of the capture (a timeout, etc.), reply with a
        // failure.
        currentCoroutineContext().ensureActive()
        failure(requestId, e)
    } catch (t: Throwable) {
        failure(requestId, t)
    }

    private fun failure(requestId: Long, t: Throwable): Message {
        runCatching { log.warn("Failed to capture the layout", t) }
        val reason = (t as? LayoutCaptureException)?.message
            ?: "${t::class.java.simpleName}: ${t.message.orEmpty()}".trimEnd(' ', ':')
        return Message.LayoutCaptureFailed(requestId, reason)
    }

    companion object {
        /** Maximum time to wait for one capture. Each inner step has its own shorter time limit. */
        val CAPTURE_TIMEOUT: Duration = LayoutCaptureTimeouts.CAPTURE

        private val WATCH_GRACE: Duration = 2.seconds

        /** Stands for "no change" inside [awaitChange]; frame markers handed to a capture never take this value. */
        private const val NO_CHANGE = NO_WINDOWS

        const val BUSY = "The previous capture has not finished yet"

        const val DISABLED = "Layout capture is turned off in the app settings (Artemis.configure)"
    }
}
