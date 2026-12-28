package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.Message
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.supports
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A Host works with SDKs of its own release or older. These tests hold it to that for published SDKs. */
class SdkCompatibilityTest {
    private fun fixture(release: String): Map<String, ByteArray> =
        checkNotNull(javaClass.getResourceAsStream("/compat/$release.txt")) { "no fixture for $release" }
            .bufferedReader().readLines().filter { it.isNotBlank() }.associate { line ->
                val (name, hex) = line.split(" ")
                name to hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            }

    /** Every published SDK with the messages it sends. Add each release that adds a message or a field. */
    private val published = mapOf(
        "1.0.0-alpha01" to Alpha01Messages.sdkToHost,
        "1.0.0-alpha02" to Alpha02Messages.sdkToHost,
        "1.0.0-alpha04" to Alpha04Messages.sdkToHost,
    )

    @Test
    fun `NFR-COMPAT-04 every message each published SDK sends is read as it was sent`() {
        published.forEach { (release, messages) ->
            val bytes = fixture(release)
            assertEquals(messages.keys, bytes.keys, release)
            messages.forEach { (name, message) ->
                assertEquals(message, ProtobufMessageCodec.decode(bytes.getValue(name)), "$release $name")
            }
            assertEquals(sentBySdk, bytes.values.map { Envelope.parseFrom(it).payloadCase }.toSet(), release)
        }
    }

    @Test
    fun `NFR-COMPAT-04 the 1_0_0-alpha02 SDK lists every first-release feature`() {
        val hello = ProtobufMessageCodec.decode(fixture("1.0.0-alpha02").getValue("AppHello")) as Message.AppHello
        SdkFeature.entries.filter { it.since == "1.0.0-alpha01" }.forEach {
            assertTrue(it.wireName in hello.appInfo.features, "$it")
            assertTrue(hello.appInfo.supports(it), "$it")
        }
    }

    @Test
    fun `NFR-COMPAT-04 FR-LAY-12 SDKs before 1_0_0-alpha04 lack device settings and their captures carry none`() {
        published.filterKeys { it in setOf("1.0.0-alpha01", "1.0.0-alpha02") }.forEach { (release, messages) ->
            val hello = messages.values.filterIsInstance<Message.AppHello>().single()
            assertFalse(hello.appInfo.supports(SdkFeature.DeviceSettings), release)
            messages.values.filterIsInstance<Message.LayoutCapture>().forEach { assertEquals(null, it.settings, release) }
        }
    }

    @Test
    fun `NFR-COMPAT-04 FR-LAY-12 the 1_0_0-alpha04 SDK lists device settings and its capture carries them`() {
        val bytes = fixture("1.0.0-alpha04")
        val hello = ProtobufMessageCodec.decode(bytes.getValue("AppHello")) as Message.AppHello
        assertTrue(hello.appInfo.supports(SdkFeature.DeviceSettings))
        val capture = ProtobufMessageCodec.decode(bytes.getValue("LayoutCapture")) as Message.LayoutCapture
        assertEquals(560, capture.settings?.densityDpi)
        assertEquals(600, capture.settings?.defaultDensityDpi)
    }

    /** Every kind of message an SDK sends. */
    private val sentBySdk = setOf(
        Envelope.PayloadCase.APP_HELLO, Envelope.PayloadCase.PONG, Envelope.PayloadCase.NETWORK_REQUEST,
        Envelope.PayloadCase.NETWORK_RESPONSE, Envelope.PayloadCase.NETWORK_FAILURE, Envelope.PayloadCase.LAYOUT_CAPTURE,
        Envelope.PayloadCase.LAYOUT_CAPTURE_FAILED, Envelope.PayloadCase.LAYOUT_UNCHANGED,
        Envelope.PayloadCase.COMPOSITION_RECORDING_STATE, Envelope.PayloadCase.DATABASE, Envelope.PayloadCase.PREFERENCES,
    )

    @Test
    fun `NFR-COMPAT-04 the 1_0_0-alpha01 SDK sends no feature list and is taken to have every first-release feature`() {
        val hello = ProtobufMessageCodec.decode(fixture("1.0.0-alpha01").getValue("AppHello")) as Message.AppHello
        assertEquals(emptySet(), hello.appInfo.features)
        SdkFeature.entries.filter { it.since == "1.0.0-alpha01" }.forEach {
            assertTrue(hello.appInfo.supports(it), "$it")
        }
    }

    @Test
    fun `NFR-COMPAT-04 the feature list survives serialization, unknown names included, in field 5 of AppInfo`() {
        val features = SdkFeature.allWireNames + "from.a.newer.sdk"
        val hello = Message.AppHello(ArtemisProtocol.VERSION, AppInfo("com.example.app", "1", 1, "1.0.0-alpha02", features))
        val bytes = ProtobufMessageCodec.encode(hello)

        assertEquals(hello, ProtobufMessageCodec.decode(bytes))
        assertEquals(features.toList(), Envelope.parseFrom(bytes).appHello.appInfo.featuresList)
        assertEquals(5, hyunh.artemis.proto.AppInfo.FEATURES_FIELD_NUMBER)
    }
}
