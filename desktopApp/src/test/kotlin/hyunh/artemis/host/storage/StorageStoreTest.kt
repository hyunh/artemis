package hyunh.artemis.host.storage

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.storage.database.DatabaseStore
import hyunh.artemis.host.storage.preferences.PreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The common part of the storage stores, through the database store; the preferences store shares it. */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageStoreTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "1.0", 1, "1.0.0")
    private val sent = mutableListOf<Message>()
    private val requests = RequestSender { sent += it; true }

    private fun TestScope.started(): DatabaseStore {
        val store = DatabaseStore(timeout = 5.seconds, clock = { 1_000L })
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        return store
    }

    private fun lastId() = (sent.last() as DatabaseMessage).requestId

    @Test
    fun `refresh sends a list request and a failure reply shows the app's reason`() = runTest {
        val store = started()
        store.refresh()
        runCurrent()
        assertEquals(listOf<Message>(DatabaseMessage.ListRequest(lastId())), sent)
        assertEquals(StorageStatus.Reading(lastId()), store.state.value.header.status)

        store.onMessage(DatabaseMessage.Failed(lastId(), "not supported"))
        runCurrent()
        assertEquals(StorageStatus.Failed(StorageFailure.Rejected("not supported")), store.state.value.header.status)
    }

    @Test
    fun `the screen reads once when it first shows in a session, not again when shown later`() = runTest {
        val store = started()
        assertTrue(sent.isEmpty(), "nothing is read before the screen shows")

        store.setVisible(true)
        runCurrent()
        assertEquals(1, sent.size)
        store.onMessage(DatabaseMessage.Failed(lastId(), "x"))
        store.setVisible(false)
        store.setVisible(true)
        runCurrent()
        assertEquals(1, sent.size, "showing it again does not read again; refresh does")

        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(2, sent.size, "a new session while the screen shows reads again")
    }

    @Test
    fun `a reply arriving after the timeout or to a replaced request is ignored`() = runTest {
        val store = started()
        store.refresh()
        runCurrent()
        val first = lastId()
        advanceTimeBy(5.seconds + 1.seconds)
        assertEquals(StorageStatus.Failed(StorageFailure.TimedOut), store.state.value.header.status)

        store.refresh()
        runCurrent()
        store.refresh()
        runCurrent()
        store.onMessage(DatabaseMessage.Failed(first, "late"))
        store.onMessage(DatabaseMessage.Failed(sent[1].let { (it as DatabaseMessage).requestId }, "replaced"))
        runCurrent()
        assertEquals(StorageStatus.Reading(lastId()), store.state.value.header.status)
    }

    @Test
    fun `refresh without a connection fails as not connected and a dropped connection fails the request in flight`() = runTest {
        val store = started()
        store.refresh()
        runCurrent()
        store.onSessionEnded()
        runCurrent()
        assertEquals(StorageStatus.Failed(StorageFailure.Disconnected), store.state.value.header.status)

        store.refresh()
        runCurrent()
        assertEquals(StorageStatus.Failed(StorageFailure.NotConnected), store.state.value.header.status)
    }

    @Test
    fun `each store takes only its own area's replies`() = runTest {
        val databases = started()
        val preferences = PreferencesStore(timeout = 5.seconds)
        backgroundScope.launch { preferences.run() }
        preferences.onSessionStarted(phone, app, requests)
        databases.refresh()
        preferences.refresh()
        runCurrent()
        val (databaseId, preferencesId) = sent.map {
            when (it) {
                is DatabaseMessage -> it.requestId
                is PreferencesMessage -> it.requestId
                else -> error("$it")
            }
        }

        // Both areas count ids on their own, so the same id may be in flight in both.
        databases.onMessage(PreferencesMessage.Failed(databaseId, "for preferences"))
        preferences.onMessage(PreferencesMessage.Failed(preferencesId, "for preferences"))
        runCurrent()
        assertIs<StorageStatus.Reading>(databases.state.value.header.status)
        assertEquals(StorageStatus.Failed(StorageFailure.Rejected("for preferences")), preferences.state.value.header.status)
    }

    /** A store whose [complete] the test controls. */
    private class CompletingStore(private val completing: suspend (Message) -> Message) :
        StorageStore(timeout = 5.seconds, clock = { 1_000L }) {
        var status: StorageStatus = StorageStatus.Idle

        override val feature = SdkFeature.Database
        override fun accepts(message: Message) = message is DatabaseMessage
        override fun requestIdOf(reply: Message) = (reply as DatabaseMessage).requestId
        override fun failureReason(reply: Message) = (reply as? DatabaseMessage.Failed)?.reason
        override fun refreshRequest(requestId: Long): Message = DatabaseMessage.ListRequest(requestId)
        override fun CoroutineScope.receive(reply: Message) = Unit
        override fun clear() = Unit
        override fun publish() {
            status = header().status
        }

        override suspend fun complete(message: Message, source: StorageSource) = completing(message)
    }

    private fun TestScope.completing(requests: RequestSender = this@StorageStoreTest.requests, complete: suspend (Message) -> Message): CompletingStore {
        val store = CompletingStore(complete)
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        return store
    }

    @Test
    fun `a request is sent as completed just before sending, and as it is if completing fails`() = runTest {
        var fail = false
        val store = completing { if (fail) error("adb failed") else DatabaseMessage.Failed((it as DatabaseMessage).requestId, "completed") }
        store.refresh()
        runCurrent()
        assertEquals(DatabaseMessage.Failed(1, "completed"), sent.last())

        fail = true
        store.refresh()
        runCurrent()
        assertEquals(DatabaseMessage.ListRequest(2), sent.last())
        assertEquals(StorageStatus.Reading(2), store.status)
    }

    @Test
    fun `completing counts toward the timeout and a newer request cancels it`() = runTest {
        val store = completing { delay(10.seconds); it }
        store.refresh()
        runCurrent()
        assertEquals(StorageStatus.Reading(1), store.status)
        store.refresh()
        advanceTimeBy(5.seconds + 1.seconds)
        assertTrue(sent.isEmpty(), "the replaced and the timed out request are never sent")
        assertEquals(StorageStatus.Failed(StorageFailure.TimedOut), store.status)
    }

    @Test
    fun `a session that ended before the request is handed to it fails as not connected`() = runTest {
        val store = completing(requests = { false }) { it }
        store.refresh()
        runCurrent()
        assertEquals(StorageStatus.Failed(StorageFailure.NotConnected), store.status)
    }

    @Test
    fun `NFR-COMPAT-04 an app whose SDK lacks the feature is not asked and the screen says which SDK it needs`() = runTest {
        val store = DatabaseStore(timeout = 5.seconds, clock = { 1_000L })
        backgroundScope.launch { store.run() }
        val olderSdk = app.copy(sdkVersion = "1.0.0-alpha09", features = setOf(SdkFeature.LayoutCapture.wireName))
        store.onSessionStarted(phone, olderSdk, requests)
        store.refresh()
        runCurrent()

        assertEquals(emptyList(), sent)
        assertEquals(
            StorageStatus.Failed(StorageFailure.NeedsNewerSdk(SdkFeature.Database, "1.0.0-alpha09")),
            store.state.value.header.status,
        )
    }
}
