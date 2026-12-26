package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.Settings

/**
 * SDK settings changed in [Artemis.configure].
 *
 * Changes made later to an instance carried out of the block are not applied. Call [Artemis.configure] again instead.
 */
public class ArtemisConfig internal constructor() {
    // The constructor takes no arguments. Internal constructors are public in bytecode, so this keeps the public API
    // identical to the no-op.
    private val base: Settings = Artemis.settings.current

    /** Whether network requests are captured. Default `true`. */
    public var network: Boolean = base.network

    /**
     * Whether layout capture is allowed. Default `true`. When off, the screen is not read even if the Host requests a
     * capture, and the reply gives "disabled" as the reason. Use it to block capture temporarily while sensitive
     * information is on screen.
     */
    public var layout: Boolean = base.layout

    /**
     * Whether the Host may read the app's storage: databases, DataStore and SharedPreferences. Default `true`. Values
     * are shown as they are stored, without masking. When off, nothing is read even if the Host asks, and the reply
     * gives "turned off" as the reason. Use it for an app whose stored data must not be shown.
     */
    public var storage: Boolean = base.storage

    /**
     * Limit in bytes for request and response bodies sent to the Host. Beyond it, only the beginning is sent and the
     * body is marked as truncated.
     *
     * The default is 4MiB (4,194,304); even with a larger value, a single body is sent up to 4MiB only. Negative
     * values count as 0, and 0 sends only the size without the body. Bodies the Host cannot display, such as images,
     * video and audio, are sent as size only regardless of this value.
     */
    public var maxBodyBytes: Long = base.maxBodyBytes

    private val maskedHeaders: MutableSet<String> = base.maskedHeaders.toMutableSet()

    /**
     * Adds a header whose value is masked before being sent to the Host. The name is case-insensitive.
     *
     * Masked by default: `Authorization`, `Cookie`, `Set-Cookie`, `Proxy-Authorization`.
     */
    public fun maskHeader(name: String) {
        maskedHeaders += name.lowercase()
    }

    /** Removes a header from masking. Default headers can be removed too. The name is case-insensitive. */
    public fun unmaskHeader(name: String) {
        maskedHeaders -= name.lowercase()
    }

    internal fun toSettings(): Settings = Settings(
        network = network,
        layout = layout,
        storage = storage,
        maxBodyBytes = maxBodyBytes.coerceAtLeast(0),
        maskedHeaders = maskedHeaders.toSet(),
    )
}
