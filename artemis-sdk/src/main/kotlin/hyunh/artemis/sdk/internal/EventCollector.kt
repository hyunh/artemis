package hyunh.artemis.sdk.internal

import hyunh.artemis.core.Message
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** 수집한 이벤트를 받는 곳. */
internal fun interface EventSink {
    /** 어느 스레드에서 불러도 되고 블록하지 않는다. */
    fun offer(event: Message)
}

/**
 * 수집 경로와 Host 세션을 잇는다. 세션이 연결되어 있는 동안에만 [current]가 있고, 없으면 수집하지 않는다.
 *
 * 수집하는 쪽은 일을 시작할 때 [current]를 한 번 잡아 끝까지 쓴다. 그 사이에 세션이 바뀌어도 새 세션에는
 * 앞부분이 없는 이벤트가 가지 않는다. 끝난 세션의 sink는 받은 것을 버린다.
 *
 * OkHttp 타입을 참조하지 않는다. OkHttp가 없는 앱에서도 서버가 이 클래스를 쓰기 때문이다.
 */
internal class EventCollector {
    private val sink = AtomicReference<EventSink?>(null)
    private val lastRequestId = AtomicLong()

    val current: EventSink? get() = sink.get()

    fun attach(sink: EventSink) = this.sink.set(sink)

    /** [sink]가 아직 지금 것일 때만 뗀다. */
    fun detach(sink: EventSink) {
        this.sink.compareAndSet(sink, null)
    }

    /** 앱 프로세스 안에서 요청마다 하나인 id. */
    fun newRequestId(): Long = lastRequestId.incrementAndGet()
}
