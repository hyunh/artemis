package hyunh.artemis.proto

import hyunh.artemis.core.ArtemisProtocol
import kotlin.test.Test
import kotlin.test.assertEquals

class EnvelopeTest {
    private fun roundTrip(envelope: Envelope): Envelope = Envelope.parseFrom(envelope.toByteArray())

    @Test
    fun `FR-CON-02 모든 payload가 직렬화 후 같은 값으로 복원된다`() {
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
        )
        samples.forEach { assertEquals(it, roundTrip(it)) }

        // payload를 추가하고 샘플을 빠뜨리지 않도록, oneof의 모든 종류를 다뤘는지 확인한다.
        val covered = samples.map { it.payloadCase }.toSet()
        val all = Envelope.PayloadCase.entries.toSet() - Envelope.PayloadCase.PAYLOAD_NOT_SET
        assertEquals(all, covered)
    }

    @Test
    fun `FR-CON-03 버전 필드의 와이어 표현은 바뀌지 않는다`() {
        // Envelope 필드 1(HostHello) / 2(AppHello) 안의 필드 1(protocol_version) = 1.
        // 이 바이트가 바뀌면 다른 버전의 상대와 버전 교환 자체가 실패해 불일치 원인을 알릴 수 없다.
        val host = envelope { hostHello = hostHello { protocolVersion = 1 } }
        val app = envelope { appHello = appHello { protocolVersion = 1 } }
        assertEquals("0a020801", host.toByteArray().toHex())
        assertEquals("12020801", app.toByteArray().toHex())
    }

    @Test
    fun `FR-CON-03 모르는 payload를 받아도 파싱은 성공하고 무시할 수 있다`() {
        // 새 버전의 상대가 보낸, 이쪽은 모르는 필드 번호 99의 메시지를 흉내낸다.
        // tag = (99 << 3) | 2 = 794 → varint 9a 06, 길이 0
        val fromNewerPeer = byteArrayOf(0x9a.toByte(), 0x06, 0x00)
        val parsed = Envelope.parseFrom(fromNewerPeer)
        assertEquals(Envelope.PayloadCase.PAYLOAD_NOT_SET, parsed.payloadCase)
    }

    @Test
    fun `FR-CON-11 AppHello는 패키지명 앱 버전 SDK 버전을 전달한다`() {
        val info = appInfo { packageName = "com.example.app"; versionName = "2.3.4"; versionCode = 20304; sdkVersion = "0.1.0" }
        val parsed = roundTrip(envelope { appHello = appHello { protocolVersion = ArtemisProtocol.VERSION; appInfo = info } })
        assertEquals(info, parsed.appHello.appInfo)
    }

    @Test
    fun `FR-CON-10 Pong은 Ping의 순번을 그대로 실어 나른다`() {
        // uint64 최댓값(Kotlin에서는 -1L로 표현)까지 손실 없이 오가는지 본다.
        val pong = roundTrip(envelope { pong = pong { sequence = -1L } })
        assertEquals(-1L, pong.pong.sequence)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
