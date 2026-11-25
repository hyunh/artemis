package hyunh.artemis.core

/**
 * SDK와 Host가 주고받는 메시지의 도메인 표현.
 *
 * 세션 로직은 이 타입만 다루고 직렬화 형식은 모른다. 바이트와의 변환은 [MessageCodec] 구현이 맡는다.
 * 그래서 JVM 전용인 Protobuf 생성 코드가 이 모듈 밖에 머문다.
 */
sealed interface Message {
    /** Host → SDK. 접속 직후 Host가 먼저 보낸다. */
    data class HostHello(val protocolVersion: Int, val hostVersion: String) : Message

    /** SDK → Host. [HostHello]에 대한 응답. 버전이 맞지 않아도 보낸 뒤 연결을 닫는다. */
    data class AppHello(val protocolVersion: Int, val appInfo: AppInfo) : Message

    /** Host → SDK. heartbeat 요청. */
    data class Ping(val sequence: Long) : Message

    /** SDK → Host. 받은 [Ping]의 [sequence]를 그대로 돌려준다. */
    data class Pong(val sequence: Long) : Message

    /** 이쪽이 모르는 종류의 메시지. 새 버전의 상대가 하위 호환으로 추가한 것이므로 무시한다. */
    data object Unknown : Message
}

/** 연결된 앱의 정보. */
data class AppInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sdkVersion: String,
)

/** [Message]와 바이트 사이의 변환. */
interface MessageCodec {
    fun encode(message: Message): ByteArray

    /**
     * 해석할 수 없는 바이트면 예외를 던진다. 형식은 맞지만 모르는 종류면 [Message.Unknown]을 돌려준다.
     */
    fun decode(bytes: ByteArray): Message
}
