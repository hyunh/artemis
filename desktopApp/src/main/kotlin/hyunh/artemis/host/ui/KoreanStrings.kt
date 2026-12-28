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

/** The Host's screen in Korean. */
object KoreanStrings :
    Strings,
    DatabaseStrings by KoreanDatabaseStrings,
    PreferencesStrings by KoreanPreferencesStrings {
    override fun feature(feature: Feature) = when (feature) {
        Feature.Network -> "네트워크"
        Feature.Layout -> "레이아웃"
        Feature.Database -> "데이터베이스"
        // The Android API name, as Android developers call it.
        Feature.Preferences -> "Preferences"
    }
    override val features = "기능"
    override val language = "언어"
    override val theme = "테마"
    override fun theme(theme: Theme) = when (theme) {
        Theme.System -> "시스템 테마"
        Theme.Light -> "밝게"
        Theme.Dark -> "어둡게"
    }
    override val device = "기기"
    override val app = "앱"
    override val selectDevice = "기기 선택"
    override val noDevice = "기기 없음"
    override val selectApp = "앱 선택"
    override val searchingForDevices = "기기를 찾고 있습니다…"

    override fun state(state: ConnectionState) = when (state) {
        is ConnectionState.Waiting -> "연결 대기"
        is ConnectionState.Connected -> "연결됨"
        is ConnectionState.Disconnected -> "끊김"
        is ConnectionState.Reconnecting -> "재연결 중"
    }

    override fun deviceState(state: DeviceState) = when (state) {
        DeviceState.Online -> "연결됨"
        DeviceState.Unauthorized -> "디버깅 허용 대기"
        DeviceState.Offline -> "오프라인"
        DeviceState.NoPermissions -> "USB 권한 없음"
        DeviceState.Unknown -> "알 수 없음"
    }

    override fun wireless(id: String) = "$id, 무선"
    override fun app(socket: SocketName) = "${socket.packageName} · 사용자 ${socket.userId}"
    override fun versionCode(code: Long) = "버전 코드 $code"

    override fun problem(problem: ConnectionProblem): ProblemMessage = when (problem) {
        ConnectionProblem.AdbNotFound -> ProblemMessage(
            "adb를 찾을 수 없습니다. (${(AdbLocator.SDK_VARIABLES + "PATH" + "Android Studio 기본 SDK 위치").joinToString(", ")}에서 찾았습니다)",
            "Android SDK Platform-Tools를 설치한 뒤 ANDROID_HOME을 SDK 경로로 설정하거나, adb가 있는 디렉터리를 PATH에 추가하세요.",
        )
        is ConnectionProblem.AdbFailed -> ProblemMessage(
            "adb 명령이 실패했습니다: ${problem.detail}",
            "터미널에서 `adb kill-server`로 adb 서버를 재시작해 보세요. 계속되면 Platform-Tools를 최신 버전으로 업데이트하세요.",
        )
        ConnectionProblem.NoDevice -> ProblemMessage(
            "연결된 기기가 없습니다.",
            "USB 케이블로 기기를 연결하고, 기기의 개발자 옵션에서 USB 디버깅을 켜세요. 에뮬레이터라면 실행 중인지 확인하세요.",
        )
        is ConnectionProblem.DeviceUnauthorized -> ProblemMessage(
            "${deviceName(problem.device)}에서 이 PC의 USB 디버깅을 아직 허용하지 않았습니다.",
            "기기 화면의 'USB 디버깅을 허용하시겠습니까?' 대화상자에서 허용을 누르세요. 대화상자가 없으면 케이블을 다시 연결하세요.",
        )
        is ConnectionProblem.DeviceUnavailable -> ProblemMessage(
            "${deviceName(problem.device)}에 접근할 수 없습니다. (상태: ${deviceState(problem.device.state)})",
            if (problem.device.state == DeviceState.NoPermissions) {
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
            "고른 기기(${problem.serial})가 연결되어 있지 않습니다.",
            "기기를 다시 연결하거나, 왼쪽 메뉴의 기기 목록에서 다른 기기를 고르세요.",
        )
        is ConnectionProblem.ConnectFailed -> ProblemMessage(
            "기기로 가는 포트에 접속하지 못했습니다: ${problem.detail}",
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
            "고른 앱(${app(problem.app)})이 기기에서 실행 중이 아닙니다.",
            "그 앱을 기기에서 실행하거나, 왼쪽 메뉴의 앱 목록에서 다른 앱을 고르세요.",
        )
        is ConnectionProblem.VersionMismatch -> ProblemMessage(
            "Host와 앱 SDK의 프로토콜 버전이 달라 연결하지 않았습니다. (Host: ${problem.hostVersion}, 앱 SDK: ${problem.appVersion})",
            if (problem.appVersion > problem.hostVersion) {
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
            "앱이 해석할 수 없는 메시지를 보냈습니다: ${problem.reason}",
            "Host와 앱 SDK의 버전을 확인하세요. 자동으로 다시 연결합니다.",
        )
        is ConnectionProblem.Unexpected -> ProblemMessage(
            "예기치 않은 오류가 발생했습니다: ${problem.detail}",
            "자동으로 다시 시도합니다. 계속되면 이 메시지와 함께 이슈를 남겨 주세요.",
        )
    }

    override val searchUrl = "URL 검색"
    override val statusCode = "상태 코드"
    override val clear = "비우기"
    override val clearFilters = "필터 해제"
    override val allMethods = "전체"
    override fun methods(label: String) = "메서드: $label"
    override val time = "시각"
    override val method = "메서드"
    override val url = "URL"
    override val status = "상태"
    override val duration = "소요 시간"
    override val size = "크기"
    override val responseSize = "응답 크기"
    override val noRequests = "아직 받은 요청이 없습니다."
    override val noMatchingRequests = "필터에 맞는 요청이 없습니다."
    override val noRequestSelected = "목록에서 요청을 고르면 헤더와 바디를 여기에 보여줍니다."
    override fun count(shown: Int, total: Int, filtered: Boolean) = if (filtered) "$shown / ${total}건" else "${total}건"

    override fun statusGroup(group: StatusGroup) = when (group) {
        StatusGroup.Success -> "2xx"
        StatusGroup.Redirect -> "3xx"
        StatusGroup.ClientError -> "4xx"
        StatusGroup.ServerError -> "5xx"
        StatusGroup.Failed -> "실패"
        StatusGroup.Pending -> "진행 중"
    }

    override fun outcome(outcome: Outcome) = when (outcome) {
        Outcome.Pending -> "진행 중"
        is Outcome.Completed -> outcome.statusCode.toString()
        is Outcome.Failed -> "실패"
        Outcome.Interrupted -> "중단"
    }

    override fun explanation(outcome: Outcome) = when (outcome) {
        Outcome.Pending -> "응답을 기다리는 중입니다."
        is Outcome.Completed -> null
        is Outcome.Failed -> "실패 사유: ${outcome.reason}"
        Outcome.Interrupted -> "결과를 받기 전에 연결이 끊겼습니다. 앱에서 요청이 어떻게 됐는지는 알 수 없습니다."
    }

    override val unknownSize = "알 수 없음"
    override val request = "요청"
    override val response = "응답"
    override val noResponse = "받은 응답이 없습니다."
    override val close = "닫기"
    override fun headers(count: Int) = "헤더 ($count)"
    override val body = "바디"
    override val loading = "불러오는 중…"
    override val masked = "가림"
    override fun bodyNotShown(error: String) = "바디를 표시하지 못했습니다: $error"
    override val noBody = "바디 없음"
    override fun truncated(total: String, captured: String) = "잘림: 전체 $total 중 앞 ${captured}만 받았습니다."
    override fun receivedOfUnknownLength(captured: String) =
        "앞 ${captured}까지 받았습니다. 전체 크기를 알 수 없어 뒤에 내용이 더 있었는지는 모릅니다(앱이 끝까지 읽기 전에 닫았거나 바디 상한에 닿음)."
    override val emptyBody = "빈 바디"
    override val bodyNotCaptured = "내용을 받지 못했습니다. 바디 상한이 0이거나, 앱이 읽지 않았거나, 다시 읽을 수 없는 바디입니다."
    override val bodySizeOnly = "이미지 같은 바이너리 바디는 내용 없이 크기만 받습니다."
    override val bodyDiscarded = "Host의 메모리 상한 때문에 바디를 버렸습니다."
    override val bodyNotText = "텍스트가 아니어서 내용을 표시하지 않습니다."
    override val invalidJson = "JSON 형식이 올바르지 않아 원문을 표시합니다."
    override val unformattedJson = "JSON이 너무 복잡해 정렬하지 않고 원문을 표시합니다."
    override val copy = "복사"
    override val copied = "받은 바디를 그대로 복사했습니다."
    override fun copiedPart(total: String, captured: String) =
        "바디가 잘려 있어 전체 $total 중 앞 ${captured}만 복사했습니다."
    override fun copiedOfUnknownLength(captured: String) =
        "받은 ${captured}만 복사했습니다. 뒤에 내용이 더 있었는지는 모릅니다."
    override fun copyFailed(error: String) = "클립보드에 복사하지 못했습니다: $error"

    override val capture = "캡처"
    override val autoRefresh = "자동 새로고침"
    override val autoRefreshHint = "앱 화면이 바뀌면 새로고침합니다. 스크린샷은 절반 해상도이며, '캡처'를 누르면 원본 해상도로 받습니다."
    override val compositionTree = "Composition 트리"
    override val restartApp = "앱 다시 시작"
    override val showLibrary = "라이브러리 Composable 보이기"
    override val capturePending = "캡처를 기다리는 중…"
    override val captureHint = "'캡처'를 누르면 앱의 지금 화면을 가져옵니다."
    override val noCaptureSelected = "캡처한 뒤 트리나 스크린샷에서 노드를 고르면 속성을 여기에 보여줍니다."
    override val pickNode = "트리나 스크린샷에서 노드를 고르세요. 같은 곳을 다시 누르면 그 아래 겹친 노드로 넘어갑니다."
    override val selectionLost = "선택한 요소가 새 화면에 없습니다. 트리나 스크린샷에서 다시 고르세요."
    override fun propertyGroup(group: PropertyGroup) = when (group) {
        PropertyGroup.Element -> "요소"
        PropertyGroup.Bounds -> "위치와 크기"
        PropertyGroup.View -> "View"
        PropertyGroup.Semantics -> "Semantics"
    }
    override fun window(index: Int, title: String) = "창 $index · $title"
    override val noParent = "부모 없음"
    override val deviceSettings = "기기 설정"
    override fun settingGroup(group: SettingGroup) = when (group) {
        SettingGroup.Text -> "글자"
        SettingGroup.Screen -> "화면 크기"
        SettingGroup.Display -> "표시 크기"
        SettingGroup.Appearance -> "테마와 언어"
        SettingGroup.SystemBars -> "시스템 영역"
    }
    override fun fontScale(scale: String) = "글자 ${scale}x"
    override val boldText = "굵은 글꼴"
    override fun darkMode(on: Boolean) = if (on) "어둡게" else "밝게"
    override fun defaultValue(value: String) = "기본 $value"
    override fun deviceSettingsNeedSdk(since: String, sdkVersion: String) =
        "앱에 Artemis SDK $since 이상이 필요합니다. 지금은 ${sdkVersion}입니다."
    override fun captureSummary(time: String, windows: Int, nodes: Int) = "$time 캡처 · 창 ${windows}개 · 노드 ${nodes}개"

    override fun outlined(window: OutlinedWindow) = if (window.undecodable) {
        "'${window.title}' 창의 스크린샷을 해석하지 못해 테두리만 그립니다."
    } else {
        "'${window.title}' 창은 스크린샷이 없어 테두리만 그립니다."
    }

    override fun captureFailure(failure: CaptureFailure, timeoutSeconds: String) = when (failure) {
        CaptureFailure.NotConnected -> ProblemMessage(
            "앱과 연결되어 있지 않아 캡처할 수 없습니다.",
            "SDK를 탑재한 앱을 기기에서 실행해 연결된 뒤 다시 캡처하세요.",
        )
        CaptureFailure.TimedOut -> ProblemMessage(
            "앱이 ${timeoutSeconds}초 안에 캡처를 보내지 않았습니다.",
            "$FROZEN 앱의 SDK가 레이아웃 캡처를 지원하지 않는 버전일 수도 있습니다.",
        )
        CaptureFailure.Disconnected -> ProblemMessage(
            "캡처를 기다리는 중에 앱과의 연결이 끊겼습니다.",
            FROZEN,
        )
        is CaptureFailure.Rejected -> ProblemMessage(
            "앱이 캡처하지 못했습니다: ${failure.reason}",
            "화면이 다 그려진 뒤 다시 캡처해 보세요.",
        )
        is CaptureFailure.Unreadable -> ProblemMessage(
            "받은 캡처를 해석하지 못했습니다: ${failure.detail}",
            "다시 캡처해 보세요. 계속되면 앱의 SDK와 Host의 버전을 확인하세요.",
        )
        is CaptureFailure.NeedsNewerSdk -> needsNewerSdk(failure.feature, failure.sdkVersion)
    }

    override fun needsNewerSdk(feature: SdkFeature, sdkVersion: String): ProblemMessage {
        val name = when (feature) {
            SdkFeature.LayoutCapture -> "레이아웃 캡처"
            SdkFeature.AutoRefresh -> "자동 새로고침"
            SdkFeature.CompositionTree -> "Composition 트리"
            SdkFeature.Database -> "데이터베이스 읽기"
            SdkFeature.Preferences -> "Preferences 읽기"
            SdkFeature.DeviceSettings -> "기기 설정"
        }
        return ProblemMessage(
            "$name 기능에는 Artemis SDK ${feature.since} 이상이 필요합니다. 앱의 SDK는 ${sdkVersion}입니다.",
            "앱의 Artemis SDK를 ${feature.since} 이상으로 올리세요. 다른 기능은 그대로 쓸 수 있습니다.",
        )
    }

    override fun autoRefreshNotice(notice: AutoRefreshNotice) = when (notice) {
        AutoRefreshNotice.Unsupported -> ProblemMessage(
            "앱의 SDK가 자동 새로고침을 지원하지 않아 멈췄습니다.",
            "앱의 Artemis SDK를 새 버전으로 올리세요. '캡처'는 그대로 쓸 수 있습니다.",
        )
        is AutoRefreshNotice.NeedsNewerSdk -> needsNewerSdk(SdkFeature.AutoRefresh, notice.sdkVersion)
        AutoRefreshNotice.TimedOut -> ProblemMessage(
            "앱이 자동 새로고침 요청에 응답하지 않았습니다. 잠시 뒤 다시 시도합니다.",
            FROZEN,
        )
        is AutoRefreshNotice.Failed -> ProblemMessage(
            "자동 새로고침 중 캡처하지 못했습니다: ${notice.reason}",
            "잠시 뒤 다시 시도합니다.",
        )
        is AutoRefreshNotice.Unreadable -> ProblemMessage(
            "자동 새로고침 중 받은 캡처를 해석하지 못했습니다: ${notice.detail}",
            "잠시 뒤 다시 시도합니다.",
        )
    }

    override val restarting = "앱을 다시 시작하는 중입니다. 다시 연결되면 첫 화면을 캡처합니다."

    override fun restartFailed(failure: RestartFailure) = "앱을 다시 시작하지 못했습니다. " + when (failure) {
        RestartFailure.NotConnected -> "앱과 연결된 뒤 다시 누르세요."
        RestartFailure.NoReply -> "앱이 응답하지 않았습니다. $FROZEN"
        is RestartFailure.Refused -> "앱이 다시 시작할 때 기록을 켜 두지 못했습니다" + (failure.reason?.let { ": $it" } ?: ".")
        RestartFailure.Disconnected -> "앱이 응답하기 전에 연결이 끊겼습니다."
        is RestartFailure.AdbFailed -> "adb가 앱을 다시 시작하지 못했습니다: ${failure.message}"
        RestartFailure.NotReconnected -> "다시 시작한 앱이 연결되지 않았습니다. 앱이 화면에 떠 있는지 확인하세요."
    }

    override fun recordingFailed(reason: String) = "Composition 트리를 켜지 못했습니다: $reason"

    override fun composition(status: CompositionStatus) = when (status) {
        CompositionStatus.Recorded -> null
        CompositionStatus.NotRecorded ->
            "지금 화면은 Composition 트리를 켜기 전에 만들어져 기록이 없습니다. 화면을 다시 열거나, 앱을 다시 시작해 첫 화면부터 기록하세요."
        CompositionStatus.Partial ->
            "화면의 일부가 Composition 트리를 켜기 전에 만들어져 기록이 없습니다. 그 부분은 semantics 트리로 보입니다. " +
                "화면을 다시 열거나, 앱을 다시 시작해 첫 화면부터 기록하세요."
        CompositionStatus.Off -> "Composition 트리를 켜기 전의 캡처입니다. 다시 캡처하세요."
        CompositionStatus.NoCompose -> "화면에 Compose로 그린 부분이 없습니다."
        CompositionStatus.Unspecified -> "앱의 SDK가 Composition 트리를 지원하지 않습니다. 앱의 Artemis SDK를 새 버전으로 올리세요."
    }

    /** See the English text of the same name. */
    override val refresh = "새로고침"
    override val reading = "읽는 중…"
    override fun readAt(time: String) = "${time}에 읽음"

    override fun storageFailure(failure: StorageFailure) = when (failure) {
        StorageFailure.NotConnected -> ProblemMessage(
            "읽을 수 없습니다: 앱과 연결되어 있지 않습니다.",
            "SDK를 붙인 앱을 기기에서 실행하고, 연결된 뒤 새로고침하세요.",
        )
        StorageFailure.TimedOut -> ProblemMessage(
            "앱이 ${StorageTimeouts.RESPONSE.inWholeSeconds}초 안에 답하지 않았습니다.",
            "$FROZEN 앱의 SDK가 저장소를 읽지 못하는 버전일 수도 있습니다.",
        )
        StorageFailure.Disconnected -> ProblemMessage(
            "읽는 중에 앱과의 연결이 끊겼습니다.",
            FROZEN,
        )
        is StorageFailure.Rejected -> ProblemMessage(
            "앱이 읽지 못했습니다: ${failure.reason}",
            "새로고침해 다시 시도하세요.",
        )
        is StorageFailure.NeedsNewerSdk -> needsNewerSdk(failure.feature, failure.sdkVersion)
    }

    private const val BACKGROUND_FROZEN = "앱이 백그라운드에 있으면 Android가 앱을 일시 정지시켜 응답하지 못합니다. 앱을 화면에 띄우세요."

    private const val FROZEN =
        "앱이 백그라운드에 있으면 시스템이 프로세스를 정지시켰을 수 있습니다. 앱을 화면에 띄운 뒤 다시 캡처하세요."
}
