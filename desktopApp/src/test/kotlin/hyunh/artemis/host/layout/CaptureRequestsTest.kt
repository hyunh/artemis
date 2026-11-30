package hyunh.artemis.host.layout

import hyunh.artemis.core.Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CaptureRequestsTest {
    private val sent = mutableListOf<Message>()
    private val send: (Message) -> Boolean = { sent += it; true }

    @Test
    fun `FR-LAY-01 요청을 보내고 같은 requestId의 캡처를 받으면 끝난다`() {
        val requests = CaptureRequests()
        val id = requests.start(send)!!
        assertEquals(listOf<Message>(Message.LayoutCaptureRequest(id)), sent)
        assertEquals(CaptureStatus.Pending(id), requests.status)

        assertNull(requests.receive(capture(id + 100)), "다른 요청의 응답은 버린다")
        assertNull(requests.receive(Message.LayoutCaptureFailed(id + 100, "other")))
        assertEquals(CaptureStatus.Pending(id), requests.status)

        val capture = capture(id)
        assertEquals(capture, requests.receive(capture))
        assertEquals(CaptureStatus.Idle, requests.status)
    }

    @Test
    fun `FR-LAY-01 한 번에 하나만 보내고 요청마다 새 id를 쓴다`() {
        val requests = CaptureRequests()
        val first = requests.start(send)!!
        assertNull(requests.start(send))
        assertEquals(1, sent.size)

        requests.receive(capture(first))
        val second = requests.start(send)!!
        assertEquals(listOf<Message>(Message.LayoutCaptureRequest(first), Message.LayoutCaptureRequest(second)), sent)
        assertEquals(true, second != first)
    }

    @Test
    fun `FR-LAY-01 시간이 다 되면 실패하고 늦게 온 응답은 버린다`() {
        val requests = CaptureRequests()
        val id = requests.start(send)!!
        requests.timedOut(id + 1)
        assertEquals(CaptureStatus.Pending(id), requests.status, "다른 요청의 시간 초과는 무시한다")

        requests.timedOut(id)
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), requests.status)
        assertNull(requests.receive(capture(id)))
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), requests.status)

        // 실패 뒤에는 다시 요청할 수 있다.
        val next = requests.start(send)!!
        assertEquals(CaptureStatus.Pending(next), requests.status)
    }

    @Test
    fun `FR-LAY-01 앱이 캡처하지 못했다고 답하면 그 이유로 실패한다`() {
        val requests = CaptureRequests()
        val id = requests.start(send)!!
        assertNull(requests.receive(Message.LayoutCaptureFailed(id, "창이 없습니다")))
        assertEquals(CaptureStatus.Failed(CaptureFailure.Rejected("창이 없습니다")), requests.status)
    }

    @Test
    fun `FR-LAY-01 연결되지 않았으면 보내지 못하고 실패한다`() {
        val requests = CaptureRequests()
        assertNull(requests.start { false })
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), requests.status)
    }

    @Test
    fun `FR-LAY-01 기다리는 중에 세션이 끝나면 곧바로 실패한다`() {
        val requests = CaptureRequests()
        requests.sessionEnded()
        assertEquals(CaptureStatus.Idle, requests.status, "기다리는 요청이 없으면 그대로다")

        val id = requests.start(send)!!
        requests.sessionEnded()
        assertEquals(CaptureStatus.Failed(CaptureFailure.Disconnected), requests.status)
        assertNull(requests.receive(capture(id)))
    }
}
