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
    fun `FR-CON-02 연달아 쓴 프레임을 경계대로 나눠 읽는다`() = runTest {
        // 빈 본문, 길이 varint가 1바이트인 본문, 2바이트 이상이 되는 본문(>= 128)을 섞는다.
        val bodies = listOf(ByteArray(0), byteArrayOf(1, 2, 3), ByteArray(300) { it.toByte() }, ByteArray(70_000) { 7 })
        val channel = ByteChannel()
        val writer = FrameWriter(channel)
        bodies.forEach { writer.write(it) }
        channel.close()

        val reader = FrameReader(channel)
        bodies.forEach { assertContentEquals(it, reader.read()) }
        assertNull(reader.read(), "프레임 경계에서 스트림이 끝나면 null이다")
    }

    @Test
    fun `FR-CON-02 길이 접두는 Protobuf length-delimited 형식과 같다`() = runTest {
        // 300 = 0b1_0010_1100 → varint ac 02
        val channel = ByteChannel()
        FrameWriter(channel).write(ByteArray(300))
        channel.close()
        val prefix = ByteArray(2).also { channel.readFully(it) }
        assertContentEquals(byteArrayOf(0xac.toByte(), 0x02), prefix)
    }

    @Test
    fun `FR-CON-10 큰 프레임은 본문이 들어오는 만큼 진행을 알린다`() = runTest {
        val channel = ByteChannel()
        var progress = 0
        val reader = FrameReader(channel, onProgress = { progress++ })
        val read = async { reader.read() }
        // 길이 300(2바이트 varint)과 본문을 세 번에 나눠 보낸다.
        channel.writeFully(byteArrayOf(0xac.toByte(), 0x02))
        channel.flush()
        runCurrent()
        repeat(3) {
            channel.writeFully(ByteArray(100) { 7 })
            channel.flush()
            runCurrent()
        }
        assertContentEquals(ByteArray(300) { 7 }, read.await())
        assertEquals(2 + 3, progress, "길이 바이트마다, 본문 조각마다 알린다")
    }

    @Test
    fun `FR-CON-04 이쪽이 채널을 닫으면 프레임 중간이어도 스트림의 끝이다`() = runTest {
        // 길이 1000을 약속하고 일부만 온 상태에서 이쪽이 연결을 닫는다.
        val channel = ByteChannel()
        channel.writeFully(byteArrayOf(0xe8.toByte(), 0x07, 1, 2, 3))
        channel.flush()
        val reader = FrameReader(channel)
        val read = async { reader.read() }
        runCurrent()
        channel.cancel(ClosedLocally())
        assertNull(read.await())

        // 길이 varint 중간이어도 같다.
        val half = ByteChannel()
        half.writeByte(0xe8.toByte())
        half.flush()
        val readHalf = async { FrameReader(half).read() }
        runCurrent()
        half.cancel(ClosedLocally())
        assertNull(readHalf.await())

        // 다른 원인으로 취소된 것은 이쪽이 닫은 것으로 보지 않는다.
        val other = ByteChannel()
        other.writeFully(byteArrayOf(5, 1))
        other.flush()
        val readOther = async { runCatching { FrameReader(other).read() } }
        runCurrent()
        other.cancel(IllegalStateException("peer reset"))
        assertIs<FramingException>(readOther.await().exceptionOrNull())
    }

    @Test
    fun `NFR-REL-05 본문 중간에 스트림이 끝나면 FramingException이다`() = runTest {
        // 길이 5를 약속하고 2바이트만 보낸다.
        val reader = FrameReader(ByteReadChannel(byteArrayOf(5, 1, 2)))
        assertFailsWith<FramingException> { reader.read() }
    }

    @Test
    fun `NFR-REL-05 길이 varint 중간에 스트림이 끝나면 FramingException이다`() = runTest {
        val reader = FrameReader(ByteReadChannel(byteArrayOf(0x80.toByte())))
        assertFailsWith<FramingException> { reader.read() }
    }

    @Test
    fun `NFR-REL-05 상한을 넘는 길이는 버퍼를 잡기 전에 거부한다`() = runTest {
        // 길이 1000을 약속하지만 상한은 100이다.
        val reader = FrameReader(ByteReadChannel(byteArrayOf(0xe8.toByte(), 0x07)), maxFrameSize = 100)
        assertFailsWith<FramingException> { reader.read() }
    }

    @Test
    fun `NFR-REL-05 끝나지 않는 길이 varint는 거부한다`() = runTest {
        val reader = FrameReader(ByteReadChannel(ByteArray(6) { 0xff.toByte() }))
        assertFailsWith<FramingException> { reader.read() }
    }
}
