package hyunh.artemis.host.network

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Message

fun body(text: String, totalSize: Long? = null, truncated: Boolean = false): HttpBody {
    val data = text.encodeToByteArray()
    return HttpBody(data, totalSize ?: data.size.toLong(), truncated)
}

fun request(
    id: Long,
    method: String = "GET",
    url: String = "https://api.example.com/items/$id",
    headers: List<HttpHeader> = emptyList(),
    body: HttpBody? = null,
) = Message.NetworkRequest(id, startTimeMs = 1_000 + id, method, url, headers, body)

fun response(
    id: Long,
    statusCode: Int = 200,
    headers: List<HttpHeader> = emptyList(),
    body: HttpBody? = null,
    durationMs: Long = 42,
) = Message.NetworkResponse(id, statusCode, headers, body, durationMs)

fun failure(id: Long, reason: String = "SocketTimeoutException: timeout", durationMs: Long = 10_000) =
    Message.NetworkFailure(id, reason, durationMs)
