package hyunh.artemis.sdk

/** [Artemis.configure]의 설정 타입. no-op이므로 값을 바꿔도 아무 효과가 없다. */
class ArtemisConfig internal constructor() {
    var network: Boolean = true

    var layout: Boolean = true

    var maxBodyBytes: Long = 4L * 1024 * 1024

    fun maskHeader(name: String) = Unit

    fun unmaskHeader(name: String) = Unit
}
