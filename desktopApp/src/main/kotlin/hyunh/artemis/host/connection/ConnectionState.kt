package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Device

/**
 * 사용자에게 보이는 연결 상태.
 *
 * - [Waiting]: 이 대상과 아직 한 번도 연결되지 않았다
 * - [Connected]: 핸드셰이크를 마치고 heartbeat가 오가는 중
 * - [Disconnected]: 연결됐다가 방금 잃었다. 다음 시도를 기다린다
 * - [Reconnecting]: 잃은 연결을 되살리려고 다시 시도하는 중
 */
sealed interface ConnectionState {
    /** @property problem 직전 시도가 실패한 이유. 첫 시도 중이면 `null`. */
    data class Waiting(val problem: ConnectionProblem?) : ConnectionState

    data class Connected(val device: Device, val app: AppInfo) : ConnectionState

    /** @property app 마지막으로 연결됐던 앱 */
    data class Disconnected(val device: Device, val app: AppInfo, val problem: ConnectionProblem) : ConnectionState

    /** @property problem 연결을 잃은 이유, 또는 그 뒤 마지막 재시도가 실패한 이유 */
    data class Reconnecting(val device: Device, val app: AppInfo, val problem: ConnectionProblem) : ConnectionState
}

/** 연결하지 못했거나 연결을 잃은 원인. 사용자에게 원인과 다음 조치를 알리는 근거가 된다. */
sealed interface ConnectionProblem {
    data object AdbNotFound : ConnectionProblem

    data class AdbFailed(val detail: String) : ConnectionProblem

    data object NoDevice : ConnectionProblem

    data class DeviceUnauthorized(val device: Device) : ConnectionProblem

    /** 오프라인, USB 권한 없음 등 adb가 기기에 접근할 수 없는 상태. */
    data class DeviceUnavailable(val device: Device) : ConnectionProblem

    /** 기기가 여러 대라 사용자가 골라야 한다. */
    data object DeviceSelectionRequired : ConnectionProblem

    /** 사용자가 고른 기기가 지금 연결되어 있지 않다. */
    data class SelectedDeviceMissing(val serial: String) : ConnectionProblem

    /** 포워드한 포트로 TCP 접속을 하지 못했다. */
    data class ConnectFailed(val detail: String) : ConnectionProblem

    /** 기기에서 SDK가 소켓을 열고 있지 않다. 소켓이 없거나, 접속은 됐지만 핸드셰이크 전에 끊겼다. */
    data object AppNotRunning : ConnectionProblem

    /** SDK를 탑재한 앱이 여럿(다른 사용자 공간의 같은 앱 포함)이라 사용자가 골라야 한다. */
    data object AppSelectionRequired : ConnectionProblem

    /** 사용자가 고른 앱이 지금 기기에서 실행 중이 아니다. */
    data class SelectedAppMissing(val app: SocketName) : ConnectionProblem

    data class VersionMismatch(val hostVersion: Int, val appVersion: Int) : ConnectionProblem

    data object HandshakeTimeout : ConnectionProblem

    data object HeartbeatTimeout : ConnectionProblem

    data object ConnectionClosed : ConnectionProblem

    data class ProtocolError(val reason: String) : ConnectionProblem

    data class Unexpected(val detail: String) : ConnectionProblem
}

/** 상태를 바꾸는 사건. */
sealed interface ConnectionEvent {
    /** 연결 시도 하나를 시작했다. */
    data object AttemptStarted : ConnectionEvent

    /** 연결되기 전에 시도가 실패했다. */
    data class AttemptFailed(val problem: ConnectionProblem) : ConnectionEvent

    data class HandshakeSucceeded(val device: Device, val app: AppInfo) : ConnectionEvent

    /** 연결된 세션이 끝났다. */
    data class SessionEnded(val problem: ConnectionProblem) : ConnectionEvent

    /** 사용자가 대상 기기를 바꿨다. 이전 대상의 이력은 버린다. */
    data object TargetChanged : ConnectionEvent
}

/** 상태 전이. 부수 효과가 없는 순수 함수다. */
fun ConnectionState.next(event: ConnectionEvent): ConnectionState = when (event) {
    ConnectionEvent.AttemptStarted -> when (this) {
        is ConnectionState.Disconnected -> ConnectionState.Reconnecting(device, app, problem)
        else -> this
    }

    is ConnectionEvent.AttemptFailed -> when (this) {
        is ConnectionState.Waiting -> ConnectionState.Waiting(event.problem)
        // 재연결 시도가 실패해도 '재연결 중'에 머문다. 표시는 그대로 두고 원인만 갱신한다.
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

/** 세션이 끝난 이유를 사용자에게 보일 원인으로 바꾼다. */
fun SessionEnd.toProblem(): ConnectionProblem = when (this) {
    SessionEnd.AppNotRunning -> ConnectionProblem.AppNotRunning
    SessionEnd.HandshakeTimeout -> ConnectionProblem.HandshakeTimeout
    is SessionEnd.VersionMismatch -> ConnectionProblem.VersionMismatch(hostVersion = localVersion, appVersion = remoteVersion)
    SessionEnd.HeartbeatTimeout -> ConnectionProblem.HeartbeatTimeout
    SessionEnd.Closed -> ConnectionProblem.ConnectionClosed
    is SessionEnd.ProtocolError -> ConnectionProblem.ProtocolError(reason)
    is SessionEnd.Failed -> ConnectionProblem.Unexpected(cause.toString())
}
