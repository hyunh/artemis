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

    /** Instead of decoding JPEG, treats any non-empty bytes as decoded. */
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
    fun `FR-LAY-01 pressing capture sends a request and keeps the reply as the last capture`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        val id = store.requestedId()
        assertEquals(listOf<Message>(Message.LayoutCaptureRequest(id)), sent)

        store.capture()
        runCurrent()
        assertEquals(1, sent.size, "pressing again while waiting does not send")

        val shot = Screenshot(byteArrayOf(1), 1080, 2400, 1f)
        store.onMessage(capture(id, window("Main", SCREEN, view(1, 0, SCREEN), screenshot = shot), notes = listOf("note")))
        runCurrent()
        val snapshot = assertNotNull(store.state.value.snapshot)
        assertEquals(CaptureStatus.Idle, store.state.value.status)
        assertEquals(1, snapshot.tree.nodeCount)
        assertNotNull(snapshot.images.single())
        assertEquals(listOf("note"), snapshot.notes)

        // A finished request does not fail as time passes.
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(CaptureStatus.Idle, store.state.value.status)
    }

    @Test
    fun `FR-LAY-01 fails without a reply in time and drops a late reply`() = runTest {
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
    fun `FR-LAY-01 shows the reason when the app reports a failure`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        store.onMessage(Message.LayoutCaptureFailed(store.requestedId(), "no visible window"))
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.Rejected("no visible window")), store.state.value.status)
    }

    @Test
    fun `FR-LAY-01 reports that capture is impossible when not connected`() = runTest {
        val store = LayoutStore(decoder = decoder)
        backgroundScope.launch { store.run() }
        store.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), store.state.value.status)

        // Same after the session ends. Nothing is sent through an ended session's channel.
        store.onSessionStarted(phone, app, requests)
        store.onSessionEnded()
        store.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), store.state.value.status)
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `FR-LAY-01 fails right away when the connection drops while waiting`() = runTest {
        val store = started()
        store.capture()
        runCurrent()
        store.onSessionEnded()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.Disconnected), store.state.value.status)
    }

    @Test
    fun `NFR-SEC-04 keeps only the last capture in memory, keeping it on reconnecting to the same app and dropping it for another app`() = runTest {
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
        assertNotNull(store.state.value.snapshot, "kept on reconnecting to the same app")

        store.onSessionEnded()
        store.onSessionStarted(tablet, app, requests)
        runCurrent()
        assertNull(store.state.value.snapshot, "dropped on connecting to another device")
    }

    @Test
    fun `FR-CON-06 FR-LAY-01 drops the previous capture on connecting to the same package in another user space`() = runTest {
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
    fun `NFR-REL-05 windows without a screenshot or with an undecodable one get no image and a reason note`() = runTest {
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
    fun `NFR-REL-05 a capture that fails to decode is reported as a failure, keeps the previous capture and accepts the next one`() = runTest {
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
    fun `FR-LAY-01 reconnecting to the same app clears the previous session failure message`() = runTest {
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
