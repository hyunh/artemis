package hyunh.artemis.host.layout

import hyunh.artemis.core.Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CaptureRequestsTest {
    private val sent = mutableListOf<Message>()
    private val send: (Message) -> Boolean = { sent += it; true }

    @Test
    fun `FR-LAY-01 sending a request and receiving a capture with the same requestId finishes it`() {
        val requests = CaptureRequests()
        val id = requests.start(send)!!
        assertEquals(listOf<Message>(Message.LayoutCaptureRequest(id)), sent)
        assertEquals(CaptureStatus.Pending(id), requests.status)

        assertNull(requests.receive(capture(id + 100)), "a reply to another request is dropped")
        assertNull(requests.receive(Message.LayoutCaptureFailed(id + 100, "other")))
        assertEquals(CaptureStatus.Pending(id), requests.status)

        val capture = capture(id)
        assertEquals(capture, requests.receive(capture))
        assertEquals(CaptureStatus.Idle, requests.status)
    }

    @Test
    fun `FR-LAY-01 sends one at a time with a new id per request`() {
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
    fun `FR-LAY-01 fails on timeout and drops a late reply`() {
        val requests = CaptureRequests()
        val id = requests.start(send)!!
        requests.timedOut(id + 1)
        assertEquals(CaptureStatus.Pending(id), requests.status, "a timeout for another request is ignored")

        requests.timedOut(id)
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), requests.status)
        assertNull(requests.receive(capture(id)))
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), requests.status)

        // After a failure, a new request can be made.
        val next = requests.start(send)!!
        assertEquals(CaptureStatus.Pending(next), requests.status)
    }

    @Test
    fun `FR-LAY-01 fails with the reason when the app replies it could not capture`() {
        val requests = CaptureRequests()
        val id = requests.start(send)!!
        assertNull(requests.receive(Message.LayoutCaptureFailed(id, "no window")))
        assertEquals(CaptureStatus.Failed(CaptureFailure.Rejected("no window")), requests.status)
    }

    @Test
    fun `FR-LAY-01 fails without sending when not connected`() {
        val requests = CaptureRequests()
        assertNull(requests.start { false })
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), requests.status)
    }

    @Test
    fun `FR-LAY-01 fails right away when the session ends while waiting`() {
        val requests = CaptureRequests()
        requests.sessionEnded()
        assertEquals(CaptureStatus.Idle, requests.status, "unchanged when no request is pending")

        val id = requests.start(send)!!
        requests.sessionEnded()
        assertEquals(CaptureStatus.Failed(CaptureFailure.Disconnected), requests.status)
        assertNull(requests.receive(capture(id)))
    }
}
