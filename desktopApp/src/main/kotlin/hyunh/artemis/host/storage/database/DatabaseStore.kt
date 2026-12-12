package hyunh.artemis.host.storage.database

import hyunh.artemis.core.DatabaseMessage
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

/** The state of the database screen. */
data class DatabaseState(val header: StorageHeader = StorageHeader())

/** What the user can do on the database screen. */
interface DatabaseActions : StorageActions {
    companion object {
        /** Does nothing. */
        val None = object : DatabaseActions {}
    }
}

/** Reads the app's databases through the SDK and keeps what was read in memory. */
class DatabaseStore(
    val timeout: Duration = StorageTimeouts.RESPONSE,
    clock: () -> Long = System::currentTimeMillis,
) : StorageStore(timeout, clock), DatabaseActions {
    private val _state = MutableStateFlow(DatabaseState())
    val state: StateFlow<DatabaseState> = _state.asStateFlow()

    override fun accepts(message: Message) = message is DatabaseMessage

    override fun requestIdOf(reply: Message) = (reply as DatabaseMessage).requestId

    override fun failureReason(reply: Message) = (reply as? DatabaseMessage.Failed)?.reason

    override fun refreshRequest(requestId: Long): Message = DatabaseMessage.ListRequest(requestId)

    override fun CoroutineScope.receive(reply: Message) = Unit

    override fun clear() = Unit

    override fun publish() {
        _state.value = DatabaseState(header())
    }
}
