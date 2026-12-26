package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.AndroidLog
import hyunh.artemis.sdk.internal.EventCollector
import hyunh.artemis.sdk.internal.SDK_VERSION
import hyunh.artemis.sdk.internal.SettingsStore

/**
 * Artemis SDK entry point.
 *
 * No initialization is needed in app code. Once the dependency is added, a provider declared in the SDK's manifest
 * starts the SDK when the app starts. To see network requests, add [ArtemisInterceptor] to your `OkHttpClient`.
 *
 * For release builds, use the no-op artifact with the same public API. Keep the app code as is and swap only the
 * dependency.
 */
public object Artemis {
    /**
     * Version of the bundled SDK. This value is also sent to the Host.
     *
     * Not `const`: a constant would be inlined into the app at compile time and could disagree with the SDK actually
     * bundled.
     */
    public val VERSION: String = SDK_VERSION

    /**
     * Whether this build contains a working Artemis. `true` in this SDK, `false` in the release no-op.
     * Unrelated to whether the Host is connected.
     */
    public val isEnabled: Boolean = true

    internal val settings = SettingsStore()

    internal val collector = EventCollector()

    private val configureLock = Any()

    /**
     * Changes the SDK settings. May be called at any time; applies from the next captured event.
     *
     * ```
     * Artemis.configure {
     *     maxBodyBytes = 100_000
     *     maskHeader("X-Api-Key")
     * }
     * ```
     *
     * An exception thrown by [block] propagates to the caller unchanged, and the settings are left unchanged.
     */
    public fun configure(block: ArtemisConfig.() -> Unit) {
        // Keeps concurrent calls from overwriting and losing each other's changes.
        val applied = synchronized(configureLock) {
            val config = ArtemisConfig()
            config.block()
            config.toSettings().also { settings.current = it }
        }
        runCatching { AndroidLog.info("Settings changed: $applied") }
    }
}
