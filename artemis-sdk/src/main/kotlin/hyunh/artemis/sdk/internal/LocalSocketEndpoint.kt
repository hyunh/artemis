package hyunh.artemis.sdk.internal

import android.net.LocalServerSocket
import android.net.LocalSocket
import java.io.InputStream
import java.io.OutputStream

/**
 * abstract namespace의 Unix 도메인 소켓. Host는 `adb forward tcp:0 localabstract:<name>`으로 접속한다.
 *
 * abstract 소켓은 파일 권한을 걸 수 없어 같은 기기의 어떤 앱이든 접속할 수 있다.
 * 그래서 [PeerConnection.peerUid]로 상대를 확인해야 한다.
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
        // LocalSocket.close()는 fd를 닫기만 해서, 다른 스레드에서 read()에 블록된 스레드를 깨우지 못한다.
        // shutdown을 먼저 해야 블록된 읽기가 끝나고 입력 펌프 스레드가 정리된다.
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
    }
}
