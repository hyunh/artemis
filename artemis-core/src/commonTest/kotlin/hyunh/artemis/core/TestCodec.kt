package hyunh.artemis.core

/**
 * 테스트용 코덱. 세션 로직이 특정 직렬화 형식에 묶이지 않았음을 보이기 위해 Protobuf가 아닌 텍스트 형식을 쓴다.
 * `종류|필드|필드…` 형태이며, 모르는 종류는 [Message.Unknown], 형식이 틀리면 예외다.
 */
object TestCodec : MessageCodec {
    override fun encode(message: Message): ByteArray = when (message) {
        is Message.HostHello -> "HostHello|${message.protocolVersion}|${message.hostVersion}"
        is Message.AppHello -> with(message.appInfo) {
            "AppHello|${message.protocolVersion}|$packageName|$versionName|$versionCode|$sdkVersion"
        }
        is Message.Ping -> "Ping|${message.sequence}"
        is Message.Pong -> "Pong|${message.sequence}"
        Message.Unknown -> "Unknown"
    }.encodeToByteArray()

    override fun decode(bytes: ByteArray): Message {
        val parts = bytes.decodeToString().split('|')
        return when (parts[0]) {
            "HostHello" -> Message.HostHello(parts[1].toInt(), parts[2])
            "AppHello" -> Message.AppHello(parts[1].toInt(), AppInfo(parts[2], parts[3], parts[4].toLong(), parts[5]))
            "Ping" -> Message.Ping(parts[1].toLong())
            "Pong" -> Message.Pong(parts[1].toLong())
            "Garbage" -> throw IllegalArgumentException("해석할 수 없는 메시지")
            else -> Message.Unknown
        }
    }

    /** 이 코덱이 해석하지 못하는 프레임 본문. */
    val GARBAGE: ByteArray = "Garbage".encodeToByteArray()

    /** 이 코덱이 모르는 종류로 해석하는 프레임 본문 (새 버전의 상대가 보낸 메시지 흉내). */
    val FROM_NEWER_PEER: ByteArray = "FutureFeature|1".encodeToByteArray()
}
