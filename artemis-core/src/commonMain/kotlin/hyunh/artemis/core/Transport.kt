package hyunh.artemis.core

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel

/**
 * 연결 하나의 양방향 바이트 스트림.
 *
 * 세션 로직은 소켓 종류를 모른다. SDK는 Android 로컬 소켓을, Host는 TCP 소켓을, 테스트는
 * [inMemoryTransportPair]를 이 형태로 감싸 넘긴다.
 */
interface Transport {
    val input: ByteReadChannel
    val output: ByteWriteChannel

    /**
     * 양방향을 모두 닫는다. 여러 번 불러도 된다. 구현은 [input]을 [ClosedLocally]로 취소해, 읽던 세션이 이쪽이
     * 닫은 것을 알게 한다.
     */
    fun close()
}

/**
 * 서로 연결된 인메모리 [Transport] 두 개. 한쪽의 [Transport.output]이 다른 쪽의 [Transport.input]이 된다.
 * 기기 없이 SDK 쪽과 Host 쪽을 한 테스트에서 붙일 때 쓴다.
 */
fun inMemoryTransportPair(): Pair<Transport, Transport> {
    val aToB = ByteChannel()
    val bToA = ByteChannel()
    return InMemoryTransport(input = bToA, output = aToB) to InMemoryTransport(input = aToB, output = bToA)
}

private class InMemoryTransport(
    override val input: ByteChannel,
    override val output: ByteChannel,
) : Transport {
    override fun close() {
        // output을 닫으면 상대는 남은 바이트를 읽은 뒤 EOF를 본다. input을 취소하면 상대의 쓰기가 실패한다.
        output.close()
        input.cancel(ClosedLocally())
    }
}
