package hyunh.artemis.proto

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.Message

/** Converts the database inspector's messages to and from [DatabaseEnvelope], the area's single envelope field. */
internal object DatabaseCodec {
    fun encode(message: DatabaseMessage): DatabaseEnvelope = when (message) {
        is DatabaseMessage.ListRequest -> databaseEnvelope {
            listRequest = databaseListRequest { requestId = message.requestId }
        }
        is DatabaseMessage.Failed -> databaseEnvelope {
            failed = databaseFailed {
                requestId = message.requestId
                reason = message.reason
            }
        }
    }

    /** [Message.Unknown] for a payload this side does not know, added by a newer peer. */
    fun decode(envelope: DatabaseEnvelope): Message = when (envelope.payloadCase) {
        DatabaseEnvelope.PayloadCase.LIST_REQUEST -> DatabaseMessage.ListRequest(envelope.listRequest.requestId)
        DatabaseEnvelope.PayloadCase.FAILED -> with(envelope.failed) { DatabaseMessage.Failed(requestId, reason) }
        DatabaseEnvelope.PayloadCase.PAYLOAD_NOT_SET, null -> Message.Unknown
    }
}
