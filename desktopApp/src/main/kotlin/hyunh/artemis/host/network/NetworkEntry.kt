package hyunh.artemis.host.network

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader

/** One row of the list: one HTTP request and its outcome. */
data class NetworkEntry(
    /** Sequence number assigned by the Host. Increases in order received and is unique within the list. */
    val key: Long,
    /**
     * Id assigned by the SDK. Unique only within the app process, so used only to pair responses and failures in the
     * same session.
     */
    val requestId: Long,
    /** Request time, in epoch milliseconds by the device clock. */
    val startTimeMs: Long,
    val method: String,
    val url: String,
    val requestHeaders: List<HttpHeader>,
    val requestBody: CapturedBody?,
    val outcome: Outcome = Outcome.Pending,
)

sealed interface Outcome {
    /** Waiting for the response. */
    data object Pending : Outcome

    data class Completed(
        val statusCode: Int,
        val headers: List<HttpHeader>,
        val body: CapturedBody?,
        val durationMs: Long,
    ) : Outcome

    /** The app did not receive a response. */
    data class Failed(val reason: String, val durationMs: Long) : Outcome

    /** The session ended before the outcome arrived. What happened to the request in the app is unknown. */
    data object Interrupted : Outcome
}

/**
 * A received body.
 *
 * @property data the received bytes. `null` if discarded because of the Host's body memory limit
 * @property capturedSize the number of bytes received. Kept after discarding
 * @property totalSize the original size. [HttpBody.UNKNOWN_SIZE] if unknown
 * @property truncated whether the SDK sent it cut shorter than the original body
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
