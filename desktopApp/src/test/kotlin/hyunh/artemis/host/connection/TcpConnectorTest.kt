package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.HostSession
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.proto.ProtobufMessageCodec
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.aSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * Verifies connecting over a real TCP socket. A local server socket plays the device side instead of adb, so no device
 * is needed. Real I/O is involved, so it runs in real time rather than virtual time.
 */
class TcpConnectorTest {
    private val appInfo = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")

    private fun withServer(block: suspend CoroutineScope.(server: ServerSocket, port: Int) -> Unit) = runBlocking {
        SelectorManager(Dispatchers.IO).use { selector ->
            aSocket(selector).tcp().bind("127.0.0.1", 0).use { server ->
                withTimeout(10.seconds) { block(server, (server.localAddress as InetSocketAddress).port) }
            }
        }
    }

    @Test
    fun `FR-CON-01 connects over TCP and handshakes with the app session on the device side`() = withServer { server, port ->
        val appEnd = async {
            val socket = server.accept()
            val transport = socket.asTransport()
            try {
                AppSession(transport, ProtobufMessageCodec, appInfo).run()
            } finally {
                transport.close()
            }
        }

        TcpConnector().use { connector ->
            val transport = connector.connect(port)
            val received = CompletableDeferred<AppInfo>()
            val hostEnd = async { HostSession(transport, ProtobufMessageCodec, "0.1.0").run { received.complete(it) } }
            assertEquals(appInfo, received.await())

            transport.close()
            hostEnd.await()
            assertEquals(SessionEnd.Closed, appEnd.await())
        }
    }

    @Test
    fun `FR-CON-09 a peer that accepts and immediately closes is judged as app not running`() = withServer { server, port ->
        // adb forward accepts the connection and closes it right away even if the target socket does not exist. Mimic
        // that.
        val closer = async { server.accept().close() }

        TcpConnector().use { connector ->
            val transport = connector.connect(port)
            try {
                assertEquals(SessionEnd.AppNotRunning, HostSession(transport, ProtobufMessageCodec, "0.1.0").run())
            } finally {
                transport.close()
            }
        }
        closer.await()
    }
}
