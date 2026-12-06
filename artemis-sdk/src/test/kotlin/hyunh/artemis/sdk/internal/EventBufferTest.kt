package hyunh.artemis.sdk.internal

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.Message
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.WindowCapture
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
            is Message.NetworkFailure -> it.id
            else -> error("$it")
        }
    }.toList()

    private fun Message.body(): HttpBody? = when (this) {
        is Message.NetworkRequest -> body
        is Message.NetworkResponse -> body
        else -> null
    }

    @Test
    fun `NFR-REL-04 개수 상한을 넘으면 아직 보내지 않은 오래된 요청부터 버린다`() {
        val buffer = EventBuffer(maxEvents = 3)
        (1L..5L).forEach { buffer.offer(request(it)) }

        assertEquals(listOf(3L, 4L, 5L), buffer.drain())
    }

    @Test
    fun `NFR-REL-04 바디 총량 상한을 넘으면 오래된 이벤트의 바디만 떼어 내고 이벤트는 남긴다`() {
        val buffer = EventBuffer(maxBodyBytes = 100)
        buffer.offer(request(1, bodySize = 40))
        buffer.offer(response(2, bodySize = 40))
        buffer.offer(request(3, bodySize = 70))

        val events = generateSequence { buffer.poll() }.toList()
        assertEquals(listOf(true, true, false), events.map { it.body()!!.truncated }, "오래된 두 이벤트의 바디만 뗀다")
        assertEquals(listOf(0, 0, 70), events.map { it.body()!!.data.size })
        assertEquals(listOf(40L, 40L, 70L), events.map { it.body()!!.totalSize }, "원래 크기는 남긴다")

        // 꺼낸 만큼 총량이 줄어 다시 담긴다.
        buffer.offer(request(4, bodySize = 60))
        buffer.offer(response(5, bodySize = 40))
        assertEquals(listOf(60, 40), generateSequence { buffer.poll() }.map { it.body()!!.data.size }.toList())
    }

    @Test
    fun `NFR-REL-04 바디 하나가 총량 상한보다 크면 바디만 버리고 이벤트는 남긴다`() {
        val buffer = EventBuffer(maxBodyBytes = 10)
        buffer.offer(request(1, bodySize = 11))

        val body = buffer.poll()!!.body()!!
        assertEquals(0, body.data.size)
        assertEquals(11L, body.totalSize)
        assertTrue(body.truncated)
    }

    @Test
    fun `NFR-REL-04 개수가 넘쳐도 이미 보낸 요청의 응답은 버리지 않고 대신 보내지 않은 요청을 짝째 버린다`() {
        val buffer = EventBuffer(maxEvents = 2)
        buffer.offer(request(1))
        assertEquals(1L, (buffer.poll() as Message.NetworkRequest).id) // 1번 요청은 Host로 나갔다.

        buffer.offer(response(1, bodySize = 0))
        buffer.offer(request(2))
        buffer.offer(request(3)) // 개수를 넘는다.

        // 1번의 응답을 버리면 Host에서 1번이 끝나지 않은 채 남는다. 아직 나가지 않은 2번을 버린다.
        assertEquals(listOf(1L, 3L), buffer.drain())
        // 2번의 끝 이벤트는 요청이 버려졌으므로 Host로 보내지 않는다.
        buffer.offer(Message.NetworkFailure(2, "timeout", 0))
        buffer.offer(response(3, bodySize = 0))
        assertEquals(listOf(3L), buffer.drain())
    }

    private fun layoutCapture(requestId: Long, screenshotSize: Int) = Message.LayoutCapture(
        requestId, 0, 1f,
        listOf(WindowCapture("Main", Rect(0, 0, 10, 10), Screenshot(ByteArray(screenshotSize), 10, 10, 1f), emptyList())),
        emptyList(),
    )

    @Test
    fun `NFR-REL-04 FR-LAY-01 개수가 넘쳐도 Host가 기다리는 레이아웃 캡처 응답은 버리지 않는다`() {
        val buffer = EventBuffer(maxEvents = 3)
        buffer.offer(Message.LayoutCaptureFailed(1, "이전 캡처가 아직 끝나지 않았다"))
        buffer.offer(layoutCapture(2, screenshotSize = 0))
        (10L..13L).forEach { buffer.offer(response(it, 0)) }

        val kept = generateSequence { buffer.poll() }.toList()
        assertEquals(3, kept.size)
        assertTrue(kept[0] is Message.LayoutCaptureFailed && kept[1] is Message.LayoutCapture, "레이아웃 응답이 남는다: $kept")
    }

    @Test
    fun `NFR-REL-04 스크린샷도 바디 총량에 들어가 그만큼 네트워크 바디를 떼어 낸다`() {
        val buffer = EventBuffer(maxBodyBytes = 100)
        buffer.offer(request(1, bodySize = 60))
        buffer.offer(layoutCapture(5, screenshotSize = 80))

        val first = buffer.poll()!!
        assertEquals(0, first.body()!!.data.size, "스크린샷 자리를 만들려고 오래된 바디를 뗐다")
        assertTrue(first.body()!!.truncated)
        val capture = buffer.poll() as Message.LayoutCapture
        assertEquals(80, capture.windows.single().screenshot!!.jpeg.size, "스크린샷은 떼지 않는다")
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
