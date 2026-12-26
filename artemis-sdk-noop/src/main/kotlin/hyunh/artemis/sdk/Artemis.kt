package hyunh.artemis.sdk

import hyunh.artemis.sdk.noop.SDK_VERSION

/**
 * No-op implementation of the Artemis SDK entry point, for release builds.
 *
 * It has the same public API as the debug SDK, so app code compiles without changes. It does nothing and never
 * connects to the Host.
 */
public object Artemis {
    /** Version of the bundled Artemis artifact. Same value as in the debug SDK. */
    public val VERSION: String = SDK_VERSION

    /** Always `false`, since this is the no-op. It is `true` in the debug SDK. */
    public val isEnabled: Boolean = false

    /** Does nothing. [block] is not run either. */
    public fun configure(block: ArtemisConfig.() -> Unit) {}
}
