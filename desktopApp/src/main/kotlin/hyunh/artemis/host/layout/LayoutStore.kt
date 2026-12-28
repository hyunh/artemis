package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.LayoutCaptureTimeouts
import hyunh.artemis.core.LiveOptions
import hyunh.artemis.core.Message
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.supports
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.connection.SessionListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * One received layout capture and its decoded result. The screen draws from this alone.
 *
 * @property images in the same order as [Message.LayoutCapture.windows]. `null` for a window with no screenshot or
 *   one that could not be decoded
 * @property notes notes sent by the SDK, plus why the Host could not draw a window
 */
class LayoutSnapshot(
    val capture: Message.LayoutCapture,
    val tree: LayoutTree,
    val images: List<ImageBitmap?>,
    /** Windows drawn as an outline only because their screenshot is missing or could not be decoded. */
    val outlinedWindows: List<OutlinedWindow>,
) {
    companion object {
        /**
         * A pixel count comfortably above several 1440×3120 screens. Only up to this much (about 256MB) is decoded
         * across all windows of one capture, so a corrupt capture declaring absurd sizes per window cannot exhaust the
         * Host's memory.
         */
        const val MAX_TOTAL_PIXELS: Long = 64L * 1024 * 1024

        /** @param maxTotalPixels the number of pixels to decode across the screenshots of all windows */
        fun of(
            capture: Message.LayoutCapture,
            decoder: ScreenshotDecoder,
            maxTotalPixels: Long = MAX_TOTAL_PIXELS,
        ): LayoutSnapshot {
            var budget = maxTotalPixels
            val images = capture.windows.map { window ->
                window.screenshot?.let { decoder.decode(it.jpeg, budget) }?.also { budget -= it.width.toLong() * it.height }
            }
            val outlined = capture.windows.mapIndexedNotNull { index, window ->
                when {
                    window.screenshot == null -> OutlinedWindow(window.title, undecodable = false)
                    images[index] == null -> OutlinedWindow(window.title, undecodable = true)
                    else -> null
                }
            }
            return LayoutSnapshot(capture, LayoutTree(capture.windows), images, outlined)
        }
    }
}

/** A window drawn as an outline only: it has no screenshot, or its screenshot could not be decoded ([undecodable]). */
data class OutlinedWindow(val title: String, val undecodable: Boolean)

/**
 * The state of the layout screen.
 *
 * @property settings the device settings [snapshot] was captured with, or `null` to show nothing about them
 */
data class LayoutState(
    val status: CaptureStatus = CaptureStatus.Idle,
    val snapshot: LayoutSnapshot? = null,
    val autoRefresh: AutoRefreshState = AutoRefreshState(),
    val composition: CompositionState = CompositionState(),
    val settings: SettingsReport? = null,
)

/**
 * The Composition tree (FR-LAY-07): whether the user turned it on, what the app reported, and a restart in progress.
 *
 * @property recording the app's last answer in this session, or `null` before it answered (or if its SDK cannot)
 * @property olderSdk the version of the connected app's SDK if it lacks the Composition tree; `null` otherwise
 */
data class CompositionState(
    val enabled: Boolean = false,
    val recording: Message.CompositionRecordingState? = null,
    val restart: RestartState = RestartState.Idle,
    val olderSdk: String? = null,
)

/** Restarting the app so its first screen is recorded. */
sealed interface RestartState {
    data object Idle : RestartState

    /** Under way: asking the app to keep recording on, restarting it, and waiting for it to reconnect. */
    data object Restarting : RestartState

    data class Failed(val failure: RestartFailure) : RestartState
}

/** Why a restart failed. */
sealed interface RestartFailure {
    /** No app is connected. */
    data object NotConnected : RestartFailure

    /** The app did not answer the request to keep recording on across the restart. */
    data object NoReply : RestartFailure

    /** The app could not keep recording on across the restart. */
    data class Refused(val reason: String?) : RestartFailure

    /** The connection dropped before the app answered. */
    data object Disconnected : RestartFailure

    /** adb could not restart the app. */
    data class AdbFailed(val message: String) : RestartFailure

    /** The app did not connect again in time after the restart. */
    data object NotReconnected : RestartFailure
}

/** Restarts an app on a device: stops it and starts its launcher activity. */
fun interface AppRestarter {
    /** @throws Exception with a message to show if it fails */
    suspend fun restart(serial: String, packageName: String, userId: Int)

    companion object {
        val Unavailable = AppRestarter { _, _, _ -> throw IllegalStateException("Cannot restart the app") }
    }
}

/**
 * Auto-refresh (FR-LAY-10): while on, the screen refreshes whenever the app's screen changes.
 *
 * @property notice why it is not refreshing right now, if something went wrong
 */
data class AutoRefreshState(val enabled: Boolean = false, val notice: AutoRefreshNotice? = null)

/** Something that stopped or interrupted auto-refresh. */
sealed interface AutoRefreshNotice {
    /** The app's SDK does not support auto-refresh. Refreshing stops until the next connection. */
    data object Unsupported : AutoRefreshNotice

    /** The app's SDK, version [sdkVersion], says it lacks auto-refresh, so nothing is asked. */
    data class NeedsNewerSdk(val sdkVersion: String) : AutoRefreshNotice

    /** The app did not answer in time. Retried after a short while. */
    data object TimedOut : AutoRefreshNotice

    /** The app could not capture, for [reason]. Retried after a short while. */
    data class Failed(val reason: String) : AutoRefreshNotice

    /** The Host could not decode the received capture. Retried after a short while. */
    data class Unreadable(val detail: String) : AutoRefreshNotice
}

/**
 * Requests captures, receives the replies, and keeps the last capture in memory.
 *
 * The receiving functions and [capture] only enqueue and return right away. State is changed only by the single
 * coroutine running [run]. Screenshots are decoded on that coroutine too, so run [run] off the UI thread.
 *
 * The last capture is kept when the connection drops, and discarded once a connection to another app or device is
 * established.
 *
 * Auto-refresh keeps one request with [LiveOptions] waiting at the SDK while it is on, the layout screen is visible and
 * an app is connected. The SDK answers once the screen changes (with a capture) or after a while without change, and
 * the next request goes out as soon as the answer arrives. A capture request the user makes meanwhile is sent as usual;
 * the SDK lets it take over.
 *
 * @param timeout how long to wait for a reply after sending a request
 * @param liveTimeout how long to wait for a reply to an auto-refresh request
 * @param retryDelay how long to wait before the next auto-refresh request after one failed
 */
class LayoutStore(
    val timeout: Duration = DEFAULT_TIMEOUT,
    private val decoder: ScreenshotDecoder = SkiaScreenshotDecoder,
    private val liveTimeout: Duration = LayoutCaptureTimeouts.LIVE_RESPONSE,
    private val retryDelay: Duration = DEFAULT_RETRY_DELAY,
    private val restarter: AppRestarter = AppRestarter.Unavailable,
    /** How long to wait for the app to answer, and then to reconnect, during a restart. */
    private val restartTimeout: Duration = DEFAULT_RESTART_TIMEOUT,
) : SessionListener {
    private val queue = Channel<CoroutineScope.() -> Unit>(Channel.UNLIMITED)
    private val requests = CaptureRequests()
    private var sender: RequestSender? = null

    /** The connected app; `null` while disconnected. */
    private var app: AppInfo? = null
    private var source: Triple<String, String, Int>? = null
    private var snapshot: LayoutSnapshot? = null
    private var timer: Job? = null

    // Auto-refresh.
    private var autoRefresh = false
    private var visible = false
    private var unsupported = false
    private var notice: AutoRefreshNotice? = null
    private var lastFrame = 0L
    private var liveId: Long? = null
    private var liveTimer: Job? = null
    private var retry: Job? = null

    // Composition tree.
    private var composition = false
    private var recording: Message.CompositionRecordingState? = null
    private var restart: RestartState = RestartState.Idle
    private var restartStep = RestartStep.None
    private var restartTimer: Job? = null

    private enum class RestartStep { None, AwaitingApp, Restarting, AwaitingSession }

    private val _state = MutableStateFlow(LayoutState())
    val state: StateFlow<LayoutState> = _state.asStateFlow()

    override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) = enqueue {
        sender = requests
        this@LayoutStore.app = app
        // Failures from the previous session (not connected, disconnected, etc.) do not apply to the new one, so clear
        // them.
        this@LayoutStore.requests.reset()
        val next = Triple(device.serial, app.packageName, userId)
        if (source != null && source != next) snapshot = null
        source = next
        // A new session may be another SDK process: start over from a full capture and check support again.
        lastFrame = 0
        unsupported = false
        notice = null
        stopLive()
        // The app only records while a Host wants it, so it is told each time it connects. Turning it off also removes
        // what a restart left behind.
        recording = null
        if (app.supports(SdkFeature.CompositionTree)) requests.send(Message.CompositionRecordingRequest(composition))
        val restarted = restartStep == RestartStep.AwaitingSession
        when (restartStep) {
            RestartStep.None -> Unit
            RestartStep.AwaitingSession -> endRestart(RestartState.Idle)
            // A new session while the old app had not answered yet: that app is gone.
            else -> endRestart(RestartState.Failed(RestartFailure.Disconnected))
        }
        pumpLive()
        // Show the restarted app's first screen, now recorded. Auto-refresh captures by itself.
        if (restarted && !autoRefresh) startCapture()
    }

    override fun onMessage(message: Message) {
        if (message is Message.CompositionRecordingState) {
            enqueue { receiveRecording(message) }
            return
        }
        val requestId = when (message) {
            is Message.LayoutCapture -> message.requestId
            is Message.LayoutCaptureFailed -> message.requestId
            is Message.LayoutUnchanged -> message.requestId
            else -> return
        }
        enqueue {
            if (requestId == liveId) {
                receiveLive(message)
            } else {
                val capture = requests.receive(message)
                if (requests.status !is CaptureStatus.Pending) stopTimer()
                if (capture != null) {
                    try {
                        snapshot = LayoutSnapshot.of(capture, decoder)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Report a capture that cannot be decoded as a failure. Keep the previous capture.
                        requests.unreadable(e.toString())
                    }
                }
                // Auto-refresh waits while a capture request is pending.
                pumpLive()
            }
        }
    }

    override fun onSessionEnded() = enqueue {
        sender = null
        app = null
        requests.sessionEnded()
        stopTimer()
        stopLive()
        // Expected while restarting; before the app answered, the restart cannot go on.
        if (restartStep == RestartStep.AwaitingApp) endRestart(RestartState.Failed(RestartFailure.Disconnected))
    }

    /** Requests a capture of the current screen. Ignored if a request is already pending. */
    fun capture() = enqueue { startCapture() }

    /**
     * Turns the Composition tree on or off. The app records screens created from then on, and stops recording when it is
     * turned off, also across restarts.
     */
    fun setComposition(enabled: Boolean) = enqueue {
        composition = enabled
        recording = null
        if (app?.supports(SdkFeature.CompositionTree) == true) sender?.send(Message.CompositionRecordingRequest(enabled))
        if (!enabled) endRestart(RestartState.Idle)
    }

    /**
     * Restarts the app so its first screen is recorded: the app is asked to keep recording on at its next start, then
     * adb restarts it, and once it reconnects its screen is captured.
     */
    fun restartApp() = enqueue {
        if (restartStep != RestartStep.None) return@enqueue
        val send = sender
        if (send == null || source == null || !composition || app?.supports(SdkFeature.CompositionTree) != true ||
            !send.send(Message.CompositionRecordingRequest(enabled = true, onRestart = true))
        ) {
            restart = RestartState.Failed(RestartFailure.NotConnected)
            return@enqueue
        }
        restart = RestartState.Restarting
        restartStep = RestartStep.AwaitingApp
        restartTimer = launch {
            delay(restartTimeout)
            enqueue { if (restartStep == RestartStep.AwaitingApp) endRestart(RestartState.Failed(RestartFailure.NoReply)) }
        }
    }

    private fun CoroutineScope.receiveRecording(state: Message.CompositionRecordingState) {
        recording = state
        if (restartStep != RestartStep.AwaitingApp) return
        restartTimer?.cancel()
        if (!state.onRestart) {
            endRestart(RestartState.Failed(RestartFailure.Refused(state.reason)))
            return
        }
        val (serial, packageName, userId) = source ?: return endRestart(RestartState.Failed(RestartFailure.NotConnected))
        restartStep = RestartStep.Restarting
        launch {
            val failure = try {
                restarter.restart(serial, packageName, userId)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            enqueue {
                if (restartStep != RestartStep.Restarting) return@enqueue
                if (failure != null) {
                    endRestart(RestartState.Failed(RestartFailure.AdbFailed(failure)))
                    return@enqueue
                }
                restartStep = RestartStep.AwaitingSession
                restartTimer = launch {
                    delay(restartTimeout)
                    enqueue { if (restartStep == RestartStep.AwaitingSession) endRestart(RestartState.Failed(RestartFailure.NotReconnected)) }
                }
            }
        }
    }

    private fun endRestart(state: RestartState) {
        restartStep = RestartStep.None
        restartTimer?.cancel()
        restartTimer = null
        restart = state
    }

    private fun CoroutineScope.startCapture() {
        val connected = app
        if (connected != null && !connected.supports(SdkFeature.LayoutCapture)) {
            requests.notSent(CaptureFailure.NeedsNewerSdk(SdkFeature.LayoutCapture, connected.sdkVersion))
            return
        }
        val id = requests.start { sender?.send(it) ?: false } ?: return
        timer = launch {
            delay(timeout)
            enqueue {
                requests.timedOut(id)
                pumpLive()
            }
        }
    }

    /** Turns auto-refresh on or off. Turning it on also retries an SDK found not to support it. */
    fun setAutoRefresh(enabled: Boolean) = enqueue {
        autoRefresh = enabled
        notice = null
        if (enabled) unsupported = false else stopLive()
        pumpLive()
    }

    /** Whether the layout screen is showing. Auto-refresh only runs while it is. */
    fun setVisible(visible: Boolean) = enqueue {
        this@LayoutStore.visible = visible
        if (!visible) stopLive()
        pumpLive()
    }

    /** Sends the next auto-refresh request if one should be waiting at the SDK and none is. */
    private fun CoroutineScope.pumpLive() {
        val send = sender ?: return
        if (!autoRefresh || !visible || unsupported || liveId != null || retry != null) return
        val connected = app
        if (connected != null && !connected.supports(SdkFeature.AutoRefresh)) {
            notice = AutoRefreshNotice.NeedsNewerSdk(connected.sdkVersion)
            return
        }
        if (requests.status is CaptureStatus.Pending) return
        val id = requests.allocateId()
        if (!send.send(Message.LayoutCaptureRequest(id, LiveOptions(afterFrame = lastFrame)))) return
        liveId = id
        liveTimer = launch {
            delay(liveTimeout)
            enqueue {
                if (liveId != id) return@enqueue
                liveId = null
                notice = AutoRefreshNotice.TimedOut
                retryLater()
            }
        }
    }

    private fun CoroutineScope.receiveLive(message: Message) {
        liveId = null
        liveTimer?.cancel()
        liveTimer = null
        when (message) {
            is Message.LayoutCapture -> {
                try {
                    snapshot = LayoutSnapshot.of(message, decoder)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notice = AutoRefreshNotice.Unreadable(e.toString())
                    retryLater()
                    return
                }
                if (message.frame == 0L) {
                    // An SDK without auto-refresh captured right away and sent no frame marker. Asking again would
                    // capture at full resolution over and over, so stop.
                    unsupported = true
                    notice = AutoRefreshNotice.Unsupported
                    return
                }
                lastFrame = message.frame
                notice = null
            }
            is Message.LayoutCaptureFailed -> {
                notice = AutoRefreshNotice.Failed(message.reason)
                retryLater()
                return
            }
            else -> Unit
        }
        pumpLive()
    }

    private fun CoroutineScope.retryLater() {
        retry = launch {
            delay(retryDelay)
            enqueue {
                retry = null
                pumpLive()
            }
        }
    }

    /** Forgets the waiting auto-refresh request; a late reply to it is ignored. */
    private fun stopLive() {
        liveId = null
        liveTimer?.cancel()
        liveTimer = null
        retry?.cancel()
        retry = null
    }

    /** Processes the queue until cancelled. */
    suspend fun run(): Unit = coroutineScope {
        for (command in queue) {
            try {
                command()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Even if one capture cannot be processed, the Host keeps running and accepts the next capture.
                System.err.println("Artemis Host: failed to process layout capture: $e")
            }
            _state.value = LayoutState(
                requests.status,
                snapshot,
                AutoRefreshState(autoRefresh, notice),
                CompositionState(
                    composition,
                    recording,
                    restart,
                    app?.takeUnless { it.supports(SdkFeature.CompositionTree) }?.sdkVersion,
                ),
                settingsReport(snapshot, app),
            )
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
    }

    private fun enqueue(command: CoroutineScope.() -> Unit) {
        queue.trySend(command)
    }

    companion object {
        /** Longer than the SDK's capture limit. See [LayoutCaptureTimeouts]. */
        val DEFAULT_TIMEOUT: Duration = LayoutCaptureTimeouts.RESPONSE

        val DEFAULT_RETRY_DELAY: Duration = 2.seconds

        /**
         * How long a restart waits for the app to answer, and then for it to reconnect. Reconnecting takes a few seconds
         * after the app starts.
         */
        val DEFAULT_RESTART_TIMEOUT: Duration = 20.seconds
    }
}

/**
 * What to show about the device settings [snapshot] was captured with: the settings, or that the connected [app]'s SDK
 * is too old to send them. `null` shows nothing, such as for a capture without settings while no app is connected.
 */
internal fun settingsReport(snapshot: LayoutSnapshot?, app: AppInfo?): SettingsReport? {
    if (snapshot == null) return null
    snapshot.capture.settings?.let { return SettingsReport.Captured(it) }
    val sdk = app?.takeUnless { it.supports(SdkFeature.DeviceSettings) } ?: return null
    return SettingsReport.NeedsNewerSdk(SdkFeature.DeviceSettings.since, sdk.sdkVersion)
}
