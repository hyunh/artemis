package hyunh.artemis.sdk

/**
 * Artemis SDK 진입점.
 *
 * Phase 1 범위는 Host와의 연결 수립까지다 — 핸드셰이크, 앱 정보 전달, heartbeat.
 * 디버깅 기능(네트워크 수집 등)은 Phase 2부터다.
 */
object Artemis
