package hyunh.artemis.host.ui

import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.SocketName
import hyunh.artemis.core.StorageTimeouts
import hyunh.artemis.host.adb.AdbLocator
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.layout.AutoRefreshNotice
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.OutlinedWindow
import hyunh.artemis.host.layout.RestartFailure
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.StatusGroup
import hyunh.artemis.host.storage.StorageFailure

/** The Host's screen in English, the default language. */
object EnglishStrings :
    Strings,
    DatabaseStrings by EnglishDatabaseStrings,
    PreferencesStrings by EnglishPreferencesStrings {
    override fun feature(feature: Feature) = when (feature) {
        Feature.Network -> "Network"
        Feature.Layout -> "Layout"
        Feature.Database -> "Database"
        Feature.Preferences -> "Preferences"
    }
    override val features = "Features"
    override val language = "Language"
    override val theme = "Theme"
    override fun theme(theme: Theme) = when (theme) {
        Theme.System -> "System theme"
        Theme.Light -> "Light"
        Theme.Dark -> "Dark"
    }
    override val device = "Device"
    override val app = "App"
    override val selectDevice = "Select a device"
    override val noDevice = "No device"
    override val selectApp = "Select an app"
    override val searchingForDevices = "Looking for devices…"

    override fun state(state: ConnectionState) = when (state) {
        is ConnectionState.Waiting -> "Waiting"
        is ConnectionState.Connected -> "Connected"
        is ConnectionState.Disconnected -> "Disconnected"
        is ConnectionState.Reconnecting -> "Reconnecting"
    }

    override fun deviceState(state: DeviceState) = when (state) {
        DeviceState.Online -> "online"
        DeviceState.Unauthorized -> "awaiting authorization"
        DeviceState.Offline -> "offline"
        DeviceState.NoPermissions -> "no USB permission"
        DeviceState.Unknown -> "unknown"
    }

    override fun wireless(id: String) = "$id, wireless"
    override fun app(socket: SocketName) = "${socket.packageName} · user ${socket.userId}"
    override fun versionCode(code: Long) = "version code $code"

    override fun problem(problem: ConnectionProblem): ProblemMessage = when (problem) {
        ConnectionProblem.AdbNotFound -> ProblemMessage(
            "adb not found. (Looked in ${(AdbLocator.SDK_VARIABLES + "PATH" + "the default Android Studio SDK location").joinToString(", ")})",
            "Install Android SDK Platform-Tools, then set ANDROID_HOME to the SDK path or add the directory containing adb to PATH.",
        )
        is ConnectionProblem.AdbFailed -> ProblemMessage(
            "An adb command failed: ${problem.detail}",
            "Restart the adb server with `adb kill-server` in a terminal. If it keeps failing, update Platform-Tools to the latest version.",
        )
        ConnectionProblem.NoDevice -> ProblemMessage(
            "No device is connected.",
            "Connect a device with a USB cable and turn on USB debugging in its developer options. For an emulator, check that it is running.",
        )
        is ConnectionProblem.DeviceUnauthorized -> ProblemMessage(
            "${deviceName(problem.device)} has not allowed USB debugging from this computer yet.",
            "Tap Allow in the \"Allow USB debugging?\" dialog on the device. If there is no dialog, reconnect the cable.",
        )
        is ConnectionProblem.DeviceUnavailable -> ProblemMessage(
            "Cannot access ${deviceName(problem.device)}. (State: ${deviceState(problem.device.state)})",
            if (problem.device.state == DeviceState.NoPermissions) {
                "This computer has no USB access permission for the device. On Linux, check your udev rules, then reconnect the cable."
            } else {
                "Reconnect the cable. If it persists, turn USB debugging off and on again on the device."
            },
        )
        ConnectionProblem.DeviceSelectionRequired -> ProblemMessage(
            "Several devices are connected.",
            "Choose the device to connect to from the device list in the left menu.",
        )
        is ConnectionProblem.SelectedDeviceMissing -> ProblemMessage(
            "The chosen device (${problem.serial}) is not connected.",
            "Reconnect it, or choose another device from the device list in the left menu.",
        )
        is ConnectionProblem.ConnectFailed -> ProblemMessage(
            "Could not connect to the port forwarded to the device: ${problem.detail}",
            "Retrying automatically. If it persists, restart the adb server with `adb kill-server` in a terminal.",
        )
        ConnectionProblem.AppNotRunning -> ProblemMessage(
            "No app with the Artemis SDK is running on the device.",
            "Run the debug build of an app that integrates the SDK on the device. The Host connects as soon as the app starts.",
        )
        ConnectionProblem.AppSelectionRequired -> ProblemMessage(
            "Several apps with the Artemis SDK are running on the device.",
            "Choose the app to connect to from the app list in the left menu. The same app may be running in several user spaces (dual apps, work profile).",
        )
        is ConnectionProblem.SelectedAppMissing -> ProblemMessage(
            "The chosen app (${app(problem.app)}) is not running on the device.",
            "Run that app on the device, or choose another app from the app list in the left menu.",
        )
        is ConnectionProblem.VersionMismatch -> ProblemMessage(
            "Did not connect: the Host and the app's SDK use different protocol versions. (Host: ${problem.hostVersion}, app SDK: ${problem.appVersion})",
            if (problem.appVersion > problem.hostVersion) {
                "The app's SDK is newer. Update the Host to the latest version."
            } else {
                "The app's SDK is older. Upgrade the app's Artemis SDK dependency to a version that matches the Host."
            },
        )
        ConnectionProblem.HandshakeTimeout -> ProblemMessage(
            "The app did not respond to the connection request.",
            "$BACKGROUND_FROZEN Otherwise, check whether the app is hung or stopped at a debugger breakpoint. Retrying automatically.",
        )
        ConnectionProblem.HeartbeatTimeout -> ProblemMessage(
            "The app stopped responding.",
            "$BACKGROUND_FROZEN Otherwise, check whether the app is hung or stopped at a debugger breakpoint. The Host reconnects when the app responds again.",
        )
        ConnectionProblem.ConnectionClosed -> ProblemMessage(
            "The connection to the app was lost.",
            "The app may have exited or the cable may have come loose. The Host reconnects when the app runs again.",
        )
        is ConnectionProblem.ProtocolError -> ProblemMessage(
            "The app sent a message the Host cannot read: ${problem.reason}",
            "Check the versions of the Host and the app's SDK. Reconnecting automatically.",
        )
        is ConnectionProblem.Unexpected -> ProblemMessage(
            "An unexpected error occurred: ${problem.detail}",
            "Retrying automatically. If it persists, please file an issue with this message.",
        )
    }

    override val searchUrl = "Search URL"
    override val statusCode = "Status code"
    override val clear = "Clear"
    override val clearFilters = "Clear filters"
    override val allMethods = "All"
    override fun methods(label: String) = "Method: $label"
    override val time = "Time"
    override val method = "Method"
    override val url = "URL"
    override val status = "Status"
    override val duration = "Duration"
    override val size = "Size"
    override val responseSize = "Response size"
    override val noRequests = "No requests yet."
    override val noMatchingRequests = "No requests match the filter."
    override val noRequestSelected = "Pick a request in the list to see its headers and body here."

    override fun count(shown: Int, total: Int, filtered: Boolean): String {
        val noun = if (total == 1) "request" else "requests"
        return if (filtered) "$shown / $total $noun" else "$total $noun"
    }

    override fun statusGroup(group: StatusGroup) = when (group) {
        StatusGroup.Success -> "2xx"
        StatusGroup.Redirect -> "3xx"
        StatusGroup.ClientError -> "4xx"
        StatusGroup.ServerError -> "5xx"
        StatusGroup.Failed -> "Failed"
        StatusGroup.Pending -> "Pending"
    }

    override fun outcome(outcome: Outcome) = when (outcome) {
        Outcome.Pending -> "Pending"
        is Outcome.Completed -> outcome.statusCode.toString()
        is Outcome.Failed -> "Failed"
        Outcome.Interrupted -> "Interrupted"
    }

    override fun explanation(outcome: Outcome) = when (outcome) {
        Outcome.Pending -> "Waiting for the response."
        is Outcome.Completed -> null
        is Outcome.Failed -> "Failure reason: ${outcome.reason}"
        Outcome.Interrupted -> "The connection was lost before the result arrived. What happened to the request in the app is unknown."
    }

    override val unknownSize = "unknown"
    override val request = "Request"
    override val response = "Response"
    override val noResponse = "No response was received."
    override val close = "Close"
    override fun headers(count: Int) = "Headers ($count)"
    override val body = "Body"
    override val loading = "Loading…"
    override val masked = "masked"
    override fun bodyNotShown(error: String) = "Could not show the body: $error"
    override val noBody = "No body"
    override fun truncated(total: String, captured: String) = "Truncated: received the first $captured of $total."
    override fun receivedOfUnknownLength(captured: String) =
        "Received the first $captured. The total size is unknown, so whether more followed is unknown " +
            "(the app closed it before reading to the end, or it hit the body limit)."
    override val emptyBody = "Empty body"
    override val bodyNotCaptured = "The content was not received. The body limit is 0, the app did not read it, or the body cannot be read twice."
    override val bodySizeOnly = "Binary bodies such as images are sent as their size only, without content."
    override val bodyDiscarded = "The body was dropped because of the Host's memory limit."
    override val bodyNotText = "Not text, so the content is not shown."
    override val invalidJson = "Not valid JSON, so the original text is shown."
    override val unformattedJson = "The JSON is too complex to format, so the original text is shown."
    override val copy = "Copy"
    override val copied = "Copied the body as received."
    override fun copiedPart(total: String, captured: String) =
        "The body was truncated: copied only the first $captured of $total."
    override fun copiedOfUnknownLength(captured: String) =
        "Copied the $captured received. Whether more followed is unknown."
    override fun copyFailed(error: String) = "Could not copy to the clipboard: $error"

    override val capture = "Capture"
    override val autoRefresh = "Auto-refresh"
    override val autoRefreshHint = "Refreshes when the app's screen changes. Screenshots are at half resolution; press Capture for full resolution."
    override val compositionTree = "Composition tree"
    override val restartApp = "Restart app"
    override val showLibrary = "Show library Composables"
    override val capturePending = "Waiting for the capture…"
    override val captureHint = "Press Capture to take the app's current screen."
    override val noCaptureSelected = "After capturing, pick a node in the tree or screenshot to see its properties here."
    override val pickNode = "Pick a node in the tree or screenshot. Clicking the same spot again moves to the overlapping node underneath."
    override val selectionLost = "The selected element is not on the new screen. Pick again in the tree or screenshot."
    override fun propertyGroup(group: PropertyGroup) = when (group) {
        PropertyGroup.Element -> "Element"
        PropertyGroup.Bounds -> "Position and size"
        PropertyGroup.View -> "View"
        PropertyGroup.Semantics -> "Semantics"
    }
    override fun window(index: Int, title: String) = "Window $index · $title"
    override val noParent = "no parent"
    override val deviceSettings = "Device settings"
    override fun settingGroup(group: SettingGroup) = when (group) {
        SettingGroup.Text -> "Text"
        SettingGroup.Screen -> "Screen size"
        SettingGroup.Display -> "Display size"
        SettingGroup.Appearance -> "Theme and language"
        SettingGroup.SystemBars -> "System bars"
    }
    override fun fontScale(scale: String) = "Text ${scale}x"
    override val boldText = "Bold text"
    override fun darkMode(on: Boolean) = if (on) "Dark" else "Light"
    override fun defaultValue(value: String) = "default $value"
    override fun deviceSettingsNeedSdk(since: String, sdkVersion: String) =
        "Requires Artemis SDK $since or later. The app has SDK $sdkVersion."

    override fun captureSummary(time: String, windows: Int, nodes: Int) =
        "Captured at $time · $windows ${if (windows == 1) "window" else "windows"} · $nodes ${if (nodes == 1) "node" else "nodes"}"

    override fun outlined(window: OutlinedWindow) = if (window.undecodable) {
        "Could not decode the screenshot of window '${window.title}', so only its outline is drawn."
    } else {
        "Window '${window.title}' has no screenshot, so only its outline is drawn."
    }

    override fun captureFailure(failure: CaptureFailure, timeoutSeconds: String) = when (failure) {
        CaptureFailure.NotConnected -> ProblemMessage(
            "Cannot capture: not connected to the app.",
            "Run an app with the SDK on the device, and capture again once it is connected.",
        )
        CaptureFailure.TimedOut -> ProblemMessage(
            "The app did not send the capture within $timeoutSeconds seconds.",
            "$FROZEN The app's SDK may also be a version without layout capture.",
        )
        CaptureFailure.Disconnected -> ProblemMessage(
            "The connection to the app was lost while waiting for the capture.",
            FROZEN,
        )
        is CaptureFailure.Rejected -> ProblemMessage(
            "The app could not capture: ${failure.reason}",
            "Try again once the screen has finished drawing.",
        )
        is CaptureFailure.Unreadable -> ProblemMessage(
            "Could not read the received capture: ${failure.detail}",
            "Capture again. If it persists, check the versions of the app's SDK and the Host.",
        )
        is CaptureFailure.NeedsNewerSdk -> needsNewerSdk(failure.feature, failure.sdkVersion)
    }

    override fun needsNewerSdk(feature: SdkFeature, sdkVersion: String): ProblemMessage {
        val name = when (feature) {
            SdkFeature.LayoutCapture -> "Layout capture"
            SdkFeature.AutoRefresh -> "Auto-refresh"
            SdkFeature.CompositionTree -> "The Composition tree"
            SdkFeature.Database -> "Reading databases"
            SdkFeature.Preferences -> "Reading preferences"
            SdkFeature.DeviceSettings -> "Device settings"
        }
        return ProblemMessage(
            "$name needs Artemis SDK ${feature.since} or later. The app has SDK $sdkVersion.",
            "Upgrade the app's Artemis SDK to ${feature.since} or later. The other features still work.",
        )
    }

    override fun autoRefreshNotice(notice: AutoRefreshNotice) = when (notice) {
        AutoRefreshNotice.Unsupported -> ProblemMessage(
            "Auto-refresh stopped: the app's SDK does not support it.",
            "Upgrade the app's Artemis SDK. Capture still works.",
        )
        is AutoRefreshNotice.NeedsNewerSdk -> needsNewerSdk(SdkFeature.AutoRefresh, notice.sdkVersion)
        AutoRefreshNotice.TimedOut -> ProblemMessage(
            "The app did not respond to the auto-refresh request. Retrying shortly.",
            FROZEN,
        )
        is AutoRefreshNotice.Failed -> ProblemMessage(
            "Auto-refresh could not capture: ${notice.reason}",
            "Retrying shortly.",
        )
        is AutoRefreshNotice.Unreadable -> ProblemMessage(
            "Auto-refresh could not read the received capture: ${notice.detail}",
            "Retrying shortly.",
        )
    }

    override val restarting = "Restarting the app. Once it reconnects, its first screen is captured."

    override fun restartFailed(failure: RestartFailure) = "Could not restart the app. " + when (failure) {
        RestartFailure.NotConnected -> "Press it again once connected to the app."
        RestartFailure.NoReply -> "The app did not respond. $FROZEN"
        is RestartFailure.Refused -> "The app could not keep recording on across the restart" + (failure.reason?.let { ": $it" } ?: ".")
        RestartFailure.Disconnected -> "The connection was lost before the app responded."
        is RestartFailure.AdbFailed -> "adb could not restart the app: ${failure.message}"
        RestartFailure.NotReconnected -> "The restarted app did not connect. Check that the app is on screen."
    }

    override fun recordingFailed(reason: String) = "Could not turn on the Composition tree: $reason"

    override fun composition(status: CompositionStatus) = when (status) {
        CompositionStatus.Recorded -> null
        CompositionStatus.NotRecorded ->
            "This screen was created before the Composition tree was turned on, so it has no record. " +
                "Reopen the screen, or restart the app to record from its first screen."
        CompositionStatus.Partial ->
            "Part of this screen was created before the Composition tree was turned on and has no record; that part is shown " +
                "as the semantics tree. Reopen the screen, or restart the app to record from its first screen."
        CompositionStatus.Off -> "This capture was taken before the Composition tree was turned on. Capture again."
        CompositionStatus.NoCompose -> "Nothing on this screen is drawn with Compose."
        CompositionStatus.Unspecified -> "The app's SDK does not support the Composition tree. Upgrade the app's Artemis SDK."
    }

    /**
     * The most common cause when the app does not respond. Since Android 12, the system freezes an app process within
     * seconds of it going to the background. The app is alive and the connection is fine, so the user can hardly guess
     * the cause.
     */
    override val refresh = "Refresh"
    override val reading = "Reading…"
    override fun readAt(time: String) = "Read at $time"

    override fun storageFailure(failure: StorageFailure) = when (failure) {
        StorageFailure.NotConnected -> ProblemMessage(
            "Cannot read: not connected to the app.",
            "Run an app with the SDK on the device, and refresh once it is connected.",
        )
        StorageFailure.TimedOut -> ProblemMessage(
            "The app did not answer within ${StorageTimeouts.RESPONSE.inWholeSeconds} seconds.",
            "$FROZEN The app's SDK may also be a version that cannot read storage.",
        )
        StorageFailure.Disconnected -> ProblemMessage(
            "The connection to the app was lost while reading.",
            FROZEN,
        )
        is StorageFailure.Rejected -> ProblemMessage(
            "The app could not read: ${failure.reason}",
            "Refresh to try again.",
        )
        is StorageFailure.NeedsNewerSdk -> needsNewerSdk(failure.feature, failure.sdkVersion)
    }

    private const val BACKGROUND_FROZEN = "When the app is in the background, Android pauses it so it cannot respond. Bring the app to the foreground."

    private const val FROZEN =
        "When the app is in the background, the system may have paused its process. Bring the app to the foreground and capture again."
}
