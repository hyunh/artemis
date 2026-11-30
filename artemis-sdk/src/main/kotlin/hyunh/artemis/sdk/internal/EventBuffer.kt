package hyunh.artemis.sdk.internal

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.Message
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel

/**
 * 세션 하나의 전송 대기 이벤트. 개수와 바디 총량에 상한이 있다.
 *
 * 넘칠 때 짝을 깨지 않는다. 요청 이벤트를 이미 보낸 요청의 끝 이벤트(응답·실패)를 버리면 Host에서 그 요청이
 * 끝나지 않은 것으로 남기 때문이다.
 * - 바디 총량을 넘으면 오래된 이벤트의 **바디만** 떼어 낸다. 이벤트는 크기만 남긴 잘린 바디로 남는다
 * - 개수를 넘으면 아직 보내지 않은 가장 오래된 **요청 이벤트**를 버리고, 그 요청의 끝 이벤트도 함께 버린다.
 *   끝 이벤트가 아직 오지 않았으면 올 때 버린다. 큐에 끝 이벤트만 남았으면 그때는 가장 오래된 것을 버린다
 *
 * Host가 느리거나 멈춰 전송이 밀려도 메모리가 계속 늘지 않게 한다. [offer]는 앱의 스레드에서 불리므로
 * 짧은 잠금 안에서 큐에 넣기만 하고 기다리지 않는다. 직렬화와 전송은 [forwardTo]를 돌리는 쪽에서 한다.
 */
internal class EventBuffer(
    private val maxEvents: Int = MAX_EVENTS,
    private val maxBodyBytes: Long = MAX_BODY_BYTES,
) : EventSink {
    private val lock = Any()
    private val queue = ArrayDeque<Message>()
    private var bodyBytes = 0L
    private var closed = false

    /** 요청 이벤트를 버려서, 나중에 오는 끝 이벤트도 버려야 하는 요청 id. */
    private val droppedRequests = LinkedHashSet<Long>()

    /** 큐에 꺼낼 것이 생겼다는 신호. 여러 번 보내도 하나로 합쳐진다. */
    private val signal = Channel<Unit>(Channel.CONFLATED)

    override fun offer(event: Message) {
        synchronized(lock) {
            if (closed) return
            finishedId(event)?.let { if (droppedRequests.remove(it)) return }
            queue.addLast(event)
            bodyBytes += bodySizeOf(event)
            stripBodiesOverLimit()
            while (queue.size > maxEvents) dropOldestRequest()
        }
        signal.trySend(Unit)
    }

    /** 바디 총량이 상한 안에 들 때까지 오래된 이벤트부터 바디를 떼어 낸다. */
    private fun stripBodiesOverLimit() {
        val events = queue.listIterator()
        while (bodyBytes > maxBodyBytes && events.hasNext()) {
            val event = events.next()
            val size = bodySizeOf(event)
            if (size == 0L) continue
            events.set(withoutBody(event))
            bodyBytes -= size
        }
    }

    private fun dropOldestRequest() {
        val index = queue.indexOfFirst { it is Message.NetworkRequest }
        if (index < 0) {
            removeOldest()
            return
        }
        val request = queue.removeAt(index) as Message.NetworkRequest
        bodyBytes -= bodySizeOf(request)
        val finish = queue.indexOfFirst { finishedId(it) == request.id }
        if (finish >= 0) {
            bodyBytes -= bodySizeOf(queue.removeAt(finish))
        } else {
            droppedRequests += request.id
            // 끝 이벤트가 끝내 오지 않는 요청(세션이 먼저 끝남 등)이 쌓이지 않게 오래된 것부터 잊는다.
            if (droppedRequests.size > maxEvents) droppedRequests.remove(droppedRequests.first())
        }
    }

    /** 가장 오래된 이벤트를 꺼낸다. 비어 있으면 `null`. */
    fun poll(): Message? = synchronized(lock) { if (queue.isEmpty()) null else removeOldest() }

    /**
     * 이벤트를 넣은 순서대로 [out]에 보낸다. [close]할 때까지 돌아오지 않는다.
     *
     * [out]이 받을 때까지 기다리는 동안 이벤트는 큐에 남아 상한의 적용을 받는다.
     */
    suspend fun forwardTo(out: SendChannel<Message>) {
        for (unused in signal) {
            while (true) out.send(poll() ?: break)
        }
    }

    /** 남은 이벤트를 버리고, 이후의 [offer]도 버린다. */
    fun close() {
        synchronized(lock) {
            closed = true
            queue.clear()
            droppedRequests.clear()
            bodyBytes = 0
        }
        signal.close()
    }

    private fun removeOldest(): Message = queue.removeFirst().also { bodyBytes -= bodySizeOf(it) }

    private fun finishedId(event: Message): Long? = when (event) {
        is Message.NetworkResponse -> event.id
        is Message.NetworkFailure -> event.id
        else -> null
    }

    /** 바디를 떼어 낸 이벤트. 원래 크기는 남기고 잘렸다고 표시한다. */
    private fun withoutBody(event: Message): Message {
        fun HttpBody.stripped() = HttpBody(ByteArray(0), totalSize, truncated = true)
        return when (event) {
            is Message.NetworkRequest -> event.copy(body = event.body?.stripped())
            is Message.NetworkResponse -> event.copy(body = event.body?.stripped())
            else -> event
        }
    }

    private fun bodySizeOf(event: Message): Long = when (event) {
        is Message.NetworkRequest -> event.body?.data?.size
        is Message.NetworkResponse -> event.body?.data?.size
        else -> null
    }?.toLong() ?: 0L

    companion object {
        // 둘 다 실측 전의 잠정값이다.
        const val MAX_EVENTS = 1_000
        const val MAX_BODY_BYTES: Long = 16L * 1024 * 1024
    }
}
