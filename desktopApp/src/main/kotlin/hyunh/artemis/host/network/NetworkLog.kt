package hyunh.artemis.host.network

import hyunh.artemis.core.Message
import java.util.TreeSet

/** 목록에 남기는 행 수의 상한. */
const val MAX_ENTRIES = 10_000

/** 목록 전체가 들고 있는 바디 바이트의 상한(잠정). */
const val MAX_TOTAL_BODY_BYTES = 256L * 1024 * 1024

/**
 * 네트워크 이벤트를 행으로 짝지어 메모리에만 보관한다. 디스크에는 아무것도 쓰지 않는다.
 *
 * - 행이 [maxEntries]를 넘으면 오래된 행부터 버린다
 * - 바디 합계가 [maxBodyBytes]를 넘으면 오래된 행의 바디만 버리고 행과 헤더는 남긴다
 * - 짝짓기는 같은 세션 안에서만 한다
 * - 다른 기기나 다른 앱에 연결되면 이전 앱의 행을 비운다. 같은 패키지라도 사용자 공간이 다르면 다른 앱이다.
 *   같은 앱에 다시 연결되면 남긴다
 *
 * 스레드에 안전하지 않다. 한 코루틴에서만 다룬다.
 */
class NetworkLog(
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxBodyBytes: Long = MAX_TOTAL_BODY_BYTES,
) {
    private data class Source(val serial: String, val packageName: String, val userId: Int)

    /** 순번 → 행. 넣은 순서를 유지하며, 행을 갱신해도 자리는 바뀌지 않는다. */
    private val entries = LinkedHashMap<Long, NetworkEntry>()

    /** 지금 세션에서 결과를 기다리는 요청: SDK의 id → 순번. */
    private val pending = HashMap<Long, Long>()

    /** 버리지 않은 바디를 가진 행의 순번. 앞이 오래된 것이다. */
    private val withBody = TreeSet<Long>()
    private var bodyBytes = 0L
    private var nextKey = 1L
    private var source: Source? = null

    /** 지금 목록의 복사본. 받은 순서다. */
    fun snapshot(): List<NetworkEntry> = ArrayList(entries.values)

    fun sessionStarted(serial: String, packageName: String, userId: Int = 0) {
        interruptPending()
        val next = Source(serial, packageName, userId)
        if (source != null && source != next) clear()
        source = next
    }

    fun sessionEnded() = interruptPending()

    /** 네트워크 이벤트가 아닌 메시지와, 짝이 되는 요청이 없는 응답·실패는 버린다. */
    fun receive(message: Message) {
        when (message) {
            is Message.NetworkRequest -> add(message)
            is Message.NetworkResponse -> finish(message.id) {
                Outcome.Completed(
                    statusCode = message.statusCode,
                    headers = message.headers,
                    body = message.body?.let(CapturedBody::of),
                    durationMs = message.durationMs,
                )
            }
            is Message.NetworkFailure -> finish(message.id) { Outcome.Failed(message.reason, message.durationMs) }
            else -> Unit
        }
    }

    fun clear() {
        entries.clear()
        pending.clear()
        withBody.clear()
        bodyBytes = 0
    }

    private fun add(request: Message.NetworkRequest) {
        // 같은 id가 또 오면 앞의 요청은 더는 짝지을 수 없다.
        pending.remove(request.id)?.let(::interrupt)
        val entry = NetworkEntry(
            key = nextKey++,
            requestId = request.id,
            startTimeMs = request.startTimeMs,
            method = request.method,
            url = request.url,
            requestHeaders = request.headers,
            requestBody = request.body?.let(CapturedBody::of),
        )
        entries[entry.key] = entry
        pending[request.id] = entry.key
        account(entry.key, entry.requestBody)
        while (entries.size > maxEntries) removeOldest()
        trimBodies()
    }

    private inline fun finish(requestId: Long, outcome: () -> Outcome) {
        val key = pending.remove(requestId) ?: return
        val entry = entries[key] ?: return
        val result = outcome()
        entries[key] = entry.copy(outcome = result)
        account(key, (result as? Outcome.Completed)?.body)
        trimBodies()
    }

    private fun interruptPending() {
        pending.values.forEach(::interrupt)
        pending.clear()
    }

    private fun interrupt(key: Long) {
        entries[key]?.let { entries[key] = it.copy(outcome = Outcome.Interrupted) }
    }

    private fun removeOldest() {
        val iterator = entries.values.iterator()
        val oldest = iterator.next()
        iterator.remove()
        pending.remove(oldest.requestId, oldest.key)
        withBody.remove(oldest.key)
        bodyBytes -= oldest.heldBodyBytes()
    }

    private fun account(key: Long, body: CapturedBody?) {
        val size = body?.data?.size ?: 0
        if (size == 0) return
        bodyBytes += size
        withBody.add(key)
    }

    private fun trimBodies() {
        while (bodyBytes > maxBodyBytes) {
            val key = withBody.pollFirst() ?: return
            val entry = entries[key] ?: continue
            bodyBytes -= entry.heldBodyBytes()
            val outcome = entry.outcome
            entries[key] = entry.copy(
                requestBody = entry.requestBody?.discard(),
                outcome = if (outcome is Outcome.Completed) outcome.copy(body = outcome.body?.discard()) else outcome,
            )
        }
    }

    private fun NetworkEntry.heldBodyBytes(): Long =
        (requestBody?.data?.size ?: 0).toLong() + ((outcome as? Outcome.Completed)?.body?.data?.size ?: 0)
}
