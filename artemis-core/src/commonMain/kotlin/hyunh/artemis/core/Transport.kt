package hyunh.artemis.core

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel

/**
 * The bidirectional byte stream of one connection.
 *
 * Session logic does not know the socket type. The SDK wraps an Android local socket, the Host a TCP socket, and
 * tests an [inMemoryTransportPair] in this shape.
 */
interface Transport {
    val input: ByteReadChannel
    val output: ByteWriteChannel

    /**
     * Closes both directions. Safe to call more than once. Implementations cancel [input] with [ClosedLocally] so
     * that a reading session knows this side closed it.
     */
    fun close()
}

/**
 * Two in-memory [Transport]s connected to each other. One side's [Transport.output] is the other side's
 * [Transport.input]. Used to connect the SDK side and the Host side in a single test without a device.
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
        // Closing output lets the peer read the remaining bytes and then see EOF. Cancelling input fails the peer's
        // writes.
        output.close()
        input.cancel(ClosedLocally())
    }
}
