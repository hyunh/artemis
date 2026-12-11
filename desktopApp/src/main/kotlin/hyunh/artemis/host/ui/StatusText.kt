package hyunh.artemis.host.ui

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.AdbLocator
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionState

/** A failure message shown to the user. [cause] is what went wrong; [action] is what to do about it. */
data class ProblemMessage(val cause: String, val action: String)

fun ConnectionProblem.toMessage(): ProblemMessage = when (this) {
    ConnectionProblem.AdbNotFound -> ProblemMessage(
        "adb를 찾을 수 없습니다. (${(AdbLocator.SDK_VARIABLES + "PATH" + AdbLocator.DEFAULT_SDK_DESCRIPTION).joinToString(", ")}에서 찾았습니다)",
        "Android SDK Platform-Tools를 설치한 뒤 ANDROID_HOME을 SDK 경로로 설정하거나, adb가 있는 디렉터리를 PATH에 추가하세요.",
    )
    is ConnectionProblem.AdbFailed -> ProblemMessage(
        "adb 명령이 실패했습니다: $detail",
        "터미널에서 `adb kill-server`로 adb 서버를 재시작해 보세요. 계속되면 Platform-Tools를 최신 버전으로 업데이트하세요.",
    )
    ConnectionProblem.NoDevice -> ProblemMessage(
        "연결된 기기가 없습니다.",
        "USB 케이블로 기기를 연결하고, 기기의 개발자 옵션에서 USB 디버깅을 켜세요. 에뮬레이터라면 실행 중인지 확인하세요.",
    )
    is ConnectionProblem.DeviceUnauthorized -> ProblemMessage(
        "${device.displayName}에서 이 PC의 USB 디버깅을 아직 허용하지 않았습니다.",
        "기기 화면의 'USB 디버깅을 허용하시겠습니까?' 대화상자에서 허용을 누르세요. 대화상자가 없으면 케이블을 다시 연결하세요.",
    )
    is ConnectionProblem.DeviceUnavailable -> ProblemMessage(
        "${device.displayName}에 접근할 수 없습니다. (상태: ${device.state.label})",
        if (device.state == DeviceState.NoPermissions) {
            "PC에 이 기기의 USB 접근 권한이 없습니다. Linux라면 udev 규칙을 확인한 뒤 케이블을 다시 연결하세요."
        } else {
            "케이블을 다시 연결하세요. 계속되면 기기의 USB 디버깅을 껐다 켜세요."
        },
    )
    ConnectionProblem.DeviceSelectionRequired -> ProblemMessage(
        "기기가 여러 대 연결되어 있습니다.",
        "왼쪽 메뉴의 기기 목록에서 연결할 기기를 고르세요.",
    )
    is ConnectionProblem.SelectedDeviceMissing -> ProblemMessage(
        "고른 기기($serial)가 연결되어 있지 않습니다.",
        "기기를 다시 연결하거나, 왼쪽 메뉴의 기기 목록에서 다른 기기를 고르세요.",
    )
    is ConnectionProblem.ConnectFailed -> ProblemMessage(
        "기기로 가는 포트에 접속하지 못했습니다: $detail",
        "자동으로 다시 시도합니다. 계속되면 터미널에서 `adb kill-server`로 adb 서버를 재시작하세요.",
    )
    ConnectionProblem.AppNotRunning -> ProblemMessage(
        "기기에서 Artemis SDK를 탑재한 앱이 실행 중이 아닙니다.",
        "SDK를 연동한 앱의 디버그 빌드를 기기에서 실행하세요. 앱이 뜨면 자동으로 연결합니다.",
    )
    ConnectionProblem.AppSelectionRequired -> ProblemMessage(
        "기기에서 Artemis SDK를 탑재한 앱이 여러 개 실행 중입니다.",
        "왼쪽 메뉴의 앱 목록에서 연결할 앱을 고르세요. 같은 앱이 여러 사용자 공간(듀얼 앱, 업무 프로필)에서 실행 중일 수 있습니다.",
    )
    is ConnectionProblem.SelectedAppMissing -> ProblemMessage(
        "고른 앱(${app.label})이 기기에서 실행 중이 아닙니다.",
        "그 앱을 기기에서 실행하거나, 왼쪽 메뉴의 앱 목록에서 다른 앱을 고르세요.",
    )
    is ConnectionProblem.VersionMismatch -> ProblemMessage(
        "Host와 앱 SDK의 프로토콜 버전이 달라 연결하지 않았습니다. (Host: $hostVersion, 앱 SDK: $appVersion)",
        if (appVersion > hostVersion) {
            "앱의 SDK가 더 새 버전입니다. Host를 최신 버전으로 업데이트하세요."
        } else {
            "앱의 SDK가 더 오래된 버전입니다. 앱의 Artemis SDK 의존성을 Host와 맞는 버전으로 올리세요."
        },
    )
    ConnectionProblem.HandshakeTimeout -> ProblemMessage(
        "앱이 연결 요청에 응답하지 않았습니다.",
        "$BACKGROUND_FROZEN 그렇지 않다면 앱이 멈췄거나 디버거 중단점에 걸려 있는지 확인하세요. 자동으로 다시 시도합니다.",
    )
    ConnectionProblem.HeartbeatTimeout -> ProblemMessage(
        "앱이 응답을 멈췄습니다.",
        "$BACKGROUND_FROZEN 그렇지 않다면 앱이 멈췄거나 디버거 중단점에 걸려 있는지 확인하세요. 앱이 다시 응답하면 자동으로 연결합니다.",
    )
    ConnectionProblem.ConnectionClosed -> ProblemMessage(
        "앱과의 연결이 끊겼습니다.",
        "앱이 종료되었거나 케이블이 빠졌을 수 있습니다. 앱이 다시 실행되면 자동으로 연결합니다.",
    )
    is ConnectionProblem.ProtocolError -> ProblemMessage(
        "앱이 해석할 수 없는 메시지를 보냈습니다: $reason",
        "Host와 앱 SDK의 버전을 확인하세요. 자동으로 다시 연결합니다.",
    )
    is ConnectionProblem.Unexpected -> ProblemMessage(
        "예기치 않은 오류가 발생했습니다: $detail",
        "자동으로 다시 시도합니다. 계속되면 이 메시지와 함께 이슈를 남겨 주세요.",
    )
}

/**
 * The most common cause when the app does not respond. Since Android 12, the system freezes an app process within
 * seconds of it going to the background. The app is alive and the connection is fine, so the user can hardly guess
 * the cause.
 */
private const val BACKGROUND_FROZEN = "앱이 백그라운드에 있으면 Android가 앱을 일시 정지시켜 응답하지 못합니다. 앱을 화면에 띄우세요."

/** The connection state name: one of the four states the requirements define. */
val ConnectionState.label: String
    get() = when (this) {
        is ConnectionState.Waiting -> "연결 대기"
        is ConnectionState.Connected -> "연결됨"
        is ConnectionState.Disconnected -> "끊김"
        is ConnectionState.Reconnecting -> "재연결 중"
    }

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

val DeviceState.label: String
    get() = when (this) {
        DeviceState.Online -> "연결됨"
        DeviceState.Unauthorized -> "디버깅 허용 대기"
        DeviceState.Offline -> "오프라인"
        DeviceState.NoPermissions -> "USB 권한 없음"
        DeviceState.Unknown -> "알 수 없음"
    }

/**
 * The label of an app list item. Appends the user ID so the same app's user spaces can be told apart, e.g.
 * `com.example.app` followed by a user label with ID 95.
 */
val SocketName.label: String get() = "$packageName · 사용자 $userId"

/**
 * Whether to show the app picker. Shown if there is at least one app. For the same reason as the device picker, the
 * remaining app must be selectable even when the chosen app is gone and only one is left.
 */
fun showsAppPicker(apps: List<SocketName>): Boolean = apps.isNotEmpty()

/**
 * The app version label, e.g. `2.3.4 (20304)`. If the app has no `versionName`, the version code is shown alone with a
 * "version code" label. Left as is, only `(1)` would remain and it would be hard to tell what it is.
 */
val AppInfo.versionText: String
    get() = versionName.trim().takeIf { it.isNotEmpty() }?.let { "$it ($versionCode)" } ?: "버전 코드 $versionCode"

/**
 * Whether to show the device picker. Shown if there is at least one device.
 *
 * If it were shown only for several devices, then when the chosen device is unplugged and only one remains, there would
 * be no way out of waiting for the chosen device. The remaining device must be selectable.
 */
fun showsDevicePicker(devices: List<Device>): Boolean = devices.isNotEmpty()

/** The label of a device list item. Unusable devices get their state appended. */
val Device.menuLabel: String
    get() = if (state == DeviceState.Online) displayName else "$displayName — ${state.label}"
