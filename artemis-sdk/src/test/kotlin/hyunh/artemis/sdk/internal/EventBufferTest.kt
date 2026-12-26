package hyunh.artemis.sdk.internal

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesMessage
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
    fun `NFR-REL-04 over the count limit the oldest unsent requests are dropped first`() {
        val buffer = EventBuffer(maxEvents = 3)
        (1L..5L).forEach { buffer.offer(request(it)) }

        assertEquals(listOf(3L, 4L, 5L), buffer.drain())
    }

    @Test
    fun `NFR-REL-04 over the total body limit only the bodies of old events are stripped and the events remain`() {
        val buffer = EventBuffer(maxBodyBytes = 100)
        buffer.offer(request(1, bodySize = 40))
        buffer.offer(response(2, bodySize = 40))
        buffer.offer(request(3, bodySize = 70))

        val events = generateSequence { buffer.poll() }.toList()
        assertEquals(listOf(true, true, false), events.map { it.body()!!.truncated }, "only the two oldest events lose their bodies")
        assertEquals(listOf(0, 0, 70), events.map { it.body()!!.data.size })
        assertEquals(listOf(40L, 40L, 70L), events.map { it.body()!!.totalSize }, "the original size is kept")

        // Taking events reduces the total, so bodies fit again.
        buffer.offer(request(4, bodySize = 60))
        buffer.offer(response(5, bodySize = 40))
        assertEquals(listOf(60, 40), generateSequence { buffer.poll() }.map { it.body()!!.data.size }.toList())
    }

    @Test
    fun `NFR-REL-04 a single body larger than the total limit is dropped while the event remains`() {
        val buffer = EventBuffer(maxBodyBytes = 10)
        buffer.offer(request(1, bodySize = 11))

        val body = buffer.poll()!!.body()!!
        assertEquals(0, body.data.size)
        assertEquals(11L, body.totalSize)
        assertTrue(body.truncated)
    }

    @Test
    fun `NFR-REL-04 on count overflow the response of an already sent request is kept and an unsent request is dropped with its pair instead`() {
        val buffer = EventBuffer(maxEvents = 2)
        buffer.offer(request(1))
        assertEquals(1L, (buffer.poll() as Message.NetworkRequest).id) // Request 1 went out to the Host.

        buffer.offer(response(1, bodySize = 0))
        buffer.offer(request(2))
        buffer.offer(request(3)) // Exceeds the count.

        // Dropping response 1 would leave request 1 unfinished in the Host. Request 2, not yet sent, is dropped instead.
        assertEquals(listOf(1L, 3L), buffer.drain())
        // The end event of request 2 is not sent to the Host, since its request was dropped.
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
    fun `NFR-REL-04 FR-LAY-01 layout capture replies the Host waits for are kept even on count overflow`() {
        val buffer = EventBuffer(maxEvents = 3)
        buffer.offer(Message.LayoutCaptureFailed(1, "previous capture still running"))
        buffer.offer(layoutCapture(2, screenshotSize = 0))
        (10L..13L).forEach { buffer.offer(response(it, 0)) }

        val kept = generateSequence { buffer.poll() }.toList()
        assertEquals(3, kept.size)
        assertTrue(kept[0] is Message.LayoutCaptureFailed && kept[1] is Message.LayoutCapture, "layout replies remain: $kept")
    }

    @Test
    fun `NFR-REL-04 FR-LAY-10 auto-refresh unchanged replies the Host waits for are kept even on count overflow`() {
        val buffer = EventBuffer(maxEvents = 3)
        buffer.offer(Message.LayoutUnchanged(1))
        (10L..13L).forEach { buffer.offer(response(it, 0)) }

        val kept = generateSequence { buffer.poll() }.toList()
        assertEquals(3, kept.size)
        assertEquals(Message.LayoutUnchanged(1), kept[0], "unchanged reply remains: $kept")
    }

    @Test
    fun `NFR-REL-04 storage replies the Host waits for are kept even on count overflow`() {
        val buffer = EventBuffer(maxEvents = 3)
        buffer.offer(DatabaseMessage.Failed(1, "not readable"))
        buffer.offer(PreferencesMessage.Failed(2, "not readable"))
        (10L..13L).forEach { buffer.offer(response(it, 0)) }

        val kept = generateSequence { buffer.poll() }.toList()
        assertEquals(3, kept.size)
        assertTrue(kept[0] is DatabaseMessage.Failed && kept[1] is PreferencesMessage.Failed, "storage replies remain: $kept")
    }

    @Test
    fun `NFR-REL-04 screenshots count toward the total body size and network bodies are stripped to make room`() {
        val buffer = EventBuffer(maxBodyBytes = 100)
        buffer.offer(request(1, bodySize = 60))
        buffer.offer(layoutCapture(5, screenshotSize = 80))

        val first = buffer.poll()!!
        assertEquals(0, first.body()!!.data.size, "an old body was stripped to make room for the screenshot")
        assertTrue(first.body()!!.truncated)
        val capture = buffer.poll() as Message.LayoutCapture
        assertEquals(80, capture.windows.single().screenshot!!.jpeg.size, "screenshots are not stripped")
    }

    @Test
    fun `FR-CON-07 after closing both remaining and new events are discarded`() {
        val buffer = EventBuffer()
        buffer.offer(request(1))
        buffer.close()
        buffer.offer(request(2))

        assertNull(buffer.poll())
    }

    @Test
    fun `NFR-REL-04 when the receiver falls behind the buffer applies the limits and forwards in order`() = runIsolated {
        val buffer = EventBuffer(maxEvents = 2)
        val out = Channel<Message>()
        val forwarder = launch { buffer.forwardTo(out) }
        buffer.offer(request(1))
        yield() // Event 1 is now being forwarded and waits for the receiver outside the limits.
        (2L..5L).forEach { buffer.offer(request(it)) }

        assertEquals(listOf(1L, 4L, 5L), List(3) { (out.receive() as Message.NetworkRequest).id })

        buffer.offer(request(6))
        assertEquals(6L, (out.receive() as Message.NetworkRequest).id)
        buffer.close()
        forwarder.join()
    }
}
