package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.LayoutCaptureTimeouts
import hyunh.artemis.core.Message
import hyunh.artemis.core.WindowCapture
import hyunh.artemis.sdk.internal.ArtemisLog
import hyunh.artemis.sdk.internal.EventSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/** Captures the current screen. */
internal fun interface LayoutCapturer {
    /**
     * Throws on failure. The exception message becomes the failure reason shown in the Host.
     * When cancelled, it must stop waiting and end right away.
     */
    suspend fun capture(): CapturedLayout

    companion object {
        /** Environment where capture is impossible (tests, etc.). Answers every request with a failure. */
        val Unsupported = LayoutCapturer { throw LayoutCaptureException("이 환경에서는 레이아웃을 캡처할 수 없다") }
    }
}

/** Result of one capture. [LayoutRequests] adds the request id and time. */
internal class CapturedLayout(
    val density: Float,
    val windows: List<WindowCapture>,
    val notes: List<String> = emptyList(),
)

/** A failure whose reason can be shown in the Host as is. */
internal class LayoutCaptureException(message: String) : Exception(message)

/**
 * Handles one session's layout capture requests.
 *
 * - [submit] is called from the coroutine where the session reads Host messages. It only hands the request over and
 *   returns right away
 * - The coroutine running [run] captures requests one at a time. Only one capture runs at once. A request arriving
 *   mid-capture is not made to wait but answered with a failure right away. Requests do not pile up, and the Host sees
 *   a reason instead of a delayed reply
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
) {
    private val busy = AtomicBoolean(false)

    /** Holds at most one, since [busy] guards it. */
    private val pending = Channel<Long>(Channel.UNLIMITED)

    /** One message from the Host. Ignored unless it is a layout capture request. Never throws. */
    fun submit(message: Message) {
        if (message !is Message.LayoutCaptureRequest) return
        try {
            if (!enabled()) {
                sink.offer(Message.LayoutCaptureFailed(message.requestId, DISABLED))
            } else if (busy.compareAndSet(false, true)) {
                pending.trySend(message.requestId)
            } else {
                sink.offer(Message.LayoutCaptureFailed(message.requestId, BUSY))
            }
        } catch (t: Throwable) {
            runCatching { log.warn("Failed to accept a layout capture request", t) }
        }
    }

    /** Handles requests in turn. Does not return until cancelled. */
    suspend fun run() {
        for (requestId in pending) {
            try {
                sink.offer(captureOnce(requestId))
            } finally {
                busy.set(false)
            }
        }
    }

    private suspend fun captureOnce(requestId: Long): Message = try {
        val capturedAt = clock()
        val layout = withContext(workContext) { withTimeoutOrNull(timeout) { capturer.capture() } }
        if (layout == null) {
            Message.LayoutCaptureFailed(requestId, "캡처가 ${timeout.inWholeSeconds}초 안에 끝나지 않았다")
        } else {
            Message.LayoutCapture(requestId, capturedAt, layout.density, layout.windows, layout.notes)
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

        const val BUSY = "이전 캡처가 아직 끝나지 않았다"

        const val DISABLED = "앱 설정(Artemis.configure)에서 레이아웃 캡처를 껐다"
    }
}
