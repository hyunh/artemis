package hyunh.artemis.host.network

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader

/** 목록의 한 행. HTTP 요청 하나와 그 결과다. */
data class NetworkEntry(
    /** Host가 붙인 순번. 받은 순서대로 커지며 목록 안에서 하나뿐이다. */
    val key: Long,
    /** SDK가 붙인 id. 앱 프로세스 안에서만 하나뿐이므로 같은 세션의 응답·실패와 짝짓는 데만 쓴다. */
    val requestId: Long,
    /** 요청 시각. 기기 시계 기준 epoch 밀리초. */
    val startTimeMs: Long,
    val method: String,
    val url: String,
    val requestHeaders: List<HttpHeader>,
    val requestBody: CapturedBody?,
    val outcome: Outcome = Outcome.Pending,
)

sealed interface Outcome {
    /** 응답을 기다리는 중. */
    data object Pending : Outcome

    data class Completed(
        val statusCode: Int,
        val headers: List<HttpHeader>,
        val body: CapturedBody?,
        val durationMs: Long,
    ) : Outcome

    /** 앱이 응답을 받지 못했다. */
    data class Failed(val reason: String, val durationMs: Long) : Outcome

    /** 결과를 받기 전에 세션이 끝났다. 앱에서 요청이 어떻게 됐는지는 알 수 없다. */
    data object Interrupted : Outcome
}

/**
 * 받은 바디.
 *
 * @property data 받은 바이트. Host의 바디 메모리 상한 때문에 버렸으면 `null`
 * @property capturedSize 받았던 바이트 수. 버린 뒤에도 남는다
 * @property totalSize 원래 크기. 알 수 없으면 [HttpBody.UNKNOWN_SIZE]
 * @property truncated SDK가 원래 바디보다 짧게 잘라 보냈는지
 */
class CapturedBody(
    val data: ByteArray?,
    val capturedSize: Int,
    val totalSize: Long,
    val truncated: Boolean,
) {
    val discarded: Boolean get() = data == null

    fun discard(): CapturedBody = CapturedBody(null, capturedSize, totalSize, truncated)

    companion object {
        fun of(body: HttpBody): CapturedBody = CapturedBody(body.data, body.data.size, body.totalSize, body.truncated)
    }
}
