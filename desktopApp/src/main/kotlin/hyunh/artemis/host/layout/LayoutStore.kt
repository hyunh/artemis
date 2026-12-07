package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.LayoutCaptureTimeouts
import hyunh.artemis.core.Message
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.connection.SessionListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * One received layout capture and its decoded result. The screen draws from this alone.
 *
 * @property images in the same order as [Message.LayoutCapture.windows]. `null` for a window with no screenshot or
 *   one that could not be decoded
 * @property notes notes sent by the SDK, plus why the Host could not draw a window
 */
class LayoutSnapshot(
    val capture: Message.LayoutCapture,
    val tree: LayoutTree,
    val images: List<ImageBitmap?>,
    val notes: List<String>,
) {
    companion object {
        /**
         * A pixel count comfortably above several 1440×3120 screens. Only up to this much (about 256MB) is decoded
         * across all windows of one capture, so a corrupt capture declaring absurd sizes per window cannot exhaust the
         * Host's memory.
         */
        const val MAX_TOTAL_PIXELS: Long = 64L * 1024 * 1024

        /** @param maxTotalPixels the number of pixels to decode across the screenshots of all windows */
        fun of(
            capture: Message.LayoutCapture,
            decoder: ScreenshotDecoder,
            maxTotalPixels: Long = MAX_TOTAL_PIXELS,
        ): LayoutSnapshot {
            var budget = maxTotalPixels
            val images = capture.windows.map { window ->
                window.screenshot?.let { decoder.decode(it.jpeg, budget) }?.also { budget -= it.width.toLong() * it.height }
            }
            val notes = buildList {
                addAll(capture.notes)
                capture.windows.forEachIndexed { index, window ->
                    when {
                        window.screenshot == null -> add("'${window.title}' 창은 스크린샷이 없어 테두리만 그립니다.")
                        images[index] == null -> add("'${window.title}' 창의 스크린샷을 해석하지 못해 테두리만 그립니다.")
                    }
                }
            }
            return LayoutSnapshot(capture, LayoutTree(capture.windows), images, notes)
        }
    }
}

/** The state of the layout screen. */
data class LayoutState(val status: CaptureStatus = CaptureStatus.Idle, val snapshot: LayoutSnapshot? = null)

/**
 * Requests captures, receives the replies, and keeps the last capture in memory.
 *
 * The receiving functions and [capture] only enqueue and return right away. State is changed only by the single
 * coroutine running [run]. Screenshots are decoded on that coroutine too, so run [run] off the UI thread.
 *
 * The last capture is kept when the connection drops, and discarded once a connection to another app or device is
 * established.
 *
 * @param timeout how long to wait for a reply after sending a request
 */
class LayoutStore(
    val timeout: Duration = DEFAULT_TIMEOUT,
    private val decoder: ScreenshotDecoder = SkiaScreenshotDecoder,
) : SessionListener {
    private val queue = Channel<CoroutineScope.() -> Unit>(Channel.UNLIMITED)
    private val requests = CaptureRequests()
    private var sender: RequestSender? = null
    private var source: Triple<String, String, Int>? = null
    private var snapshot: LayoutSnapshot? = null
    private var timer: Job? = null

    private val _state = MutableStateFlow(LayoutState())
    val state: StateFlow<LayoutState> = _state.asStateFlow()

    override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) = enqueue {
        sender = requests
        // Failures from the previous session (not connected, disconnected, etc.) do not apply to the new one, so clear
        // them.
        this@LayoutStore.requests.reset()
        val next = Triple(device.serial, app.packageName, userId)
        if (source != null && source != next) snapshot = null
        source = next
    }

    override fun onMessage(message: Message) {
        if (message is Message.LayoutCapture || message is Message.LayoutCaptureFailed) {
            enqueue {
                val capture = requests.receive(message)
                if (requests.status !is CaptureStatus.Pending) stopTimer()
                if (capture != null) {
                    try {
                        snapshot = LayoutSnapshot.of(capture, decoder)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Report a capture that cannot be decoded as a failure. Keep the previous capture.
                        requests.unreadable(e.toString())
                    }
                }
            }
        }
    }

    override fun onSessionEnded() = enqueue {
        sender = null
        requests.sessionEnded()
        stopTimer()
    }

    /** Requests a capture of the current screen. Ignored if a request is already pending. */
    fun capture() = enqueue {
        val id = requests.start { sender?.send(it) ?: false } ?: return@enqueue
        timer = launch {
            delay(timeout)
            enqueue { requests.timedOut(id) }
        }
    }

    /** Processes the queue until cancelled. */
    suspend fun run(): Unit = coroutineScope {
        for (command in queue) {
            try {
                command()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Even if one capture cannot be processed, the Host keeps running and accepts the next capture.
                System.err.println("Artemis Host: failed to process layout capture: $e")
            }
            _state.value = LayoutState(requests.status, snapshot)
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
    }

    private fun enqueue(command: CoroutineScope.() -> Unit) {
        queue.trySend(command)
    }

    companion object {
        /** Longer than the SDK's capture limit. See [LayoutCaptureTimeouts]. */
        val DEFAULT_TIMEOUT: Duration = LayoutCaptureTimeouts.RESPONSE
    }
}
