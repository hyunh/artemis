package hyunh.artemis.host.ui

import androidx.compose.runtime.staticCompositionLocalOf
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.SocketName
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

/** The languages the Host's screen can be shown in. */
enum class Language(val strings: Strings, val nativeName: String) {
    English(EnglishStrings, "English"),
    Korean(KoreanStrings, "한국어"),
    ;

    companion object {
        val DEFAULT = English
    }
}

/** The strings of the language the screen is shown in. */
val LocalStrings = staticCompositionLocalOf<Strings> { Language.DEFAULT.strings }

/**
 * Every text shown on the Host's screen, in one language. Texts the app's SDK sends (failure reasons, capture notes) and
 * details from adb or exceptions are shown as they are, inside these texts.
 *
 * Choosing which text to show is left to the callers; an implementation only words it.
 *
 * The texts of the storage screens live in their own interfaces ([DatabaseStrings], [PreferencesStrings]), which this
 * one includes; each language delegates them to its object for that screen.
 */
interface Strings : DatabaseStrings, PreferencesStrings {
    // Left menu
    fun feature(feature: Feature): String
    val features: String
    val language: String
    val theme: String
    fun theme(theme: Theme): String
    val device: String
    val app: String
    val selectDevice: String
    val noDevice: String
    val selectApp: String
    val searchingForDevices: String
    fun state(state: ConnectionState): String
    fun deviceState(state: DeviceState): String

    /** Marks a device connected over wireless adb, as in `R58M123, wireless`. */
    fun wireless(id: String): String

    /** An app list item: the package name and the user ID, so the same app's user spaces can be told apart. */
    fun app(socket: SocketName): String

    /** The version of an app without a `versionName`. */
    fun versionCode(code: Long): String

    /** The cause and next step of a connection failure. */
    fun problem(problem: ConnectionProblem): ProblemMessage

    // Network
    val searchUrl: String
    val statusCode: String
    val clear: String
    val clearFilters: String
    val allMethods: String
    fun methods(label: String): String
    val time: String
    val method: String
    val url: String
    val status: String
    val duration: String
    val size: String
    val responseSize: String
    val noRequests: String
    val noMatchingRequests: String
    val noRequestSelected: String
    fun count(shown: Int, total: Int, filtered: Boolean): String
    fun statusGroup(group: StatusGroup): String

    /** The status column for an outcome without a status code. */
    fun outcome(outcome: Outcome): String

    /** An explanation added under the status in the details. `null` if there is nothing to explain. */
    fun explanation(outcome: Outcome): String?
    val unknownSize: String
    val request: String
    val response: String
    val noResponse: String
    val close: String
    fun headers(count: Int): String
    val body: String
    val loading: String
    val masked: String
    fun bodyNotShown(error: String): String
    val noBody: String
    fun truncated(total: String, captured: String): String
    fun receivedOfUnknownLength(captured: String): String
    val emptyBody: String
    val bodyNotCaptured: String
    val bodySizeOnly: String
    val bodyDiscarded: String
    val bodyNotText: String
    val invalidJson: String
    val unformattedJson: String
    val copy: String
    val copied: String
    fun copiedPart(total: String, captured: String): String
    fun copiedOfUnknownLength(captured: String): String
    fun copyFailed(error: String): String

    // Layout
    val capture: String
    val autoRefresh: String
    val autoRefreshHint: String
    val compositionTree: String
    val restartApp: String
    val showLibrary: String
    val capturePending: String
    val captureHint: String
    val noCaptureSelected: String
    val pickNode: String
    val selectionLost: String

    /** The heading of a group of attributes. The attribute names themselves are the same in every language. */
    fun propertyGroup(group: PropertyGroup): String
    fun window(index: Int, title: String): String
    val noParent: String

    /** The device settings a capture was taken with. The setting names themselves are the same in every language. */
    val deviceSettings: String
    fun settingGroup(group: SettingGroup): String
    fun fontScale(scale: String): String
    val boldText: String
    fun darkMode(on: Boolean): String

    /** Beside a setting the user changed: the value the device ships with. */
    fun defaultValue(value: String): String
    fun deviceSettingsNeedSdk(since: String, sdkVersion: String): String

    fun captureSummary(time: String, windows: Int, nodes: Int): String
    fun outlined(window: OutlinedWindow): String
    fun captureFailure(failure: CaptureFailure, timeoutSeconds: String): ProblemMessage

    /** The app's SDK, version [sdkVersion], is older than [feature], so the Host did not ask for it. */
    fun needsNewerSdk(feature: SdkFeature, sdkVersion: String): ProblemMessage
    fun autoRefreshNotice(notice: AutoRefreshNotice): ProblemMessage
    val restarting: String
    fun restartFailed(failure: RestartFailure): String
    fun recordingFailed(reason: String): String

    /** What to tell about the Composition tree of a capture with [status], or `null` if nothing. */
    fun composition(status: CompositionStatus): String?

    // Storage screens (databases and preferences)
    val refresh: String
    val reading: String

    /** When the screen's content was read, as in `Read at 14:03:12`. */
    fun readAt(time: String): String

    /** Why a read failed and what to do. */
    fun storageFailure(failure: StorageFailure): ProblemMessage
}
