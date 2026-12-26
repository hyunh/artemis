package hyunh.artemis.host.storage.preferences

import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.StorageTimeouts
import hyunh.artemis.host.storage.StorageActions
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration

/**
 * The state of the preferences screen.
 *
 * @property files the stores in the app, or `null` before the list was read
 * @property selected the store chosen in the list
 * @property content what was read from [selected], or `null` until it is read
 * @property selectedItem the key (or Proto DataStore field id) chosen in [content]
 */
data class PreferencesState(
    val header: StorageHeader = StorageHeader(),
    val files: List<PreferencesFileInfo>? = null,
    val selected: StoreRef? = null,
    val content: PreferencesContent? = null,
    val selectedItem: String? = null,
)

/** What the user can do on the preferences screen. */
interface PreferencesActions : StorageActions {
    /** Shows [store], reading it. */
    fun select(store: StoreRef) {}

    /** Shows the value of a key or field ([PreferencesState.selectedItem]) in the details panel. */
    fun selectItem(id: String?) {}

    companion object {
        /** Does nothing. */
        val None = object : PreferencesActions {}
    }
}

/**
 * Reads the app's key-value stores (DataStore and SharedPreferences) through the SDK and keeps what was read in memory.
 *
 * Refreshing reads the list, then the selected store again if it is still there, keeping the selected key if it is
 * still there too. DataStore files arrive as bytes and are interpreted here.
 */
class PreferencesStore(
    val timeout: Duration = StorageTimeouts.RESPONSE,
    clock: () -> Long = System::currentTimeMillis,
) : StorageStore(timeout, clock), PreferencesActions {
    private val _state = MutableStateFlow(PreferencesState())
    val state: StateFlow<PreferencesState> = _state.asStateFlow()

    private var files: List<PreferencesFileInfo>? = null
    private var selected: StoreRef? = null
    private var content: PreferencesContent? = null
    private var selectedItem: String? = null

    override val feature = SdkFeature.Preferences

    override fun accepts(message: Message) = message is PreferencesMessage

    override fun requestIdOf(reply: Message) = (reply as PreferencesMessage).requestId

    override fun failureReason(reply: Message) = (reply as? PreferencesMessage.Failed)?.reason

    override fun refreshRequest(requestId: Long): Message = PreferencesMessage.ListRequest(requestId)

    override fun CoroutineScope.receive(reply: Message) {
        when (reply) {
            is PreferencesMessage.Files -> {
                files = reply.files
                val still = selected?.takeIf { ref -> reply.files.any { it.kind == ref.kind && it.name == ref.name } }
                if (still == null) {
                    selected = null
                    content = null
                    selectedItem = null
                } else {
                    request { PreferencesMessage.FileRequest(it, still.kind, still.name) }
                }
            }
            is PreferencesMessage.DataStoreFile -> show(contentOf(reply))
            is PreferencesMessage.SharedPreferencesFile -> show(contentOf(reply))
            else -> Unit
        }
    }

    private fun show(read: PreferencesContent) {
        // A reply for a store no longer selected is not shown.
        if (read.ref != selected) return
        content = read
        if (selectedItem != null && selectedItem !in read.itemIds()) selectedItem = null
    }

    override fun select(store: StoreRef) = enqueue {
        if (store == selected) return@enqueue
        selected = store
        content = null
        selectedItem = null
        request { PreferencesMessage.FileRequest(it, store.kind, store.name) }
        publish()
    }

    override fun selectItem(id: String?) = enqueue {
        selectedItem = id
        publish()
    }

    override fun clear() {
        files = null
        selected = null
        content = null
        selectedItem = null
    }

    override fun publish() {
        _state.value = PreferencesState(header(), files, selected, content, selectedItem)
    }
}

/** The ids [PreferencesState.selectedItem] can take in this content. */
fun PreferencesContent.itemIds(): Set<String> = when (this) {
    is PreferencesContent.Entries -> entries.mapTo(HashSet()) { it.key }
    is PreferencesContent.ProtoFields -> rows.mapTo(HashSet()) { it.id }
    is PreferencesContent.TooLarge, is PreferencesContent.Unreadable -> emptySet()
}
