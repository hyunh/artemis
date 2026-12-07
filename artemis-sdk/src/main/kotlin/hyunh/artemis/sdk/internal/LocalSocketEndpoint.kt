package hyunh.artemis.sdk.internal

import android.net.LocalServerSocket
import android.net.LocalSocket
import java.io.InputStream
import java.io.OutputStream

/**
 * Unix domain socket in the abstract namespace. The Host connects with `adb forward tcp:0 localabstract:<name>`.
 *
 * An abstract socket cannot carry file permissions, so any app on the same device can connect to it.
 * That is why the peer must be checked with [PeerConnection.peerUid].
 */
internal class LocalSocketBinder(private val name: String) : EndpointBinder {
    override fun bind(): ServerEndpoint = LocalServerEndpoint(LocalServerSocket(name))
}

private class LocalServerEndpoint(private val server: LocalServerSocket) : ServerEndpoint {
    override fun accept(): PeerConnection = LocalPeerConnection(server.accept())

    override fun close() {
        runCatching { server.close() }
    }
}

private class LocalPeerConnection(private val socket: LocalSocket) : PeerConnection {
    override fun peerUid(): Int = socket.peerCredentials.uid

    override val input: InputStream get() = socket.inputStream
    override val output: OutputStream get() = socket.outputStream

    override fun close() {
        // LocalSocket.close() only closes the fd, so it does not wake a thread blocked in read() on another thread.
        // Shutting down first ends the blocked read and lets the input pump thread clean up.
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
    }
}
