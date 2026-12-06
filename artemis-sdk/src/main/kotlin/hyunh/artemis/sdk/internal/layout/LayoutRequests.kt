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

/** 지금 화면을 캡처한다. */
internal fun interface LayoutCapturer {
    /**
     * 실패하면 예외를 던진다. 예외의 메시지가 Host에 보이는 실패 사유가 된다.
     * 취소되면 기다리던 것을 그만두고 바로 끝나야 한다.
     */
    suspend fun capture(): CapturedLayout

    companion object {
        /** 캡처할 수 없는 환경(테스트 등). 요청마다 실패로 답한다. */
        val Unsupported = LayoutCapturer { throw LayoutCaptureException("이 환경에서는 레이아웃을 캡처할 수 없다") }
    }
}

/** 캡처 한 번의 결과. 요청 id와 시각은 [LayoutRequests]가 붙인다. */
internal class CapturedLayout(
    val density: Float,
    val windows: List<WindowCapture>,
    val notes: List<String> = emptyList(),
)

/** 캡처하지 못한 이유를 Host에 그대로 보여 줄 수 있는 실패. */
internal class LayoutCaptureException(message: String) : Exception(message)

/**
 * 세션 하나의 레이아웃 캡처 요청을 처리한다.
 *
 * - [submit]은 세션이 Host의 메시지를 읽는 코루틴에서 불린다. 요청을 넘기기만 하고 바로 돌아온다
 * - [run]을 돌리는 코루틴이 요청을 하나씩 캡처한다. 캡처는 한 번에 하나다. 캡처 중에 온 요청에는 기다리게 하지 않고
 *   바로 실패로 답한다. 요청이 쌓이지 않고, Host는 응답이 늦어지는 대신 이유를 본다
 * - 결과와 실패는 모두 [sink](세션의 이벤트 버퍼)로 보낸다. 세션이 끝난 뒤의 결과는 버퍼가 버린다
 * - 캡처의 어떤 예외도 밖으로 나가지 않고 [Message.LayoutCaptureFailed]가 된다
 */
internal class LayoutRequests(
    private val capturer: LayoutCapturer,
    private val sink: EventSink,
    private val log: ArtemisLog,
    /** 캡처를 돌릴 곳. 요청을 기다리는 일은 [run]을 부른 곳에서 한다. */
    private val workContext: CoroutineContext = EmptyCoroutineContext,
    private val timeout: Duration = CAPTURE_TIMEOUT,
    private val clock: () -> Long = System::currentTimeMillis,
    /** 캡처를 허용하는지. 요청이 올 때마다 본다. 꺼져 있으면 캡처하지 않고 [DISABLED]로 답한다. */
    private val enabled: () -> Boolean = { true },
) {
    private val busy = AtomicBoolean(false)

    /** [busy]가 막으므로 많아야 하나가 들어 있다. */
    private val pending = Channel<Long>(Channel.UNLIMITED)

    /** Host가 보낸 메시지 하나. 레이아웃 캡처 요청이 아니면 무시한다. 예외를 던지지 않는다. */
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
            runCatching { log.warn("레이아웃 캡처 요청을 받지 못했다", t) }
        }
    }

    /** 요청을 차례로 처리한다. 취소될 때까지 돌아오지 않는다. */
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
        // 세션이 끝나 취소된 것이면 그대로 끝낸다. 캡처 안쪽의 시간 초과 등이 새어 나온 것이면 실패로 답한다.
        currentCoroutineContext().ensureActive()
        failure(requestId, e)
    } catch (t: Throwable) {
        failure(requestId, t)
    }

    private fun failure(requestId: Long, t: Throwable): Message {
        runCatching { log.warn("레이아웃을 캡처하지 못했다", t) }
        val reason = (t as? LayoutCaptureException)?.message
            ?: "${t::class.java.simpleName}: ${t.message.orEmpty()}".trimEnd(' ', ':')
        return Message.LayoutCaptureFailed(requestId, reason)
    }

    companion object {
        /** 캡처 하나를 기다리는 최대 시간. 안쪽 단계마다 더 짧은 시간 제한이 따로 있다. */
        val CAPTURE_TIMEOUT: Duration = LayoutCaptureTimeouts.CAPTURE

        const val BUSY = "이전 캡처가 아직 끝나지 않았다"

        const val DISABLED = "앱 설정(Artemis.configure)에서 레이아웃 캡처를 껐다"
    }
}
