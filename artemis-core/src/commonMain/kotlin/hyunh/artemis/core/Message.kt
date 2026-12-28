package hyunh.artemis.core

/**
 * Domain representation of the messages exchanged between the SDK and the Host.
 *
 * Session logic deals only with these types and does not know the serialization format. Conversion to and from bytes
 * is up to a [MessageCodec] implementation, which keeps the JVM-only Protobuf generated code outside this module.
 */
sealed interface Message {
    /** Host → SDK. Sent first by the Host right after connecting. */
    data class HostHello(val protocolVersion: Int, val hostVersion: String) : Message

    /**
     * SDK → Host. Reply to [HostHello]. Sent even if the versions do not match, after which the connection is closed.
     */
    data class AppHello(val protocolVersion: Int, val appInfo: AppInfo) : Message

    /** Host → SDK. Heartbeat request. */
    data class Ping(val sequence: Long) : Message

    /** SDK → Host. Echoes back the [sequence] of the received [Ping]. */
    data class Pong(val sequence: Long) : Message

    /**
     * SDK → Host. When the app sends an HTTP request. Followed by a [NetworkResponse] or [NetworkFailure] with the
     * same [id].
     *
     * @property id Unique per request within the app process
     * @property startTimeMs Time of the request, in epoch milliseconds by the device clock
     * @property body `null` for a request without a body
     */
    data class NetworkRequest(
        val id: Long,
        val startTimeMs: Long,
        val method: String,
        val url: String,
        val headers: List<HttpHeader>,
        val body: HttpBody?,
    ) : Message

    /**
     * SDK → Host. When the response body has been fully received or the app closed the response.
     *
     * @property durationMs From the start of the request to the completion of the response
     */
    data class NetworkResponse(
        val id: Long,
        val statusCode: Int,
        val headers: List<HttpHeader>,
        val body: HttpBody?,
        val durationMs: Long,
    ) : Message

    /**
     * SDK → Host. When no response was received (DNS failure, timeout, cancellation, etc.).
     *
     * @property reason Human-readable failure reason
     */
    data class NetworkFailure(val id: Long, val reason: String, val durationMs: Long) : Message

    /**
     * Host → SDK. Request to capture the current screen. Only one is sent at a time.
     *
     * @property live `null` captures right away at full resolution. Otherwise this is an auto-refresh request: the SDK
     *   replies with a capture once the screen has changed, or with [LayoutUnchanged] if it does not change in time
     */
    data class LayoutCaptureRequest(val requestId: Long, val live: LiveOptions? = null) : Message

    /**
     * SDK → Host. Capture result.
     *
     * @property capturedAtMs Time of the capture, in epoch milliseconds by the device clock
     * @property density Screen density, used to convert px to dp
     * @property windows Ordered from the bottom window to the top window
     * @property notes Human-readable notes
     * @property frame Marker of the screen state this capture saw. The Host passes it back as
     *   [LiveOptions.afterFrame]. 0 if the SDK does not support auto-refresh
     * @property composition Whether [WindowCapture.composables] were read, and why not
     * @property settings The device settings the screen was drawn with. `null` from an SDK without
     *   [SdkFeature.DeviceSettings], or if they could not be read
     */
    data class LayoutCapture(
        val requestId: Long,
        val capturedAtMs: Long,
        val density: Float,
        val windows: List<WindowCapture>,
        val notes: List<String> = emptyList(),
        val frame: Long = 0,
        val composition: CompositionStatus = CompositionStatus.Unspecified,
        val settings: DeviceSettings? = null,
    ) : Message

    /** SDK → Host. When the capture failed. */
    data class LayoutCaptureFailed(val requestId: Long, val reason: String) : Message

    /**
     * SDK → Host. Reply to an auto-refresh request when the screen did not change within [LiveOptions.maxWaitMs], or
     * when a newer request took its place. The Host sends the next request.
     */
    data class LayoutUnchanged(override val requestId: Long) : Message, Reply

    /**
     * Host → SDK. Turns Composition tree recording on or off. Recording only applies to screens created after it is
     * turned on. Turning it off also stops recording at the next app start.
     *
     * @property onRestart With [enabled]: also turn recording on at the next app starts, from the first screen (the
     *   Host is about to restart the app). When `false`, that setting is left as is. Ignored when [enabled] is `false`
     */
    data class CompositionRecordingRequest(val enabled: Boolean, val onRestart: Boolean = false) : Message

    /**
     * SDK → Host. Reply to [CompositionRecordingRequest]: the recording state after handling it.
     *
     * @property onRestart Whether recording will also be on at the next app start
     * @property reason Why recording could not be turned on as requested; `null` if it was
     */
    data class CompositionRecordingState(val enabled: Boolean, val onRestart: Boolean, val reason: String? = null) : Message

    /** A message type this side does not know. Added backward-compatibly by a newer peer, so it is ignored. */
    data object Unknown : Message
}

/**
 * A reply the Host is waiting for. The SDK never drops one when its send queue overflows, because the Host would keep
 * waiting for it until its timeout.
 */
interface Reply {
    val requestId: Long

    /** Size of the large data the reply carries, counted against the send queue's limit on large data. */
    val sizeBytes: Long get() = 0
}

/**
 * A single HTTP header.
 *
 * @property value A fixed string if the header is masked
 * @property masked Whether the SDK masked the value. Distinguishes it from an original value that happens to equal that
 *   fixed string
 */
data class HttpHeader(val name: String, val value: String, val masked: Boolean = false)

/**
 * An HTTP body.
 *
 * @property data The leading part of the body, holding at most the body limit
 * @property totalSize Original size in bytes, or [UNKNOWN_SIZE] if unknown
 * @property truncated Whether [data] was cut shorter than the original body
 */
class HttpBody(val data: ByteArray, val totalSize: Long, val truncated: Boolean) {
    // ByteArray compares by reference, not content, so implement these by hand instead of using a data class.
    override fun equals(other: Any?): Boolean =
        other is HttpBody && data.contentEquals(other.data) && totalSize == other.totalSize && truncated == other.truncated

    override fun hashCode(): Int = (data.contentHashCode() * 31 + totalSize.hashCode()) * 31 + truncated.hashCode()

    override fun toString(): String = "HttpBody(${data.size} bytes, totalSize=$totalSize, truncated=$truncated)"

    companion object {
        const val UNKNOWN_SIZE: Long = -1
    }
}

/**
 * Information about the connected app.
 *
 * @property features [SdkFeature.wireName]s of the features the app's SDK has, including names this side does not know.
 *   Empty from an SDK older than the list; check a feature with [supports]
 */
data class AppInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sdkVersion: String,
    val features: Set<String> = emptySet(),
)

/** Conversion between a [Message] and bytes. */
interface MessageCodec {
    fun encode(message: Message): ByteArray

    /**
     * Throws if the bytes cannot be decoded. Returns [Message.Unknown] if the format is valid but the type is unknown.
     */
    fun decode(bytes: ByteArray): Message
}
