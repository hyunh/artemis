package hyunh.artemis.sdk.internal

import hyunh.artemis.core.ClosedLocally
import hyunh.artemis.core.Transport
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.availableForRead
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 블로킹 스트림 한 쌍([PeerConnection])을 core의 [Transport]로 감싼다.
 *
 * 방향마다 전용 스레드가 하나씩 돌며 소켓 스트림과 채널 사이에서 바이트를 옮긴다. 블로킹 I/O를
 * 세션 스레드에서 분리해야 상대가 응답하지 않을 때도 세션의 타임아웃이 제때 돈다.
 * 앱과 공유하는 전역 스레드 풀(`Dispatchers.IO` 등)은 쓰지 않는다.
 *
 * 입력이 끝나거나(EOF, 읽기 실패) 출력이 실패하면 상대가 떠난 것으로 본다. 세션은 이를
 * 스트림의 끝으로 받는다.
 */
internal class StreamTransport(
    private val connection: PeerConnection,
    private val threadName: String,
    private val log: ArtemisLog,
) : Transport {
    private val inbound = ByteChannel()
    private val outbound = ByteChannel()
    private val closed = AtomicBoolean(false)

    @Volatile private var outputPump: Thread? = null

    override val input: ByteReadChannel get() = inbound
    override val output: ByteWriteChannel get() = outbound

    /** 펌프 스레드를 띄운다. 한 번만 부른다. */
    fun start() {
        artemisThread("$threadName-in", log, ::pumpInput).start()
        outputPump = artemisThread("$threadName-out", log, ::pumpOutput).also { it.start() }
    }

    /**
     * 세션이 마지막으로 보낸 바이트를 먼저 내보낸 뒤 닫는다.
     *
     * 버전이 맞지 않을 때처럼 세션은 마지막 메시지를 보내자마자 끝나고 곧바로 이 메서드가 불린다.
     * 송신 채널을 바로 취소하면 펌프가 아직 소켓에 쓰지 않은 그 메시지가 사라진다. 그래서 송신 채널을
     * 정상 종료해 펌프가 남은 바이트를 쓰고 끝나기를 잠깐 기다린 다음 소켓을 닫는다. 상대가 받지 않아
     * 쓰기가 막혀 있으면 기다림을 끝내고 소켓을 닫아 쓰기를 깨운다.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { outbound.close() }
        val pump = outputPump
        if (pump != null && pump !== Thread.currentThread()) {
            runCatching { pump.join(DRAIN_TIMEOUT_MS) }
        }
        // 소켓을 닫아 블록된 read()(와 막힌 write())를 깨운다. 그다음 채널을 취소해 세션 쪽 읽기·쓰기를 끝낸다.
        connection.close()
        inbound.cancel(ClosedLocally())
        outbound.cancel(null)
    }

    /** 소켓 → [inbound]. 이 스레드 전용이라 runBlocking 안에서 블로킹 read를 해도 된다. */
    private fun pumpInput() = runBlocking {
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            val stream = connection.input
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                inbound.writeFully(buffer, 0, count)
                inbound.flush()
            }
        } catch (_: Exception) {
            // 상대가 끊었거나 close()로 소켓이 닫혔다. 스트림의 끝과 같게 다룬다.
        }
        // 이미 취소된 채널이면 실패하지만, 그때는 할 일이 없다.
        runCatching { inbound.flushAndClose() }
    }

    /** [outbound] → 소켓. 쓰기가 실패하면 연결 전체를 닫아 세션이 끝나게 한다. */
    private fun pumpOutput() = runBlocking {
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            val stream = connection.output
            while (true) {
                val count = outbound.readAvailable(buffer, 0, buffer.size)
                if (count < 0) {
                    stream.flush()
                    break
                }
                stream.write(buffer, 0, count)
                // 프레임이 여러 조각으로 들어와도 남은 것이 없을 때만 flush한다.
                if (outbound.availableForRead == 0) stream.flush()
            }
        } catch (_: Exception) {
            // 쓰기 실패 또는 close()에 의한 채널 취소.
        }
        close()
    }

    private companion object {
        const val BUFFER_SIZE = 8 * 1024

        /** 닫기 전에 남은 송신 바이트를 내보내기를 기다리는 최대 시간. */
        const val DRAIN_TIMEOUT_MS = 1_000L
    }
}
