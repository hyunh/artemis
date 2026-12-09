package hyunh.artemis.sdk.internal

import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.LiveOptions
import hyunh.artemis.core.Message
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture
import hyunh.artemis.proto.ProtobufMessageCodec
import hyunh.artemis.sdk.internal.layout.CapturedLayout
import hyunh.artemis.sdk.internal.layout.CompositionRecorder
import hyunh.artemis.sdk.internal.layout.LayoutCaptureException
import hyunh.artemis.sdk.internal.layout.LayoutCapturer
import hyunh.artemis.sdk.internal.layout.LayoutRequests
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Connects a Host layout capture request → SDK server → capture → Host. The screen capture itself is faked. */
class LayoutSessionTest {
    private val binder = LoopbackBinder()
    private val log = RecordingLog()
    private var server: ArtemisServer? = null
    private val hosts = mutableListOf<TestHost>()

    /** Names of the threads that ran captures. */
    private val captureThreads = Collections.synchronizedSet(mutableSetOf<String>())
    private val captures = AtomicInteger()

    private val sample = CapturedLayout(
        density = 3f,
        windows = listOf(
            WindowCapture(
                title = "MainActivity",
                bounds = Rect(0, 0, 1080, 2400),
                screenshot = Screenshot(byteArrayOf(1, 2, 3), 1080, 2400, 1f),
                nodes = listOf(
                    LayoutNode(
                        1, LayoutNode.NO_PARENT, NodeKind.View, "DecorView", Rect(0, 0, 1080, 2400),
                        view = ViewAttributes("DecorView", null, Insets.ZERO, null, Visibility.Visible, 1f, "#FFFFFFFF"),
                    ),
                    LayoutNode(
                        2, 1, NodeKind.Compose, "Button", Rect(10, 10, 100, 60),
                        semantics = SemanticsAttributes(listOf("OK"), null, "ok", "Button", listOf("OnClick" to "(action)")),
                    ),
                ),
            ),
            WindowCapture("Dialog", Rect(100, 800, 980, 1600), null, emptyList()),
        ),
        notes = listOf("window without screenshot: Dialog"),
    )

    @AfterTest
    fun tearDown() {
        server?.close()
        binder.close()
        hosts.forEach { it.close() }
        assertTrue(eventually { liveThreadNames("artemis-").isEmpty() }, "SDK threads left: ${liveThreadNames("artemis-")}")
    }

    private fun startServer(
        settings: SettingsStore = SettingsStore(),
        recorder: CompositionRecorder = CompositionRecorder.Unsupported,
        capturer: LayoutCapturer,
    ) {
        val recording = LayoutCapturer { options ->
            captureThreads += Thread.currentThread().name.substringBefore(" @")
            captures.incrementAndGet()
            capturer.capture(options)
        }
        server = ArtemisServer(binder, { testAppInfo }, ProtobufMessageCodec, log, EventCollector(), testTimings, recording, settings, recorder = recorder)
            .also { it.start() }
    }

    private class ConnectedHost(val host: TestHost, val requests: Channel<Message>, val received: Channel<Message>) {
        fun request(id: Long) = host.run { requests.send(Message.LayoutCaptureRequest(id)) }

        fun next(): Message = host.run { received.receive() }
    }

    private fun connectHost(): ConnectedHost {
        val host = TestHost(binder.port).also { hosts += it }
        val requests = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        val connected = CompletableDeferred<Unit>()
        host.startSession(onMessage = { received.send(it) }, outgoing = requests) { connected.complete(Unit) }
        host.run { connected.await() }
        return ConnectedHost(host, requests, received)
    }

    @Test
    fun `FR-LAY-01 FR-LAY-05 FR-LAY-08 a Host request gets the capture result with the same request id`() {
        startServer { sample }
        val connected = connectHost()

        connected.request(41)

        val capture = connected.next() as Message.LayoutCapture
        assertEquals(41, capture.requestId)
        assertEquals(sample.windows, capture.windows)
        assertEquals(sample.notes, capture.notes)
        assertEquals(3f, capture.density)
    }

    @Test
    fun `FR-LAY-10 an auto-refresh request through the session is captured first and then answered unchanged`() {
        startServer(capturer = { sample })
        val host = connectHost()

        host.host.run { host.requests.send(Message.LayoutCaptureRequest(1, LiveOptions(afterFrame = 0))) }
        val first = host.next() as Message.LayoutCapture
        assertTrue(first.frame != 0L, "carries a frame marker for the next request")

        host.host.run { host.requests.send(Message.LayoutCaptureRequest(2, LiveOptions(afterFrame = first.frame, maxWaitMs = 100))) }
        assertEquals(Message.LayoutUnchanged(2), host.next())
        assertEquals(1, captures.get())
    }

    @Test
    fun `FR-SDK-03 with layout turned off in app settings the connected Host gets a disabled reason instead of a capture`() {
        val settings = SettingsStore().apply { current = Settings(layout = false) }
        startServer(settings) { sample }
        val connected = connectHost()

        connected.request(1)
        assertEquals(Message.LayoutCaptureFailed(1, LayoutRequests.DISABLED), connected.next())
        assertEquals(0, captures.get(), "the screen is not read")

        settings.current = Settings(layout = true)
        connected.request(2)
        assertEquals(2, (connected.next() as Message.LayoutCapture).requestId)
    }

    /** Records what the session asks of it. */
    private class FakeRecorder : CompositionRecorder {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())

        @Volatile override var recording = false

        override fun request(enabled: Boolean, onRestart: Boolean, allowed: Boolean): Message.CompositionRecordingState {
            events += "request $enabled $onRestart $allowed"
            recording = enabled && allowed
            return Message.CompositionRecordingState(recording, onRestart = recording && onRestart)
        }

        override fun onHostConnected() {
            events += "connected"
        }

        override fun onSessionEnded() {
            events += "ended"
            recording = false
        }
    }

    @Test
    fun `FR-LAY-07 the Host turns recording on through the session and it is turned off when the session ends`() {
        val recorder = FakeRecorder()
        val settings = SettingsStore()
        startServer(settings, recorder) { sample }
        val connected = connectHost()

        connected.host.run { connected.requests.send(Message.CompositionRecordingRequest(enabled = true, onRestart = true)) }
        assertEquals(Message.CompositionRecordingState(enabled = true, onRestart = true), connected.next())

        // The app's settings are passed on as they are when the request arrives.
        settings.current = Settings(layout = false)
        connected.host.run { connected.requests.send(Message.CompositionRecordingRequest(enabled = true)) }
        assertEquals(Message.CompositionRecordingState(enabled = false, onRestart = false), connected.next())

        connected.host.close()
        assertTrue(eventually { "ended" in recorder.events })
        assertEquals(listOf("connected", "request true true true", "request true false false", "ended"), recorder.events.toList())
    }

    @Test
    fun `FR-LAY-07 the Composable nodes and the recording status of a capture reach the Host`() {
        val composable = LayoutNode(
            3, 1, NodeKind.Composable, "Greeting", Rect(10, 10, 100, 60), key = Long.MIN_VALUE or 5,
            composable = ComposableAttributes("Main.kt", 12, library = false, semanticsNodeId = 2),
        )
        val window = sample.windows.first().copy(composables = listOf(composable))
        startServer { CapturedLayout(sample.density, listOf(window), composition = CompositionStatus.Partial) }
        val connected = connectHost()

        connected.request(1)

        val capture = connected.next() as Message.LayoutCapture
        assertEquals(CompositionStatus.Partial, capture.composition)
        assertEquals(listOf(composable), capture.windows.single().composables)
    }

    @Test
    fun `NFR-REL-01 when a capture fails the session continues and the Host gets the reason`() {
        val attempts = AtomicInteger()
        startServer {
            if (attempts.incrementAndGet() == 1) throw LayoutCaptureException("no visible window")
            sample
        }
        val connected = connectHost()

        connected.request(1)
        assertEquals(Message.LayoutCaptureFailed(1, "no visible window"), connected.next())

        connected.request(2)
        assertEquals(2, (connected.next() as Message.LayoutCapture).requestId)
    }

    @Test
    fun `NFR-PERF-06 captures run on a session-only thread that does not exist before a request arrives`() {
        startServer { sample }
        val connected = connectHost()
        assertTrue(eventually { liveThreadNames("artemis-session").isNotEmpty() })
        assertEquals(emptyList(), liveThreadNames("artemis-layout"))

        connected.request(1)
        connected.next()

        assertEquals(setOf("artemis-layout"), captureThreads.toSet())
    }

    @Test
    fun `FR-LAY-01 captures happen only as requested and the capture thread ends with the connection`() {
        startServer { sample }
        val connected = connectHost()
        connected.request(1)
        connected.next()
        connected.host.close()

        assertTrue(eventually { liveThreadNames("artemis-session").isEmpty() && liveThreadNames("artemis-layout").isEmpty() })
        assertEquals(1, captures.get())
    }

    @Test
    fun `NFR-ISO-05 capturing does not use coroutine threads shared with the app`() {
        startServer { sample }
        val connected = connectHost()

        repeat(5) {
            connected.request(it.toLong())
            connected.next()
        }

        val shared = liveThreadNames("DefaultDispatcher") + liveThreadNames("kotlinx.coroutines.DefaultExecutor")
        assertEquals(emptyList(), shared)
    }

    @Test
    fun `NFR-REL-01 no capture thread is left when the Host disconnects mid-capture`() {
        val started = CompletableDeferred<Unit>()
        startServer {
            started.complete(Unit)
            awaitCancellation()
        }
        val connected = connectHost()
        connected.request(1)
        connected.host.run { started.await() }

        connected.host.close()

        assertTrue(eventually { liveThreadNames("artemis-layout").isEmpty() }, "threads left: ${liveThreadNames("artemis-")}")
    }
}
