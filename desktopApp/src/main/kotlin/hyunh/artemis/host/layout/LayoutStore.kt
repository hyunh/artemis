package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.AppInfo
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
import kotlin.time.Duration.Companion.seconds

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
        fun of(capture: Message.LayoutCapture, decoder: ScreenshotDecoder): LayoutSnapshot {
            val images = capture.windows.map { window -> window.screenshot?.let { decoder.decode(it.jpeg) } }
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
    private val decoder: ScreenshotDecoder = SkiaScreenshotDecoder(),
) : SessionListener {
    private val queue = Channel<CoroutineScope.() -> Unit>(Channel.UNLIMITED)
    private val requests = CaptureRequests()
    private var sender: RequestSender? = null
    private var source: Pair<String, String>? = null
    private var snapshot: LayoutSnapshot? = null
    private var timer: Job? = null

    private val _state = MutableStateFlow(LayoutState())
    val state: StateFlow<LayoutState> = _state.asStateFlow()

    override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender) = enqueue {
        sender = requests
        val next = device.serial to app.packageName
        if (source != null && source != next) {
            snapshot = null
            this@LayoutStore.requests.reset()
        }
        source = next
    }

    override fun onMessage(message: Message) {
        if (message is Message.LayoutCapture || message is Message.LayoutCaptureFailed) {
            enqueue {
                val capture = requests.receive(message)
                if (requests.status !is CaptureStatus.Pending) stopTimer()
                if (capture != null) snapshot = LayoutSnapshot.of(capture, decoder)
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
        val DEFAULT_TIMEOUT: Duration = 5.seconds
    }
}
