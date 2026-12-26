package hyunh.artemis.host.layout

import hyunh.artemis.core.Message
import hyunh.artemis.core.SdkFeature

/** The progress of a capture request. */
sealed interface CaptureStatus {
    /** No request. The last request succeeded, or none has been made yet. */
    data object Idle : CaptureStatus

    data class Pending(val requestId: Long) : CaptureStatus

    data class Failed(val failure: CaptureFailure) : CaptureStatus
}

/** Why a capture failed. */
sealed interface CaptureFailure {
    /** The request could not be sent because no app is connected. */
    data object NotConnected : CaptureFailure

    /** No reply arrived within the set time. */
    data object TimedOut : CaptureFailure

    /** The connection dropped while waiting for the reply. */
    data object Disconnected : CaptureFailure

    /** The app replied that it could not capture. */
    data class Rejected(val reason: String) : CaptureFailure

    /** The Host could not decode the received capture. */
    data class Unreadable(val detail: String) : CaptureFailure

    /** The app's SDK, version [sdkVersion], is older than [feature]. Nothing was sent. */
    data class NeedsNewerSdk(val feature: SdkFeature, val sdkVersion: String) : CaptureFailure
}

/**
 * Matches capture requests with their replies. Only one request is in flight at a time.
 *
 * Knows nothing of time or I/O. The caller sends the request and measures the timeout, and reports the outcome here.
 */
class CaptureRequests {
    private var nextId = 1L

    var status: CaptureStatus = CaptureStatus.Idle
        private set

    /**
     * A new request id. Auto-refresh requests take theirs from here too, so their replies are never mistaken for a
     * capture request's reply.
     */
    fun allocateId(): Long = nextId++

    /**
     * Starts a new request. If one is already in flight, does nothing and returns `null`.
     *
     * @param send sends the request; `false` if it could not be sent, in which case it fails as not connected
     * @return the id of the request sent
     */
    fun start(send: (Message) -> Boolean): Long? {
        if (status is CaptureStatus.Pending) return null
        val id = allocateId()
        status = if (send(Message.LayoutCaptureRequest(id))) {
            CaptureStatus.Pending(id)
        } else {
            CaptureStatus.Failed(CaptureFailure.NotConnected)
        }
        return id.takeIf { status is CaptureStatus.Pending }
    }

    /**
     * Matches a received message with the in-flight request.
     *
     * @return the capture if it belongs to the in-flight request; `null` for a reply to another request (such as one
     *   that arrived after the timeout) or for a failure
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

    /** Request [requestId] has timed out. Does nothing if the request has already finished. */
    fun timedOut(requestId: Long) {
        if ((status as? CaptureStatus.Pending)?.requestId == requestId) status = CaptureStatus.Failed(CaptureFailure.TimedOut)
    }

    /** The capture received via [receive] could not be decoded. */
    fun unreadable(detail: String) {
        status = CaptureStatus.Failed(CaptureFailure.Unreadable(detail))
    }

    /** A capture was asked for but not sent, because of [failure]. Does nothing while a request is in flight. */
    fun notSent(failure: CaptureFailure) {
        if (status !is CaptureStatus.Pending) status = CaptureStatus.Failed(failure)
    }

    /** The session has ended. An in-flight request can no longer get a reply, so it fails. */
    fun sessionEnded() {
        if (status is CaptureStatus.Pending) status = CaptureStatus.Failed(CaptureFailure.Disconnected)
    }

    /** A new session has started, so clears the last failure. An in-flight request is left as is. */
    fun reset() {
        if (status is CaptureStatus.Failed) status = CaptureStatus.Idle
    }
}
