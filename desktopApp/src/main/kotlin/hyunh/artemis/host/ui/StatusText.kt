package hyunh.artemis.host.ui

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionState

/** A failure message shown to the user. [cause] is what went wrong; [action] is what to do about it. */
data class ProblemMessage(val cause: String, val action: String)

val ConnectionState.problem: ConnectionProblem?
    get() = when (this) {
        is ConnectionState.Waiting -> problem
        is ConnectionState.Connected -> null
        is ConnectionState.Disconnected -> problem
        is ConnectionState.Reconnecting -> problem
    }

/** The connected or last connected app. */
val ConnectionState.app: AppInfo?
    get() = when (this) {
        is ConnectionState.Waiting -> null
        is ConnectionState.Connected -> app
        is ConnectionState.Disconnected -> app
        is ConnectionState.Reconnecting -> app
    }

/**
 * Whether to show the app picker. Shown if there is at least one app. For the same reason as the device picker, the
 * remaining app must be selectable even when the chosen app is gone and only one is left.
 */
fun showsAppPicker(apps: List<SocketName>): Boolean = apps.isNotEmpty()

/**
 * The app version label, e.g. `2.3.4 (20304)`. If the app has no `versionName`, the version code is shown alone with a
 * "version code" label. Left as is, only `(1)` would remain and it would be hard to tell what it is.
 */
fun Strings.versionText(app: AppInfo): String =
    app.versionName.trim().takeIf { it.isNotEmpty() }?.let { "$it (${app.versionCode})" } ?: versionCode(app.versionCode)

/**
 * Whether to show the device picker. Shown if there is at least one device.
 *
 * If it were shown only for several devices, then when the chosen device is unplugged and only one remains, there would
 * be no way out of waiting for the chosen device. The remaining device must be selectable.
 */
fun showsDevicePicker(devices: List<Device>): Boolean = devices.isNotEmpty()

/**
 * The name of a device on screen. Includes the model name when known. A wireless connection shows the device serial and a
 * wireless marker instead of the long adb name.
 */
fun Strings.deviceName(device: Device): String {
    val id = device.wirelessId?.let(::wireless) ?: device.serial
    return device.model?.let { "$it ($id)" } ?: id
}

/** The label of a device list item. Unusable devices get their state appended. */
fun Strings.menuLabel(device: Device): String =
    if (device.state == DeviceState.Online) deviceName(device) else "${deviceName(device)} — ${deviceState(device.state)}"
