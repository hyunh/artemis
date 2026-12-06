package hyunh.artemis.core

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readByte
import io.ktor.utils.io.writeByte
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 바이트 스트림 위의 메시지 경계.
 *
 * 프레임 하나는 `varint(본문 길이) + 본문`이다. Protobuf의 length-delimited 형식과 같다.
 */
object Framing {
    /**
     * 프레임 본문의 최대 크기. 손상된 길이 값 때문에 거대한 버퍼를 잡는 것을 막는다.
     * 이후 기능(스크린샷 등)을 감안해 넉넉히 잡는다.
     */
    const val MAX_FRAME_SIZE: Int = 32 * 1024 * 1024
}

/** 길이 varint가 차지할 수 있는 최대 바이트 수 (32비트 길이). */
private const val MAX_LENGTH_VARINT_BYTES = 5

/** 프레임 중간에 스트림이 끝났다. [FrameReader] 안에서만 쓴다. */
private class EndOfStream : Exception()

/** 원인 사슬을 따라갈 최대 깊이. 순환하는 원인에 갇히지 않게 한다. */
private const val MAX_CAUSE_DEPTH = 8

/**
 * 이쪽이 연결을 닫았다는 표시. [Transport.close]는 읽기 채널을 이 원인으로 취소한다. [FrameReader]는 이 원인으로 끝난
 * 읽기를 프레임 중간이어도 오류가 아니라 스트림의 끝으로 본다. 상대가 프레임을 덜 보내고 떠난 것이 아니기 때문이다.
 */
class ClosedLocally : Exception("이쪽이 연결을 닫았다")

/** 스트림이 프레임 형식을 어겼다. 이 연결은 더 읽을 수 없다. */
class FramingException(message: String) : Exception(message)

/**
 * [channel]에서 프레임을 하나씩 읽는다.
 *
 * @param onProgress 바이트를 받을 때마다 불린다. 큰 프레임은 본문이 다 올 때까지 여러 번 불린다. 상대가 살아 있는지
 *   메시지 단위가 아니라 바이트 단위로 판단할 때 쓴다. 읽는 코루틴에서 바로 불리므로 가벼워야 한다
 */
class FrameReader(
    private val channel: ByteReadChannel,
    private val maxFrameSize: Int = Framing.MAX_FRAME_SIZE,
    private val onProgress: () -> Unit = {},
) {
    /**
     * 다음 프레임의 본문을 돌려준다. 프레임 경계에서 스트림이 끝나면 `null`이다. 이쪽이 연결을 닫았으면
     * ([ClosedLocally]) 프레임 중간이어도 `null`이다.
     *
     * @throws FramingException 상대가 프레임 중간에 스트림을 끝냈거나 길이가 잘못됐을 때
     */
    suspend fun read(): ByteArray? {
        val length = readLength() ?: return null
        val body = ByteArray(length)
        var offset = 0
        try {
            // 한 번에 다 읽지 않고 들어오는 만큼씩 읽어, 큰 프레임을 받는 동안에도 진행을 알린다.
            while (offset < length) {
                val count = channel.readAvailable(body, offset, length - offset)
                if (count < 0) throw EndOfStream()
                offset += count
                if (count > 0) onProgress()
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (closedByThisSide()) return null
            throw FramingException("프레임 본문을 읽는 중 스트림이 끝났다 (기대 ${length}바이트, 받은 ${offset}바이트)")
        }
        return body
    }

    /** 이쪽이 연결을 닫아 채널이 [ClosedLocally]로 취소됐는지. 채널은 원인을 감싸 돌려주므로 원인 사슬을 본다. */
    private fun closedByThisSide(): Boolean =
        generateSequence(channel.closedCause) { it.cause }.take(MAX_CAUSE_DEPTH).any { it is ClosedLocally }

    private suspend fun readLength(): Int? {
        var result = 0L
        var shift = 0
        repeat(MAX_LENGTH_VARINT_BYTES) { index ->
            val byte = try {
                channel.readByte().toInt() and 0xff
            } catch (_: Exception) {
                // 상대가 채널을 취소하면 읽기가 CancellationException 계열로 실패할 수 있다.
                // 이 코루틴이 실제로 취소된 경우만 전파하고, 나머지는 스트림의 끝으로 본다.
                currentCoroutineContext().ensureActive()
                if (index == 0 || closedByThisSide()) return null
                throw FramingException("프레임 길이를 읽는 중 스트림이 끝났다")
            }
            onProgress()
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) {
                if (result > maxFrameSize) throw FramingException("프레임이 너무 크다: ${result}바이트 (상한 ${maxFrameSize})")
                return result.toInt()
            }
            shift += 7
        }
        throw FramingException("프레임 길이 varint가 너무 길다")
    }
}

/**
 * [channel]에 프레임을 쓴다. 여러 코루틴이 동시에 써도 프레임이 섞이지 않는다.
 *
 * 본문은 [WRITE_CHUNK]씩 나눠 쓰고 조각마다 내보낸다. 채널이 가득 차면 내보내기가 상대(또는 전송 계층)가 읽어 갈
 * 때까지 멈추므로, 조각을 다 내보낼 때마다 [onProgress]를 부르면 큰 프레임을 보내는 동안에도 바이트가 실제로 빠져나가고
 * 있음을 알 수 있다.
 *
 * @param onProgress 본문 조각을 내보낼 때마다 불린다. 쓰는 코루틴에서 바로 불리므로 가벼워야 한다
 */
class FrameWriter(private val channel: ByteWriteChannel, private val onProgress: () -> Unit = {}) {
    private val mutex = Mutex()

    suspend fun write(body: ByteArray) {
        require(body.size <= Framing.MAX_FRAME_SIZE) { "프레임이 너무 크다: ${body.size}바이트" }
        mutex.withLock {
            var remaining = body.size
            while (remaining >= 0x80) {
                channel.writeByte(((remaining and 0x7f) or 0x80).toByte())
                remaining = remaining ushr 7
            }
            channel.writeByte(remaining.toByte())
            var offset = 0
            while (offset < body.size) {
                val end = minOf(offset + WRITE_CHUNK, body.size)
                channel.writeFully(body, offset, end)
                channel.flush()
                offset = end
                onProgress()
            }
            if (body.isEmpty()) channel.flush()
        }
    }

    private companion object {
        /** 본문을 나눠 쓰는 크기. 진행을 알리는 간격이다. */
        const val WRITE_CHUNK = 64 * 1024
    }
}
