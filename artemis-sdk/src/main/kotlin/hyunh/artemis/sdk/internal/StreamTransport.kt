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
 * Wraps a pair of blocking streams ([PeerConnection]) as a core [Transport].
 *
 * One dedicated thread per direction moves bytes between the socket stream and the channel. Blocking I/O must be kept
 * off the session thread so the session's timeouts fire on time even when the peer does not respond.
 * Global thread pools shared with the app (`Dispatchers.IO`, etc.) are not used.
 *
 * When input ends (EOF, read failure) or output fails, the peer is considered gone. The session sees this as the end
 * of the stream.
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

    /** Starts the pump threads. Call only once. */
    fun start() {
        artemisThread("$threadName-in", log, ::pumpInput).start()
        outputPump = artemisThread("$threadName-out", log, ::pumpOutput).also { it.start() }
    }

    /**
     * Flushes the last bytes the session sent, then closes.
     *
     * In cases like a version mismatch, the session ends right after sending its last message and this method is
     * called immediately. Cancelling the outbound channel at once would lose that message if the pump has not yet
     * written it to the socket. So the outbound channel is closed normally, we wait briefly for the pump to write the
     * remaining bytes and finish, and then close the socket. If the write is stuck because the peer is not reading,
     * the wait ends and closing the socket wakes the write.
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { outbound.close() }
        val pump = outputPump
        if (pump != null && pump !== Thread.currentThread()) {
            runCatching { pump.join(DRAIN_TIMEOUT_MS) }
        }
        // Closing the socket wakes a blocked read() (and a stuck write()). Then cancelling the channels ends the session's
        // reads and writes.
        connection.close()
        inbound.cancel(ClosedLocally())
        outbound.cancel(null)
    }

    /** Socket → [inbound]. This thread is dedicated, so a blocking read inside runBlocking is fine. */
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
            // The peer disconnected or close() closed the socket. Treated the same as end of stream.
        }
        // Fails if the channel was already cancelled, but then there is nothing to do.
        runCatching { inbound.flushAndClose() }
    }

    /** [outbound] → socket. A failed write closes the whole connection so the session ends. */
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
                // Even if a frame arrives in several pieces, flush only when nothing is left.
                if (outbound.availableForRead == 0) stream.flush()
            }
        } catch (_: Exception) {
            // Write failure, or channel cancellation by close().
        }
        close()
    }

    private companion object {
        const val BUFFER_SIZE = 8 * 1024

        /** Maximum time to wait for remaining outbound bytes to flush before closing. */
        const val DRAIN_TIMEOUT_MS = 1_000L
    }
}
