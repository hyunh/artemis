package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.HostSession
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.LiveOptions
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
import kotlin.test.assertTrue

class ProtobufMessageCodecTest {
    private val appInfo = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")

    @Test
    fun `FR-CON-02 every message is restored to the same value after Protobuf serialization`() {
        val samples = listOf(
            Message.HostHello(ArtemisProtocol.VERSION, "0.1.0"),
            Message.AppHello(ArtemisProtocol.VERSION, appInfo),
            Message.Ping(7),
            Message.Pong(Long.MAX_VALUE),
            Message.Pong(-1), // uint64 maximum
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
            Message.LayoutCaptureRequest(requestId = 4, live = LiveOptions(afterFrame = -2, minIntervalMs = 500, settleMs = 300, maxWaitMs = 5000, screenshotScale = 0.5f)),
            layoutCapture,
            layoutCapture.copy(requestId = 4, frame = Long.MIN_VALUE),
            Message.LayoutCaptureFailed(requestId = 3, reason = "no activity"),
            Message.LayoutUnchanged(requestId = 4),
        )
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Check that every case is covered, so the domain conversion is added along with any new payload in Envelope's
        // oneof.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).payloadCase }.toSet()
        assertEquals(Envelope.PayloadCase.entries.toSet() - Envelope.PayloadCase.PAYLOAD_NOT_SET, covered)
    }

    /** One View with one Compose node inside it, plus a window with a screenshot and one without. */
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
                        semantics = SemanticsAttributes(listOf("OK"), "Confirm", "ok-button", "Button", listOf("Disabled" to "false")),
                        key = (7L shl 33) or (1L shl 32) or 42,
                    ),
                ),
            ),
            WindowCapture(title = "Dialog", bounds = Rect(100, 1000, 1340, 1600), screenshot = null, nodes = emptyList()),
        ),
        notes = listOf("dialogs are missing from the screenshot"),
    )

    @Test
    fun `FR-LAY-05 FR-LAY-06 FR-LAY-08 optional values stay absent after a round trip`() {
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
    fun `FR-NET-04 FR-NET-06 no body vs empty body and the truncated and masked flags stay distinct after a round trip`() {
        val noBody = Message.NetworkResponse(1, 204, emptyList(), body = null, durationMs = 1)
        val emptyBody = noBody.copy(body = HttpBody(ByteArray(0), totalSize = 0, truncated = false))
        assertEquals(noBody, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(noBody)))
        assertEquals(emptyBody, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(emptyBody)))

        // A header whose original value really is "<masked>" and a header masked by the SDK differ only by the masked
        // flag.
        val headers = listOf(HttpHeader("X-Literal", "<masked>", masked = false), HttpHeader("Cookie", "<masked>", masked = true))
        val decoded = ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(noBody.copy(headers = headers)))
        assertEquals(headers, (decoded as Message.NetworkResponse).headers)
    }

    @Test
    fun `FR-CON-02 network event field numbers do not change`() {
        // Inside Envelope field 7 (NetworkFailure): id=1 (field 1), reason="x" (field 2), duration_ms=2 (field 3).
        // If the numbers change, an SDK and a Host on different versions read each other's events differently.
        val bytes = ProtobufMessageCodec.encode(Message.NetworkFailure(id = 1, reason = "x", durationMs = 2))
        assertEquals("3a0708011201781802", bytes.joinToString("") { "%02x".format(it) })
        assertEquals(5, Envelope.NETWORK_REQUEST_FIELD_NUMBER)
        assertEquals(6, Envelope.NETWORK_RESPONSE_FIELD_NUMBER)
    }

    @Test
    fun `FR-CON-02 layout message field numbers do not change`() {
        // Inside Envelope field 8 (LayoutCaptureRequest): request_id=1 (field 1).
        val bytes = ProtobufMessageCodec.encode(Message.LayoutCaptureRequest(1))
        assertEquals("42020801", bytes.joinToString("") { "%02x".format(it) })
        assertEquals(9, Envelope.LAYOUT_CAPTURE_FIELD_NUMBER)
        assertEquals(10, Envelope.LAYOUT_CAPTURE_FAILED_FIELD_NUMBER)
    }

    @Test
    fun `FR-LAY-10 auto-refresh field numbers do not change`() {
        // Inside Envelope field 8: request_id=1 (field 1), live (field 2) holding after_frame=1 (1), min_interval_ms=2
        // (2), settle_ms=3 (3), max_wait_ms=4 (4), screenshot_scale=0.5 (5, fixed32 0x3f000000).
        val request = ProtobufMessageCodec.encode(Message.LayoutCaptureRequest(1, LiveOptions(1, 2, 3, 4, 0.5f)))
        assertEquals("42110801120d08011002180320042d0000003f", request.toHex())
        // Envelope field 11 (LayoutUnchanged): request_id=1.
        assertEquals("5a020801", ProtobufMessageCodec.encode(Message.LayoutUnchanged(1)).toHex())
        // LayoutCapture.frame is field 6, LayoutNode.key is field 8.
        val node = LayoutNode(1, 0, NodeKind.View, "", Rect(0, 0, 0, 0), key = 1)
        val capture = Message.LayoutCapture(0, 0, 0f, listOf(WindowCapture("", Rect(0, 0, 0, 0), null, listOf(node))), frame = 1)
        val bytes = ProtobufMessageCodec.encode(capture).toHex()
        assertTrue("4001" in bytes, bytes) // key = 1 (field 8, varint)
        assertTrue(bytes.endsWith("3001"), bytes) // frame = 1 (field 6, varint), the last field of LayoutCapture
    }

    @Test
    fun `FR-LAY-10 a request from an older Host has no live options and a capture from an older SDK has no frame or keys`() {
        // Bytes that an older Host / SDK produce: only the fields that existed before auto-refresh.
        val oldRequest = ProtobufMessageCodec.decode(fromHex("42020801"))
        assertEquals(Message.LayoutCaptureRequest(1, live = null), oldRequest)

        val oldCapture = envelope {
            layoutCapture = layoutCapture {
                requestId = 1
                windows += windowCapture { nodes += layoutNode { id = 1; name = "View" } }
            }
        }.toByteArray()
        val decoded = ProtobufMessageCodec.decode(oldCapture) as Message.LayoutCapture
        assertEquals(0, decoded.frame)
        assertEquals(LayoutNode.NO_KEY, decoded.windows.single().nodes.single().key)
    }

    @Test
    fun `FR-CON-03 unknown payload is decoded as Unknown`() {
        // Field number 99, length 0 (see EnvelopeTest)
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(byteArrayOf(0x9a.toByte(), 0x06, 0x00)))
    }

    @Test
    fun `NFR-REL-05 undecodable bytes are reported with an exception`() {
        // Field 1 (HostHello) announces a length of 10 but has no body.
        assertFails { ProtobufMessageCodec.decode(byteArrayOf(0x0a, 0x0a)) }
    }

    @Test
    fun `FR-CON-11 app info is delivered when SDK and Host sessions are connected with the Protobuf codec`() = runTest {
        val (hostSide, appSide) = inMemoryTransportPair()
        val received = CompletableDeferred<AppInfo>()
        val appEnd = async { AppSession(appSide, ProtobufMessageCodec, appInfo).run() }
        val hostEnd = async { HostSession(hostSide, ProtobufMessageCodec, "0.1.0").run { received.complete(it) } }

        assertEquals(appInfo, received.await())
        hostSide.close()
        assertEquals(SessionEnd.Closed, appEnd.await())
        hostEnd.await()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
