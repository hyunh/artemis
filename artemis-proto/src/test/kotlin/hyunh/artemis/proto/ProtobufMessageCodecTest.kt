package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.HostSession
import hyunh.artemis.core.Message
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.core.inMemoryTransportPair
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class ProtobufMessageCodecTest {
    private val appInfo = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")

    @Test
    fun `FR-CON-02 모든 메시지가 Protobuf로 직렬화 후 같은 값으로 복원된다`() {
        val samples = listOf(
            Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"),
            Message.AppHello(ArtemisProtocol.VERSION, appInfo),
            Message.Ping(7),
            Message.Pong(Long.MAX_VALUE),
            Message.Pong(-1), // uint64 최댓값
        )
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Envelope의 oneof에 payload가 추가되면 도메인 변환도 함께 추가하도록, 모든 종류를 다뤘는지 확인한다.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).payloadCase }.toSet()
        assertEquals(Envelope.PayloadCase.entries.toSet() - Envelope.PayloadCase.PAYLOAD_NOT_SET, covered)
    }

    @Test
    fun `FR-CON-03 모르는 payload는 Unknown으로 해석된다`() {
        // 필드 번호 99, 길이 0 (EnvelopeTest 참조)
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(byteArrayOf(0x9a.toByte(), 0x06, 0x00)))
    }

    @Test
    fun `NFR-REL-05 해석할 수 없는 바이트는 예외로 알린다`() {
        // 필드 1(HostHello)이 길이 10을 약속하지만 본문이 없다.
        assertFails { ProtobufMessageCodec.decode(byteArrayOf(0x0a, 0x0a)) }
    }

    @Test
    fun `FR-CON-11 Protobuf 코덱으로 SDK와 Host 세션을 붙이면 앱 정보가 전달된다`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val received = CompletableDeferred<AppInfo>()
        val appEnd = async { AppSession(appSide, ProtobufMessageCodec, appInfo).run() }
        val hostEnd = async { HostSession(hostSide, ProtobufMessageCodec, "0.1.0").run { received.complete(it) } }

        assertEquals(appInfo, received.await())
        hostSide.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }
}
