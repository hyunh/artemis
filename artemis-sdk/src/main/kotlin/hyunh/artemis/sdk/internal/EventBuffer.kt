package hyunh.artemis.sdk.internal

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.Message
import hyunh.artemis.core.Reply
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel

/**
 * Events of one session waiting to be sent. Both the count and the total body size are bounded.
 *
 * Overflow never breaks pairs: dropping the end event (response or failure) of a request whose request event was
 * already sent would leave that request unfinished in the Host.
 * - Over the total body size, **only the bodies** of old events are stripped. The events remain, with a truncated body
 *   that keeps only the size
 * - Over the count, the oldest unsent **request event** is dropped along with that request's end event. If the end
 *   event has not arrived yet, it is dropped when it arrives. If only end events are left in the queue, the oldest one
 *   is dropped then
 * - **Layout capture replies are never dropped**, nor replies to Composition tree recording requests or any other
 *   [Reply] (auto-refresh "unchanged" replies, storage replies). The Host is waiting for them, and requests are
 *   answered one at a time, so there are only a few in the queue. Screenshot and reply sizes count toward the total
 *   body size but are not stripped; network bodies are stripped instead to make room
 *
 * Keeps memory from growing without bound even when the Host is slow or stalled and sending falls behind. [offer] is
 * called on app threads, so it only enqueues under a short lock and never waits. Serialization and sending happen on
 * the side running [forwardTo].
 */
internal class EventBuffer(
    private val maxEvents: Int = MAX_EVENTS,
    private val maxBodyBytes: Long = MAX_BODY_BYTES,
) : EventSink {
    private val lock = Any()
    private val queue = ArrayDeque<Message>()
    private var bodyBytes = 0L
    private var closed = false

    /** Ids of requests whose request event was dropped, so their later end events must be dropped too. */
    private val droppedRequests = LinkedHashSet<Long>()

    /** Signal that the queue has something to take. Multiple sends merge into one. */
    private val signal = Channel<Unit>(Channel.CONFLATED)

    override fun offer(event: Message) {
        synchronized(lock) {
            if (closed) return
            finishedId(event)?.let { if (droppedRequests.remove(it)) return }
            queue.addLast(event)
            bodyBytes += bodySizeOf(event)
            stripBodiesOverLimit()
            while (queue.size > maxEvents && queue.any { !isProtectedReply(it) }) dropOldestRequest()
        }
        signal.trySend(Unit)
    }

    /** Strips bodies from the oldest events until the total fits the limit. Screenshots in layout replies are kept. */
    private fun stripBodiesOverLimit() {
        val events = queue.listIterator()
        while (bodyBytes > maxBodyBytes && events.hasNext()) {
            val event = events.next()
            if (isProtectedReply(event)) continue
            val size = bodySizeOf(event)
            if (size == 0L) continue
            events.set(withoutBody(event))
            bodyBytes -= size
        }
    }

    private fun dropOldestRequest() {
        val index = queue.indexOfFirst { it is Message.NetworkRequest }
        if (index < 0) {
            // Layout replies stay. If nothing else can be dropped, the limit is briefly exceeded (by one or two at most).
            val oldest = queue.indexOfFirst { !isProtectedReply(it) }
            if (oldest >= 0) bodyBytes -= bodySizeOf(queue.removeAt(oldest))
            return
        }
        val request = queue.removeAt(index) as Message.NetworkRequest
        bodyBytes -= bodySizeOf(request)
        val finish = queue.indexOfFirst { finishedId(it) == request.id }
        if (finish >= 0) {
            bodyBytes -= bodySizeOf(queue.removeAt(finish))
        } else {
            droppedRequests += request.id
            // Forget the oldest first so requests whose end event never comes (the session ended first, etc.) do not pile up.
            if (droppedRequests.size > maxEvents) droppedRequests.remove(droppedRequests.first())
        }
    }

    /** Takes the oldest event. `null` if empty. */
    fun poll(): Message? = synchronized(lock) { if (queue.isEmpty()) null else removeOldest() }

    /**
     * Sends events to [out] in the order they were offered. Does not return until [close].
     *
     * While waiting for [out] to receive, events stay in the queue and remain subject to the limits.
     */
    suspend fun forwardTo(out: SendChannel<Message>) {
        for (unused in signal) {
            while (true) out.send(poll() ?: break)
        }
    }

    /** Discards remaining events, and discards later [offer]s too. */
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

    /** The event with its body stripped. Keeps the original size and marks it truncated. */
    private fun withoutBody(event: Message): Message {
        fun HttpBody.stripped() = HttpBody(ByteArray(0), totalSize, truncated = true)
        return when (event) {
            is Message.NetworkRequest -> event.copy(body = event.body?.stripped())
            is Message.NetworkResponse -> event.copy(body = event.body?.stripped())
            else -> event
        }
    }

    private fun isProtectedReply(event: Message) =
        event is Message.LayoutCapture || event is Message.LayoutCaptureFailed || event is Message.CompositionRecordingState ||
            event is Reply

    /** Size of the large data an event carries: network bodies and layout capture screenshots. */
    private fun bodySizeOf(event: Message): Long = when (event) {
        is Message.NetworkRequest -> event.body?.data?.size?.toLong()
        is Message.NetworkResponse -> event.body?.data?.size?.toLong()
        is Message.LayoutCapture -> event.windows.sumOf { it.screenshot?.jpeg?.size?.toLong() ?: 0L }
        is Reply -> event.sizeBytes
        else -> null
    } ?: 0L

    companion object {
        // Both are final values (confirmed 2026-12-07), after a burst of 10,000 requests on a real device completed
        // without failures.
        const val MAX_EVENTS = 1_000
        const val MAX_BODY_BYTES: Long = 16L * 1024 * 1024
    }
}
