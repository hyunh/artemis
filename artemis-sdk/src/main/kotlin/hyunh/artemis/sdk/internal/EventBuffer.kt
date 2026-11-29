package hyunh.artemis.sdk.internal

import hyunh.artemis.core.Message
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel

/**
 * 세션 하나의 전송 대기 이벤트. 개수와 바디 총량에 상한이 있고, 넘으면 오래된 것부터 버린다.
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

    /** 큐에 꺼낼 것이 생겼다는 신호. 여러 번 보내도 하나로 합쳐진다. */
    private val signal = Channel<Unit>(Channel.CONFLATED)

    override fun offer(event: Message) {
        synchronized(lock) {
            if (closed) return
            queue.addLast(event)
            bodyBytes += bodySizeOf(event)
            while (queue.size > maxEvents || bodyBytes > maxBodyBytes) removeOldest()
        }
        signal.trySend(Unit)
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
            bodyBytes = 0
        }
        signal.close()
    }

    private fun removeOldest(): Message = queue.removeFirst().also { bodyBytes -= bodySizeOf(it) }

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
