package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Message
import hyunh.artemis.core.Rect
import hyunh.artemis.core.WindowCapture
import hyunh.artemis.sdk.internal.EventSink
import hyunh.artemis.sdk.internal.RecordingLog
import hyunh.artemis.sdk.internal.runIsolated
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class LayoutRequestsTest {
    private val sent = Channel<Message>(Channel.UNLIMITED)
    private val sink = EventSink { sent.trySend(it) }
    private val log = RecordingLog()
    private val window = WindowCapture("MainActivity", Rect(0, 0, 10, 10), null, emptyList())

    @Test
    fun `FR-LAY-01 the result is sent with the request id and capture time`() = runIsolated {
        val requests = LayoutRequests({ CapturedLayout(2.75f, listOf(window), listOf("note")) }, sink, log, clock = { 1234L })
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(7))

        assertEquals(Message.LayoutCapture(7, 1234L, 2.75f, listOf(window), listOf("note")), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 the next request is accepted after a capture finishes`() = runIsolated {
        var count = 0
        val requests = LayoutRequests({ CapturedLayout(1f, listOf(window.copy(title = "${++count}"))) }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))
        assertEquals("1", (sent.receive() as Message.LayoutCapture).windows.single().title)
        requests.submit(Message.LayoutCaptureRequest(2))
        val second = sent.receive() as Message.LayoutCapture
        assertEquals(2, second.requestId)
        assertEquals("2", second.windows.single().title)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 a request arriving mid-capture is answered with a failure right away instead of waiting`() = runIsolated {
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val requests = LayoutRequests({
            started.complete(Unit)
            release.await()
            CapturedLayout(1f, listOf(window))
        }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))
        started.await()
        requests.submit(Message.LayoutCaptureRequest(2))

        assertEquals(Message.LayoutCaptureFailed(2, LayoutRequests.BUSY), sent.receive())
        release.complete(Unit)
        assertEquals(1, (sent.receive() as Message.LayoutCapture).requestId)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-SDK-03 with layout capture off the screen is not read and the reply says disabled and turning it back on captures again`() = runIsolated {
        var enabled = false
        var captures = 0
        val requests = LayoutRequests({ captures++; CapturedLayout(1f, listOf(window)) }, sink, log, enabled = { enabled })
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))
        assertEquals(Message.LayoutCaptureFailed(1, LayoutRequests.DISABLED), sent.receive())
        assertEquals(0, captures)

        enabled = true
        requests.submit(Message.LayoutCaptureRequest(2))
        assertEquals(2, (sent.receive() as Message.LayoutCapture).requestId)
        assertEquals(1, captures)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 messages other than layout requests are ignored`() = runIsolated {
        val requests = LayoutRequests({ error("must not be called") }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.Ping(1))
        requests.submit(Message.Unknown)

        assertTrue(sent.tryReceive().isFailure)
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-REL-01 capture exceptions do not escape and become failures carrying the reason`() = runIsolated {
        val failures = ArrayDeque<Throwable>(
            listOf(LayoutCaptureException("no visible window"), IllegalStateException("broken"), OutOfMemoryError()),
        )
        val requests = LayoutRequests({ throw failures.removeFirst() }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))
        assertEquals(Message.LayoutCaptureFailed(1, "no visible window"), sent.receive())
        requests.submit(Message.LayoutCaptureRequest(2))
        assertEquals(Message.LayoutCaptureFailed(2, "IllegalStateException: broken"), sent.receive())
        requests.submit(Message.LayoutCaptureRequest(3))
        assertEquals(Message.LayoutCaptureFailed(3, "OutOfMemoryError"), sent.receive())

        // Requests keep being accepted after a failure.
        assertTrue(worker.isActive)
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-REL-01 a timeout leaking out of the capture does not stop processing and is answered with a failure`() = runIsolated {
        val requests = LayoutRequests({ withTimeout(1.milliseconds) { awaitCancellation() } }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))

        assertIs<Message.LayoutCaptureFailed>(sent.receive())
        requests.submit(Message.LayoutCaptureRequest(2))
        assertEquals(2, (sent.receive() as Message.LayoutCaptureFailed).requestId)
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-PERF-04 a capture that does not finish in time is answered with a failure`() = runIsolated {
        val requests = LayoutRequests({ awaitCancellation() }, sink, log, timeout = 50.milliseconds)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))

        val failed = sent.receive() as Message.LayoutCaptureFailed
        assertEquals(1, failed.requestId)
        assertTrue("시간" in failed.reason || "초" in failed.reason, failed.reason)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 when the session ends and is cancelled the ongoing capture stops and sends no result`() = runIsolated {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val requests = LayoutRequests({
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))
        started.await()
        worker.cancelAndJoin()

        assertTrue(stopped.isCompleted)
        assertTrue(sent.tryReceive().isFailure)
    }
}
