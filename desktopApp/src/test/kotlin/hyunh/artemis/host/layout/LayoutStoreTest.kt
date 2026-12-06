package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.RequestSender
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class LayoutStoreTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val tablet = Device("R58M123", DeviceState.Online, "Galaxy Tab")
    private val app = AppInfo("com.example.app", "1.0", 1, "0.1.0")
    private val sent = mutableListOf<Message>()
    private val requests = RequestSender { sent += it; true }

    /** JPEG 대신 바이트 수가 0이 아니면 해석한 것으로 친다. */
    private val decoder = ScreenshotDecoder { bytes, _ -> if (bytes.isEmpty()) null else ImageBitmap(1, 1) }

    private fun TestScope.started(): LayoutStore {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder)
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        return store
    }

    private fun LayoutStore.requestedId(): Long = (state.value.status as CaptureStatus.Pending).requestId

    @Test
    fun `FR-LAY-01 캡처를 누르면 요청을 보내고 응답을 받아 마지막 캡처로 둔다`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        val id = store.requestedId()
        assertEquals(listOf<Message>(Message.LayoutCaptureRequest(id)), sent)

        store.capture()
        runCurrent()
        assertEquals(1, sent.size, "기다리는 동안 또 누르면 보내지 않는다")

        val shot = Screenshot(byteArrayOf(1), 1080, 2400, 1f)
        store.onMessage(capture(id, window("Main", SCREEN, view(1, 0, SCREEN), screenshot = shot), notes = listOf("note")))
        runCurrent()
        val snapshot = assertNotNull(store.state.value.snapshot)
        assertEquals(CaptureStatus.Idle, store.state.value.status)
        assertEquals(1, snapshot.tree.nodeCount)
        assertNotNull(snapshot.images.single())
        assertEquals(listOf("note"), snapshot.notes)

        // 시간이 지나도 끝난 요청은 실패가 되지 않는다.
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(CaptureStatus.Idle, store.state.value.status)
    }

    @Test
    fun `FR-LAY-01 시간 안에 응답이 없으면 실패하고 늦게 온 응답은 버린다`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        val id = store.requestedId()
        advanceTimeBy(4_999.milliseconds)
        runCurrent()
        assertEquals(CaptureStatus.Pending(id), store.state.value.status)

        advanceTimeBy(2.milliseconds)
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), store.state.value.status)

        store.onMessage(capture(id, window("Main", SCREEN)))
        runCurrent()
        assertNull(store.state.value.snapshot)
    }

    @Test
    fun `FR-LAY-01 앱이 실패를 알리면 그 이유를 보인다`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        store.onMessage(Message.LayoutCaptureFailed(store.requestedId(), "보이는 창이 없습니다"))
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.Rejected("보이는 창이 없습니다")), store.state.value.status)
    }

    @Test
    fun `FR-LAY-01 연결되지 않았으면 캡처할 수 없다고 알린다`() = runTest {
        val store = LayoutStore(decoder = decoder)
        backgroundScope.launch { store.run() }
        store.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), store.state.value.status)

        // 세션이 끝난 뒤에도 마찬가지다. 끝난 세션의 통로로 보내지 않는다.
        store.onSessionStarted(phone, app, requests)
        store.onSessionEnded()
        store.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), store.state.value.status)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `FR-LAY-01 기다리는 중에 연결이 끊기면 곧바로 실패한다`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        store.onSessionEnded()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.Disconnected), store.state.value.status)
    }

    @Test
    fun `NFR-SEC-04 마지막 캡처는 메모리에 하나만 두고 같은 앱에 다시 연결하면 남기고 다른 앱이면 버린다`() = runTest {
        val store = started()
        suspend fun captureOnce(title: String) {
            store.capture()
            runCurrent()
            store.onMessage(capture(store.requestedId(), window(title, SCREEN)))
            runCurrent()
        }
        captureOnce("First")
        captureOnce("Second")
        assertEquals("Second", store.state.value.snapshot?.capture?.windows?.single()?.title)

        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertNotNull(store.state.value.snapshot, "같은 앱에 다시 연결하면 남긴다")

        store.onSessionEnded()
        store.onSessionStarted(tablet, app, requests)
        runCurrent()
        assertNull(store.state.value.snapshot, "다른 기기에 연결하면 버린다")
    }

    @Test
    fun `FR-CON-06 FR-LAY-01 같은 패키지라도 다른 사용자 공간의 앱에 연결하면 이전 캡처를 버린다`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        store.onMessage(capture(store.requestedId(), window("Main", SCREEN)))
        runCurrent()
        assertNotNull(store.state.value.snapshot)

        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests, userId = 95)
        runCurrent()
        assertNull(store.state.value.snapshot)
    }

    @Test
    fun `NFR-REL-05 스크린샷이 없거나 해석하지 못한 창은 이미지 없이 이유를 남긴다`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        val broken = Screenshot(ByteArray(0), 1080, 2400, 1f)
        store.onMessage(capture(store.requestedId(), window("Main", SCREEN), window("Dialog", Rect(0, 0, 10, 10), screenshot = broken)))
        runCurrent()
        val snapshot = assertNotNull(store.state.value.snapshot)
        assertEquals(listOf(null, null), snapshot.images)
        assertEquals(
            listOf("'Main' 창은 스크린샷이 없어 테두리만 그립니다.", "'Dialog' 창의 스크린샷을 해석하지 못해 테두리만 그립니다."),
            snapshot.notes,
        )
    }

    @Test
    fun `NFR-REL-05 캡처를 해석하다 실패하면 실패로 알리고 직전 캡처는 남기며 다음 캡처를 받는다`() = runTest {
        var fail = false
        val store = LayoutStore(decoder = { _, _ -> if (fail) error("boom") else ImageBitmap(1, 1) })
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests)
        val shot = Screenshot(byteArrayOf(1), 1, 1, 1f)
        suspend fun captureOnce(title: String) {
            store.capture()
            runCurrent()
            store.onMessage(capture(store.requestedId(), window(title, SCREEN, screenshot = shot)))
            runCurrent()
        }
        captureOnce("First")
        fail = true
        captureOnce("Broken")
        val status = assertIs<CaptureStatus.Failed>(store.state.value.status)
        assertIs<CaptureFailure.Unreadable>(status.failure)
        assertEquals("First", store.state.value.snapshot?.capture?.windows?.single()?.title)

        fail = false
        captureOnce("Next")
        assertEquals(CaptureStatus.Idle, store.state.value.status)
        assertEquals("Next", store.state.value.snapshot?.capture?.windows?.single()?.title)
    }

    @Test
    fun `FR-LAY-01 같은 앱에 다시 연결되면 지난 세션의 실패 안내를 지운다`() = runTest {
        val store = LayoutStore(decoder = decoder)
        backgroundScope.launch { store.run() }
        store.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), store.state.value.status)

        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(CaptureStatus.Idle, store.state.value.status)
    }
}
