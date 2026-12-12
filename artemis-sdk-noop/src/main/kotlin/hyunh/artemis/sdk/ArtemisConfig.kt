package hyunh.artemis.sdk

/** Configuration type for [Artemis.configure]. This is the no-op, so changing values has no effect. */
class ArtemisConfig internal constructor() {
    var network: Boolean = true

    var layout: Boolean = true

    var storage: Boolean = true

    var maxBodyBytes: Long = 4L * 1024 * 1024

    fun maskHeader(name: String) = Unit

    fun unmaskHeader(name: String) = Unit
}
