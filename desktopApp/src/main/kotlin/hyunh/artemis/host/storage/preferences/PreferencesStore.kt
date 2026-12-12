package hyunh.artemis.host.storage.preferences

import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.Message
import hyunh.artemis.core.StorageTimeouts
import hyunh.artemis.host.storage.StorageActions
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration

/** The state of the preferences screen. */
data class PreferencesState(val header: StorageHeader = StorageHeader())

/** What the user can do on the preferences screen. */
interface PreferencesActions : StorageActions {
    companion object {
        /** Does nothing. */
        val None = object : PreferencesActions {}
    }
}

/** Reads the app's key-value stores (DataStore and SharedPreferences) through the SDK and keeps what was read in memory. */
class PreferencesStore(
    val timeout: Duration = StorageTimeouts.RESPONSE,
    clock: () -> Long = System::currentTimeMillis,
) : StorageStore(timeout, clock), PreferencesActions {
    private val _state = MutableStateFlow(PreferencesState())
    val state: StateFlow<PreferencesState> = _state.asStateFlow()

    override fun accepts(message: Message) = message is PreferencesMessage

    override fun requestIdOf(reply: Message) = (reply as PreferencesMessage).requestId

    override fun failureReason(reply: Message) = (reply as? PreferencesMessage.Failed)?.reason

    override fun refreshRequest(requestId: Long): Message = PreferencesMessage.ListRequest(requestId)

    override fun CoroutineScope.receive(reply: Message) = Unit

    override fun clear() = Unit

    override fun publish() {
        _state.value = PreferencesState(header())
    }
}
