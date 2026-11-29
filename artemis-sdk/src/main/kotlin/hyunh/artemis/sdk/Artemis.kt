package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.AndroidLog
import hyunh.artemis.sdk.internal.EventCollector
import hyunh.artemis.sdk.internal.SettingsStore

/**
 * Artemis SDK 진입점.
 *
 * 앱 코드에서 따로 초기화할 필요는 없다. 의존성을 추가하면 SDK의 매니페스트에 선언된 provider가
 * 앱 시작 시 SDK를 띄운다. 네트워크 요청을 보려면 `OkHttpClient`에 [ArtemisInterceptor]를 추가한다.
 *
 * release 빌드에는 같은 공개 API를 가진 no-op 아티팩트를 붙인다. 앱 코드는 그대로 두고 의존성만 바꾼다.
 */
object Artemis {
    /**
     * 탑재된 SDK의 버전. Host에도 이 값이 전달된다.
     *
     * `const`가 아니다. 상수로 두면 앱 쪽에 컴파일 시점 값이 인라인되어, 실제로 탑재된 SDK와
     * 어긋날 수 있다.
     */
    val VERSION: String = "0.1.0"

    /**
     * 이 빌드에 동작하는 Artemis가 들어 있는지. 이 SDK에서는 `true`, release용 no-op에서는 `false`다.
     * Host와의 연결 여부와는 관계없다.
     */
    val isEnabled: Boolean = true

    internal val settings = SettingsStore()

    internal val collector = EventCollector()

    private val configureLock = Any()

    /**
     * SDK 설정을 바꾼다. 언제 불러도 되고, 다음에 수집하는 이벤트부터 적용된다.
     *
     * ```
     * Artemis.configure {
     *     maxBodyBytes = 100_000
     *     maskHeader("X-Api-Key")
     * }
     * ```
     *
     * [block]이 던진 예외는 호출한 쪽으로 그대로 나가며, 그때 설정은 바뀌지 않는다.
     */
    fun configure(block: ArtemisConfig.() -> Unit) {
        // 동시에 불러도 한쪽의 변경이 다른 쪽에 덮여 사라지지 않게 한다.
        val applied = synchronized(configureLock) {
            val config = ArtemisConfig()
            config.block()
            config.toSettings().also { settings.current = it }
        }
        runCatching { AndroidLog.info("설정을 바꿨다: $applied") }
    }
}
