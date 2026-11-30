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

    /**
     * SDK → Host. 앱이 HTTP 요청을 보낼 때. 같은 [id]의 [NetworkResponse]나 [NetworkFailure]가 뒤따른다.
     *
     * @property id 앱 프로세스 안에서 요청마다 하나
     * @property startTimeMs 요청 시각. 기기 시계 기준 epoch 밀리초
     * @property body 바디가 없는 요청이면 `null`
     */
    data class NetworkRequest(
        val id: Long,
        val startTimeMs: Long,
        val method: String,
        val url: String,
        val headers: List<HttpHeader>,
        val body: HttpBody?,
    ) : Message

    /**
     * SDK → Host. 응답 바디를 끝까지 받았거나 앱이 응답을 닫았을 때.
     *
     * @property durationMs 요청 시작부터 응답 완료까지
     */
    data class NetworkResponse(
        val id: Long,
        val statusCode: Int,
        val headers: List<HttpHeader>,
        val body: HttpBody?,
        val durationMs: Long,
    ) : Message

    /**
     * SDK → Host. 응답을 받지 못했을 때 (DNS 실패, 타임아웃, 취소 등).
     *
     * @property reason 사람이 읽을 실패 사유
     */
    data class NetworkFailure(val id: Long, val reason: String, val durationMs: Long) : Message

    /** Host → SDK. 지금 화면을 캡처해 달라는 요청. 한 번에 하나만 보낸다. */
    data class LayoutCaptureRequest(val requestId: Long) : Message

    /**
     * SDK → Host. 캡처 결과.
     *
     * @property capturedAtMs 캡처 시각. 기기 시계 기준 epoch 밀리초
     * @property density 화면 밀도. px를 dp로 바꿀 때 쓴다
     * @property windows 아래 창부터 위 창 순서
     * @property notes 사람이 읽을 참고 사항
     */
    data class LayoutCapture(
        val requestId: Long,
        val capturedAtMs: Long,
        val density: Float,
        val windows: List<WindowCapture>,
        val notes: List<String> = emptyList(),
    ) : Message

    /** SDK → Host. 캡처하지 못했을 때. */
    data class LayoutCaptureFailed(val requestId: Long, val reason: String) : Message

    /** 이쪽이 모르는 종류의 메시지. 새 버전의 상대가 하위 호환으로 추가한 것이므로 무시한다. */
    data object Unknown : Message
}

/**
 * HTTP 헤더 하나.
 *
 * @property value 가린 헤더면 고정 문자열이다
 * @property masked SDK가 값을 가렸는지. 원래 값이 그 고정 문자열과 같은 경우와 구분한다
 */
data class HttpHeader(val name: String, val value: String, val masked: Boolean = false)

/**
 * HTTP 바디.
 *
 * @property data 바디의 앞부분. 바디 상한까지만 담는다
 * @property totalSize 원래 크기(바이트). 알 수 없으면 [UNKNOWN_SIZE]
 * @property truncated [data]가 원래 바디보다 짧게 잘렸는지
 */
class HttpBody(val data: ByteArray, val totalSize: Long, val truncated: Boolean) {
    // ByteArray는 내용이 아니라 참조로 비교되므로 data class 대신 직접 구현한다.
    override fun equals(other: Any?): Boolean =
        other is HttpBody && data.contentEquals(other.data) && totalSize == other.totalSize && truncated == other.truncated

    override fun hashCode(): Int = (data.contentHashCode() * 31 + totalSize.hashCode()) * 31 + truncated.hashCode()

    override fun toString(): String = "HttpBody(${data.size}바이트, totalSize=$totalSize, truncated=$truncated)"

    companion object {
        const val UNKNOWN_SIZE: Long = -1
    }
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
