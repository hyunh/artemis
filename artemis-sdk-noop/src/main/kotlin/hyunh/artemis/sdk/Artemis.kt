package hyunh.artemis.sdk

/**
 * Artemis SDK 진입점의 no-op 구현. release 빌드에서 쓴다.
 *
 * debug용 SDK와 공개 API가 같아 앱 코드를 바꾸지 않아도 컴파일된다. 아무 일도 하지 않으며 Host와
 * 연결하지 않는다.
 */
object Artemis {
    /** 탑재된 Artemis 아티팩트의 버전. debug용 SDK와 같은 값이다. */
    val VERSION: String = "0.1.0"

    /** no-op이므로 늘 `false`다. debug용 SDK에서는 `true`다. */
    val isEnabled: Boolean = false

    /** 아무 일도 하지 않는다. [block]도 실행하지 않는다. */
    fun configure(block: ArtemisConfig.() -> Unit) = Unit
}
