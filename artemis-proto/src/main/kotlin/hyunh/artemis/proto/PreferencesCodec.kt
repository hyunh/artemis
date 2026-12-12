package hyunh.artemis.proto

import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesMessage

/** Converts the preferences inspector's messages to and from [PreferencesEnvelope], the area's single envelope field. */
internal object PreferencesCodec {
    fun encode(message: PreferencesMessage): PreferencesEnvelope = when (message) {
        is PreferencesMessage.ListRequest -> preferencesEnvelope {
            listRequest = preferencesListRequest { requestId = message.requestId }
        }
        is PreferencesMessage.Failed -> preferencesEnvelope {
            failed = preferencesFailed {
                requestId = message.requestId
                reason = message.reason
            }
        }
    }

    /** [Message.Unknown] for a payload this side does not know, added by a newer peer. */
    fun decode(envelope: PreferencesEnvelope): Message = when (envelope.payloadCase) {
        PreferencesEnvelope.PayloadCase.LIST_REQUEST -> PreferencesMessage.ListRequest(envelope.listRequest.requestId)
        PreferencesEnvelope.PayloadCase.FAILED -> with(envelope.failed) { PreferencesMessage.Failed(requestId, reason) }
        PreferencesEnvelope.PayloadCase.PAYLOAD_NOT_SET, null -> Message.Unknown
    }
}
