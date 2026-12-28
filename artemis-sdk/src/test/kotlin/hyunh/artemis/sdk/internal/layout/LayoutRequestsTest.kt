package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.LiveOptions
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
import kotlinx.coroutines.yield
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

        assertEquals(Message.LayoutCapture(7, 1234L, 2.75f, listOf(window), listOf("note"), composition = CompositionStatus.Off), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-12 the device settings read with the screen go out with the capture`() = runIsolated {
        val settings = DeviceSettings(1.3f, null, 1080, 2340, 384, 832, 384, 450, 420, true, "ko-KR", false, null, null, null)
        val requests = LayoutRequests({ CapturedLayout(2.8125f, listOf(window), settings = settings) }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(7))

        assertEquals(settings, assertIs<Message.LayoutCapture>(sent.receive()).settings)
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
        assertTrue("seconds" in failed.reason, failed.reason)
        worker.cancelAndJoin()
    }

    private fun liveRequest(id: Long, afterFrame: Long, scale: Float = 0.5f) =
        Message.LayoutCaptureRequest(id, LiveOptions(afterFrame, maxWaitMs = 1_000, screenshotScale = scale))

    @Test
    fun `FR-LAY-10 an auto-refresh request captures once the screen changes and carries the new frame and scale`() = runIsolated {
        val changed = CompletableDeferred<Long>()
        val seen = mutableListOf<CaptureOptions>()
        val requests = LayoutRequests(
            { options -> seen += options; CapturedLayout(1f, listOf(window)) },
            sink, log, watcher = { options -> assertEquals(5, options.afterFrame); changed.await() },
        )
        val worker = launch { requests.run() }

        requests.submit(liveRequest(1, afterFrame = 5, scale = 0.5f))
        assertTrue(sent.tryReceive().isFailure, "nothing is sent until the screen changes")
        changed.complete(9)

        val capture = sent.receive() as Message.LayoutCapture
        assertEquals(1, capture.requestId)
        assertEquals(9, capture.frame)
        assertEquals(listOf(CaptureOptions(0.5f, live = true)), seen)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-10 an auto-refresh request on a screen that does not change is answered unchanged without capturing`() = runIsolated {
        val requests = LayoutRequests({ error("must not capture") }, sink, log, watcher = { null })
        val worker = launch { requests.run() }

        requests.submit(liveRequest(3, afterFrame = 5))

        assertEquals(Message.LayoutUnchanged(3), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 FR-LAY-10 a manual capture takes over an auto-refresh request that is waiting for a change`() = runIsolated {
        val stoppedWatching = CompletableDeferred<Unit>()
        val seen = mutableListOf<CaptureOptions>()
        val requests = LayoutRequests(
            { options -> seen += options; CapturedLayout(1f, listOf(window)) },
            sink, log,
            watcher = {
                try {
                    awaitCancellation()
                } finally {
                    stoppedWatching.complete(Unit)
                }
            },
        )
        val worker = launch { requests.run() }

        requests.submit(liveRequest(1, afterFrame = 5))
        yield()
        requests.submit(Message.LayoutCaptureRequest(2))

        assertEquals(Message.LayoutUnchanged(1), sent.receive())
        val manual = sent.receive() as Message.LayoutCapture
        assertEquals(2, manual.requestId)
        assertEquals(listOf(CaptureOptions.Manual), seen, "the manual capture is taken at full resolution")
        assertTrue(stoppedWatching.isCompleted)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 FR-LAY-10 a manual capture waits behind an auto-refresh capture instead of being refused`() = runIsolated {
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val requests = LayoutRequests(
            { options ->
                if (options.live) {
                    started.complete(Unit)
                    release.await()
                }
                CapturedLayout(1f, listOf(window))
            },
            sink, log,
        )
        val worker = launch { requests.run() }

        requests.submit(liveRequest(1, afterFrame = 0))
        started.await()
        requests.submit(Message.LayoutCaptureRequest(2))
        // A third request while both are taken is refused as before.
        requests.submit(Message.LayoutCaptureRequest(3))
        assertEquals(Message.LayoutCaptureFailed(3, LayoutRequests.BUSY), sent.receive())
        release.complete(Unit)

        assertEquals(1, (sent.receive() as Message.LayoutCapture).requestId)
        assertEquals(2, (sent.receive() as Message.LayoutCapture).requestId)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-SDK-03 FR-LAY-10 with layout capture off auto-refresh requests are refused without watching the screen`() = runIsolated {
        val requests = LayoutRequests({ error("must not capture") }, sink, log, enabled = { false }, watcher = { error("must not watch") })
        val worker = launch { requests.run() }

        requests.submit(liveRequest(1, afterFrame = 0))

        assertEquals(Message.LayoutCaptureFailed(1, LayoutRequests.DISABLED), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-REL-01 an exception while watching the screen becomes a failure and the next request is still handled`() = runIsolated {
        var calls = 0
        val requests = LayoutRequests(
            { CapturedLayout(1f, listOf(window)) },
            sink, log,
            watcher = { if (++calls == 1) throw IllegalStateException("broken") else 8L },
        )
        val worker = launch { requests.run() }

        requests.submit(liveRequest(1, afterFrame = 5))
        assertEquals(Message.LayoutCaptureFailed(1, "IllegalStateException: broken"), sent.receive())
        requests.submit(liveRequest(2, afterFrame = 5))
        assertEquals(8, (sent.receive() as Message.LayoutCapture).frame)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 a manual capture carries no frame marker`() = runIsolated {
        val requests = LayoutRequests({ CapturedLayout(1f, listOf(window)) }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))

        assertEquals(0, (sent.receive() as Message.LayoutCapture).frame)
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
