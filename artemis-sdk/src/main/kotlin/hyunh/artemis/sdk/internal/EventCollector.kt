package hyunh.artemis.sdk.internal

import hyunh.artemis.core.Message
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Receives captured events. */
internal fun interface EventSink {
    /** May be called from any thread and does not block. */
    fun offer(event: Message)
}

/**
 * Connects the capture path to the Host session. [current] exists only while a session is connected; without it
 * nothing is captured.
 *
 * A capturer takes [current] once when it starts a unit of work and uses it until the end. Even if the session
 * changes in between, the new session never receives an event missing its beginning. The sink of an ended session
 * discards what it receives.
 *
 * Does not reference OkHttp types, because the server uses this class even in apps without OkHttp.
 */
internal class EventCollector {
    private val sink = AtomicReference<EventSink?>(null)
    private val lastRequestId = AtomicLong()

    val current: EventSink? get() = sink.get()

    fun attach(sink: EventSink) = this.sink.set(sink)

    /** Detaches [sink] only if it is still the current one. */
    fun detach(sink: EventSink) {
        this.sink.compareAndSet(sink, null)
    }

    /** An id unique to each request within the app process. */
    fun newRequestId(): Long = lastRequestId.incrementAndGet()
}
