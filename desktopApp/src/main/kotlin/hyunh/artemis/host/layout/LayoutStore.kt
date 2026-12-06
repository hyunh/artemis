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
 * 받은 레이아웃 캡처 하나와 그 해석 결과. 화면은 이것만 보고 그린다.
 *
 * @property images [Message.LayoutCapture.windows]와 같은 순서. 스크린샷이 없거나 해석하지 못한 창은 `null`
 * @property notes SDK가 보낸 참고 사항과, Host가 창을 그리지 못한 이유
 */
class LayoutSnapshot(
    val capture: Message.LayoutCapture,
    val tree: LayoutTree,
    val images: List<ImageBitmap?>,
    val notes: List<String>,
) {
    companion object {
        /**
         * 1440×3120 화면 몇 장을 넉넉히 넘는 픽셀 수. 캡처 하나의 모든 창을 합쳐 이만큼(약 256MB)까지만 해석한다.
         * 손상된 캡처가 창마다 터무니없는 크기를 적어 보내도 Host가 메모리를 다 쓰지 않는다.
         */
        const val MAX_TOTAL_PIXELS: Long = 64L * 1024 * 1024

        /** @param maxTotalPixels 모든 창의 스크린샷을 합쳐 해석할 픽셀 수 */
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

/** 레이아웃 화면의 상태. */
data class LayoutState(val status: CaptureStatus = CaptureStatus.Idle, val snapshot: LayoutSnapshot? = null)

/**
 * 캡처를 요청하고 응답을 받아 마지막 캡처 하나를 메모리에 둔다.
 *
 * 받는 쪽 함수와 [capture]는 큐에 넣기만 하고 바로 돌아온다. 상태는 [run]을 돌리는 코루틴 하나만 고친다.
 * 스크린샷 해석도 그 코루틴에서 하므로, [run]은 UI 스레드가 아닌 곳에서 돌린다.
 *
 * 마지막 캡처는 연결이 끊겨도 남기고, 다른 앱이나 기기와 연결이 성립하면 버린다.
 *
 * @param timeout 요청을 보낸 뒤 응답을 기다리는 시간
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
        // 지난 세션의 실패(연결 안 됨, 끊김 등)는 새 세션과 상관없으므로 지운다.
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
                        // 해석하지 못한 캡처는 실패로 알린다. 직전 캡처는 그대로 둔다.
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

    /** 지금 화면의 캡처를 요청한다. 이미 기다리는 요청이 있으면 무시한다. */
    fun capture() = enqueue {
        val id = requests.start { sender?.send(it) ?: false } ?: return@enqueue
        timer = launch {
            delay(timeout)
            enqueue { requests.timedOut(id) }
        }
    }

    /** 취소될 때까지 큐를 처리한다. */
    suspend fun run(): Unit = coroutineScope {
        for (command in queue) {
            try {
                command()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 캡처 하나를 처리하지 못해도 Host는 계속 동작하고 다음 캡처를 받는다.
                System.err.println("Artemis Host: 레이아웃 캡처를 처리하지 못했다: $e")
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
        /** SDK의 캡처 상한보다 길다. [LayoutCaptureTimeouts] 참조. */
        val DEFAULT_TIMEOUT: Duration = LayoutCaptureTimeouts.RESPONSE
    }
}
