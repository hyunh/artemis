package hyunh.artemis.core

/**
 * Messages of the database inspector: the Host reads the app's SQLite databases through the SDK.
 *
 * Every message carries the [requestId] of the request it belongs to; replies use the id of their request. The codec
 * puts all of them into the area's single envelope field, so new messages are added here and in the area's codec only.
 */
sealed interface DatabaseMessage : Message {
    val requestId: Long

    /** Host → SDK. Asks for the app's databases. */
    data class ListRequest(override val requestId: Long) : DatabaseMessage

    /** SDK → Host. The request could not be handled, for [reason] (shown in the Host as is). */
    data class Failed(override val requestId: Long, val reason: String) : DatabaseMessage, Reply
}
