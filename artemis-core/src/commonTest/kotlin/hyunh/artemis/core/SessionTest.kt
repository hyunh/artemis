package hyunh.artemis.core

import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeByte
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class) // testScheduler.currentTime
class SessionTest {
    private val appInfo = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")
    private val timings = SessionTimings()

    /** Plays the peer of a session by hand. Used to imitate a peer that violates the protocol. */
    private class RawPeer(private val transport: Transport) {
        private val reader = FrameReader(transport.input)
        private val writer = FrameWriter(transport.output)
        suspend fun send(message: Message) = writer.write(TestCodec.encode(message))
        suspend fun sendRaw(body: ByteArray) = writer.write(body)
        suspend fun receive(): Message? = reader.read()?.let(TestCodec::decode)
        fun close() = transport.close()
    }

    private fun TestScope.connect(
        hostVersion: String = "0.1.0",
    ): Triple<HostSession, AppSession, Pair<Transport, Transport>> {
        val (hostSide, appSide) = inMemoryTransportPair()
        return Triple(
            HostSession(hostSide, TestCodec, hostVersion, timings),
            AppSession(appSide, TestCodec, appInfo, timings),
            hostSide to appSide,
        )
    }

    @Test
    fun `FR-CON-11 Host receives the app info once the handshake completes`() = runTest {
        val (host, app, transports) = connect()
        val received = CompletableDeferred<AppInfo>()
        val appEnd = async { app.run() }
        val hostEnd = async { host.run { received.complete(it) } }

        assertEquals(appInfo, received.await())
        transports.second.close()
        assertEquals(SessionEnd.Closed, hostEnd.await())
        appEnd.await()
    }

    @Test
    fun `FR-NET-07 events sent by the SDK while connected reach the Host in order and the heartbeat continues`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val outgoing = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings, outgoing).run() }
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run(onMessage = { received.send(it) }) }

        (1L..3L).forEach { outgoing.send(TestCodec.networkRequest(it)) }
        assertEquals((1L..3L).map(TestCodec::networkRequest), List(3) { received.receive() })

        testScheduler.advanceTimeBy(1.minutes)
        assertFalse(hostEnd.isCompleted, "heartbeat must continue after events are sent")
        outgoing.send(TestCodec.networkRequest(4))
        assertEquals(TestCodec.networkRequest(4), received.receive())

        hostSide.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    @Test
    fun `FR-LAY-01 capture requests sent by the Host reach the SDK in order and the heartbeat continues`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val requests = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run(onMessage = { received.send(it) }) }
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings, outgoing = requests).run() }

        (1L..2L).forEach { requests.send(Message.LayoutCaptureRequest(it)) }
        assertEquals(listOf(Message.LayoutCaptureRequest(1), Message.LayoutCaptureRequest(2)), List(2) { received.receive() })

        testScheduler.advanceTimeBy(1.minutes)
        assertFalse(hostEnd.isCompleted, "heartbeat must continue after requests are sent")
        assertFalse(appEnd.isCompleted)
        assertTrue(received.isEmpty, "Pings are not passed to the SDK's onMessage")

        hostSide.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    @Test
    fun `FR-LAY-01 requests queued before the handshake are not sent before HostHello`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(appSide)
        val requests = Channel<Message>(Channel.UNLIMITED).apply { trySend(Message.LayoutCaptureRequest(1)) }
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings, outgoing = requests).run() }

        assertIs<Message.HostHello>(peer.receive(), "a request went out before the handshake")
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        // After connecting, Pings and requests flow. The request must arrive.
        val afterHandshake = List(2) { peer.receive() }
        assertTrue(Message.LayoutCaptureRequest(1) in afterHandshake, "$afterHandshake")

        peer.close()
        hostEnd.await()
    }

    @Test
    fun `FR-CON-07 events queued before the handshake are not sent before AppHello`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val outgoing = Channel<Message>(Channel.UNLIMITED).apply { trySend(TestCodec.networkRequest(1)) }
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings, outgoing).run() }

        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive(), "an event went out before the handshake reply")
        assertEquals(TestCodec.networkRequest(1), peer.receive())

        peer.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
    }

    @Test
    fun `FR-CON-10 connection stays up while heartbeats are exchanged`() = runTest {
        val (host, app, transports) = connect()
        val hostEnd = async { host.run() }
        val appEnd = async { app.run() }

        testScheduler.advanceTimeBy(10.minutes)
        assertFalse(hostEnd.isCompleted, "Host must not judge the connection lost when Pongs arrive in time")
        assertFalse(appEnd.isCompleted, "SDK must not tear down the connection when Pings arrive in time")

        transports.first.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    @Test
    fun `FR-CON-03 on version mismatch both sides refuse the connection and the Host knows both versions`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }

        val otherVersion = ArtemisProtocol.VERSION + 1
        peer.send(Message.HostHello(otherVersion, "9.9.9"))
        // Even on mismatch, the SDK reports its own version before disconnecting.
        val reply = assertIs<Message.AppHello>(peer.receive())
        assertEquals(ArtemisProtocol.VERSION, reply.protocolVersion)
        assertEquals(SessionEnd.VersionMismatch(ArtemisProtocol.VERSION, otherVersion), appEnd.await())

        // Host side: receiving an AppHello with a different version ends with both versions.
        val (hostSide2, appSide2) = inMemoryTransportPair()
        val fakeApp = RawPeer(appSide2)
        var connected = false
        val hostEnd = async { HostSession(hostSide2, TestCodec, "0.1.0", timings).run { connected = true } }
        assertIs<Message.HostHello>(fakeApp.receive())
        fakeApp.send(Message.AppHello(otherVersion, appInfo))
        assertEquals(SessionEnd.VersionMismatch(ArtemisProtocol.VERSION, otherVersion), hostEnd.await())
        assertFalse(connected)
    }

    @Test
    fun `FR-CON-09 Host judges the app not running when disconnected before AppHello`() = runTest {
        // adb forward accepts the connection even without a target socket and then drops it immediately. Imitate that.
        val (hostSide, appSide) = inMemoryTransportPair()
        appSide.close()
        var connected = false
        val end = HostSession(hostSide, TestCodec, "0.1.0", timings).run { connected = true }
        assertEquals(SessionEnd.AppNotRunning, end)
        assertFalse(connected, "a successful socket connect must not be treated as connected")
    }

    @Test
    fun `FR-CON-09 Host judges the app not running even when disconnected after HostHello is received`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(appSide)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        assertIs<Message.HostHello>(peer.receive())
        peer.close()
        assertEquals(SessionEnd.AppNotRunning, hostEnd.await())
    }

    @Test
    fun `FR-CON-10 Host judges the connection lost when the SDK sends no Pong`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(appSide)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        assertIs<Message.HostHello>(peer.receive())
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        // Receive the Ping but never answer it.
        assertIs<Message.Ping>(peer.receive())

        val start = testScheduler.currentTime
        assertEquals(SessionEnd.HeartbeatTimeout, hostEnd.await())
        assertEquals(timings.pongTimeout.inWholeMilliseconds, testScheduler.currentTime - start)
    }

    /** Sends [body] as one frame in [chunk]-byte pieces every [every]. Imitates a slow connection. */
    private suspend fun Transport.sendSlowly(body: ByteArray, chunk: Int, every: kotlin.time.Duration, upTo: Int = body.size) {
        var length = body.size
        while (length >= 0x80) {
            output.writeByte(((length and 0x7f) or 0x80).toByte())
            length = length ushr 7
        }
        output.writeByte(length.toByte())
        var offset = 0
        while (offset < upTo) {
            val count = minOf(chunk, upTo - offset)
            output.writeFully(body, offset, offset + count)
            output.flush()
            offset += count
            delay(every)
        }
    }

    @Test
    fun `FR-CON-10 a late Pong is not judged a disconnect while a large event is being received slowly`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val received = Channel<Message>(Channel.UNLIMITED)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run(onMessage = { received.send(it) }) }
        val peer = RawPeer(appSide)
        assertIs<Message.HostHello>(peer.receive())
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        val ping = assertIs<Message.Ping>(peer.receive())

        // A large event queued ahead of the Pong. Sending all of it takes more than twice the Pong timeout.
        val event = ("NetworkRequest|7|" + "x".repeat(12 * 1024)).encodeToByteArray()
        appSide.sendSlowly(event, chunk = 1024, every = 1.seconds)
        assertTrue(testScheduler.currentTime > timings.pongTimeout.inWholeMilliseconds * 2)
        peer.send(Message.Pong(ping.sequence))

        assertEquals(TestCodec.networkRequest(7), received.receive())
        assertIs<Message.Ping>(peer.receive(), "the connection continues and the next Ping arrives")
        assertTrue(hostEnd.isActive)
        peer.close()
        assertEquals(SessionEnd.Closed, hostEnd.await())
    }

    @Test
    fun `FR-CON-10 when bytes stop mid large event the connection is judged lost one Pong timeout after that`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        val peer = RawPeer(appSide)
        assertIs<Message.HostHello>(peer.receive())
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        assertIs<Message.Ping>(peer.receive())

        val event = ("NetworkRequest|7|" + "x".repeat(12 * 1024)).encodeToByteArray()
        appSide.sendSlowly(event, chunk = 1024, every = 1.seconds, upTo = 8 * 1024)
        // The last piece arrived one second ago.
        val lastByte = testScheduler.currentTime - 1_000
        assertEquals(SessionEnd.HeartbeatTimeout, hostEnd.await())
        assertEquals(lastByte + timings.pongTimeout.inWholeMilliseconds, testScheduler.currentTime)
    }

    /** Codec that pads network request events by [padding] bytes. Imitates large events. */
    private class PaddedCodec(private val padding: Int) : MessageCodec {
        override fun encode(message: Message): ByteArray =
            if (message is Message.NetworkRequest) "NetworkRequest|${message.id}|${"x".repeat(padding)}".encodeToByteArray() else TestCodec.encode(message)

        override fun decode(bytes: ByteArray): Message = TestCodec.decode(bytes)
    }

    /**
     * Reads [chunk] bytes every [every] on the Host side. Stops after reading [total] bytes or at [stopAfter] bytes.
     * `readAvailable` returns only one channel segment (a few KB) at a time, so keep reading until [chunk] is filled
     * before each pause.
     */
    private suspend fun Transport.readSlowly(total: Int, chunk: Int, every: kotlin.time.Duration, stopAfter: Int = total): Int {
        val buffer = ByteArray(chunk)
        val limit = minOf(total, stopAfter)
        var read = 0
        while (read < limit) {
            var inTick = 0
            while (inTick < chunk && read < limit) {
                val count = input.readAvailable(buffer, 0, minOf(chunk - inTick, limit - read))
                if (count < 0) return read
                inTick += count
                read += count
            }
            delay(every)
        }
        return read
    }

    @Test
    fun `FR-CON-10 SDK does not disconnect without Host Pings while it is sending a large event`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val outgoing = Channel<Message>(Channel.UNLIMITED)
        val size = 3 * 1024 * 1024
        val appEnd = async { AppSession(appSide, PaddedCodec(size), appInfo, timings, outgoing).run() }
        val peer = RawPeer(hostSide)
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())

        // The Host reads only 128KB per second. Receiving it all takes longer than the idle limit, and no Ping is sent
        // meanwhile.
        outgoing.send(TestCodec.networkRequest(7))
        val start = testScheduler.currentTime
        hostSide.readSlowly(total = size, chunk = 128 * 1024, every = 1.seconds)
        assertTrue(testScheduler.currentTime - start > timings.idleTimeout.inWholeMilliseconds, "receiving took longer than the limit")
        assertTrue(appEnd.isActive, "connection stays up while sent bytes are draining")

        // Once everything is sent, the Host sends nothing, so the session ends after the idle limit.
        assertEquals(SessionEnd.HeartbeatTimeout, appEnd.await())
    }

    @Test
    fun `FR-CON-10 SDK disconnects after the idle limit when its outgoing bytes stop draining`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val outgoing = Channel<Message>(Channel.UNLIMITED)
        val size = 3 * 1024 * 1024
        val appEnd = async { AppSession(appSide, PaddedCodec(size), appInfo, timings, outgoing).run() }
        val peer = RawPeer(hostSide)
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())

        // The Host reads a little and then stops (from the app's view, the same as the Host disappearing).
        outgoing.send(TestCodec.networkRequest(7))
        hostSide.readSlowly(total = size, chunk = 128 * 1024, every = 1.seconds, stopAfter = 512 * 1024)
        val stopped = testScheduler.currentTime
        assertEquals(SessionEnd.HeartbeatTimeout, appEnd.await())
        assertTrue(testScheduler.currentTime - stopped <= timings.idleTimeout.inWholeMilliseconds, "ends within the limit after stopping")
    }

    @Test
    fun `FR-CON-10 SDK tears down the connection when the Host sends no Ping`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())

        val start = testScheduler.currentTime
        assertEquals(SessionEnd.HeartbeatTimeout, appEnd.await())
        assertEquals(timings.idleTimeout.inWholeMilliseconds, testScheduler.currentTime - start)
    }

    @Test
    fun `FR-CON-10 SDK echoes the Ping sequence number in the Pong`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())

        listOf(1L, 42L, Long.MAX_VALUE).forEach {
            peer.send(Message.Ping(it))
            assertEquals(Message.Pong(it), peer.receive())
        }
        peer.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
    }

    @Test
    fun `FR-CON-09 when the peer does not answer the handshake it is not treated as connected and ends after the timeout`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        val appEnd = async { AppSession(inMemoryTransportPair().second, TestCodec, appInfo, timings).run() }
        assertEquals(SessionEnd.HandshakeTimeout, hostEnd.await())
        assertEquals(SessionEnd.HandshakeTimeout, appEnd.await())
        appSide.close()
    }

    @Test
    fun `FR-CON-03 unknown message types are ignored and the connection continues`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }

        peer.sendRaw(TestCodec.FROM_NEWER_PEER) // before the handshake
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())
        peer.sendRaw(TestCodec.FROM_NEWER_PEER) // after the handshake
        peer.send(Message.Ping(1))
        assertEquals(Message.Pong(1), peer.receive())

        peer.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
    }

    @Test
    fun `FR-CON-04 closing on this side while receiving a large message ends as Closed rather than a protocol error`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val host = HostSession(hostSide, TestCodec, "0.1.0", timings)
        val app = RawPeer(appSide)
        val hostEnd = async { host.run() }
        assertIs<Message.HostHello>(app.receive())
        app.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        // Send only the start of a frame of length 1000. The Host keeps waiting for the rest of the body.
        appSide.output.writeFully(byteArrayOf(0xe8.toByte(), 0x07, 1, 2, 3))
        appSide.output.flush()
        testScheduler.runCurrent()

        hostSide.close()
        assertEquals(SessionEnd.Closed, hostEnd.await())
    }

    @Test
    fun `NFR-REL-05 receiving an undecodable message ends with ProtocolError without throwing`() = runTest {
        // Host side
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeApp = RawPeer(appSide)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        assertIs<Message.HostHello>(fakeApp.receive())
        fakeApp.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        assertIs<Message.Ping>(fakeApp.receive())
        fakeApp.sendRaw(TestCodec.GARBAGE)
        assertIs<SessionEnd.ProtocolError>(hostEnd.await())

        // SDK side
        val (hostSide2, appSide2) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide2)
        val appEnd = async { AppSession(appSide2, TestCodec, appInfo, timings).run() }
        fakeHost.sendRaw(TestCodec.GARBAGE)
        assertIs<SessionEnd.ProtocolError>(appEnd.await())
    }

    @Test
    fun `NFR-REL-05 violating the handshake order ends with ProtocolError`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }
        fakeHost.send(Message.Ping(1)) // Ping first, without HostHello
        assertIs<SessionEnd.ProtocolError>(appEnd.await())
    }

    @Test
    fun `NFR-REL-01 session ends without throwing even when the codec throws`() = runTest {
        val broken = object : MessageCodec {
            override fun encode(message: Message): ByteArray = throw IllegalStateException("injected failure")
            override fun decode(bytes: ByteArray): Message = TestCodec.decode(bytes)
        }
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, broken, appInfo, timings).run() }
        fakeHost.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        val end = assertIs<SessionEnd.Failed>(appEnd.await())
        assertEquals("injected failure", end.cause.message)
    }

    @Test
    fun `NFR-REL-01 an outgoing message over the frame limit ends as an internal error rather than a disconnect`() = runTest {
        val oversized = object : MessageCodec {
            override fun encode(message: Message): ByteArray =
                if (message is Message.AppHello) ByteArray(Framing.MAX_FRAME_SIZE + 1) else TestCodec.encode(message)
            override fun decode(bytes: ByteArray): Message = TestCodec.decode(bytes)
        }
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, oversized, appInfo, timings).run() }
        fakeHost.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))

        val end = assertIs<SessionEnd.Failed>(appEnd.await(), "misreporting it as the peer closing (Closed) hides the cause")
        assertIs<IllegalStateException>(end.cause)
    }

    @Test
    fun `FR-CON-10 heartbeat timing constants that would drop a healthy connection are rejected`() {
        val result = runCatching { SessionTimings(pingInterval = 5.seconds, pongTimeout = 5.seconds, idleTimeout = 10.seconds) }
        assertTrue(result.isFailure)
    }
}
