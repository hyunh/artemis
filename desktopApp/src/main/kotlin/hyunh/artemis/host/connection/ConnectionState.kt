package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Device

/**
 * The connection state shown to the user.
 *
 * - [Waiting]: never connected to this target yet
 * - [Connected]: handshake done and heartbeats are flowing
 * - [Disconnected]: was connected and just lost it. Waiting for the next attempt
 * - [Reconnecting]: retrying to restore the lost connection
 */
sealed interface ConnectionState {
    /** @property problem why the previous attempt failed. `null` during the first attempt. */
    data class Waiting(val problem: ConnectionProblem?) : ConnectionState

    data class Connected(val device: Device, val app: AppInfo) : ConnectionState

    /** @property app the last connected app */
    data class Disconnected(val device: Device, val app: AppInfo, val problem: ConnectionProblem) : ConnectionState

    /** @property problem why the connection was lost, or why the latest retry after that failed */
    data class Reconnecting(val device: Device, val app: AppInfo, val problem: ConnectionProblem) : ConnectionState
}

/** Why a connection could not be made or was lost. The basis for telling the user the cause and what to do next. */
sealed interface ConnectionProblem {
    data object AdbNotFound : ConnectionProblem

    data class AdbFailed(val detail: String) : ConnectionProblem

    data object NoDevice : ConnectionProblem

    data class DeviceUnauthorized(val device: Device) : ConnectionProblem

    /** adb cannot reach the device: offline, no USB permission, etc. */
    data class DeviceUnavailable(val device: Device) : ConnectionProblem

    /** Several devices are attached, so the user must choose one. */
    data object DeviceSelectionRequired : ConnectionProblem

    /** The device the user chose is not connected right now. */
    data class SelectedDeviceMissing(val serial: String) : ConnectionProblem

    /** Could not make a TCP connection to the forwarded port. */
    data class ConnectFailed(val detail: String) : ConnectionProblem

    /**
     * The SDK has no socket open on the device: there is no socket, or it connected but closed before the handshake.
     */
    data object AppNotRunning : ConnectionProblem

    /** Several apps embed the SDK (including the same app in other user spaces), so the user must choose one. */
    data object AppSelectionRequired : ConnectionProblem

    /** The app the user chose is not running on the device right now. */
    data class SelectedAppMissing(val app: SocketName) : ConnectionProblem

    data class VersionMismatch(val hostVersion: Int, val appVersion: Int) : ConnectionProblem

    data object HandshakeTimeout : ConnectionProblem

    data object HeartbeatTimeout : ConnectionProblem

    data object ConnectionClosed : ConnectionProblem

    data class ProtocolError(val reason: String) : ConnectionProblem

    data class Unexpected(val detail: String) : ConnectionProblem
}

/** An event that changes the state. */
sealed interface ConnectionEvent {
    /** A connection attempt has started. */
    data object AttemptStarted : ConnectionEvent

    /** The attempt failed before connecting. */
    data class AttemptFailed(val problem: ConnectionProblem) : ConnectionEvent

    data class HandshakeSucceeded(val device: Device, val app: AppInfo) : ConnectionEvent

    /** The connected session has ended. */
    data class SessionEnded(val problem: ConnectionProblem) : ConnectionEvent

    /** The user changed the target device. The previous target's history is discarded. */
    data object TargetChanged : ConnectionEvent
}

/** State transition. A pure function with no side effects. */
fun ConnectionState.next(event: ConnectionEvent): ConnectionState = when (event) {
    ConnectionEvent.AttemptStarted -> when (this) {
        is ConnectionState.Disconnected -> ConnectionState.Reconnecting(device, app, problem)
        else -> this
    }

    is ConnectionEvent.AttemptFailed -> when (this) {
        is ConnectionState.Waiting -> ConnectionState.Waiting(event.problem)
        // A failed reconnect attempt stays in 'reconnecting'. The display is unchanged; only the cause is updated.
        is ConnectionState.Reconnecting -> copy(problem = event.problem)
        is ConnectionState.Disconnected -> copy(problem = event.problem)
        is ConnectionState.Connected -> ConnectionState.Disconnected(device, app, event.problem)
    }

    is ConnectionEvent.HandshakeSucceeded -> ConnectionState.Connected(event.device, event.app)

    is ConnectionEvent.SessionEnded -> when (this) {
        is ConnectionState.Connected -> ConnectionState.Disconnected(device, app, event.problem)
        else -> next(ConnectionEvent.AttemptFailed(event.problem))
    }

    ConnectionEvent.TargetChanged -> ConnectionState.Waiting(null)
}

/** Converts why the session ended into a cause to show the user. */
fun SessionEnd.toProblem(): ConnectionProblem = when (this) {
    SessionEnd.AppNotRunning -> ConnectionProblem.AppNotRunning
    SessionEnd.HandshakeTimeout -> ConnectionProblem.HandshakeTimeout
    is SessionEnd.VersionMismatch -> ConnectionProblem.VersionMismatch(hostVersion = localVersion, appVersion = remoteVersion)
    SessionEnd.HeartbeatTimeout -> ConnectionProblem.HeartbeatTimeout
    SessionEnd.Closed -> ConnectionProblem.ConnectionClosed
    is SessionEnd.ProtocolError -> ConnectionProblem.ProtocolError(reason)
    is SessionEnd.Failed -> ConnectionProblem.Unexpected(cause.toString())
}
