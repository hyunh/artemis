package hyunh.artemis.host.layout

import hyunh.artemis.core.DeviceSettings

/** The device settings that came with a capture, or why there are none. */
sealed interface SettingsReport {
    data class Captured(val settings: DeviceSettings) : SettingsReport

    /** The app's SDK, version [sdkVersion], is older than [since], the first one that sends them. */
    data class NeedsNewerSdk(val since: String, val sdkVersion: String) : SettingsReport
}
