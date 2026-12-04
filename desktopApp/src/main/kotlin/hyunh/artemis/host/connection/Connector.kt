package hyunh.artemis.host.connection

import hyunh.artemis.core.ClosedLocally
import hyunh.artemis.core.Transport
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import kotlinx.coroutines.Dispatchers

/** PC 로컬 포트로 접속해 [Transport]를 연다. 테스트에서는 인메모리 전송을 돌려주는 가짜로 바꾼다. */
fun interface Connector {
    suspend fun connect(port: Int): Transport
}

/** `adb forward`가 연 `127.0.0.1` 포트에 TCP로 접속한다. */
class TcpConnector(private val host: String = "127.0.0.1") : Connector, AutoCloseable {
    private val selector = SelectorManager(Dispatchers.IO)

    override suspend fun connect(port: Int): Transport = aSocket(selector).tcp().connect(host, port).asTransport()

    override fun close() = selector.close()
}

/** ktor 소켓을 [Transport]로 감싼다. 프레임 단위로 flush하므로 자동 flush는 끈다. */
internal fun Socket.asTransport(): Transport = SocketTransport(this)

private class SocketTransport(private val socket: Socket) : Transport {
    override val input = socket.openReadChannel()
    override val output = socket.openWriteChannel(autoFlush = false)

    override fun close() {
        input.cancel(ClosedLocally())
        socket.close()
    }
}
