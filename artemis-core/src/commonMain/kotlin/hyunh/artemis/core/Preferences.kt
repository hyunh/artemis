package hyunh.artemis.core

/**
 * Messages of the preferences inspector: the Host reads the app's key-value stores (Preferences DataStore, Proto
 * DataStore and SharedPreferences) through the SDK.
 *
 * Every message carries the [requestId] of the request it belongs to; replies use the id of their request. The codec
 * puts all of them into the area's single envelope field, so new messages are added here and in the area's codec only.
 */
sealed interface PreferencesMessage : Message {
    val requestId: Long

    /** Host → SDK. Asks for the app's key-value stores. */
    data class ListRequest(override val requestId: Long) : PreferencesMessage

    /** SDK → Host. The request could not be handled, for [reason] (shown in the Host as is). */
    data class Failed(override val requestId: Long, val reason: String) : PreferencesMessage, Reply
}
