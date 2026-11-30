package hyunh.artemis.host.layout

import hyunh.artemis.core.Message

/** 캡처 요청의 진행 상태. */
sealed interface CaptureStatus {
    /** 요청이 없다. 마지막 요청은 성공했거나 아직 요청한 적이 없다. */
    data object Idle : CaptureStatus

    data class Pending(val requestId: Long) : CaptureStatus

    data class Failed(val failure: CaptureFailure) : CaptureStatus
}

/** 캡처하지 못한 이유. */
sealed interface CaptureFailure {
    /** 연결된 앱이 없어 요청을 보내지 못했다. */
    data object NotConnected : CaptureFailure

    /** 정한 시간 안에 응답이 오지 않았다. */
    data object TimedOut : CaptureFailure

    /** 응답을 기다리는 중에 연결이 끊겼다. */
    data object Disconnected : CaptureFailure

    /** 앱이 캡처하지 못했다고 답했다. */
    data class Rejected(val reason: String) : CaptureFailure

    /** 받은 캡처를 Host가 해석하지 못했다. */
    data class Unreadable(val detail: String) : CaptureFailure
}

/**
 * 캡처 요청과 응답의 짝을 맞춘다. 한 번에 요청 하나만 진행한다.
 *
 * 시간과 입출력을 모른다. 요청을 보내는 일과 시간 초과를 재는 일은 부르는 쪽이 하고, 그 결과를 여기에 알린다.
 */
class CaptureRequests {
    private var nextId = 1L

    var status: CaptureStatus = CaptureStatus.Idle
        private set

    /**
     * 새 요청을 시작한다. 이미 진행 중이면 아무것도 하지 않고 `null`을 돌려준다.
     *
     * @param send 요청을 보낸다. 보내지 못하면 `false`. 이때는 연결되지 않은 것으로 실패한다
     * @return 보낸 요청의 id
     */
    fun start(send: (Message) -> Boolean): Long? {
        if (status is CaptureStatus.Pending) return null
        val id = nextId++
        status = if (send(Message.LayoutCaptureRequest(id))) {
            CaptureStatus.Pending(id)
        } else {
            CaptureStatus.Failed(CaptureFailure.NotConnected)
        }
        return id.takeIf { status is CaptureStatus.Pending }
    }

    /**
     * 받은 메시지를 진행 중인 요청과 맞춘다.
     *
     * @return 진행 중인 요청의 캡처면 그 캡처. 다른 요청의 응답(시간을 넘겨 늦게 온 것 등)이나 실패는 `null`
     */
    fun receive(message: Message): Message.LayoutCapture? {
        val pending = status as? CaptureStatus.Pending ?: return null
        return when (message) {
            is Message.LayoutCapture -> if (message.requestId == pending.requestId) {
                status = CaptureStatus.Idle
                message
            } else {
                null
            }
            is Message.LayoutCaptureFailed -> {
                if (message.requestId == pending.requestId) status = CaptureStatus.Failed(CaptureFailure.Rejected(message.reason))
                null
            }
            else -> null
        }
    }

    /** [requestId] 요청의 시간이 다 됐다. 이미 끝난 요청이면 아무것도 하지 않는다. */
    fun timedOut(requestId: Long) {
        if ((status as? CaptureStatus.Pending)?.requestId == requestId) status = CaptureStatus.Failed(CaptureFailure.TimedOut)
    }

    /** [receive]로 받은 캡처를 해석하지 못했다. */
    fun unreadable(detail: String) {
        status = CaptureStatus.Failed(CaptureFailure.Unreadable(detail))
    }

    /** 세션이 끝났다. 진행 중인 요청은 응답을 받을 수 없으므로 실패한다. */
    fun sessionEnded() {
        if (status is CaptureStatus.Pending) status = CaptureStatus.Failed(CaptureFailure.Disconnected)
    }

    /** 새 세션이 시작돼 지난 실패를 지운다. 진행 중인 요청은 그대로 둔다. */
    fun reset() {
        if (status is CaptureStatus.Failed) status = CaptureStatus.Idle
    }
}
