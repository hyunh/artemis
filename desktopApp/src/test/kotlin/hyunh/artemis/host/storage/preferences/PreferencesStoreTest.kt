package hyunh.artemis.host.storage.preferences

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.storage.StorageFailure
import hyunh.artemis.host.storage.StorageStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PreferencesStoreTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "1.0", 1, "1.0.0")
    private val sent = mutableListOf<Message>()
    private val requests = RequestSender { sent += it; true }

    private val settings = PreferencesFileInfo(PreferencesKind.PreferencesDataStore, "settings.preferences_pb", 10)
    private val prefs = PreferencesFileInfo(PreferencesKind.SharedPreferences, "prefs", 20)
    private val prefsRef = StoreRef(prefs.kind, prefs.name)

    private fun TestScope.started(): PreferencesStore {
        val store = PreferencesStore(timeout = 5.seconds, clock = { 1_000L })
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        return store
    }

    private val last get() = sent.last() as PreferencesMessage

    private fun sharedFile(requestId: Long, vararg values: Pair<String, Int>) = PreferencesMessage.SharedPreferencesFile(
        requestId,
        prefs.name,
        values.map { (key, value) -> SharedPreferenceEntry(key, SharedPreferenceValue.IntValue(value)) },
        values.size,
    )

    /** Shows the screen and answers its list request with [files]. */
    private fun TestScope.listed(store: PreferencesStore, vararg files: PreferencesFileInfo) {
        store.setVisible(true)
        runCurrent()
        store.onMessage(PreferencesMessage.FileList(last.requestId, files.toList()))
        runCurrent()
    }

    @Test
    fun `FR-STO-01 the screen reads the list of stores when it first shows`() = runTest {
        val store = started()
        listed(store, settings, prefs)

        assertEquals(listOf<Message>(PreferencesMessage.ListRequest(1)), sent)
        assertEquals(listOf(settings, prefs), store.state.value.files)
        assertEquals(StorageStatus.Idle, store.state.value.header.status)
        assertEquals(1_000L, store.state.value.header.readAtMs)
    }

    @Test
    fun `FR-STO-22 FR-STO-23 selecting a store reads it, and selecting a key shows it`() = runTest {
        val store = started()
        listed(store, settings, prefs)

        store.select(prefsRef)
        runCurrent()
        assertEquals(PreferencesMessage.FileRequest(2, PreferencesKind.SharedPreferences, "prefs"), last)
        assertEquals(StorageStatus.Reading(2), store.state.value.header.status)

        store.onMessage(sharedFile(2, "a" to 1, "b" to 2))
        store.selectItem("b")
        runCurrent()
        val state = store.state.value
        assertEquals(prefsRef, state.selected)
        assertEquals(listOf("a", "b"), assertIs<PreferencesContent.Entries>(state.content).entries.map { it.key })
        assertEquals("b", state.selectedItem)
    }

    @Test
    fun `FR-STO-02 refresh reads the list and the selected store again, keeping the selected key`() = runTest {
        val store = started()
        listed(store, settings, prefs)
        store.select(prefsRef)
        runCurrent()
        store.onMessage(sharedFile(2, "a" to 1, "b" to 2))
        store.selectItem("b")
        runCurrent()

        store.refresh()
        runCurrent()
        assertEquals(PreferencesMessage.ListRequest(3), last)
        store.onMessage(PreferencesMessage.FileList(3, listOf(settings, prefs.copy(sizeBytes = 30))))
        runCurrent()
        assertEquals(PreferencesMessage.FileRequest(4, PreferencesKind.SharedPreferences, "prefs"), last)

        store.onMessage(sharedFile(4, "a" to 10, "b" to 20))
        runCurrent()
        val state = store.state.value
        assertEquals(prefsRef, state.selected)
        assertEquals(StoredValue.IntValue(20), assertIs<PreferencesContent.Entries>(state.content).entries[1].value)
        assertEquals("b", state.selectedItem)
    }

    @Test
    fun `FR-STO-02 after refresh a key that is gone is unselected, and a store that is gone is unselected`() = runTest {
        val store = started()
        listed(store, settings, prefs)
        store.select(prefsRef)
        runCurrent()
        store.onMessage(sharedFile(2, "a" to 1, "b" to 2))
        store.selectItem("b")
        runCurrent()

        store.refresh()
        runCurrent()
        store.onMessage(PreferencesMessage.FileList(3, listOf(settings, prefs)))
        runCurrent()
        store.onMessage(sharedFile(4, "a" to 1))
        runCurrent()
        assertNull(store.state.value.selectedItem)
        assertEquals(prefsRef, store.state.value.selected)

        store.refresh()
        runCurrent()
        store.onMessage(PreferencesMessage.FileList(5, listOf(settings)))
        runCurrent()
        val state = store.state.value
        assertNull(state.selected)
        assertNull(state.content)
        assertEquals(PreferencesMessage.ListRequest(5), last, "no store is read when the selected one is gone")
    }

    @Test
    fun `FR-STO-02 nothing changes until refresh, even when another reply arrives`() = runTest {
        val store = started()
        listed(store, settings, prefs)
        store.select(prefsRef)
        runCurrent()
        store.onMessage(sharedFile(2, "a" to 1))
        runCurrent()
        val before = store.state.value

        // A reply to no request in flight (such as a late one) is ignored.
        store.onMessage(sharedFile(2, "a" to 99))
        store.onMessage(PreferencesMessage.FileList(1, emptyList()))
        runCurrent()
        assertEquals(before, store.state.value)
    }

    @Test
    fun `FR-STO-21 a DataStore reply is interpreted in the Host`() = runTest {
        val store = started()
        val profile = PreferencesFileInfo(PreferencesKind.ProtoDataStore, "profile.pb", 2)
        listed(store, profile)
        store.select(StoreRef(profile.kind, profile.name))
        runCurrent()
        store.onMessage(PreferencesMessage.DataStoreFile(2, profile.kind, profile.name, 2, byteArrayOf(0x08, 0x01), tooLarge = false))
        runCurrent()

        val content = assertIs<PreferencesContent.ProtoFields>(store.state.value.content)
        assertEquals(listOf("1"), content.rows.map { it.id })
    }

    @Test
    fun `FR-STO-03 a store the app could not read shows the app's reason and keeps the list`() = runTest {
        val store = started()
        listed(store, settings, prefs)
        store.select(prefsRef)
        runCurrent()
        store.onMessage(PreferencesMessage.Failed(2, "prefs no longer exists. Refresh the list"))
        runCurrent()

        val state = store.state.value
        assertEquals(StorageStatus.Failed(StorageFailure.Rejected("prefs no longer exists. Refresh the list")), state.header.status)
        assertEquals(listOf(settings, prefs), state.files)
        assertNull(state.content)
    }

    @Test
    fun `what was read is dropped when another app connects, and kept when the same app reconnects`() = runTest {
        val store = started()
        listed(store, settings, prefs)
        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(listOf(settings, prefs), store.state.value.files)

        store.onSessionEnded()
        store.onSessionStarted(phone, app.copy(packageName = "com.example.other"), requests)
        runCurrent()
        assertNull(store.state.value.files)
    }
}
