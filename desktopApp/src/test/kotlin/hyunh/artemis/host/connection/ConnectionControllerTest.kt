package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.FrameReader
import hyunh.artemis.core.FrameWriter
import hyunh.artemis.core.Message
import hyunh.artemis.core.SessionTimings
import hyunh.artemis.core.SocketName
import hyunh.artemis.core.Transport
import hyunh.artemis.core.inMemoryTransportPair
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.AdbException
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.network.NetworkStore
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.request
import hyunh.artemis.host.network.response
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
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

        /** 기기마다 listen 중인 소켓. 기본은 모든 기기에서 [APP] 하나다. */
        var sockets: (String) -> List<String> = { listOf(APP.value, "chrome_devtools_remote") }

        /** 지금 걸려 있는 포워드의 기기 쪽 소켓: 포트 → 소켓 이름. */
        val forwardedSockets = mutableMapOf<Int, String>()

        /** 참이면 forward가 포워드를 만든 뒤 포트를 돌려주지 않고 멈춘다. 그 사이에 취소되는 경우를 흉내낸다. */
        var hangAfterForward = false

        /** 지금 걸려 있는 포워드: 포트 → serial. */
        val forwards = mutableMapOf<Int, String>()
        private var nextPort = 50000

        override suspend fun devices(): List<Device> {
            devicesFailure?.let { throw it }
            return devices
        }

        override suspend fun listeningSockets(serial: String): List<String> = sockets(serial)

        override suspend fun forward(serial: String, socketName: String): Int {
            check(SocketName.parse(socketName) != null) { "Artemis 소켓이 아닌 곳에 포워드를 걸었다: $socketName" }
            val port = nextPort++.also {
                forwards[it] = serial
                forwardedSockets[it] = socketName
            }
            if (hangAfterForward) awaitCancellation()
            return port
        }

        override suspend fun removeForwards(serial: String, socketName: String) {
            forwards.entries.removeAll { (port, forwarded) -> forwarded == serial && forwardedSockets[port] == socketName }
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
        val network = NetworkStore()
        val controller = ConnectionController(adb, connector, "0.1.0", settings, listener = network)
        private val networkJob = scope.backgroundScope.launch { network.run() }
        val job: Job = scope.backgroundScope.launch { controller.run() }
        val state get() = controller.state.value
    }

    private fun TestScope.start(vararg devices: Device = arrayOf(phone)): Fixture = Fixture(this, devices.toList()).also { runCurrent() }

    private fun TestScope.advance(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    @Test
    fun `FR-CON-06 SDK를 탑재한 앱이 하나면 그 앱의 소켓으로 연결한다`() = runTest {
        val f = start()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(listOf(APP), f.controller.apps.value, "Artemis가 아닌 소켓은 목록에 없다")
        assertEquals(APP, f.controller.targetApp.value)
        assertEquals(mapOf(50000 to APP.value), f.adb.forwardedSockets)
    }

    @Test
    fun `FR-CON-06 같은 앱이 여러 사용자 공간에서 실행 중이면 사용자가 고를 때까지 기다리고 고른 앱에 연결한다`() = runTest {
        val dual = SocketName(APP.packageName, 95)
        val f = Fixture(this, listOf(phone)).apply { adb.sockets = { listOf(dual.value, APP.value) } }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AppSelectionRequired), f.state)
        assertEquals(listOf(APP, dual), f.controller.apps.value, "사용자 ID 순서다")
        assertEquals(null, f.controller.targetApp.value)
        assertEquals(emptyList(), f.connector.ports, "고르기 전에는 접속하지 않는다")

        f.controller.selectApp(dual)
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(dual, f.controller.targetApp.value)
        assertEquals(listOf(dual.value), f.adb.forwardedSockets.values.toList())
    }

    @Test
    fun `FR-CON-06 연결 중 다른 앱을 고르면 이전 포워드를 지우고 새 앱에 연결한다`() = runTest {
        val other = SocketName("com.example.other", 0)
        val f = Fixture(this, listOf(phone)).apply { adb.sockets = { listOf(APP.value, other.value) } }
        f.controller.selectApp(APP)
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)

        f.controller.selectApp(other)
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(other, f.controller.targetApp.value)
        assertEquals(mapOf(50001 to other.value), f.adb.forwardedSockets.filterKeys { it in f.adb.forwards })
    }

    @Test
    fun `FR-CON-06 세션 시작을 알릴 때 연결한 앱의 사용자 ID를 함께 넘긴다`() = runTest {
        val dual = SocketName(APP.packageName, 95)
        val users = mutableListOf<Int>()
        val adb = FakeAdb(listOf(phone)).apply { sockets = { listOf(dual.value) } }
        val listener = object : SessionListener {
            override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) {
                users += userId
            }
        }
        backgroundScope.launch { ConnectionController(adb, FakeConnector(backgroundScope, runningApp), "0.1.0", settings, listener = listener).run() }
        runCurrent()
        assertEquals(listOf(95), users)
    }

    @Test
    fun `FR-CON-06 고른 앱이 사라지면 그 앱을 기다린다`() = runTest {
        val dual = SocketName(APP.packageName, 95)
        val f = Fixture(this, listOf(phone)).apply {
            adb.sockets = { listOf(APP.value, dual.value) }
            controller.selectApp(dual)
        }
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)

        f.adb.sockets = { listOf(APP.value) }
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Reconnecting(phone, appInfo, ConnectionProblem.SelectedAppMissing(dual)), f.state)
    }

    @Test
    fun `FR-CON-09 SDK 소켓이 하나도 없으면 접속하지 않고 앱 미실행으로 판정한다`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { adb.sockets = { listOf("chrome_devtools_remote") } }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AppNotRunning), f.state)
        assertEquals(emptyList(), f.connector.ports)
        assertEquals(emptyMap(), f.adb.forwards)

        f.adb.sockets = { listOf(APP.value) }
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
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
    fun `FR-CON-05 NFR-REL-03 응답하지 않는 앱에는 재시도 간격을 늘리고 응답하면 다시 연결한다`() = runTest {
        // 백그라운드에서 정지된 앱처럼 접속은 받지만 아무 응답도 하지 않는다.
        val starts = mutableListOf<Long>()
        val frozen: suspend (Transport) -> Unit = {
            starts += currentTime
            RawApp(it).drain()
        }
        val f = Fixture(this, listOf(phone)).apply { connector.app = frozen }
        runCurrent()

        advance(50.seconds)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.HandshakeTimeout), f.state)
        // 시도마다 핸드셰이크를 5초 기다린 뒤, 1·2·4·4·4초를 쉰다.
        val handshake = timings.handshakeTimeout.inWholeMilliseconds
        val waits = listOf(1_000L, 2_000L, 4_000L, 4_000L, 4_000L)
        assertEquals(waits.runningFold(0L) { at, wait -> at + handshake + wait }, starts.take(6))

        // 앱이 다시 응답하면 늘어난 간격(상한 4초) 안에 연결된다.
        f.connector.app = runningApp
        advance(timings.handshakeTimeout + settings.maxUnresponsiveRetryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `FR-CON-05 응답하지 않는 시도가 이어질 때만 재시도 간격을 두 배씩 상한까지 늘린다`() {
        val delays = (0..6).map { settings.retryDelay(it) }
        assertEquals(listOf(1, 1, 2, 4, 4, 4, 4).map { it.seconds }, delays)
        assertEquals(4.seconds, settings.retryDelay(10_000), "넘치지 않는다")
        // 상한이 기본 간격보다 짧으면 기본 간격을 쓴다.
        assertEquals(3.seconds, ConnectionSettings(retryInterval = 3.seconds, maxUnresponsiveRetryInterval = 1.seconds).retryDelay(5))
    }

    @Test
    fun `FR-CON-01 포워드를 거는 도중 취소되면 만들어졌을 수 있는 포워드를 찾아 지운다`() = runTest {
        val f = Fixture(this, listOf(phone, tablet)).apply {
            adb.hangAfterForward = true
            controller.select(phone.serial)
        }
        runCurrent()
        assertEquals(mapOf(50000 to phone.serial), f.adb.forwards, "포워드는 만들어졌지만 Host는 포트를 받지 못했다")

        // 기기를 바꾸면 진행 중인 시도가 취소된다.
        f.adb.hangAfterForward = false
        f.controller.select(tablet.serial)
        advance(settings.retryInterval)
        assertEquals(mapOf(50001 to tablet.serial), f.adb.forwards)
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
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

    /** 핸드셰이크 뒤 [events]에 넣는 이벤트를 Host로 보내는 앱. */
    private fun sendingApp(events: Channel<Message>): suspend (Transport) -> Unit =
        { AppSession(it, ProtobufMessageCodec, appInfo, timings, outgoing = events).run() }

    /** 앱이 새 [events]로 다시 연결한다. */
    private fun TestScope.restartApp(f: Fixture, events: Channel<Message>) {
        f.connector.app = sendingApp(events)
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)
        assertIs<ConnectionState.Connected>(f.state)
    }

    @Test
    fun `FR-NET-07 NFR-PERF-07 세션에서 받은 네트워크 이벤트를 저장소에 짝지어 쌓는다`() = runTest {
        val f = start()
        val events = Channel<Message>(Channel.UNLIMITED)
        restartApp(f, events)

        events.trySend(request(1, method = "POST"))
        advance(500.milliseconds)
        assertEquals(Outcome.Pending, f.network.entries.value.single().outcome)

        events.trySend(response(1, statusCode = 201))
        advance(500.milliseconds)
        val entry = f.network.entries.value.single()
        assertEquals("POST", entry.method)
        assertEquals(201, assertIs<Outcome.Completed>(entry.outcome).statusCode)

        advance(60.seconds)
        assertIs<ConnectionState.Connected>(f.state, "이벤트를 받아도 heartbeat는 이어진다")
    }

    @Test
    fun `FR-NET-07 FR-CON-05 연결을 잃으면 진행 중인 행은 중단되고 같은 앱에 다시 연결해도 목록이 남는다`() = runTest {
        val f = start()
        val events = Channel<Message>(Channel.UNLIMITED)
        restartApp(f, events)
        events.trySend(request(1))
        advance(500.milliseconds)

        val next = Channel<Message>(Channel.UNLIMITED)
        restartApp(f, next)
        next.trySend(request(1))
        next.trySend(response(1))
        advance(500.milliseconds)

        val (before, after) = f.network.entries.value
        assertEquals(Outcome.Interrupted, before.outcome)
        assertIs<Outcome.Completed>(after.outcome)
    }

    @Test
    fun `FR-CON-06 FR-NET-07 다른 기기에 연결하면 이전 기기의 목록을 비운다`() = runTest {
        val f = start(phone)
        val events = Channel<Message>(Channel.UNLIMITED)
        restartApp(f, events)
        events.trySend(request(1))
        f.adb.devices = listOf(phone, tablet)
        advance(settings.devicePollInterval)
        assertEquals(1, f.network.entries.value.size)

        f.connector.app = runningApp
        f.controller.select(tablet.serial)
        runCurrent()
        advance(500.milliseconds)
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
        assertEquals(emptyList(), f.network.entries.value)
    }

    @Test
    fun `FR-NET-07 Host가 취소한 세션에도 종료를 알리고 연결되지 않은 시도에는 아무것도 알리지 않는다`() = runTest {
        val calls = mutableListOf<String>()
        val listener = object : SessionListener {
            override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) {
                calls += "started ${device.serial}"
            }

            override fun onSessionEnded() {
                calls += "ended"
            }
        }
        val connector = FakeConnector(backgroundScope, appNotRunning)
        val controller = ConnectionController(FakeAdb(listOf(phone)), connector, "0.1.0", settings, listener = listener)
        val job = backgroundScope.launch { controller.run() }
        advance(settings.retryInterval * 3)
        assertEquals(emptyList(), calls)

        connector.app = runningApp
        advance(settings.retryInterval)
        job.cancelAndJoin()
        assertEquals(listOf("started ${phone.serial}", "ended"), calls)
    }

    @Test
    fun `FR-CON-01 Host가 끝나면 걸어 둔 포워드를 지운다`() = runTest {
        val f = start()
        assertEquals(1, f.adb.forwards.size)
        f.job.cancelAndJoin()
        assertEquals(emptyMap(), f.adb.forwards)
    }

    private companion object {
        /** 기기에서 SDK가 연 소켓. */
        val APP = SocketName("com.example.app", 0)
    }
}
