package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.HostSession
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture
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
            Message.LayoutCaptureRequest(requestId = 3),
            layoutCapture,
            Message.LayoutCaptureFailed(requestId = 3, reason = "액티비티가 없다"),
        )
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Envelope의 oneof에 payload가 추가되면 도메인 변환도 함께 추가하도록, 모든 종류를 다뤘는지 확인한다.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).payloadCase }.toSet()
        assertEquals(Envelope.PayloadCase.entries.toSet() - Envelope.PayloadCase.PAYLOAD_NOT_SET, covered)
    }

    /** View 하나와 그 안의 Compose 노드 하나, 스크린샷이 있는 창과 없는 창. */
    private val layoutCapture = Message.LayoutCapture(
        requestId = 3,
        capturedAtMs = 1_795_000_000_000,
        density = 3.5f,
        windows = listOf(
            WindowCapture(
                title = "MainActivity",
                bounds = Rect(0, 0, 1440, 3120),
                screenshot = Screenshot(byteArrayOf(-1, -40, -1, -32), width = 720, height = 1560, scale = 0.5f),
                nodes = listOf(
                    LayoutNode(
                        id = 1, parentId = LayoutNode.NO_PARENT, kind = NodeKind.View, name = "FrameLayout", bounds = Rect(0, 0, 1440, 3120),
                        view = ViewAttributes("android.widget.FrameLayout", "content", Insets(1, 2, 3, 4), Insets(5, 6, 7, 8), Visibility.Visible, 0.5f, "#FFFAFAFA"),
                    ),
                    LayoutNode(
                        id = 2, parentId = 1, kind = NodeKind.Compose, name = "Button", bounds = Rect(56, 183, 659, 273),
                        semantics = SemanticsAttributes(listOf("OK"), "확인", "ok-button", "Button", listOf("Disabled" to "false")),
                    ),
                ),
            ),
            WindowCapture(title = "Dialog", bounds = Rect(100, 1000, 1340, 1600), screenshot = null, nodes = emptyList()),
        ),
        notes = listOf("다이얼로그는 스크린샷에 없음"),
    )

    @Test
    fun `FR-LAY-05 FR-LAY-06 FR-LAY-08 비어 있을 수 있는 값은 왕복 후에도 없음으로 남는다`() {
        val bare = Message.LayoutCapture(
            requestId = 1, capturedAtMs = 0, density = 1f,
            windows = listOf(
                WindowCapture(
                    title = "", bounds = Rect(0, 0, 1, 1), screenshot = null,
                    nodes = listOf(
                        LayoutNode(1, 0, NodeKind.View, "View", Rect(0, 0, 1, 1), view = ViewAttributes("android.view.View", null, Insets.ZERO, null, Visibility.Gone, 1f, null)),
                        LayoutNode(2, 1, NodeKind.Compose, "Node", Rect(0, 0, 1, 1), semantics = SemanticsAttributes()),
                    ),
                ),
            ),
        )
        assertEquals(bare, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(bare)))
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
    fun `FR-CON-02 레이아웃 메시지의 필드 번호는 바뀌지 않는다`() {
        // Envelope 필드 8(LayoutCaptureRequest) 안에 request_id=1(필드 1).
        val bytes = ProtobufMessageCodec.encode(Message.LayoutCaptureRequest(1))
        assertEquals("42020801", bytes.joinToString("") { "%02x".format(it) })
        assertEquals(9, Envelope.LAYOUT_CAPTURE_FIELD_NUMBER)
        assertEquals(10, Envelope.LAYOUT_CAPTURE_FAILED_FIELD_NUMBER)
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
