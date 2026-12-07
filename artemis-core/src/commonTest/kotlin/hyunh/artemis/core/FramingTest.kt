package hyunh.artemis.core

import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeByte
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class) // runCurrent
class FramingTest {
    @Test
    fun `FR-CON-02 frames written back to back are read back split at their boundaries`() = runTest {
        // Mix an empty body, a body whose length varint is 1 byte, and bodies whose varint is 2+ bytes (>= 128).
        val bodies = listOf(ByteArray(0), byteArrayOf(1, 2, 3), ByteArray(300) { it.toByte() }, ByteArray(70_000) { 7 })
        val channel = ByteChannel()
        val writer = FrameWriter(channel)
        bodies.forEach { writer.write(it) }
        channel.close()

        val reader = FrameReader(channel)
        bodies.forEach { assertContentEquals(it, reader.read()) }
        assertNull(reader.read(), "a stream ending at a frame boundary yields null")
    }

    @Test
    fun `FR-CON-02 length prefix matches the Protobuf length-delimited format`() = runTest {
        // 300 = 0b1_0010_1100 → varint ac 02
        val channel = ByteChannel()
        FrameWriter(channel).write(ByteArray(300))
        channel.close()
        val prefix = ByteArray(2).also { channel.readFully(it) }
        assertContentEquals(byteArrayOf(0xac.toByte(), 0x02), prefix)
    }

    @Test
    fun `FR-CON-10 a large frame reports progress as its body arrives`() = runTest {
        val channel = ByteChannel()
        var progress = 0
        val reader = FrameReader(channel, onProgress = { progress++ })
        val read = async { reader.read() }
        // Send the length 300 (2-byte varint) and the body in three pieces.
        channel.writeFully(byteArrayOf(0xac.toByte(), 0x02))
        channel.flush()
        runCurrent()
        repeat(3) {
            channel.writeFully(ByteArray(100) { 7 })
            channel.flush()
            runCurrent()
        }
        assertContentEquals(ByteArray(300) { 7 }, read.await())
        assertEquals(2 + 3, progress, "reports once per length byte and once per body piece")
    }

    @Test
    fun `FR-CON-04 closing the channel on this side ends the stream even mid-frame`() = runTest {
        // This side closes the connection after a length of 1000 was announced but only part of the body arrived.
        val channel = ByteChannel()
        channel.writeFully(byteArrayOf(0xe8.toByte(), 0x07, 1, 2, 3))
        channel.flush()
        val reader = FrameReader(channel)
        val read = async { reader.read() }
        runCurrent()
        channel.cancel(ClosedLocally())
        assertNull(read.await())

        // Same in the middle of the length varint.
        val half = ByteChannel()
        half.writeByte(0xe8.toByte())
        half.flush()
        val readHalf = async { FrameReader(half).read() }
        runCurrent()
        half.cancel(ClosedLocally())
        assertNull(readHalf.await())

        // Cancellation with any other cause is not treated as this side closing.
        val other = ByteChannel()
        other.writeFully(byteArrayOf(5, 1))
        other.flush()
        val readOther = async { runCatching { FrameReader(other).read() } }
        runCurrent()
        other.cancel(IllegalStateException("peer reset"))
        assertIs<FramingException>(readOther.await().exceptionOrNull())
    }

    @Test
    fun `NFR-REL-05 stream ending mid-body is a FramingException`() = runTest {
        // Announce a length of 5 and send only 2 bytes.
        val reader = FrameReader(ByteReadChannel(byteArrayOf(5, 1, 2)))
        assertFailsWith<FramingException> { reader.read() }
    }

    @Test
    fun `NFR-REL-05 stream ending mid length varint is a FramingException`() = runTest {
        val reader = FrameReader(ByteReadChannel(byteArrayOf(0x80.toByte())))
        assertFailsWith<FramingException> { reader.read() }
    }

    @Test
    fun `NFR-REL-05 length over the limit is rejected before allocating a buffer`() = runTest {
        // Announce a length of 1000 while the limit is 100.
        val reader = FrameReader(ByteReadChannel(byteArrayOf(0xe8.toByte(), 0x07)), maxFrameSize = 100)
        assertFailsWith<FramingException> { reader.read() }
    }

    @Test
    fun `NFR-REL-05 unterminated length varint is rejected`() = runTest {
        val reader = FrameReader(ByteReadChannel(ByteArray(6) { 0xff.toByte() }))
        assertFailsWith<FramingException> { reader.read() }
    }
}
