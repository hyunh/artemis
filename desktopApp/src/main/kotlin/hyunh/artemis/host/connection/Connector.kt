package hyunh.artemis.host.connection

import hyunh.artemis.core.ClosedLocally
import hyunh.artemis.core.Transport
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import kotlinx.coroutines.Dispatchers

/**
 * Connects to a local port on the PC and opens a [Transport]. Tests replace it with a fake that returns an in-memory
 * transport.
 */
fun interface Connector {
    suspend fun connect(port: Int): Transport
}

/** Connects over TCP to the `127.0.0.1` port opened by `adb forward`. */
class TcpConnector(private val host: String = "127.0.0.1") : Connector, AutoCloseable {
    private val selector = SelectorManager(Dispatchers.IO)

    override suspend fun connect(port: Int): Transport = aSocket(selector).tcp().connect(host, port).asTransport()

    override fun close() = selector.close()
}

/** Wraps a ktor socket as a [Transport]. Auto-flush is off because we flush per frame. */
internal fun Socket.asTransport(): Transport = SocketTransport(this)

private class SocketTransport(private val socket: Socket) : Transport {
    override val input = socket.openReadChannel()
    override val output = socket.openWriteChannel(autoFlush = false)

    override fun close() {
        input.cancel(ClosedLocally())
        socket.close()
    }
}
