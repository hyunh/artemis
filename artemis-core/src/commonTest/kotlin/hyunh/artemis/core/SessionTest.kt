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

    /** 세션 하나의 상대 역할을 손으로 하는 쪽. 프로토콜을 어기는 상대를 흉내낼 때 쓴다. */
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
    fun `FR-CON-11 핸드셰이크가 끝나면 Host가 앱 정보를 받는다`() = runTest {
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
    fun `FR-NET-07 연결된 동안 SDK가 보낸 이벤트가 순서대로 Host에 전달되고 heartbeat도 계속된다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val outgoing = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings, outgoing).run() }
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run(onMessage = { received.send(it) }) }

        (1L..3L).forEach { outgoing.send(TestCodec.networkRequest(it)) }
        assertEquals((1L..3L).map(TestCodec::networkRequest), List(3) { received.receive() })

        testScheduler.advanceTimeBy(1.minutes)
        assertFalse(hostEnd.isCompleted, "이벤트를 보낸 뒤에도 heartbeat가 이어져야 한다")
        outgoing.send(TestCodec.networkRequest(4))
        assertEquals(TestCodec.networkRequest(4), received.receive())

        hostSide.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    @Test
    fun `FR-LAY-01 Host가 보낸 캡처 요청이 순서대로 SDK에 전달되고 heartbeat도 계속된다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val requests = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run(onMessage = { received.send(it) }) }
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings, outgoing = requests).run() }

        (1L..2L).forEach { requests.send(Message.LayoutCaptureRequest(it)) }
        assertEquals(listOf(Message.LayoutCaptureRequest(1), Message.LayoutCaptureRequest(2)), List(2) { received.receive() })

        testScheduler.advanceTimeBy(1.minutes)
        assertFalse(hostEnd.isCompleted, "요청을 보낸 뒤에도 heartbeat가 이어져야 한다")
        assertFalse(appEnd.isCompleted)
        assertTrue(received.isEmpty, "Ping은 SDK의 onMessage로 넘어가지 않는다")

        hostSide.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    @Test
    fun `FR-LAY-01 핸드셰이크 전에 쌓인 요청은 HostHello보다 먼저 나가지 않는다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(appSide)
        val requests = Channel<Message>(Channel.UNLIMITED).apply { trySend(Message.LayoutCaptureRequest(1)) }
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings, outgoing = requests).run() }

        assertIs<Message.HostHello>(peer.receive(), "핸드셰이크보다 요청이 먼저 나갔다")
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        // 연결된 뒤에는 Ping과 요청이 오간다. 요청이 반드시 도착해야 한다.
        val afterHandshake = List(2) { peer.receive() }
        assertTrue(Message.LayoutCaptureRequest(1) in afterHandshake, "$afterHandshake")

        peer.close()
        hostEnd.await()
    }

    @Test
    fun `FR-CON-07 핸드셰이크 전에 쌓인 이벤트는 AppHello보다 먼저 나가지 않는다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val outgoing = Channel<Message>(Channel.UNLIMITED).apply { trySend(TestCodec.networkRequest(1)) }
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings, outgoing).run() }

        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive(), "핸드셰이크 응답보다 이벤트가 먼저 나갔다")
        assertEquals(TestCodec.networkRequest(1), peer.receive())

        peer.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
    }

    @Test
    fun `FR-CON-10 heartbeat가 오가는 동안에는 연결이 유지된다`() = runTest {
        val (host, app, transports) = connect()
        val hostEnd = async { host.run() }
        val appEnd = async { app.run() }

        testScheduler.advanceTimeBy(10.minutes)
        assertFalse(hostEnd.isCompleted, "Pong이 제때 오면 Host는 끊김으로 판정하지 않는다")
        assertFalse(appEnd.isCompleted, "Ping이 제때 오면 SDK는 연결을 정리하지 않는다")

        transports.first.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    @Test
    fun `FR-CON-03 버전이 다르면 양쪽 모두 연결을 거부하고 Host는 두 버전을 안다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }

        val otherVersion = ArtemisProtocol.VERSION + 1
        peer.send(Message.HostHello(otherVersion, "9.9.9"))
        // 버전이 달라도 SDK는 자기 버전을 알려준 뒤 끊는다.
        val reply = assertIs<Message.AppHello>(peer.receive())
        assertEquals(ArtemisProtocol.VERSION, reply.protocolVersion)
        assertEquals(SessionEnd.VersionMismatch(ArtemisProtocol.VERSION, otherVersion), appEnd.await())

        // Host 쪽: 다른 버전의 AppHello를 받으면 두 버전을 담아 끝난다.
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
    fun `FR-CON-09 AppHello 전에 끊기면 Host는 앱이 실행 중이 아닌 것으로 판정한다`() = runTest {
        // adb forward는 대상 소켓이 없어도 접속을 받아준 뒤 바로 끊는다. 그 상황을 흉내낸다.
        val (hostSide, appSide) = inMemoryTransportPair()
        appSide.close()
        var connected = false
        val end = HostSession(hostSide, TestCodec, "0.1.0", timings).run { connected = true }
        assertEquals(SessionEnd.AppNotRunning, end)
        assertFalse(connected, "접속 성공을 연결됨으로 판단하지 않는다")
    }

    @Test
    fun `FR-CON-09 Host는 HostHello를 받은 뒤 끊겨도 앱 미실행으로 판정한다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(appSide)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        assertIs<Message.HostHello>(peer.receive())
        peer.close()
        assertEquals(SessionEnd.AppNotRunning, hostEnd.await())
    }

    @Test
    fun `FR-CON-10 SDK가 Pong을 보내지 않으면 Host는 끊김으로 판정한다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(appSide)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        assertIs<Message.HostHello>(peer.receive())
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        // Ping을 받기만 하고 답하지 않는다.
        assertIs<Message.Ping>(peer.receive())

        val start = testScheduler.currentTime
        assertEquals(SessionEnd.HeartbeatTimeout, hostEnd.await())
        assertEquals(timings.pongTimeout.inWholeMilliseconds, testScheduler.currentTime - start)
    }

    /** [peer]가 [body]를 한 프레임으로, [chunk]바이트씩 [every]마다 나눠 보낸다. 느린 연결을 흉내낸다. */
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
    fun `FR-CON-10 큰 이벤트를 느리게 받는 동안에는 Pong이 늦어도 끊김으로 판정하지 않는다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val received = Channel<Message>(Channel.UNLIMITED)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run(onMessage = { received.send(it) }) }
        val peer = RawPeer(appSide)
        assertIs<Message.HostHello>(peer.receive())
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        val ping = assertIs<Message.Ping>(peer.receive())

        // 큰 이벤트가 Pong보다 먼저 줄을 섰다. 다 보내는 데 Pong 대기 시간의 두 배가 넘게 걸린다.
        val event = ("NetworkRequest|7|" + "x".repeat(12 * 1024)).encodeToByteArray()
        appSide.sendSlowly(event, chunk = 1024, every = 1.seconds)
        assertTrue(testScheduler.currentTime > timings.pongTimeout.inWholeMilliseconds * 2)
        peer.send(Message.Pong(ping.sequence))

        assertEquals(TestCodec.networkRequest(7), received.receive())
        assertIs<Message.Ping>(peer.receive(), "연결이 이어져 다음 Ping이 온다")
        assertTrue(hostEnd.isActive)
        peer.close()
        assertEquals(SessionEnd.Closed, hostEnd.await())
    }

    @Test
    fun `FR-CON-10 큰 이벤트를 받다가 바이트가 끊기면 그때부터 Pong 대기 시간 뒤 끊김으로 판정한다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        val peer = RawPeer(appSide)
        assertIs<Message.HostHello>(peer.receive())
        peer.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        assertIs<Message.Ping>(peer.receive())

        val event = ("NetworkRequest|7|" + "x".repeat(12 * 1024)).encodeToByteArray()
        appSide.sendSlowly(event, chunk = 1024, every = 1.seconds, upTo = 8 * 1024)
        // 마지막 조각은 1초 전에 왔다.
        val lastByte = testScheduler.currentTime - 1_000
        assertEquals(SessionEnd.HeartbeatTimeout, hostEnd.await())
        assertEquals(lastByte + timings.pongTimeout.inWholeMilliseconds, testScheduler.currentTime)
    }

    /** 네트워크 요청 이벤트를 [padding]바이트만큼 부풀려 보내는 코덱. 큰 이벤트를 흉내낸다. */
    private class PaddedCodec(private val padding: Int) : MessageCodec {
        override fun encode(message: Message): ByteArray =
            if (message is Message.NetworkRequest) "NetworkRequest|${message.id}|${"x".repeat(padding)}".encodeToByteArray() else TestCodec.encode(message)

        override fun decode(bytes: ByteArray): Message = TestCodec.decode(bytes)
    }

    /**
     * Host 쪽에서 [every]마다 [chunk]바이트씩 읽는다. [total]바이트를 읽거나 [stopAfter]바이트에서 멈춘다.
     * `readAvailable`은 한 번에 채널의 한 조각(수 KB)만 주므로, 한 번 쉬기 전에 [chunk]를 채울 때까지 읽는다.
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
    fun `FR-CON-10 SDK가 큰 이벤트를 보내는 동안에는 Host의 Ping이 없어도 끊지 않는다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val outgoing = Channel<Message>(Channel.UNLIMITED)
        val size = 3 * 1024 * 1024
        val appEnd = async { AppSession(appSide, PaddedCodec(size), appInfo, timings, outgoing).run() }
        val peer = RawPeer(hostSide)
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())

        // Host는 초당 128KB만 읽는다. 다 받는 데 무수신 한도보다 오래 걸리고, 그동안 Ping을 보내지 않는다.
        outgoing.send(TestCodec.networkRequest(7))
        val start = testScheduler.currentTime
        hostSide.readSlowly(total = size, chunk = 128 * 1024, every = 1.seconds)
        assertTrue(testScheduler.currentTime - start > timings.idleTimeout.inWholeMilliseconds, "한도보다 오래 받았다")
        assertTrue(appEnd.isActive, "보낸 바이트가 빠져나가는 동안에는 연결을 유지한다")

        // 다 보낸 뒤에는 Host가 아무것도 보내지 않으므로 무수신 한도 뒤 끝난다.
        assertEquals(SessionEnd.HeartbeatTimeout, appEnd.await())
    }

    @Test
    fun `FR-CON-10 SDK가 보내던 바이트가 빠져나가지 않으면 무수신 한도 뒤 끊는다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val outgoing = Channel<Message>(Channel.UNLIMITED)
        val size = 3 * 1024 * 1024
        val appEnd = async { AppSession(appSide, PaddedCodec(size), appInfo, timings, outgoing).run() }
        val peer = RawPeer(hostSide)
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())

        // Host가 조금 읽다가 멈춘다(앱 쪽에서 보면 Host가 사라진 것과 같다).
        outgoing.send(TestCodec.networkRequest(7))
        hostSide.readSlowly(total = size, chunk = 128 * 1024, every = 1.seconds, stopAfter = 512 * 1024)
        val stopped = testScheduler.currentTime
        assertEquals(SessionEnd.HeartbeatTimeout, appEnd.await())
        assertTrue(testScheduler.currentTime - stopped <= timings.idleTimeout.inWholeMilliseconds, "멈춘 뒤 한도 안에 끝난다")
    }

    @Test
    fun `FR-CON-10 Host가 Ping을 보내지 않으면 SDK는 연결을 정리한다`() = runTest {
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
    fun `FR-CON-10 SDK는 Ping의 순번을 그대로 Pong에 담는다`() = runTest {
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
    fun `FR-CON-09 상대가 핸드셰이크에 답하지 않으면 연결됨으로 보지 않고 정해진 시간 뒤 끝난다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        val appEnd = async { AppSession(inMemoryTransportPair().second, TestCodec, appInfo, timings).run() }
        assertEquals(SessionEnd.HandshakeTimeout, hostEnd.await())
        assertEquals(SessionEnd.HandshakeTimeout, appEnd.await())
        appSide.close()
    }

    @Test
    fun `FR-CON-03 모르는 종류의 메시지는 무시하고 연결을 이어간다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val peer = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }

        peer.sendRaw(TestCodec.FROM_NEWER_PEER) // 핸드셰이크 전
        peer.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        assertIs<Message.AppHello>(peer.receive())
        peer.sendRaw(TestCodec.FROM_NEWER_PEER) // 핸드셰이크 후
        peer.send(Message.Ping(1))
        assertEquals(Message.Pong(1), peer.receive())

        peer.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
    }

    @Test
    fun `FR-CON-04 큰 메시지를 받는 도중 이쪽이 연결을 닫으면 프로토콜 오류가 아니라 닫힘으로 끝난다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val host = HostSession(hostSide, TestCodec, "0.1.0", timings)
        val app = RawPeer(appSide)
        val hostEnd = async { host.run() }
        assertIs<Message.HostHello>(app.receive())
        app.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        // 길이 1000짜리 프레임의 앞부분만 보낸다. Host는 본문을 마저 기다린다.
        appSide.output.writeFully(byteArrayOf(0xe8.toByte(), 0x07, 1, 2, 3))
        appSide.output.flush()
        testScheduler.runCurrent()

        hostSide.close()
        assertEquals(SessionEnd.Closed, hostEnd.await())
    }

    @Test
    fun `NFR-REL-05 해석할 수 없는 메시지를 받으면 예외 없이 ProtocolError로 끝난다`() = runTest {
        // Host 쪽
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeApp = RawPeer(appSide)
        val hostEnd = async { HostSession(hostSide, TestCodec, "0.1.0", timings).run() }
        assertIs<Message.HostHello>(fakeApp.receive())
        fakeApp.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        assertIs<Message.Ping>(fakeApp.receive())
        fakeApp.sendRaw(TestCodec.GARBAGE)
        assertIs<SessionEnd.ProtocolError>(hostEnd.await())

        // SDK 쪽
        val (hostSide2, appSide2) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide2)
        val appEnd = async { AppSession(appSide2, TestCodec, appInfo, timings).run() }
        fakeHost.sendRaw(TestCodec.GARBAGE)
        assertIs<SessionEnd.ProtocolError>(appEnd.await())
    }

    @Test
    fun `NFR-REL-05 핸드셰이크 순서를 어기면 ProtocolError로 끝난다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, TestCodec, appInfo, timings).run() }
        fakeHost.send(Message.Ping(1)) // HostHello 없이 Ping부터
        assertIs<SessionEnd.ProtocolError>(appEnd.await())
    }

    @Test
    fun `NFR-REL-01 코덱이 예외를 던져도 세션은 예외 없이 끝난다`() = runTest {
        val broken = object : MessageCodec {
            override fun encode(message: Message): ByteArray = throw IllegalStateException("주입한 실패")
            override fun decode(bytes: ByteArray): Message = TestCodec.decode(bytes)
        }
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, broken, appInfo, timings).run() }
        fakeHost.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))
        val end = assertIs<SessionEnd.Failed>(appEnd.await())
        assertEquals("주입한 실패", end.cause.message)
    }

    @Test
    fun `NFR-REL-01 보낼 메시지가 프레임 상한을 넘으면 연결 끊김이 아니라 내부 오류로 끝난다`() = runTest {
        val oversized = object : MessageCodec {
            override fun encode(message: Message): ByteArray =
                if (message is Message.AppHello) ByteArray(Framing.MAX_FRAME_SIZE + 1) else TestCodec.encode(message)
            override fun decode(bytes: ByteArray): Message = TestCodec.decode(bytes)
        }
        val (hostSide, appSide) = inMemoryTransportPair()
        val fakeHost = RawPeer(hostSide)
        val appEnd = async { AppSession(appSide, oversized, appInfo, timings).run() }
        fakeHost.send(Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"))

        val end = assertIs<SessionEnd.Failed>(appEnd.await(), "상대가 닫았다(Closed)고 잘못 보고하면 원인을 알 수 없다")
        assertIs<IllegalStateException>(end.cause)
    }

    @Test
    fun `FR-CON-10 heartbeat 시간 상수가 정상 연결을 끊는 조합이면 거부한다`() {
        val result = runCatching { SessionTimings(pingInterval = 5.seconds, pongTimeout = 5.seconds, idleTimeout = 10.seconds) }
        assertTrue(result.isFailure)
    }
}
