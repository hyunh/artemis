package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.Settings

/**
 * [Artemis.configure]에서 바꾸는 SDK 설정.
 *
 * 블록 밖으로 들고 나가 나중에 바꿔도 반영되지 않는다. 바꾸려면 [Artemis.configure]를 다시 부른다.
 */
class ArtemisConfig internal constructor() {
    // 생성자에 인자를 두지 않는다. 내부 생성자도 바이트코드에서는 공개되므로, no-op과 공개 API를 맞추기 위해서다.
    private val base: Settings = Artemis.settings.current

    /** 네트워크 요청 수집 여부. 기본 `true`. */
    var network: Boolean = base.network

    /**
     * 레이아웃 캡처 허용 여부. 기본 `true`. 끄면 Host가 캡처를 요청해도 화면을 읽지 않고, 꺼져 있다는 사유로 답한다.
     * 화면에 민감한 정보가 보이는 동안 잠시 막을 때 쓴다.
     */
    var layout: Boolean = base.layout

    /**
     * 요청·응답 바디를 Host로 보낼 때의 상한(바이트). 넘으면 앞부분만 보내고 잘렸다고 표시한다.
     *
     * 기본값은 4MiB(4,194,304)이고, 그보다 큰 값을 넣어도 바디 하나는 4MiB까지만 보낸다. 음수는 0으로 보며,
     * 0이면 바디 없이 크기만 보낸다. 이미지·영상·오디오처럼 Host가 내용을 보여줄 수 없는 바디는 이 값과
     * 관계없이 크기만 보낸다.
     */
    var maxBodyBytes: Long = base.maxBodyBytes

    private val maskedHeaders: MutableSet<String> = base.maskedHeaders.toMutableSet()

    /**
     * Host로 보내기 전에 값을 가릴 헤더를 추가한다. 이름의 대소문자는 가리지 않는다.
     *
     * 기본 대상은 `Authorization`, `Cookie`, `Set-Cookie`, `Proxy-Authorization`이다.
     */
    fun maskHeader(name: String) {
        maskedHeaders += name.lowercase()
    }

    /** 마스킹 대상에서 뺀다. 기본 대상도 뺄 수 있다. 이름의 대소문자는 가리지 않는다. */
    fun unmaskHeader(name: String) {
        maskedHeaders -= name.lowercase()
    }

    internal fun toSettings(): Settings = Settings(
        network = network,
        layout = layout,
        maxBodyBytes = maxBodyBytes.coerceAtLeast(0),
        maskedHeaders = maskedHeaders.toSet(),
    )
}
