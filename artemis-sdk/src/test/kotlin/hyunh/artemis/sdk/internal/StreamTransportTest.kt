package hyunh.artemis.sdk.internal

import hyunh.artemis.core.FrameReader
import hyunh.artemis.core.FrameWriter
import io.ktor.utils.io.toByteArray
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamTransportTest {
    private val log = RecordingLog()
    private val cleanup = mutableListOf<() -> Unit>()

    @AfterTest
    fun tearDown() {
        cleanup.forEach { runCatching(it) }
        assertTrue(eventually { liveThreadNames(THREAD).isEmpty() }, "펌프 스레드가 남았다: ${liveThreadNames(THREAD)}")
    }

    /** 스트림을 직접 지정하는 [PeerConnection]. 닫히기 전까지 [input]을 막아 둘 수도 있다. */
    private class FakeConnection(
        input: InputStream? = null,
        override val output: OutputStream = ByteArrayOutputStream(),
    ) : PeerConnection {
        val closed = CountDownLatch(1)
        override val input: InputStream = input ?: object : InputStream() {
            override fun read(): Int {
                closed.await()
                return -1
            }
        }

        override fun peerUid(): Int = ADB_SHELL_UID
        override fun close() = closed.countDown()
    }

    private fun transportOf(connection: PeerConnection) =
        StreamTransport(connection, THREAD, log).also {
            it.start()
            cleanup += it::close
        }

    @Test
    fun `FR-CON-02 소켓에서 읽은 바이트가 순서대로 전달되고 EOF가 스트림의 끝이 된다`() {
        val bytes = ByteArray(100_000) { it.toByte() } // 펌프 버퍼보다 커서 여러 번 나뉘어 온다
        val transport = transportOf(FakeConnection(input = ByteArrayInputStream(bytes)))

        assertContentEquals(bytes, runIsolated { transport.input.toByteArray() })
    }

    @Test
    fun `FR-CON-02 채널에 쓴 프레임이 소켓으로 나간다`() {
        val output = ByteArrayOutputStream()
        val transport = transportOf(FakeConnection(output = output))

        runIsolated { FrameWriter(transport.output).write(byteArrayOf(1, 2, 3)) }

        assertTrue(eventually { output.size() == 4 })
        assertContentEquals(byteArrayOf(3, 1, 2, 3), output.toByteArray())
    }

    @Test
    fun `FR-CON-04 상대가 소켓을 닫으면 입력이 프레임 경계에서 끝난다`() {
        val (peer, local) = socketPair()
        val transport = transportOf(SocketConnection(local, ADB_SHELL_UID))
        peer.getOutputStream().apply { write(byteArrayOf(2, 7, 8)); flush() }
        peer.close()

        runIsolated {
            val reader = FrameReader(transport.input)
            assertContentEquals(byteArrayOf(7, 8), reader.read())
            assertNull(reader.read())
        }
    }

    @Test
    fun `NFR-PERF-06 close는 읽기에 블록된 펌프를 깨워 스레드를 정리하고 상대에게 EOF를 보낸다`() {
        val (peer, local) = socketPair()
        cleanup += peer::close
        val transport = transportOf(SocketConnection(local, ADB_SHELL_UID))
        assertEquals(listOf("$THREAD-in", "$THREAD-out"), liveThreadNames(THREAD))

        transport.close()

        assertTrue(eventually { liveThreadNames(THREAD).isEmpty() }, "남은 스레드: ${liveThreadNames(THREAD)}")
        peer.soTimeout = 5_000
        assertEquals(-1, peer.getInputStream().read())
    }

    @Test
    fun `NFR-REL-01 소켓 쓰기가 실패하면 연결 전체를 닫아 세션이 끝나게 한다`() {
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("Broken pipe")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("Broken pipe")
        }
        val connection = FakeConnection(output = failing)
        val transport = transportOf(connection)

        runIsolated { FrameWriter(transport.output).write(byteArrayOf(1)) }

        assertTrue(connection.closed.await(5, TimeUnit.SECONDS), "연결이 닫히지 않았다")
        runIsolated {
            assertNull(FrameReader(transport.input).read())
            assertFailsWith<Exception> { FrameWriter(transport.output).write(byteArrayOf(1)) }
        }
    }

    private companion object {
        const val THREAD = "adapter-test"
    }
}
