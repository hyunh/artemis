package hyunh.artemis.sdk

/** Configuration type for [Artemis.configure]. This is the no-op, so changing values has no effect. */
public class ArtemisConfig internal constructor() {
    public var network: Boolean = true

    public var layout: Boolean = true

    public var storage: Boolean = true

    public var maxBodyBytes: Long = 4L * 1024 * 1024

    public fun maskHeader(name: String) {}

    public fun unmaskHeader(name: String) {}
}
