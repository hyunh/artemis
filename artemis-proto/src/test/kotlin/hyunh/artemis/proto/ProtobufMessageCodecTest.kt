package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.PreferencesMessage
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
            layoutCapture.copy(requestId = 5, windows = listOf(composableWindow), composition = CompositionStatus.Partial),
            Message.CompositionRecordingRequest(enabled = true, onRestart = true),
            Message.CompositionRecordingRequest(enabled = false),
            Message.CompositionRecordingState(enabled = true, onRestart = false, reason = "cannot write the marker"),
            Message.CompositionRecordingState(enabled = false, onRestart = false),
            // Storage areas: their own tests cover every message of the area.
            DatabaseMessage.ListRequest(requestId = 6),
            PreferencesMessage.ListRequest(requestId = 7),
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

    /** A window whose Compose View carries a recorded composition: a user Composable over a library one. */
    private val composableWindow = WindowCapture(
        title = "MainActivity",
        bounds = Rect(0, 0, 1440, 3120),
        screenshot = null,
        nodes = listOf(
            LayoutNode(1, LayoutNode.NO_PARENT, NodeKind.View, "AndroidComposeView", Rect(0, 0, 1440, 3120), key = 7L shl 33),
            LayoutNode(2, 1, NodeKind.Compose, "Node", Rect(0, 0, 100, 50), semantics = SemanticsAttributes(listOf("Hi"))),
        ),
        composables = listOf(
            LayoutNode(
                id = 3, parentId = 1, kind = NodeKind.Composable, name = "Greeting", bounds = Rect(0, 0, 100, 50),
                key = Long.MIN_VALUE or 99, composable = ComposableAttributes("MainActivity.kt", 42, library = false, semanticsNodeId = 2),
            ),
            LayoutNode(
                id = 4, parentId = 3, kind = NodeKind.Composable, name = "Text", bounds = Rect(0, 0, 100, 50),
                key = -1, composable = ComposableAttributes(file = null, line = 0, library = true),
            ),
        ),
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
    fun `FR-LAY-07 Composition tree field numbers do not change`() {
        // Envelope field 12 (CompositionRecordingRequest): enabled=true (1), on_restart=true (2).
        assertEquals("6204080110 01".replace(" ", ""), ProtobufMessageCodec.encode(Message.CompositionRecordingRequest(true, true)).toHex())
        // Envelope field 13 (CompositionRecordingState): enabled=true (1), on_restart=true (2), reason="x" (3).
        assertEquals("6a0708011001 1a0178".replace(" ", ""), ProtobufMessageCodec.encode(Message.CompositionRecordingState(true, true, "x")).toHex())
        // LayoutCapture.composition is field 7, WindowCapture.composables field 5, LayoutNode.composable field 9 holding
        // file (1), line (2), library (3) and semantics_node_id (4). NODE_KIND_COMPOSABLE is 3.
        val node = LayoutNode(1, 0, NodeKind.Composable, "", Rect(0, 0, 0, 0), composable = ComposableAttributes("F", 2, true, 3))
        val window = WindowCapture("", Rect(0, 0, 0, 0), null, emptyList(), composables = listOf(node))
        val bytes = ProtobufMessageCodec.encode(Message.LayoutCapture(0, 0, 0f, listOf(window), composition = CompositionStatus.NoCompose)).toHex()
        assertTrue("1803" in bytes, bytes) // kind = COMPOSABLE (field 3)
        assertTrue("4a090a014610021801 2003".replace(" ", "") in bytes, bytes) // composable (field 9)
        assertTrue(bytes.endsWith("3805"), bytes) // composition = NO_COMPOSE (field 7), the last field of LayoutCapture
        assertTrue("2a" in bytes, bytes) // composables (field 5, length-delimited)
    }

    @Test
    fun `FR-LAY-07 a capture from an older SDK has no Composition tree and an unknown status reads as unspecified`() {
        val oldCapture = envelope {
            layoutCapture = layoutCapture {
                requestId = 1
                windows += windowCapture { nodes += layoutNode { id = 1; name = "View" } }
            }
        }.toByteArray()
        val decoded = ProtobufMessageCodec.decode(oldCapture) as Message.LayoutCapture
        assertEquals(CompositionStatus.Unspecified, decoded.composition)
        assertEquals(emptyList(), decoded.windows.single().composables)

        // A status value added by a newer SDK (99).
        val newer = envelope { layoutCapture = layoutCapture { compositionValue = 99 } }.toByteArray()
        assertEquals(CompositionStatus.Unspecified, (ProtobufMessageCodec.decode(newer) as Message.LayoutCapture).composition)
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

    private val settings = DeviceSettings(
        fontScale = 1.3f,
        boldText = false,
        widthPx = 1080,
        heightPx = 2340,
        widthDp = 384,
        heightDp = 832,
        smallestWidthDp = 384,
        densityDpi = 450,
        defaultDensityDpi = 420,
        darkMode = true,
        locale = "ko-KR",
        rtl = false,
        statusBar = Insets(0, 110, 0, 0),
        navigationBar = Insets(0, 0, 0, 63),
        cutout = Insets.ZERO,
    )

    @Test
    fun `FR-LAY-12 device settings stay the same after a round trip, unknown ones staying absent`() {
        val capture = Message.LayoutCapture(1, 0, 2.8125f, emptyList(), settings = settings)
        assertEquals(capture, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(capture)))
        // Bold text off and a zero cutout are values, not absent ones.
        val decoded = ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(capture)) as Message.LayoutCapture
        assertEquals(false, decoded.settings?.boldText)
        assertEquals(Insets.ZERO, decoded.settings?.cutout)

        val unknown = settings.copy(boldText = null, defaultDensityDpi = null, statusBar = null, navigationBar = null, cutout = null)
        val bare = capture.copy(settings = unknown)
        assertEquals(bare, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(bare)))
        val none = capture.copy(settings = null)
        assertEquals(none, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(none)))
    }

    @Test
    fun `FR-LAY-12 device settings field numbers do not change`() {
        // LayoutCapture.settings is field 8, holding font_scale (1, fixed32 1.5 = 0x3fc00000), bold_text (2) and cutout
        // (15) with top (2). Unset and zero values are not written.
        val only = DeviceSettings(1.5f, true, 0, 0, 0, 0, 0, 0, null, false, "", false, null, null, Insets(0, 1, 0, 0))
        val bytes = ProtobufMessageCodec.encode(Message.LayoutCapture(0, 0, 0f, emptyList(), settings = only)).toHex()
        assertTrue(bytes.endsWith("420b0d0000c03f10017a021001"), bytes)
        // The other fields, each holding 1 or "x": width_px (3) to rtl (12), then status_bar (13) and navigation_bar (14).
        val all = DeviceSettings(0f, null, 1, 1, 1, 1, 1, 1, 1, true, "x", true, Insets(1, 0, 0, 0), Insets(1, 0, 0, 0), null)
        val fields = ProtobufMessageCodec.encode(Message.LayoutCapture(0, 0, 0f, emptyList(), settings = all)).toHex()
        assertTrue(fields.endsWith("18012001280130013801400148015001 5a0178 6001 6a020801 72020801".replace(" ", "")), fields)
    }

    @Test
    fun `FR-LAY-12 a capture from an older SDK has no device settings`() {
        val oldCapture = envelope { layoutCapture = layoutCapture { requestId = 1 } }.toByteArray()
        assertEquals(null, (ProtobufMessageCodec.decode(oldCapture) as Message.LayoutCapture).settings)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
