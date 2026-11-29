package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.HostSession
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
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
            Message.NetworkRequest(
                id = 1,
                startTimeMs = 1_795_000_000_000,
                method = "POST",
                url = "https://api.example.com/v1/items?q=1",
                headers = listOf(HttpHeader("Content-Type", "application/json"), HttpHeader("Authorization", "<masked>", masked = true)),
                body = HttpBody("{\"a\":1}".encodeToByteArray(), totalSize = 7, truncated = false),
            ),
            Message.NetworkRequest(2, 0, "GET", "https://example.com", emptyList(), body = null),
            Message.NetworkResponse(
                id = 1,
                statusCode = 201,
                headers = listOf(HttpHeader("Set-Cookie", "<masked>", masked = true)),
                body = HttpBody(ByteArray(10) { it.toByte() }, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true),
                durationMs = 42,
            ),
            Message.NetworkFailure(id = 2, reason = "SocketTimeoutException: timeout", durationMs = 10_000),
        )
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Envelope의 oneof에 payload가 추가되면 도메인 변환도 함께 추가하도록, 모든 종류를 다뤘는지 확인한다.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).payloadCase }.toSet()
        assertEquals(Envelope.PayloadCase.entries.toSet() - Envelope.PayloadCase.PAYLOAD_NOT_SET, covered)
    }

    @Test
    fun `FR-NET-04 FR-NET-06 바디가 없음과 빈 바디, 잘림과 가림 표시가 왕복 후에도 구분된다`() {
        val noBody = Message.NetworkResponse(1, 204, emptyList(), body = null, durationMs = 1)
        val emptyBody = noBody.copy(body = HttpBody(ByteArray(0), totalSize = 0, truncated = false))
        assertEquals(noBody, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(noBody)))
        assertEquals(emptyBody, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(emptyBody)))

        // 원래 값이 정말 "<masked>"인 헤더와 SDK가 가린 헤더는 masked 표시로만 구분된다.
        val headers = listOf(HttpHeader("X-Literal", "<masked>", masked = false), HttpHeader("Cookie", "<masked>", masked = true))
        val decoded = ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(noBody.copy(headers = headers)))
        assertEquals(headers, (decoded as Message.NetworkResponse).headers)
    }

    @Test
    fun `FR-CON-02 네트워크 이벤트의 필드 번호는 바뀌지 않는다`() {
        // Envelope 필드 7(NetworkFailure) 안에 id=1(필드 1), reason="x"(필드 2), duration_ms=2(필드 3).
        // 번호가 바뀌면 다른 버전의 SDK와 Host가 서로의 이벤트를 다르게 읽는다.
        val bytes = ProtobufMessageCodec.encode(Message.NetworkFailure(id = 1, reason = "x", durationMs = 2))
        assertEquals("3a0708011201781802", bytes.joinToString("") { "%02x".format(it) })
        assertEquals(5, Envelope.NETWORK_REQUEST_FIELD_NUMBER)
        assertEquals(6, Envelope.NETWORK_RESPONSE_FIELD_NUMBER)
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
