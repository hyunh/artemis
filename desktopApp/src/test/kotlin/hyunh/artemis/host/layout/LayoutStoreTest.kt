package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.Message
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SdkFeature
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

    /** Composition tree recording requests, kept apart from capture requests. */
    private val recordingSent = mutableListOf<Message.CompositionRecordingRequest>()
    private val requests = RequestSender {
        if (it is Message.CompositionRecordingRequest) recordingSent += it else sent += it
        true
    }

    /** Restarts asked of adb: serial, package, user. */
    private val restarts = mutableListOf<Triple<String, String, Int>>()
    private var restartFailure: Exception? = null
    private val restarter = AppRestarter { serial, packageName, userId ->
        restarts += Triple(serial, packageName, userId)
        restartFailure?.let { throw it }
    }

    /** Instead of decoding JPEG, treats any non-empty bytes as decoded. */
    private val decoder = ScreenshotDecoder { bytes, _ -> if (bytes.isEmpty()) null else ImageBitmap(1, 1) }

    private fun TestScope.started(): LayoutStore {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, restarter = restarter, restartTimeout = 10.seconds)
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
        assertEquals(listOf("note"), snapshot.capture.notes)
        assertEquals(emptyList(), snapshot.outlinedWindows)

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
        assertEquals(listOf(OutlinedWindow("Main", undecodable = false), OutlinedWindow("Dialog", undecodable = true)), snapshot.outlinedWindows)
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

    // --- Auto-refresh (FR-LAY-10)

    private fun TestScope.liveStore(): LayoutStore {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, liveTimeout = 20.seconds, retryDelay = 2.seconds)
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests)
        store.setVisible(true)
        store.setAutoRefresh(true)
        runCurrent()
        return store
    }

    private fun liveRequests() = sent.filterIsInstance<Message.LayoutCaptureRequest>().filter { it.live != null }

    private fun lastLive() = liveRequests().last()

    @Test
    fun `FR-LAY-10 auto-refresh keeps one request waiting and asks again after each answer with the last frame`() = runTest {
        val store = liveStore()
        assertEquals(1, liveRequests().size)
        assertEquals(0, lastLive().live!!.afterFrame, "the first request captures right away")

        store.onMessage(capture(lastLive().requestId, window("Main", SCREEN)).copy(frame = 41))
        runCurrent()
        assertEquals("Main", store.state.value.snapshot?.capture?.windows?.single()?.title)
        assertEquals(2, liveRequests().size)
        assertEquals(41, lastLive().live!!.afterFrame)

        store.onMessage(Message.LayoutUnchanged(lastLive().requestId))
        runCurrent()
        assertEquals(3, liveRequests().size)
        assertEquals(41, lastLive().live!!.afterFrame, "unchanged keeps the frame")
        assertEquals(CaptureStatus.Idle, store.state.value.status, "auto-refresh does not touch the capture button state")
    }

    @Test
    fun `FR-LAY-10 auto-refresh runs only while it is on, the layout screen is showing and an app is connected`() = runTest {
        val store = LayoutStore(decoder = decoder)
        backgroundScope.launch { store.run() }
        store.setAutoRefresh(true)
        store.setVisible(true)
        runCurrent()
        assertEquals(0, liveRequests().size, "not connected")

        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(1, liveRequests().size)

        store.setVisible(false)
        runCurrent()
        store.onMessage(capture(lastLive().requestId, window("Late", SCREEN)).copy(frame = 3))
        runCurrent()
        assertNull(store.state.value.snapshot, "a reply after leaving the screen is ignored")
        assertEquals(1, liveRequests().size)

        store.setVisible(true)
        runCurrent()
        assertEquals(2, liveRequests().size)
        store.setAutoRefresh(false)
        store.onMessage(Message.LayoutUnchanged(lastLive().requestId))
        runCurrent()
        assertEquals(2, liveRequests().size, "nothing more once turned off")
        assertEquals(false, store.state.value.autoRefresh.enabled)
    }

    @Test
    fun `FR-LAY-10 an SDK without auto-refresh is detected by the missing frame marker and refreshing stops`() = runTest {
        val store = liveStore()
        store.onMessage(capture(lastLive().requestId, window("Main", SCREEN)))
        runCurrent()
        assertNotNull(store.state.value.snapshot, "its capture is still shown")
        assertEquals(AutoRefreshNotice.Unsupported, store.state.value.autoRefresh.notice)
        advanceTimeBy(30.seconds)
        runCurrent()
        assertEquals(1, liveRequests().size)

        // A new connection may be an updated SDK, so it tries again.
        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(2, liveRequests().size)
        assertNull(store.state.value.autoRefresh.notice)
    }

    @Test
    fun `FR-LAY-10 after a failure or no answer auto-refresh shows why and tries again after a while`() = runTest {
        val store = liveStore()
        store.onMessage(Message.LayoutCaptureFailed(lastLive().requestId, "no visible window"))
        runCurrent()
        assertEquals(AutoRefreshNotice.Failed("no visible window"), store.state.value.autoRefresh.notice)
        assertEquals(1, liveRequests().size)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(2, liveRequests().size)

        advanceTimeBy(20.seconds)
        runCurrent()
        assertEquals(AutoRefreshNotice.TimedOut, store.state.value.autoRefresh.notice)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(3, liveRequests().size)

        store.onMessage(capture(lastLive().requestId, window("Main", SCREEN)).copy(frame = 9))
        runCurrent()
        assertNull(store.state.value.autoRefresh.notice, "a capture clears the notice")
    }

    @Test
    fun `FR-LAY-01 FR-LAY-10 pressing capture during auto-refresh sends a capture request and auto-refresh resumes after it`() = runTest {
        val store = liveStore()
        val waiting = lastLive().requestId
        store.capture()
        runCurrent()
        val manual = store.requestedId()
        assertEquals(Message.LayoutCaptureRequest(manual), sent.last())

        // The SDK lets the capture request take over the waiting one.
        store.onMessage(Message.LayoutUnchanged(waiting))
        runCurrent()
        assertEquals(1, liveRequests().size, "no auto-refresh request while the capture request is pending")

        store.onMessage(capture(manual, window("Full", SCREEN)))
        runCurrent()
        assertEquals("Full", store.state.value.snapshot?.capture?.windows?.single()?.title)
        assertEquals(2, liveRequests().size)
    }

    @Test
    fun `FR-LAY-10 a new connection starts auto-refresh over from a capture`() = runTest {
        val store = liveStore()
        store.onMessage(capture(lastLive().requestId, window("Main", SCREEN)).copy(frame = 41))
        runCurrent()
        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(0, lastLive().live!!.afterFrame)
    }

    // --- Composition tree (FR-LAY-07)

    private fun LayoutStore.composition() = state.value.composition

    /** A store connected to [app] of user 95 with the Composition tree on, and the app's answer to turning it on. */
    private fun TestScope.compositionStore(): LayoutStore {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, restarter = restarter, restartTimeout = 10.seconds)
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests, userId = 95)
        store.setComposition(true)
        store.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = false))
        runCurrent()
        return store
    }

    @Test
    fun `FR-LAY-07 NFR-PERF-06 every connection tells the app whether to record, off unless the user turned it on`() = runTest {
        val store = started()
        assertEquals(listOf(Message.CompositionRecordingRequest(enabled = false)), recordingSent)

        store.setComposition(true)
        store.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = false))
        runCurrent()
        assertEquals(Message.CompositionRecordingRequest(enabled = true), recordingSent.last())
        assertEquals(CompositionState(enabled = true, recording = Message.CompositionRecordingState(true, false)), store.composition())

        // A new connection is told again, and what the previous app said no longer applies.
        store.onSessionEnded()
        store.onSessionStarted(phone, app, requests)
        runCurrent()
        assertEquals(Message.CompositionRecordingRequest(enabled = true), recordingSent.last())
        assertNull(store.composition().recording)

        store.setComposition(false)
        runCurrent()
        assertEquals(Message.CompositionRecordingRequest(enabled = false), recordingSent.last())
    }

    @Test
    fun `FR-LAY-07 restarting keeps recording on in the app, restarts it with adb in its user space and captures its first screen`() = runTest {
        val store = compositionStore()

        store.restartApp()
        runCurrent()
        assertEquals(Message.CompositionRecordingRequest(enabled = true, onRestart = true), recordingSent.last())
        assertEquals(RestartState.Restarting, store.composition().restart)
        assertEquals(emptyList(), restarts, "adb waits for the app to keep recording on")

        store.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = true))
        runCurrent()
        assertEquals(listOf(Triple(phone.serial, app.packageName, 95)), restarts)

        // The app goes away and comes back.
        store.onSessionEnded()
        runCurrent()
        assertEquals(RestartState.Restarting, store.composition().restart)
        store.onSessionStarted(phone, app, requests, userId = 95)
        runCurrent()
        assertEquals(RestartState.Idle, store.composition().restart)
        assertEquals(Message.CompositionRecordingRequest(enabled = true), recordingSent.last())
        assertEquals(Message.LayoutCaptureRequest(store.requestedId()), sent.last(), "the first screen is captured")
    }

    @Test
    fun `FR-LAY-07 a restart that cannot go on says why`() = runTest {
        // The app does not answer.
        val silent = compositionStore()
        silent.restartApp()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.NoReply), silent.composition().restart)

        // The app cannot keep recording on.
        silent.restartApp()
        runCurrent()
        silent.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = false, reason = "disk full"))
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.Refused("disk full")), silent.composition().restart)

        // adb fails.
        restartFailure = IllegalStateException("device offline")
        silent.restartApp()
        runCurrent()
        silent.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = true))
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.AdbFailed("device offline")), silent.composition().restart)

        // The app does not come back.
        restartFailure = null
        silent.restartApp()
        runCurrent()
        silent.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = true))
        runCurrent()
        silent.onSessionEnded()
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.NotReconnected), silent.composition().restart)
    }

    @Test
    fun `FR-LAY-07 restarting needs a connected app and the Composition tree turned on`() = runTest {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, restarter = restarter)
        backgroundScope.launch { store.run() }
        store.setComposition(true)
        store.restartApp()
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.NotConnected), store.composition().restart)

        val off = started()
        off.restartApp()
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.NotConnected), off.composition().restart)
        assertEquals(emptyList(), restarts)
    }

    @Test
    fun `FR-LAY-07 a connection lost before the app answered ends the restart, and turning off cancels it`() = runTest {
        val store = compositionStore()
        store.restartApp()
        runCurrent()
        store.onSessionEnded()
        runCurrent()
        assertEquals(RestartState.Failed(RestartFailure.Disconnected), store.composition().restart)

        store.onSessionStarted(phone, app, requests, userId = 95)
        store.restartApp()
        runCurrent()
        store.setComposition(false)
        store.onMessage(Message.CompositionRecordingState(enabled = true, onRestart = true))
        runCurrent()
        assertEquals(RestartState.Idle, store.composition().restart)
        assertEquals(emptyList(), restarts)
    }

    @Test
    fun `NFR-COMPAT-04 an app whose SDK lacks the layout features is not asked and the screen says which SDK it needs`() = runTest {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, restarter = restarter, restartTimeout = 10.seconds)
        backgroundScope.launch { store.run() }
        val olderSdk = app.copy(sdkVersion = "1.0.0-alpha09", features = setOf(SdkFeature.Database.wireName))
        store.onSessionStarted(phone, olderSdk, requests)
        store.capture()
        store.setComposition(true)
        store.setVisible(true)
        store.setAutoRefresh(true)
        runCurrent()

        assertEquals(emptyList(), sent)
        assertEquals(emptyList(), recordingSent)
        val state = store.state.value
        assertEquals(CaptureStatus.Failed(CaptureFailure.NeedsNewerSdk(SdkFeature.LayoutCapture, "1.0.0-alpha09")), state.status)
        assertEquals(AutoRefreshNotice.NeedsNewerSdk("1.0.0-alpha09"), state.autoRefresh.notice)
        assertEquals("1.0.0-alpha09", state.composition.olderSdk)
    }

    @Test
    fun `NFR-COMPAT-04 an app whose SDK has the layout features reports no older SDK`() = runTest {
        val store = started()
        store.setComposition(true)
        runCurrent()
        assertNull(store.state.value.composition.olderSdk)
        assertEquals(2, recordingSent.size, "told on connecting and on turning it on")
    }

    private val settings = DeviceSettings(1.3f, true, 1080, 2400, 411, 914, 411, 420, 420, false, "en-US", false, null, null, null)

    @Test
    fun `FR-LAY-12 the device settings of the last capture are shown, and none before a capture`() = runTest {
        val newer = app.copy(features = SdkFeature.allWireNames)
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, restarter = restarter, restartTimeout = 10.seconds)
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, newer, requests)
        runCurrent()
        assertNull(store.state.value.settings)

        store.capture()
        runCurrent()
        store.onMessage(capture(store.requestedId(), window("Main", SCREEN, view(1, 0, SCREEN))).copy(settings = settings))
        runCurrent()
        assertEquals(SettingsReport.Captured(settings), store.state.value.settings)

        // An SDK that has the feature but could not read them shows nothing about them.
        store.capture()
        runCurrent()
        store.onMessage(capture(store.requestedId(), window("Main", SCREEN, view(1, 0, SCREEN))))
        runCurrent()
        assertNull(store.state.value.settings)
    }

    @Test
    fun `FR-LAY-12 NFR-COMPAT-04 a capture from an SDK without device settings says which SDK sends them`() = runTest {
        val store = LayoutStore(timeout = 5.seconds, decoder = decoder, restarter = restarter, restartTimeout = 10.seconds)
        backgroundScope.launch { store.run() }
        val older = app.copy(sdkVersion = "1.0.0-alpha02", features = SdkFeature.allWireNames - SdkFeature.DeviceSettings.wireName)
        store.onSessionStarted(phone, older, requests)
        store.capture()
        runCurrent()
        store.onMessage(capture(store.requestedId(), window("Main", SCREEN, view(1, 0, SCREEN))))
        runCurrent()
        assertEquals(SettingsReport.NeedsNewerSdk("1.0.0-alpha04", "1.0.0-alpha02"), store.state.value.settings)

        // Once the app is gone, the capture stays but there is no SDK to tell about.
        store.onSessionEnded()
        runCurrent()
        assertNull(store.state.value.settings)
    }
}
