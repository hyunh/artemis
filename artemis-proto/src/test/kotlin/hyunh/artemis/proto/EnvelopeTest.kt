package hyunh.artemis.proto

import hyunh.artemis.core.ArtemisProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

class EnvelopeTest {
    private fun roundTrip(envelope: Envelope): Envelope = Envelope.parseFrom(envelope.toByteArray())

    @Test
    fun `FR-CON-02 every payload is restored to the same value after serialization`() {
        val samples = listOf(
            envelope { hostHello = hostHello { protocolVersion = 1; hostVersion = "0.1.0" } },
            envelope {
                appHello = appHello {
                    protocolVersion = 1
                    appInfo = appInfo { packageName = "com.example"; versionName = "1.0"; versionCode = 1; sdkVersion = "0.1.0" }
                }
            },
            envelope { ping = ping { sequence = 7 } },
            envelope { pong = pong { sequence = 7 } },
            envelope {
                networkRequest = networkRequest {
                    id = 1
                    startTimeMs = 1_795_000_000_000
                    method = "GET"
                    url = "https://example.com"
                    headers += httpHeader { name = "Authorization"; value = "<masked>"; masked = true }
                    body = httpBody { data = com.google.protobuf.ByteString.copyFromUtf8("hi"); totalSize = 2 }
                }
            },
            envelope { networkResponse = networkResponse { id = 1; statusCode = 200; durationMs = 5 } },
            envelope { networkFailure = networkFailure { id = 2; reason = "UnknownHostException"; durationMs = 3 } },
            envelope { layoutCaptureRequest = layoutCaptureRequest { requestId = 1 } },
            envelope {
                layoutCapture = layoutCapture {
                    requestId = 1
                    density = 2f
                    windows += windowCapture {
                        title = "MainActivity"
                        nodes += layoutNode { id = 1; kind = NodeKind.NODE_KIND_VIEW; name = "FrameLayout" }
                    }
                }
            },
            envelope { layoutCaptureFailed = layoutCaptureFailed { requestId = 1; reason = "no activity" } },
            envelope { layoutUnchanged = layoutUnchanged { requestId = 1 } },
            envelope { compositionRecordingRequest = compositionRecordingRequest { enabled = true; onRestart = true } },
            envelope { compositionRecordingState = compositionRecordingState { enabled = true; reason = "no Compose" } },
            envelope { database = databaseEnvelope { listRequest = databaseListRequest { requestId = 1 } } },
            envelope { preferences = preferencesEnvelope { listRequest = preferencesListRequest { requestId = 1 } } },
        )
        samples.forEach { assertEquals(it, roundTrip(it)) }

        // Check that every case of the oneof is covered, so a sample is not forgotten when a payload is added.
        val covered = samples.map { it.payloadCase }.toSet()
        val all = Envelope.PayloadCase.entries.toSet() - Envelope.PayloadCase.PAYLOAD_NOT_SET
        assertEquals(all, covered)
    }

    @Test
    fun `FR-CON-03 wire representation of the version field does not change`() {
        // Field 1 (protocol_version) = 1 inside Envelope field 1 (HostHello) / 2 (AppHello).
        // If these bytes change, the version exchange itself fails with a peer on another version, and the cause of the
        // mismatch cannot be reported.
        val host = envelope { hostHello = hostHello { protocolVersion = 1 } }
        val app = envelope { appHello = appHello { protocolVersion = 1 } }
        assertEquals("0a020801", host.toByteArray().toHex())
        assertEquals("12020801", app.toByteArray().toHex())
    }

    @Test
    fun `FR-CON-03 an unknown payload still parses successfully and can be ignored`() {
        // Imitate a message with field number 99, sent by a newer peer and unknown to this side.
        // tag = (99 << 3) | 2 = 794 → varint 9a 06, length 0
        val fromNewerPeer = byteArrayOf(0x9a.toByte(), 0x06, 0x00)
        val parsed = Envelope.parseFrom(fromNewerPeer)
        assertEquals(Envelope.PayloadCase.PAYLOAD_NOT_SET, parsed.payloadCase)
    }

    @Test
    fun `FR-CON-11 AppHello carries the package name, app version and SDK version`() {
        val info = appInfo { packageName = "com.example.app"; versionName = "2.3.4"; versionCode = 20304; sdkVersion = "0.1.0" }
        val parsed = roundTrip(envelope { appHello = appHello { protocolVersion = ArtemisProtocol.VERSION; appInfo = info } })
        assertEquals(info, parsed.appHello.appInfo)
    }

    @Test
    fun `FR-CON-10 Pong carries the Ping sequence number unchanged`() {
        // Check that values up to the uint64 maximum (represented as -1L in Kotlin) round-trip without loss.
        val pong = roundTrip(envelope { pong = pong { sequence = -1L } })
        assertEquals(-1L, pong.pong.sequence)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
