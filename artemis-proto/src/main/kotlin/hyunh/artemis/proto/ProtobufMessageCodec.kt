package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec

/** core의 [Message]를 `.proto`의 [Envelope]로 직렬화한다. SDK와 Host가 같은 인스턴스를 쓴다. */
object ProtobufMessageCodec : MessageCodec {
    override fun encode(message: Message): ByteArray = when (message) {
        is Message.HostHello -> envelope {
            hostHello = hostHello {
                protocolVersion = message.protocolVersion
                hostVersion = message.hostVersion
            }
        }
        is Message.AppHello -> envelope {
            appHello = appHello {
                protocolVersion = message.protocolVersion
                appInfo = message.appInfo.toProto()
            }
        }
        is Message.Ping -> envelope { ping = ping { sequence = message.sequence } }
        is Message.Pong -> envelope { pong = pong { sequence = message.sequence } }
        is Message.NetworkRequest -> envelope {
            networkRequest = networkRequest {
                id = message.id
                startTimeMs = message.startTimeMs
                method = message.method
                url = message.url
                headers += message.headers.map { it.toProto() }
                message.body?.let { body = it.toProto() }
            }
        }
        is Message.NetworkResponse -> envelope {
            networkResponse = networkResponse {
                id = message.id
                statusCode = message.statusCode
                headers += message.headers.map { it.toProto() }
                message.body?.let { body = it.toProto() }
                durationMs = message.durationMs
            }
        }
        is Message.NetworkFailure -> envelope {
            networkFailure = networkFailure {
                id = message.id
                reason = message.reason
                durationMs = message.durationMs
            }
        }
        Message.Unknown -> throw IllegalArgumentException("Message.Unknown은 받은 메시지를 나타낼 뿐 보낼 수 없다")
    }.toByteArray()

    /** @throws com.google.protobuf.InvalidProtocolBufferException 해석할 수 없는 바이트일 때 */
    override fun decode(bytes: ByteArray): Message {
        val envelope = Envelope.parseFrom(bytes)
        return when (envelope.payloadCase) {
            Envelope.PayloadCase.HOST_HELLO -> with(envelope.hostHello) { Message.HostHello(protocolVersion, hostVersion) }
            Envelope.PayloadCase.APP_HELLO -> with(envelope.appHello) { Message.AppHello(protocolVersion, appInfo.toDomain()) }
            Envelope.PayloadCase.PING -> Message.Ping(envelope.ping.sequence)
            Envelope.PayloadCase.PONG -> Message.Pong(envelope.pong.sequence)
            Envelope.PayloadCase.NETWORK_REQUEST -> with(envelope.networkRequest) {
                Message.NetworkRequest(
                    id = id,
                    startTimeMs = startTimeMs,
                    method = method,
                    url = url,
                    headers = headersList.map { it.toDomain() },
                    body = if (hasBody()) body.toDomain() else null,
                )
            }
            Envelope.PayloadCase.NETWORK_RESPONSE -> with(envelope.networkResponse) {
                Message.NetworkResponse(
                    id = id,
                    statusCode = statusCode,
                    headers = headersList.map { it.toDomain() },
                    body = if (hasBody()) body.toDomain() else null,
                    durationMs = durationMs,
                )
            }
            Envelope.PayloadCase.NETWORK_FAILURE -> with(envelope.networkFailure) {
                Message.NetworkFailure(id = id, reason = reason, durationMs = durationMs)
            }
            // 새 버전의 상대가 추가한 payload. 하위 호환 규칙에 따라 무시할 수 있게 넘긴다.
            Envelope.PayloadCase.PAYLOAD_NOT_SET, null -> Message.Unknown
        }
    }

    private fun AppInfo.toProto() = appInfo {
        packageName = this@toProto.packageName
        versionName = this@toProto.versionName
        versionCode = this@toProto.versionCode
        sdkVersion = this@toProto.sdkVersion
    }

    private fun hyunh.artemis.proto.AppInfo.toDomain() = AppInfo(packageName, versionName, versionCode, sdkVersion)

    private fun HttpHeader.toProto() = httpHeader {
        name = this@toProto.name
        value = this@toProto.value
        masked = this@toProto.masked
    }

    private fun hyunh.artemis.proto.HttpHeader.toDomain() = HttpHeader(name, value, masked)

    private fun HttpBody.toProto() = httpBody {
        data = com.google.protobuf.ByteString.copyFrom(this@toProto.data)
        totalSize = this@toProto.totalSize
        truncated = this@toProto.truncated
    }

    private fun hyunh.artemis.proto.HttpBody.toDomain() = HttpBody(data.toByteArray(), totalSize, truncated)
}
