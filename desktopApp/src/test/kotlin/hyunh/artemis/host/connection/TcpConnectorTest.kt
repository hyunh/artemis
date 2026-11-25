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
 * 실제 TCP 소켓으로 접속을 검증한다. adb 대신 로컬 서버 소켓이 기기 쪽 역할을 하므로 기기가 필요 없다.
 * 실제 입출력이 끼므로 가상 시간이 아니라 실제 시간으로 돈다.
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
    fun `FR-CON-01 TCP로 접속해 기기 쪽 앱 세션과 핸드셰이크한다`() = withServer { server, port ->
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
    fun `FR-CON-09 접속은 되지만 곧바로 끊기는 상대는 앱 미실행으로 판정한다`() = withServer { server, port ->
        // adb forward는 대상 소켓이 없어도 접속을 받아준 뒤 곧바로 끊는다. 그 동작을 흉내낸다.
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
