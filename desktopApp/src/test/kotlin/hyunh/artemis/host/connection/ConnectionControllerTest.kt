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
 * Verifies the whole connection loop without a device.
 *
 * adb is replaced with [FakeAdb] and sockets with [inMemoryTransportPair], and the device side is a real [AppSession]
 * or a peer that mimics the protocol by hand. Time is virtual.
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

        /** Listening sockets per device. By default, just [APP] on every device. */
        var sockets: (String) -> List<String> = { listOf(APP.value, "chrome_devtools_remote") }

        /** Device-side socket of each current forward: port → socket name. */
        val forwardedSockets = mutableMapOf<Int, String>()

        /**
 * If true, forward creates the forward and then hangs without returning the port. Mimics being cancelled in between.
 */
        var hangAfterForward = false

        /** Current forwards: port → serial. */
        val forwards = mutableMapOf<Int, String>()
        private var nextPort = 50000

        override suspend fun devices(): List<Device> {
            devicesFailure?.let { throw it }
            return devices
        }

        override suspend fun listeningSockets(serial: String): List<String> = sockets(serial)

        override suspend fun forward(serial: String, socketName: String): Int {
            check(SocketName.parse(socketName) != null) { "forwarded to a socket that is not Artemis: $socketName" }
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

        override suspend fun restartApp(serial: String, packageName: String, userId: Int) = Unit

        override suspend fun removeForward(serial: String, port: Int) {
            check(forwards.remove(port) == serial) { "tried to remove a forward that was never set: $serial:$port" }
        }
    }

    /** Creates an in-memory transport per connection and runs [app] on the device end. */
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

    /** A device-side peer that handles the protocol by hand. */
    private class RawApp(transport: Transport) {
        private val reader = FrameReader(transport.input)
        private val writer = FrameWriter(transport.output)
        suspend fun receive(): Message? = reader.read()?.let(ProtobufMessageCodec::decode)
        suspend fun send(message: Message) = writer.write(ProtobufMessageCodec.encode(message))
        suspend fun sendRaw(bytes: ByteArray) = writer.write(bytes)

        /** Only receives until the peer closes. */
        suspend fun drain() {
            while (receive() != null) Unit
        }
    }

    private val runningApp: suspend (Transport) -> Unit = { AppSession(it, ProtobufMessageCodec, appInfo, timings).run() }

    /**
     * A device where the SDK has not opened a socket. Same as adb accepting the connection and closing it right away.
     */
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
    fun `FR-CON-06 connects to the app socket when exactly one app embeds the SDK`() = runTest {
        val f = start()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(listOf(APP), f.controller.apps.value, "non-Artemis sockets are not listed")
        assertEquals(APP, f.controller.targetApp.value)
        assertEquals(mapOf(50000 to APP.value), f.adb.forwardedSockets)
    }

    @Test
    fun `FR-CON-06 with the same app running in several user spaces it waits for the user to choose and connects to that app`() = runTest {
        val dual = SocketName(APP.packageName, 95)
        val f = Fixture(this, listOf(phone)).apply { adb.sockets = { listOf(dual.value, APP.value) } }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AppSelectionRequired), f.state)
        assertEquals(listOf(APP, dual), f.controller.apps.value, "ordered by user ID")
        assertEquals(null, f.controller.targetApp.value)
        assertEquals(emptyList(), f.connector.ports, "does not connect before a choice is made")

        f.controller.selectApp(dual)
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(dual, f.controller.targetApp.value)
        assertEquals(listOf(dual.value), f.adb.forwardedSockets.values.toList())
    }

    @Test
    fun `FR-CON-06 choosing another app while connected removes the old forward and connects to the new app`() = runTest {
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
    fun `FR-CON-06 session start notification carries the user ID of the connected app`() = runTest {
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
    fun `FR-CON-06 waits for the chosen app when it disappears`() = runTest {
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
    fun `FR-CON-09 with no SDK socket it does not connect and judges app not running`() = runTest {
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
    fun `FR-CON-11 FR-GUI-02 after handshaking with the app the connected state holds device and app info`() = runTest {
        val f = start()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(phone, f.controller.target.value)
        assertEquals(mapOf(50000 to phone.serial), f.adb.forwards)
    }

    @Test
    fun `FR-CON-10 the connection stays up while heartbeats flow`() = runTest {
        val f = start()
        advance(60.seconds)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(1, f.connector.ports.size, "does not reconnect while the connection is alive")
    }

    @Test
    fun `FR-CON-09 when the target app is not running it is judged app not running rather than connected`() = runTest {
        val adb = FakeAdb(listOf(phone))
        val connector = FakeConnector(backgroundScope, appNotRunning)
        val controller = ConnectionController(adb, connector, "0.1.0", settings)
        backgroundScope.launch { controller.run() }
        runCurrent()

        assertEquals(ConnectionState.Waiting(ConnectionProblem.AppNotRunning), controller.state.value)
        assertEquals(phone, controller.target.value, "shows on which device the app is not running")
    }

    @Test
    fun `FR-CON-05 when the app exits it goes through disconnected and reconnecting and reconnects automatically when the app returns`() = runTest {
        val f = start()

        f.connector.app = appNotRunning
        f.connector.lastAppSide!!.close()
        runCurrent()
        assertEquals(ConnectionState.Disconnected(phone, appInfo, ConnectionProblem.ConnectionClosed), f.state)

        advance(settings.retryInterval)
        assertEquals(ConnectionState.Reconnecting(phone, appInfo, ConnectionProblem.AppNotRunning), f.state)
        advance(settings.retryInterval * 5)
        assertIs<ConnectionState.Reconnecting>(f.state, "stays reconnecting until the app returns")

        val restarted = appInfo.copy(versionCode = 20305)
        f.connector.app = { AppSession(it, ProtobufMessageCodec, restarted, timings).run() }
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, restarted), f.state)
        assertEquals(1, f.adb.forwards.size, "does not set up the forward again for the same device")
    }

    @Test
    fun `FR-CON-05 NFR-REL-03 backs off retries for an unresponsive app and reconnects once it responds`() = runTest {
        // Like an app frozen in the background: accepts connections but never responds.
        val starts = mutableListOf<Long>()
        val frozen: suspend (Transport) -> Unit = {
            starts += currentTime
            RawApp(it).drain()
        }
        val f = Fixture(this, listOf(phone)).apply { connector.app = frozen }
        runCurrent()

        advance(50.seconds)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.HandshakeTimeout), f.state)
        // Each attempt waits 5 seconds for the handshake, then rests 1, 2, 4, 4, 4 seconds.
        val handshake = timings.handshakeTimeout.inWholeMilliseconds
        val waits = listOf(1_000L, 2_000L, 4_000L, 4_000L, 4_000L)
        assertEquals(waits.runningFold(0L) { at, wait -> at + handshake + wait }, starts.take(6))

        // Once the app responds again, it connects within the grown interval (capped at 4 seconds).
        f.connector.app = runningApp
        advance(timings.handshakeTimeout + settings.maxUnresponsiveRetryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `FR-CON-05 doubles the retry interval up to the cap only while attempts keep getting no response`() {
        val delays = (0..6).map { settings.retryDelay(it) }
        assertEquals(listOf(1, 1, 2, 4, 4, 4, 4).map { it.seconds }, delays)
        assertEquals(4.seconds, settings.retryDelay(10_000), "does not overflow")
        // If the cap is shorter than the base interval, the base interval is used.
        assertEquals(3.seconds, ConnectionSettings(retryInterval = 3.seconds, maxUnresponsiveRetryInterval = 1.seconds).retryDelay(5))
    }

    @Test
    fun `FR-CON-01 forwards to the app socket left by a force-quit Host are removed before forwarding again`() = runTest {
        val f = Fixture(this, listOf(phone, tablet))
        // Left behind: one to this app on this device, and others that must stay (another socket, another device).
        f.adb.forwards += mapOf(40000 to phone.serial, 40001 to phone.serial, 40002 to tablet.serial)
        f.adb.forwardedSockets += mapOf(40000 to APP.value, 40001 to "chrome_devtools_remote", 40002 to APP.value)
        f.controller.select(phone.serial)
        runCurrent()

        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(mapOf(40001 to phone.serial, 40002 to tablet.serial, 50000 to phone.serial), f.adb.forwards)
    }

    @Test
    fun `FR-CON-01 cancellation while forwarding finds and removes a forward that may have been created`() = runTest {
        val f = Fixture(this, listOf(phone, tablet)).apply {
            adb.hangAfterForward = true
            controller.select(phone.serial)
        }
        runCurrent()
        assertEquals(mapOf(50000 to phone.serial), f.adb.forwards, "the forward was created but the Host never got the port")

        // Changing the device cancels the attempt in progress.
        f.adb.hangAfterForward = false
        f.controller.select(tablet.serial)
        advance(settings.retryInterval)
        assertEquals(mapOf(50001 to tablet.serial), f.adb.forwards)
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
    }

    @Test
    fun `FR-CON-10 judges disconnected when the app sends no Pong`() = runTest {
        val f = start()
        f.connector.app = { transport ->
            val raw = RawApp(transport)
            assertIs<Message.HostHello>(raw.receive())
            raw.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
            raw.drain() // Does not answer Ping.
        }
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)

        advance(timings.pongTimeout)
        assertEquals(ConnectionState.Disconnected(phone, appInfo, ConnectionProblem.HeartbeatTimeout), f.state)
    }

    @Test
    fun `FR-CON-03 with different protocol versions it does not connect and reports both versions`() = runTest {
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
    fun `NFR-REL-05 the connection loop keeps running and reconnects after a corrupt message`() = runTest {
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
    fun `NFR-REL-05 the connection loop keeps running after an unexpected exception in an attempt`() = runTest {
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
    fun `NFR-USE-02 without adb it judges adb not installed and connects once installed`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { adb.devicesFailure = AdbException.NotFound() }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AdbNotFound), f.state)

        f.adb.devicesFailure = null
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-USE-02 a failed adb command is judged with the adb message`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { adb.devicesFailure = AdbException.CommandFailed("cannot connect to daemon") }
        runCurrent()
        assertEquals(ConnectionState.Waiting(ConnectionProblem.AdbFailed("cannot connect to daemon")), f.state)
    }

    @Test
    fun `NFR-USE-02 without a device it judges no device and connects once plugged in`() = runTest {
        val f = start(*emptyArray())
        assertEquals(ConnectionState.Waiting(ConnectionProblem.NoDevice), f.state)
        assertEquals(null, f.controller.target.value)

        f.adb.devices = listOf(phone)
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-USE-02 a device without USB debugging allowed is judged awaiting authorization and gets no forward`() = runTest {
        val locked = phone.copy(state = DeviceState.Unauthorized)
        val f = start(locked)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.DeviceUnauthorized(locked)), f.state)
        assertEquals(emptyMap(), f.adb.forwards)

        f.adb.devices = listOf(phone)
        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
    }

    @Test
    fun `NFR-USE-02 an offline device is judged unavailable`() = runTest {
        val offline = phone.copy(state = DeviceState.Offline)
        val f = start(offline)
        assertEquals(ConnectionState.Waiting(ConnectionProblem.DeviceUnavailable(offline)), f.state)
    }

    @Test
    fun `FR-CON-06 with several devices it waits for the user to choose and connects to that device`() = runTest {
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
    fun `FR-CON-06 connects to the only usable device among several`() = runTest {
        val f = start(phone.copy(state = DeviceState.Offline), tablet)
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
    }

    @Test
    fun `FR-CON-06 choosing another device while connected removes the old forward and connects to the new device`() = runTest {
        val f = start(phone)
        f.adb.devices = listOf(phone, tablet)
        advance(settings.devicePollInterval)
        assertEquals(listOf(phone, tablet), f.controller.devices.value, "refreshes the device list while connected too")

        f.controller.select(tablet.serial)
        runCurrent()
        assertEquals(ConnectionState.Connected(tablet, appInfo), f.state)
        assertEquals(listOf(tablet.serial), f.adb.forwards.values.toList())
    }

    @Test
    fun `FR-CON-06 choosing the currently connected device again does not drop the connection`() = runTest {
        val f = start(phone)
        f.controller.select(phone.serial)
        runCurrent()
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(1, f.connector.ports.size)
    }

    @Test
    fun `FR-CON-06 waits for the chosen device when it is unplugged`() = runTest {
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
    fun `FR-CON-01 failing to connect to the forwarded port removes the forward and sets up a new one next attempt`() = runTest {
        val f = Fixture(this, listOf(phone)).apply { connector.failure = IOException("Connection refused") }
        runCurrent()
        val waiting = assertIs<ConnectionState.Waiting>(f.state)
        assertIs<ConnectionProblem.ConnectFailed>(waiting.problem)
        assertEquals(emptyMap(), f.adb.forwards)

        advance(settings.retryInterval)
        assertEquals(ConnectionState.Connected(phone, appInfo), f.state)
        assertEquals(listOf(50000, 50001), f.connector.ports)
    }

    /** An app that sends to the Host the events put into [events] after the handshake. */
    private fun sendingApp(events: Channel<Message>): suspend (Transport) -> Unit =
        { AppSession(it, ProtobufMessageCodec, appInfo, timings, outgoing = events).run() }

    /** The app reconnects with new [events]. */
    private fun TestScope.restartApp(f: Fixture, events: Channel<Message>) {
        f.connector.app = sendingApp(events)
        f.connector.lastAppSide!!.close()
        advance(settings.retryInterval)
        assertIs<ConnectionState.Connected>(f.state)
    }

    @Test
    fun `FR-NET-07 NFR-PERF-07 pairs network events received on the session and stores them`() = runTest {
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
        assertIs<ConnectionState.Connected>(f.state, "heartbeats continue while receiving events")
    }

    @Test
    fun `FR-NET-07 FR-CON-05 losing the connection interrupts pending rows and the list survives reconnecting to the same app`() = runTest {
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
    fun `FR-CON-06 FR-NET-07 connecting to another device clears the previous device list`() = runTest {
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
    fun `FR-NET-07 reports the end of a session cancelled by the Host and nothing for attempts that never connected`() = runTest {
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
    fun `FR-CON-01 removes the forward it set up when the Host exits`() = runTest {
        val f = start()
        assertEquals(1, f.adb.forwards.size)
        f.job.cancelAndJoin()
        assertEquals(emptyMap(), f.adb.forwards)
    }

    private companion object {
        /** The socket the SDK opened on the device. */
        val APP = SocketName("com.example.app", 0)
    }
}
