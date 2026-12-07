package hyunh.artemis.core

/** Protocol constants shared by the SDK and the Host. */
object ArtemisProtocol {
    /**
     * Protocol version, bumped per breaking change. Both sides must have the same value to connect.
     * Not bumped for backward-compatible additions of fields or messages.
     */
    const val VERSION: Int = 1
}
