package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.FrameReader
import hyunh.artemis.core.FrameWriter
import hyunh.artemis.core.Message
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SessionTimings
import hyunh.artemis.core.Transport
import hyunh.artemis.core.inMemoryTransportPair
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionController
import hyunh.artemis.host.connection.ConnectionSettings
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.connection.Connector
import hyunh.artemis.host.connection.SessionListener
import hyunh.artemis.host.network.NetworkStore
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Checks, without a device, the path from a Host capture request to the SDK and from the reply back to screen state.
 *
 * adb is replaced with a fake and sockets with an in-memory transport, and a real [AppSession] runs on the device end.
 * Time is virtual.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LayoutCaptureFlowTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val appInfo = AppInfo("com.example.app", "1.0", 1, "0.1.0")
    private val timings = SessionTimings()

    private class OneDeviceAdb(private val device: Device) : Adb {
        override suspend fun devices() = listOf(device)
        override suspend fun listeningSockets(serial: String) = listOf("artemis_com.example.app_0")
        override suspend fun forward(serial: String, socketName: String) = 50000
        override suspend fun removeForward(serial: String, port: Int) = Unit
        override suspend fun removeForwards(serial: String, socketName: String) = Unit

        override suspend fun restartApp(serial: String, packageName: String, userId: Int) = Unit
    }

    private class InMemoryConnector(private val scope: CoroutineScope, var app: suspend (Transport) -> Unit) : Connector {
        override suspend fun connect(port: Int): Transport {
            val (hostSide, appSide) = inMemoryTransportPair()
            val behavior = app
            scope.launch {
                try {
                    behavior(appSide)
                } finally {
                    appSide.close()
                }
            }
            return hostSide
        }
    }

    /**
     * An SDK that answers capture requests with [answer]. Received capture requests are kept in [received], Composition
     * tree recording requests in [recording], which it answers by turning recording on or off.
     */
    private inner class FakeSdk(private val answer: (Message.LayoutCaptureRequest) -> Message?) {
        val received = mutableListOf<Message>()
        val recording = mutableListOf<Message.CompositionRecordingRequest>()

        val behavior: suspend (Transport) -> Unit = { transport ->
            val events = Channel<Message>(Channel.UNLIMITED)
            AppSession(transport, ProtobufMessageCodec, appInfo, timings, outgoing = events).run(onMessage = { message ->
                when (message) {
                    is Message.LayoutCaptureRequest -> {
                        received += message
                        answer(message)?.let { events.trySend(it) }
                    }
                    is Message.CompositionRecordingRequest -> {
                        recording += message
                        events.trySend(Message.CompositionRecordingState(message.enabled, onRestart = message.enabled && message.onRestart))
                    }
                    else -> received += message
                }
            })
        }
    }

    private inner class Fixture(scope: TestScope, app: suspend (Transport) -> Unit, timeout: Duration = 5.seconds) {
        constructor(scope: TestScope, sdk: FakeSdk) : this(scope, sdk.behavior)

        val layout = LayoutStore(timeout = timeout, decoder = { _, _ -> ImageBitmap(1, 1) })
        val network = NetworkStore()
        val connector = InMemoryConnector(scope.backgroundScope, app)
        val controller = ConnectionController(
            OneDeviceAdb(phone),
            connector,
            "0.1.0",
            ConnectionSettings(sessionTimings = timings),
            listener = SessionListener.of(network, layout),
        )

        init {
            scope.backgroundScope.launch { layout.run() }
            scope.backgroundScope.launch { network.run() }
            scope.backgroundScope.launch { controller.run() }
        }
    }

    private fun TestScope.advance(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    @Test
    fun `FR-LAY-01 a capture request reaches the SDK and the capture with the same requestId becomes screen state`() = runTest {
        val sdk = FakeSdk { request ->
            capture(request.requestId, window("MainActivity", SCREEN, view(1, 0, SCREEN), screenshot = Screenshot(jpeg(4, 4), 4, 4, 1f)))
        }
        val f = Fixture(this, sdk)
        runCurrent()
        assertIs<ConnectionState.Connected>(f.controller.state.value)

        f.layout.capture()
        advance(10.milliseconds)
        val request = assertIs<Message.LayoutCaptureRequest>(sdk.received.single())
        val snapshot = assertNotNull(f.layout.state.value.snapshot)
        assertEquals(request.requestId, snapshot.capture.requestId)
        assertEquals("MainActivity", snapshot.capture.windows.single().title)
        assertEquals(CaptureStatus.Idle, f.layout.state.value.status)
        assertEquals(emptyList(), f.network.entries.value, "layout messages do not go into the network list")
    }

    @Test
    fun `FR-LAY-01 fails with the reason when the SDK reports a failure`() = runTest {
        val f = Fixture(this, FakeSdk { Message.LayoutCaptureFailed(it.requestId, "no window") })
        runCurrent()
        f.layout.capture()
        advance(10.milliseconds)
        assertEquals(CaptureStatus.Failed(CaptureFailure.Rejected("no window")), f.layout.state.value.status)
    }

    @Test
    fun `FR-LAY-01 fails on timeout with an SDK that does not know the request`() = runTest {
        val sdk = FakeSdk { null }
        val f = Fixture(this, sdk)
        runCurrent()
        f.layout.capture()
        advance(4.seconds)
        assertIs<CaptureStatus.Pending>(f.layout.state.value.status)
        assertEquals(1, sdk.received.size)
        advance(1.seconds)
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), f.layout.state.value.status)
        assertIs<ConnectionState.Connected>(f.controller.state.value, "the connection stays up")
    }

    @Test
    fun `FR-LAY-01 when a frozen app drops the connection the pending request fails and requests made while disconnected are not sent to the next session`() = runTest {
        // The default 5-second timeout fires before the heartbeat verdict (up to about 7 seconds). Make it longer to
        // exercise
// the disconnect path.
        val f = Fixture(this, frozenApp(), timeout = 30.seconds)
        runCurrent()
        assertIs<ConnectionState.Connected>(f.controller.state.value)

        f.layout.capture()
        runCurrent()
        assertIs<CaptureStatus.Pending>(f.layout.state.value.status)
        // From the next connection on, a normal SDK answers.
        val sdk = FakeSdk { capture(it.requestId, window("Main", SCREEN)) }
        f.connector.app = sdk.behavior

        var waited = Duration.ZERO
        while (f.controller.state.value is ConnectionState.Connected && waited < 20.seconds) {
            advance(100.milliseconds)
            waited += 100.milliseconds
        }
        assertIs<ConnectionState.Disconnected>(f.controller.state.value)
        assertEquals(CaptureStatus.Failed(CaptureFailure.Disconnected), f.layout.state.value.status)

        // A request made while disconnected ends as not sent and does not carry over to the next session.
        f.layout.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), f.layout.state.value.status)
        advance(2.seconds)
        assertIs<ConnectionState.Connected>(f.controller.state.value)
        assertEquals(emptyList(), sdk.received)

        // Capturing works again in the new session.
        f.layout.capture()
        advance(10.milliseconds)
        assertEquals(CaptureStatus.Idle, f.layout.state.value.status)
        assertEquals(1, sdk.received.size)
    }

    /**
 * An app that answers only the handshake and only receives after that. Sends no Pong, like a process frozen in the
 * background.
 */
    private fun frozenApp(): suspend (Transport) -> Unit = { transport ->
        val reader = FrameReader(transport.input)
        val writer = FrameWriter(transport.output)
        reader.read()
        writer.write(ProtobufMessageCodec.encode(Message.AppHello(ArtemisProtocol.VERSION, appInfo)))
        while (reader.read() != null) Unit
    }

    @Test
    fun `FR-LAY-10 auto-refresh requests reach the SDK with their options and refreshed captures become screen state`() = runTest {
        var frame = 0L
        val sdk = FakeSdk { request ->
            val live = request.live ?: return@FakeSdk null
            if (live.afterFrame == frame && frame != 0L) {
                // The screen does not change: a real SDK keeps the request waiting.
                null
            } else {
                frame++
                capture(request.requestId, window("Screen $frame", SCREEN, view(1, 0, SCREEN))).copy(frame = frame)
            }
        }
        val f = Fixture(this, sdk)
        f.layout.setVisible(true)
        f.layout.setAutoRefresh(true)
        runCurrent()
        advance(1.seconds)

        val live = sdk.received.filterIsInstance<Message.LayoutCaptureRequest>().mapNotNull { it.live }
        assertEquals(0, live.first().afterFrame)
        assertEquals(0.5f, live.first().screenshotScale)
        assertEquals(1, live[1].afterFrame, "the next request carries the frame of the capture it got")
        assertEquals("Screen 1", f.layout.state.value.snapshot?.capture?.windows?.single()?.title)
    }

    @Test
    fun `FR-LAY-07 turning the Composition tree on reaches the SDK and its answer reaches the screen state`() = runTest {
        val sdk = FakeSdk { null }
        val f = Fixture(this, sdk)
        runCurrent()
        assertEquals(listOf(Message.CompositionRecordingRequest(enabled = false)), sdk.recording, "told on connecting")

        f.layout.setComposition(true)
        advance(10.milliseconds)

        assertEquals(Message.CompositionRecordingRequest(enabled = true), sdk.recording.last())
        assertEquals(Message.CompositionRecordingState(enabled = true, onRestart = false), f.layout.state.value.composition.recording)
    }
}
