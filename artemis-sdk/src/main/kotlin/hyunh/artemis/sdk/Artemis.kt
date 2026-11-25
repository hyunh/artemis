package hyunh.artemis.sdk

/**
 * Artemis SDK 진입점.
 *
 * 앱 코드에서 따로 초기화할 필요는 없다. 의존성을 추가하면 SDK의 매니페스트에 선언된 provider가
 * 앱 시작 시 SDK를 띄운다.
 *
 * Phase 1 범위는 Host와의 연결 수립까지다 — 핸드셰이크, 앱 정보 전달, heartbeat.
 * 디버깅 기능(네트워크 수집 등)은 Phase 2부터다.
 */
object Artemis {
    /**
     * 탑재된 SDK의 버전. Host에도 이 값이 전달된다.
     *
     * `const`가 아니다. 상수로 두면 앱 쪽에 컴파일 시점 값이 인라인되어, 실제로 탑재된 SDK와
     * 어긋날 수 있다.
     */
    val VERSION: String = "0.1.0"
}
