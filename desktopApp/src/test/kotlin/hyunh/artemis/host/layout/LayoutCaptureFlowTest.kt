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
 * 기기 없이 Host의 캡처 요청이 SDK까지 가고 응답이 화면 상태까지 오는 길을 확인한다.
 *
 * adb는 가짜로, 소켓은 인메모리 전송으로 바꾸고, 기기 쪽 끝에서는 실제 [AppSession]을 돌린다. 시간은 가상
 * 시간이다.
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

    /** 요청을 받으면 [answer]로 답하는 SDK. 받은 요청은 [received]에 남는다. */
    private inner class FakeSdk(private val answer: (Message.LayoutCaptureRequest) -> Message?) {
        val received = mutableListOf<Message>()

        val behavior: suspend (Transport) -> Unit = { transport ->
            val events = Channel<Message>(Channel.UNLIMITED)
            AppSession(transport, ProtobufMessageCodec, appInfo, timings, outgoing = events).run(onMessage = { message ->
                received += message
                if (message is Message.LayoutCaptureRequest) answer(message)?.let { events.trySend(it) }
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
    fun `FR-LAY-01 캡처 요청이 SDK에 닿고 같은 requestId의 캡처가 화면 상태가 된다`() = runTest {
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
        assertEquals(emptyList(), f.network.entries.value, "레이아웃 메시지는 네트워크 목록에 들어가지 않는다")
    }

    @Test
    fun `FR-LAY-01 SDK가 실패를 알리면 그 이유로 실패한다`() = runTest {
        val f = Fixture(this, FakeSdk { Message.LayoutCaptureFailed(it.requestId, "창이 없습니다") })
        runCurrent()
        f.layout.capture()
        advance(10.milliseconds)
        assertEquals(CaptureStatus.Failed(CaptureFailure.Rejected("창이 없습니다")), f.layout.state.value.status)
    }

    @Test
    fun `FR-LAY-01 요청을 모르는 SDK에는 시간이 다 되면 실패한다`() = runTest {
        val sdk = FakeSdk { null }
        val f = Fixture(this, sdk)
        runCurrent()
        f.layout.capture()
        advance(4.seconds)
        assertIs<CaptureStatus.Pending>(f.layout.state.value.status)
        assertEquals(1, sdk.received.size)
        advance(1.seconds)
        assertEquals(CaptureStatus.Failed(CaptureFailure.TimedOut), f.layout.state.value.status)
        assertIs<ConnectionState.Connected>(f.controller.state.value, "연결은 그대로다")
    }

    @Test
    fun `FR-LAY-01 앱이 정지해 연결이 끊기면 기다리던 요청이 실패하고 끊긴 동안의 요청은 다음 세션에 보내지 않는다`() = runTest {
        // 기본 5초 타임아웃은 heartbeat 판정(최대 약 7초)보다 먼저 걸린다. 끊김 경로를 보려고 길게 둔다.
        val f = Fixture(this, frozenApp(), timeout = 30.seconds)
        runCurrent()
        assertIs<ConnectionState.Connected>(f.controller.state.value)

        f.layout.capture()
        runCurrent()
        assertIs<CaptureStatus.Pending>(f.layout.state.value.status)
        // 다음 접속부터는 정상 SDK가 받는다.
        val sdk = FakeSdk { capture(it.requestId, window("Main", SCREEN)) }
        f.connector.app = sdk.behavior

        var waited = Duration.ZERO
        while (f.controller.state.value is ConnectionState.Connected && waited < 20.seconds) {
            advance(100.milliseconds)
            waited += 100.milliseconds
        }
        assertIs<ConnectionState.Disconnected>(f.controller.state.value)
        assertEquals(CaptureStatus.Failed(CaptureFailure.Disconnected), f.layout.state.value.status)

        // 끊긴 동안 누른 요청은 보내지 못한 것으로 끝나고, 다음 세션으로 넘어가지 않는다.
        f.layout.capture()
        runCurrent()
        assertEquals(CaptureStatus.Failed(CaptureFailure.NotConnected), f.layout.state.value.status)
        advance(2.seconds)
        assertIs<ConnectionState.Connected>(f.controller.state.value)
        assertEquals(emptyList(), sdk.received)

        // 새 세션에서는 다시 캡처할 수 있다.
        f.layout.capture()
        advance(10.milliseconds)
        assertEquals(CaptureStatus.Idle, f.layout.state.value.status)
        assertEquals(1, sdk.received.size)
    }

    /** 핸드셰이크에만 답하고 그 뒤로는 받기만 하는 앱. 백그라운드에서 정지된 프로세스처럼 Pong을 보내지 않는다. */
    private fun frozenApp(): suspend (Transport) -> Unit = { transport ->
        val reader = FrameReader(transport.input)
        val writer = FrameWriter(transport.output)
        reader.read()
        writer.write(ProtobufMessageCodec.encode(Message.AppHello(ArtemisProtocol.VERSION, appInfo)))
        while (reader.read() != null) Unit
    }
}
