package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.FrameReader
import hyunh.artemis.core.FrameWriter
import hyunh.artemis.core.Message
import hyunh.artemis.core.SessionTimings
import hyunh.artemis.core.Transport
import hyunh.artemis.core.inMemoryTransportPair
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.AdbException
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 기기 없이 연결 루프 전체를 검증한다.
 *
 * adb는 [FakeAdb]로, 소켓은 [inMemoryTransportPair]로 바꾸고, 기기 쪽에는 실제 [AppSession]이나
 * 프로토콜을 손으로 흉내내는 상대를 붙인다. 시간은 가상 시간이다.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionControllerTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val tablet = Device("R58M123", DeviceState.Online, "Galaxy Tab")
    private val appInfo = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")
    private val timings = SessionTimings()
    private val settings = ConnectionSettings(retryInterval = 1.seconds, devicePollInterval = 2.seconds, sessionTimings = timings)

    private class FakeAdb(var devices: List<Device>) : Adb {
        var devicesFailure: Exception? = null

        /** 지금 걸려 있는 포워드: 포트 → serial. */
        val forwards = mutableMapOf<Int, String>()
        private var nextPort = 50000

        override suspend fun devices(): List<Device> {
            devicesFailure?.let { throw it }
            return devices
        }

        override suspend fun forward(serial: String, socketName: String): Int {
            check(socketName == ARTEMIS_SOCKET_NAME)
            return nextPort++.also { forwards[it] = serial }
        }

        override suspend fun removeForward(serial: String, port: Int) {
            check(forwards.remove(port) == serial) { "걸지 않은 포워드를 지우려 했다: $serial:$port" }
        }
    }

    /** 접속할 때마다 인메모리 전송을 만들고, 기기 쪽 끝에서 [app]을 돌린다. */
    private class FakeConnector(private val scope: CoroutineScope, var app: suspend (Transport) -> Unit) : Connector {
        var failure: Exception? = null
        val ports = mutableListOf<Int>()
        var lastAppSide: Transport? = null

        override suspend fun connect(port: Int): Transport {
            ports += port
            failure?.let {
                failure = null
                throw it
            }
            val (hostSide, appSide) = inMemoryTransportPair()
            lastAppSide = appSide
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

    /** 프로토콜을 손으로 다루는 기기 쪽 상대. */
    private class RawApp(transport: Transport) {
        private val reader = FrameReader(transport.input)
        private val writer = FrameWriter(transport.output)
        suspend fun receive(): Message? = reader.read()?.let(ProtobufMessageCodec::decode)
        suspend fun send(message: Message) = writer.write(ProtobufMessageCodec.encode(message))
        suspend fun sendRaw(bytes: ByteArray) = writer.write(bytes)

        /** 상대가 닫을 때까지 받기만 한다. */
        suspend fun drain() {
            while (receive() != null) Unit
        }
    }

    private val runningApp: suspend (Transport) -> Unit = { AppSession(it, ProtobufMessageCodec, appInfo, timings).run() }

    /** SDK가 소켓을 열지 않은 기기. adb가 접속을 받아준 뒤 곧바로 끊는 것과 같다. */
    private val appNotRunning: suspend (Transport) -> Unit = {}

    private inner class Fixture(scope: TestScope, devices: List<Device>) {
        val adb = FakeAdb(devices)
        val connector = FakeConnector(scope.backgroundScope, runningApp)
        val controller = ConnectionController(adb, connector, "0.1.0", settings)
        val job: Job = scope.backgroundScope.launch { controller.run() }
        val state get() = controller.state.value
    }

    private fun TestScope.start(vararg devices: Device = arrayOf(phone)): Fixture = Fixture(this, devices.toList()).also { runCurrent() }

    private fun TestScope.advance(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    @Test
    fun `FR-CON-11 FR-GUI-02 앱과 핸드셰이크하면 연결됨 상태가 기기와 앱 정보를 갖는다`() = runTest {
        val f = start()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(phone, f.controller.target.value)
        assertEquals(mapOf(50000 to phone.serial), f.adb.forwards)
    }

    @Test
    fun `FR-CON-10 heartbeat가 오가는 동안에는 연결이 유지된다`() = runTest {
        val f = start()
        advance(60.seconds)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(1, f.connector.ports.size, "연결이 살아 있는 동안 다시 접속하지 않는다")
    }

    @Test
    fun `FR-CON-09 대상 앱이 실행 중이 아니면 연결됨이 아니라 앱 미실행으로 판정한다`() = runTest {
        val adb = FakeAdb(listOf(phone))
        val connector = FakeConnector(backgroundScope, appNotRunning)
        val controller = ConnectionController(adb, connector, "0.1.0", settings)
        backgroundScope.launch { controller.run() }
        runCurrent()

        assertEquals(ConnectionState.Waiting(ConnectionProblem.AppNotRunning), controller.state.value)
        assertEquals(phone, controller.target.value, "어느 기기에서 앱이 실행 중이 아닌지 보여준다")
    }

    @Test
    fun `FR-CON-05 앱이 종료되면 끊김과 재연결 중을 거쳐 앱이 다시 뜰 때 자동으로 연결된다`() = runTest {
        val f = start()

        f.connector.app = appNotRunning
        f.connector.lastAppSide!!.close()
        runCurrent()
        assertEquals(ConnectionState.Disconnected(phone, appInfo, ConnectionProblem.ConnectionClosed), f.state)

        advance(settings.retryInterval)
        assertEquals(ConnectionState.Reconnecting(phone, appInfo, ConnectionProblem.AppNotRunning), f.state)
        advance(settings.retryInterval * 5)
        assertIs<ConnectionState.Reconnecting>(f.state, "앱이 돌아올 때까지 재연결 중에 머문다")

        val restarted = appInfo.copy(versionCode = 20305)
        f.connector.app = { AppSession(it, ProtobufMessageCodec, restarted, timings).run() }
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, restarted), f.state)
        assertEquals(1, f.adb.forwards.size, "같은 기기면 포워드를 다시 걸지 않는다")
    }

    @Test
    fun `FR-CON-10 앱이 Pong을 보내지 않으면 끊김으로 판정한다`() = runTest {
        val f = start()
        f.connector.app = { transport ->
            val raw = RawApp(transport)
            assertIs<Message.HostHello>(raw.receive())
            raw.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
            raw.drain() // Ping에 답하지 않는다.
        }
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)

        advance(timings.pongTimeout)
        assertEquals(ConnectionState.Disconnected(phone, appInfo, ConnectionProblem.HeartbeatTimeout), f.state)
    }

    @Test
    fun `FR-CON-03 프로토콜 버전이 다르면 연결하지 않고 양쪽 버전을 알린다`() = runTest {
        val adb = FakeAdb(listOf(phone))
        val newerVersion = ArtemisProtocol.VERSION + 1
        val connector = FakeConnector(backgroundScope) { transport ->
            val raw = RawApp(transport)
            raw.receive()
            raw.send(Message.AppHello(newerVersion, appInfo))
            raw.drain()
        }
        val controller = ConnectionController(adb, connector, "0.1.0", settings)
        backgroundScope.launch { controller.run() }
        runCurrent()

        assertEquals(
            ConnectionState.Waiting(ConnectionProblem.VersionMismatch(hostVersion = ArtemisProtocol.VERSION, appVersion = newerVersion)),
            controller.state.value,
        )
    }

    @Test
    fun `NFR-REL-05 손상된 메시지를 받아도 연결 루프는 계속 돌고 다시 연결한다`() = runTest {
        val f = start()
        f.connector.app = { transport ->
            val raw = RawApp(transport)
            raw.receive()
            raw.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
            raw.sendRaw(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte()))
            raw.drain()
        }
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)

        val state = assertIs<ConnectionState.Disconnected>(f.state)
        assertIs<ConnectionProblem.ProtocolError>(state.problem)

        f.connector.app = runningApp
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-REL-05 시도 중 예기치 않은 예외가 나도 연결 루프는 계속 돈다`() = runTest {
        val adb = FakeAdb(listOf(phone)).apply { devicesFailure = IllegalStateException("boom") }
        val connector = FakeConnector(backgroundScope, runningApp)
        val controller = ConnectionController(adb, connector, "0.1.0", settings)
        backgroundScope.launch { controller.run() }
        runCurrent()

        val waiting = assertIs<ConnectionState.Waiting>(controller.state.value)
        assertIs<ConnectionProblem.Unexpected>(waiting.problem)

        adb.devicesFailure = null
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), controller.state.value)
    }

    @Test
    fun `NFR-USE-02 adb가 없으면 adb 미설치로 판정하고 설치되면 이어서 연결한다`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { adb.devicesFailure = AdbException.NotFound() }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AdbNotFound), f.state)

        f.adb.devicesFailure = null
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-USE-02 adb 명령이 실패하면 adb의 메시지를 담아 판정한다`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { adb.devicesFailure = AdbException.CommandFailed("cannot connect to daemon") }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AdbFailed("cannot connect to daemon")), f.state)
    }

    @Test
    fun `NFR-USE-02 기기가 없으면 기기 없음으로 판정하고 꽂히면 연결한다`() = runTest {
        val f = start(*emptyArray())
        assertEquals(ConnectionState.Waiting(ConnectionProblem.NoDevice), f.state)
        assertEquals(null, f.controller.target.value)

        f.adb.devices = listOf(phone)
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-USE-02 USB 디버깅을 허용하지 않은 기기는 권한 대기로 판정하고 포워드를 걸지 않는다`() = runTest {
        val locked = phone.copy(state = DeviceState.Unauthorized)
        val f = start(locked)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.DeviceUnauthorized(locked)), f.state)
        assertEquals(emptyMap(), f.adb.forwards)

        f.adb.devices = listOf(phone)
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-USE-02 오프라인 기기는 접근 불가로 판정한다`() = runTest {
        val offline = phone.copy(state = DeviceState.Offline)
        val f = start(offline)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.DeviceUnavailable(offline)), f.state)
    }

    @Test
    fun `FR-CON-06 기기가 여러 대면 사용자가 고를 때까지 기다리고 고른 기기에 연결한다`() = runTest {
        val f = start(phone, tablet)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.DeviceSelectionRequired), f.state)
        assertEquals(listOf(phone, tablet), f.controller.devices.value)
        assertEquals(emptyMap(), f.adb.forwards)

        f.controller.select(tablet.serial)
        runCurrent()
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
        assertEquals(listOf(tablet.serial), f.adb.forwards.values.toList())
    }

    @Test
    fun `FR-CON-06 여러 대 중 쓸 수 있는 기기가 하나뿐이면 그 기기에 연결한다`() = runTest {
        val f = start(phone.copy(state = DeviceState.Offline), tablet)
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
    }

    @Test
    fun `FR-CON-06 연결 중 다른 기기를 고르면 이전 포워드를 지우고 새 기기에 연결한다`() = runTest {
        val f = start(phone)
        f.adb.devices = listOf(phone, tablet)
        advance(settings.devicePollInterval)
        assertEquals(listOf(phone, tablet), f.controller.devices.value, "연결된 동안에도 기기 목록을 갱신한다")

        f.controller.select(tablet.serial)
        runCurrent()
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
        assertEquals(listOf(tablet.serial), f.adb.forwards.values.toList())
    }

    @Test
    fun `FR-CON-06 지금 연결된 기기를 다시 고르면 연결을 끊지 않는다`() = runTest {
        val f = start(phone)
        f.controller.select(phone.serial)
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(1, f.connector.ports.size)
    }

    @Test
    fun `FR-CON-06 고른 기기가 빠지면 그 기기를 기다린다`() = runTest {
        val f = start(phone, tablet)
        f.controller.select(tablet.serial)
        runCurrent()

        f.adb.devices = listOf(phone)
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Reconnecting(tablet, appInfo, ConnectionProblem.SelectedDeviceMissing(tablet.serial)), f.state)
        assertEquals(null, f.controller.target.value)
    }

    @Test
    fun `FR-CON-01 포워드한 포트에 접속하지 못하면 포워드를 지우고 다음 시도에서 새로 건다`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { connector.failure = IOException("Connection refused") }
        runCurrent()
        val waiting = assertIs<ConnectionState.Waiting>(f.state)
        assertIs<ConnectionProblem.ConnectFailed>(waiting.problem)
        assertEquals(emptyMap(), f.adb.forwards)

        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(listOf(50000, 50001), f.connector.ports)
    }

    @Test
    fun `FR-CON-01 Host가 끝나면 걸어 둔 포워드를 지운다`() = runTest {
        val f = start()
        assertEquals(1, f.adb.forwards.size)
        f.job.cancelAndJoin()
        assertEquals(emptyMap(), f.adb.forwards)
    }
}
