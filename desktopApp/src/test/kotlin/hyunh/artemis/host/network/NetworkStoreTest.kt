package hyunh.artemis.host.network

import hyunh.artemis.core.AppInfo
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.RequestSender
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkStoreTest {
    private val device = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "1.0", 1, "0.1.0")

    @Test
    fun `NFR-PERF-07 received events are only enqueued and reflected in the list within 500ms`() = runTest {
        val store = NetworkStore()
        store.onSessionStarted(device, app, RequestSender.None)
        store.onMessage(request(1))
        assertEquals(emptyList(), store.entries.value, "not reflected before the processing coroutine runs")

        backgroundScope.launch { store.run() }
        runCurrent()
        assertEquals(1, store.entries.value.size)

        // An event arriving right after a publish is also reflected without delay.
        store.onMessage(response(1))
        advanceTimeBy(500.milliseconds)
        assertIs<Outcome.Completed>(store.entries.value.single().outcome)
    }

    @Test
    fun `NFR-PERF-08 the list never exceeds 10000 rows even after a burst of events`() = runTest {
        val store = NetworkStore()
        backgroundScope.launch { store.run() }
        store.onSessionStarted(device, app, RequestSender.None)
        for (id in 1L..12_000L) store.onMessage(request(id))
        advanceTimeBy(1_000.milliseconds)
        assertEquals(10_000, store.entries.value.size)
        assertEquals(12_000L, store.entries.value.last().requestId)
    }

    @Test
    fun `FR-NET-12 clearing is applied after events received earlier`() = runTest {
        val store = NetworkStore()
        backgroundScope.launch { store.run() }
        store.onSessionStarted(device, app, RequestSender.None)
        store.onMessage(request(1))
        store.clear()
        store.onMessage(request(2))
        advanceTimeBy(500.milliseconds)
        assertEquals(listOf(2L), store.entries.value.map { it.requestId })

        store.clear()
        advanceTimeBy(500.milliseconds)
        assertEquals(emptyList(), store.entries.value)
    }

    @Test
    fun `FR-NET-07 on session end pending rows are published as interrupted`() = runTest {
        val store = NetworkStore()
        backgroundScope.launch { store.run() }
        store.onSessionStarted(device, app, RequestSender.None)
        store.onMessage(request(1))
        store.onSessionEnded()
        runCurrent()
        assertEquals(Outcome.Interrupted, store.entries.value.single().outcome)
    }
}
