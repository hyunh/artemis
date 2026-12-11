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
 * Message boundaries on top of a byte stream.
 *
 * A frame is `varint(body length) + body`, the same as Protobuf's length-delimited format.
 */
object Framing {
    /**
     * Maximum size of a frame body. Prevents allocating a huge buffer because of a corrupted length value.
     * Set generously to allow for later features (screenshots, etc.).
     */
    const val MAX_FRAME_SIZE: Int = 32 * 1024 * 1024
}

/** Maximum number of bytes a length varint can take (32-bit length). */
private const val MAX_LENGTH_VARINT_BYTES = 5

/** The stream ended in the middle of a frame. Used only inside [FrameReader]. */
private class EndOfStream : Exception()

/** Maximum depth to follow the cause chain. Keeps a cyclic cause from trapping the walk. */
private const val MAX_CAUSE_DEPTH = 8

/**
 * Marker that this side closed the connection. [Transport.close] cancels the read channel with this cause.
 * [FrameReader] treats a read that ended with this cause as the end of the stream rather than an error, even in the
 * middle of a frame, because it does not mean the peer left before sending the whole frame.
 */
class ClosedLocally : Exception("Closed by this side")

/** The stream violated the frame format. Nothing more can be read from this connection. */
class FramingException(message: String) : Exception(message)

/**
 * Reads frames one at a time from [channel].
 *
 * @param onProgress Called whenever bytes are received. For a large frame it is called several times until the whole
 *   body has arrived. Used to judge whether the peer is alive per byte rather than per message. Called directly on the
 *   reading coroutine, so it must be lightweight
 */
class FrameReader(
    private val channel: ByteReadChannel,
    private val maxFrameSize: Int = Framing.MAX_FRAME_SIZE,
    private val onProgress: () -> Unit = {},
) {
    /**
     * Returns the body of the next frame, or `null` if the stream ends at a frame boundary. Also `null` if this side
     * closed the connection ([ClosedLocally]), even in the middle of a frame.
     *
     * @throws FramingException if the peer ended the stream in the middle of a frame or the length is invalid
     */
    suspend fun read(): ByteArray? {
        val length = readLength() ?: return null
        val body = ByteArray(length)
        var offset = 0
        try {
            // Read whatever has arrived instead of everything at once, so progress is reported while a large frame
            // arrives.
            while (offset < length) {
                val count = channel.readAvailable(body, offset, length - offset)
                if (count < 0) throw EndOfStream()
                offset += count
                if (count > 0) onProgress()
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (closedByThisSide()) return null
            throw FramingException("Stream ended while reading a frame body (expected ${length} bytes, got ${offset})")
        }
        return body
    }

    /**
     * Whether this side closed the connection, cancelling the channel with [ClosedLocally]. The channel wraps the
     * cause, so walk the cause chain.
     */
    private fun closedByThisSide(): Boolean =
        generateSequence(channel.closedCause) { it.cause }.take(MAX_CAUSE_DEPTH).any { it is ClosedLocally }

    private suspend fun readLength(): Int? {
        var result = 0L
        var shift = 0
        repeat(MAX_LENGTH_VARINT_BYTES) { index ->
            val byte = try {
                channel.readByte().toInt() and 0xff
            } catch (_: Exception) {
                // If the peer cancels the channel, the read can fail with a CancellationException subtype.
                // Propagate only when this coroutine was actually cancelled; treat everything else as end of stream.
                currentCoroutineContext().ensureActive()
                if (index == 0 || closedByThisSide()) return null
                throw FramingException("Stream ended while reading a frame length")
            }
            onProgress()
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) {
                if (result > maxFrameSize) throw FramingException("Frame too large: ${result} bytes (limit ${maxFrameSize})")
                return result.toInt()
            }
            shift += 7
        }
        throw FramingException("Frame length varint too long")
    }
}

/**
 * Writes frames to [channel]. Frames do not interleave even when several coroutines write at once.
 *
 * The body is written in [WRITE_CHUNK] pieces, flushing each one. When the channel is full, flushing suspends until
 * the peer (or the transport layer) reads, so calling [onProgress] after each piece is flushed shows that bytes are
 * actually draining out even while a large frame is being sent.
 *
 * @param onProgress Called whenever a body piece is flushed. Called directly on the writing coroutine, so it must be
 *   lightweight
 */
class FrameWriter(private val channel: ByteWriteChannel, private val onProgress: () -> Unit = {}) {
    private val mutex = Mutex()

    suspend fun write(body: ByteArray) {
        require(body.size <= Framing.MAX_FRAME_SIZE) { "Frame too large: ${body.size} bytes" }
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
        /** Size of the pieces the body is written in; also the progress reporting interval. */
        const val WRITE_CHUNK = 64 * 1024
    }
}
