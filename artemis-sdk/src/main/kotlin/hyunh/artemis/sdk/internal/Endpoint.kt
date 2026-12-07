package hyunh.artemis.sdk.internal

import java.io.InputStream
import java.io.OutputStream

/**
 * Abstraction of the socket on which the SDK waits for the Host to connect.
 *
 * The real implementation is an Android local socket ([LocalSocketBinder]). Tests swap in one that runs without a device.
 */
internal fun interface EndpointBinder {
    /** Opens and binds the socket. Throws if the name is already in use. */
    fun bind(): ServerEndpoint
}

internal interface ServerEndpoint {
    /** Blocks until the next connection. */
    fun accept(): PeerConnection

    fun close()
}

/** One accepted connection. */
internal interface PeerConnection {
    /** UID of the connected peer process. Throws if it cannot be determined. */
    fun peerUid(): Int

    val input: InputStream
    val output: OutputStream

    /** Closes both directions. Must also wake a read blocked on another thread. Safe to call repeatedly; never throws. */
    fun close()
}

/** Decides whether a peer's connection should be accepted. */
internal object PeerPolicy {
    private const val ROOT_UID = 0
    private const val SHELL_UID = 2000

    /**
     * Accepts only connections through adb. adbd usually runs as shell (2000), and as root (0) after `adb root`.
     * Other apps on the same device (UID 10000 and up) and system processes are rejected.
     */
    fun isAllowed(uid: Int): Boolean = uid == ROOT_UID || uid == SHELL_UID
}
