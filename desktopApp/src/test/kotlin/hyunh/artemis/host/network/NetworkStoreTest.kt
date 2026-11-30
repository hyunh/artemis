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
    fun `NFR-PERF-07 받은 이벤트는 큐에만 넣고 돌아오며 500ms 안에 목록에 반영한다`() = runTest {
        val store = NetworkStore()
        store.onSessionStarted(device, app, RequestSender.None)
        store.onMessage(request(1))
        assertEquals(emptyList(), store.entries.value, "처리하는 코루틴이 돌기 전에는 반영하지 않는다")

        backgroundScope.launch { store.run() }
        runCurrent()
        assertEquals(1, store.entries.value.size)

        // 직전에 내보낸 직후에 온 이벤트도 늦지 않게 반영한다.
        store.onMessage(response(1))
        advanceTimeBy(500.milliseconds)
        assertIs<Outcome.Completed>(store.entries.value.single().outcome)
    }

    @Test
    fun `NFR-PERF-08 한꺼번에 몰린 이벤트를 모두 받아도 목록은 10000건을 넘지 않는다`() = runTest {
        val store = NetworkStore()
        backgroundScope.launch { store.run() }
        store.onSessionStarted(device, app, RequestSender.None)
        for (id in 1L..12_000L) store.onMessage(request(id))
        advanceTimeBy(1_000.milliseconds)
        assertEquals(10_000, store.entries.value.size)
        assertEquals(12_000L, store.entries.value.last().requestId)
    }

    @Test
    fun `FR-NET-12 비우기는 먼저 받은 이벤트 뒤에 적용한다`() = runTest {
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
    fun `FR-NET-07 세션 종료를 받으면 진행 중인 행을 중단으로 내보낸다`() = runTest {
        val store = NetworkStore()
        backgroundScope.launch { store.run() }
        store.onSessionStarted(device, app, RequestSender.None)
        store.onMessage(request(1))
        store.onSessionEnded()
        runCurrent()
        assertEquals(Outcome.Interrupted, store.entries.value.single().outcome)
    }
}
