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
    fun `FR-LAY-01 요청 id와 캡처 시각을 붙여 결과를 보낸다`() = runIsolated {
        val requests = LayoutRequests({ CapturedLayout(2.75f, listOf(window), listOf("참고")) }, sink, log, clock = { 1234L })
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(7))

        assertEquals(Message.LayoutCapture(7, 1234L, 2.75f, listOf(window), listOf("참고")), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 캡처를 마친 뒤에는 다음 요청을 받는다`() = runIsolated {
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
    fun `FR-LAY-01 캡처 중에 온 요청은 기다리게 하지 않고 바로 실패로 답한다`() = runIsolated {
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
    fun `FR-SDK-03 레이아웃 캡처를 끄면 화면을 읽지 않고 꺼져 있다고 답하며 다시 켜면 캡처한다`() = runIsolated {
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
    fun `FR-LAY-01 레이아웃 요청이 아닌 메시지는 무시한다`() = runIsolated {
        val requests = LayoutRequests({ error("불리면 안 된다") }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.Ping(1))
        requests.submit(Message.Unknown)

        assertTrue(sent.tryReceive().isFailure)
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-REL-01 캡처의 예외는 밖으로 나가지 않고 사유를 담은 실패가 된다`() = runIsolated {
        val failures = ArrayDeque<Throwable>(
            listOf(LayoutCaptureException("보이는 창이 없다"), IllegalStateException("깨졌다"), OutOfMemoryError()),
        )
        val requests = LayoutRequests({ throw failures.removeFirst() }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))
        assertEquals(Message.LayoutCaptureFailed(1, "보이는 창이 없다"), sent.receive())
        requests.submit(Message.LayoutCaptureRequest(2))
        assertEquals(Message.LayoutCaptureFailed(2, "IllegalStateException: 깨졌다"), sent.receive())
        requests.submit(Message.LayoutCaptureRequest(3))
        assertEquals(Message.LayoutCaptureFailed(3, "OutOfMemoryError"), sent.receive())

        // 실패한 뒤에도 계속 요청을 받는다.
        assertTrue(worker.isActive)
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-REL-01 캡처 안쪽의 시간 초과가 새어 나와도 처리를 멈추지 않고 실패로 답한다`() = runIsolated {
        val requests = LayoutRequests({ withTimeout(1.milliseconds) { awaitCancellation() } }, sink, log)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))

        assertIs<Message.LayoutCaptureFailed>(sent.receive())
        requests.submit(Message.LayoutCaptureRequest(2))
        assertEquals(2, (sent.receive() as Message.LayoutCaptureFailed).requestId)
        worker.cancelAndJoin()
    }

    @Test
    fun `NFR-PERF-04 시간 안에 끝나지 않는 캡처는 실패로 답한다`() = runIsolated {
        val requests = LayoutRequests({ awaitCancellation() }, sink, log, timeout = 50.milliseconds)
        val worker = launch { requests.run() }

        requests.submit(Message.LayoutCaptureRequest(1))

        val failed = sent.receive() as Message.LayoutCaptureFailed
        assertEquals(1, failed.requestId)
        assertTrue("시간" in failed.reason || "초" in failed.reason, failed.reason)
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-LAY-01 세션이 끝나 취소되면 진행 중인 캡처도 멈추고 결과를 보내지 않는다`() = runIsolated {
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
