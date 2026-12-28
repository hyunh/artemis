package hyunh.artemis.host.layout

import hyunh.artemis.core.Insets
import kotlin.math.abs

/** The device settings that came with a capture, or why there are none. */
sealed interface SettingsReport {
    data class Captured(val settings: DeviceSettings) : SettingsReport

    /** The app's SDK, version [sdkVersion], is older than [since], the first one that sends them. */
    data class NeedsNewerSdk(val since: String, val sdkVersion: String) : SettingsReport
}

/**
 * The device settings that shaped the captured screen. There is one set for a capture, whatever its windows and nodes.
 *
 * @property boldText `null` when the Android version has no such setting
 * @property defaultDensityDpi the density the device ships with, or `null` if unknown
 */
data class DeviceSettings(
    val fontScale: Float,
    val boldText: Boolean?,
    val widthPx: Int,
    val heightPx: Int,
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int,
    val densityDpi: Int,
    val defaultDensityDpi: Int?,
    val darkMode: Boolean,
    val locale: String,
    val rtl: Boolean,
    val statusBar: Insets,
    val navigationBar: Insets,
    val cutout: Insets,
) {
    val density: Float get() = densityDpi / 160f

    val landscape: Boolean get() = widthPx > heightPx

    /** Whether the user made text larger or smaller. */
    val fontScaled: Boolean get() = abs(fontScale - 1f) > 0.001f

    /** Whether the user made everything on the display larger or smaller. */
    val displayScaled: Boolean get() = defaultDensityDpi != null && defaultDensityDpi != densityDpi
}
