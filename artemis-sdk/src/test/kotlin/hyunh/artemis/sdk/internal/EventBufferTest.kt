package hyunh.artemis.sdk.internal

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.Message
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EventBufferTest {
    private fun request(id: Long, bodySize: Int = 0) = Message.NetworkRequest(
        id, 0, "GET", "http://x", emptyList(), HttpBody(ByteArray(bodySize), bodySize.toLong(), false),
    )

    private fun response(id: Long, bodySize: Int) =
        Message.NetworkResponse(id, 200, emptyList(), HttpBody(ByteArray(bodySize), bodySize.toLong(), false), 0)

    private fun EventBuffer.drain(): List<Long> = generateSequence { poll() }.map {
        when (it) {
            is Message.NetworkRequest -> it.id
            is Message.NetworkResponse -> it.id
            else -> error("$it")
        }
    }.toList()

    @Test
    fun `NFR-REL-04 개수 상한을 넘으면 오래된 것부터 버린다`() {
        val buffer = EventBuffer(maxEvents = 3)
        (1L..5L).forEach { buffer.offer(request(it)) }

        assertEquals(listOf(3L, 4L, 5L), buffer.drain())
    }

    @Test
    fun `NFR-REL-04 바디 총량 상한을 넘으면 개수에 여유가 있어도 오래된 것부터 버린다`() {
        val buffer = EventBuffer(maxBodyBytes = 100)
        buffer.offer(request(1, bodySize = 40))
        buffer.offer(response(2, bodySize = 40))
        buffer.offer(request(3, bodySize = 70))

        assertEquals(listOf(3L), buffer.drain())

        // 꺼낸 만큼 총량이 줄어 다시 담긴다.
        buffer.offer(request(4, bodySize = 60))
        buffer.offer(response(5, bodySize = 40))
        assertEquals(listOf(4L, 5L), buffer.drain())
    }

    @Test
    fun `NFR-REL-04 바디 하나가 총량 상한보다 크면 남지 않는다`() {
        val buffer = EventBuffer(maxBodyBytes = 10)
        buffer.offer(request(1, bodySize = 11))

        assertNull(buffer.poll())
    }

    @Test
    fun `FR-CON-07 닫은 뒤에는 남은 이벤트와 새 이벤트를 모두 버린다`() {
        val buffer = EventBuffer()
        buffer.offer(request(1))
        buffer.close()
        buffer.offer(request(2))

        assertNull(buffer.poll())
    }

    @Test
    fun `NFR-REL-04 받는 쪽이 밀리면 버퍼에서 상한을 적용하고 순서대로 넘긴다`() = runIsolated {
        val buffer = EventBuffer(maxEvents = 2)
        val out = Channel<Message>()
        val forwarder = launch { buffer.forwardTo(out) }
        buffer.offer(request(1))
        yield() // 1번은 넘기는 중이 되어 상한 밖에서 받는 쪽을 기다린다.
        (2L..5L).forEach { buffer.offer(request(it)) }

        assertEquals(listOf(1L, 4L, 5L), List(3) { (out.receive() as Message.NetworkRequest).id })

        buffer.offer(request(6))
        assertEquals(6L, (out.receive() as Message.NetworkRequest).id)
        buffer.close()
        forwarder.join()
    }
}
