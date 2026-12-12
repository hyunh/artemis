package hyunh.artemis.core

/**
 * Codec for tests. Uses a text format instead of Protobuf to show that session logic is not tied to a particular
 * serialization format. The shape is `type|field|field…`; an unknown type yields [Message.Unknown] and a malformed
 * one throws.
 */
object TestCodec : MessageCodec {
    override fun encode(message: Message): ByteArray = when (message) {
        is Message.HostHello -> "HostHello|${message.protocolVersion}|${message.hostVersion}"
        is Message.AppHello -> with(message.appInfo) {
            "AppHello|${message.protocolVersion}|$packageName|$versionName|$versionCode|$sdkVersion"
        }
        is Message.Ping -> "Ping|${message.sequence}"
        is Message.Pong -> "Pong|${message.sequence}"
        // Session tests only check whether events are delivered, not their content, so events carry only the id.
        is Message.NetworkRequest -> "NetworkRequest|${message.id}"
        is Message.LayoutCaptureRequest -> "LayoutCaptureRequest|${message.requestId}"
        is Message.NetworkResponse, is Message.NetworkFailure, is Message.LayoutCapture, is Message.LayoutCaptureFailed,
        is Message.LayoutUnchanged, is Message.CompositionRecordingRequest, is Message.CompositionRecordingState,
        is DatabaseMessage, is PreferencesMessage,
        ->
            throw UnsupportedOperationException("Test codec does not handle ${message::class.simpleName}")
        Message.Unknown -> "Unknown"
    }.encodeToByteArray()

    override fun decode(bytes: ByteArray): Message {
        val parts = bytes.decodeToString().split('|')
        return when (parts[0]) {
            "HostHello" -> Message.HostHello(parts[1].toInt(), parts[2])
            "AppHello" -> Message.AppHello(parts[1].toInt(), AppInfo(parts[2], parts[3], parts[4].toLong(), parts[5]))
            "Ping" -> Message.Ping(parts[1].toLong())
            "Pong" -> Message.Pong(parts[1].toLong())
            "NetworkRequest" -> networkRequest(parts[1].toLong())
            "LayoutCaptureRequest" -> Message.LayoutCaptureRequest(parts[1].toLong())
            "Garbage" -> throw IllegalArgumentException("undecodable message")
            else -> Message.Unknown
        }
    }

    /** A network request event this codec can round-trip. Everything except [id] is fixed. */
    fun networkRequest(id: Long) = Message.NetworkRequest(id, 0, "GET", "https://example.com", emptyList(), null)

    /** A frame body this codec cannot decode. */
    val GARBAGE: ByteArray = "Garbage".encodeToByteArray()

    /** A frame body this codec decodes as an unknown type (imitates a message from a newer peer). */
    val FROM_NEWER_PEER: ByteArray = "FutureFeature|1".encodeToByteArray()
}
