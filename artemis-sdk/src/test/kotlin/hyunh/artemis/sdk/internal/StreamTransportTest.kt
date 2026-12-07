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
        assertTrue(eventually { liveThreadNames(THREAD).isEmpty() }, "pump threads left: ${liveThreadNames(THREAD)}")
    }

    /** [PeerConnection] with explicitly given streams. It can also keep [input] blocked until closed. */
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
    fun `FR-CON-02 bytes read from the socket are delivered in order and EOF ends the stream`() {
        val bytes = ByteArray(100_000) { it.toByte() } // Larger than the pump buffer, so it arrives in several pieces
        val transport = transportOf(FakeConnection(input = ByteArrayInputStream(bytes)))

        assertContentEquals(bytes, runIsolated { transport.input.toByteArray() })
    }

    @Test
    fun `FR-CON-02 frames written to the channel go out on the socket`() {
        val output = ByteArrayOutputStream()
        val transport = transportOf(FakeConnection(output = output))

        runIsolated { FrameWriter(transport.output).write(byteArrayOf(1, 2, 3)) }

        assertTrue(eventually { output.size() == 4 })
        assertContentEquals(byteArrayOf(3, 1, 2, 3), output.toByteArray())
    }

    @Test
    fun `FR-CON-04 when the peer closes the socket the input ends at a frame boundary`() {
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
    fun `NFR-PERF-06 close wakes the pump blocked on read, cleans up its threads and sends EOF to the peer`() {
        val (peer, local) = socketPair()
        cleanup += peer::close
        val transport = transportOf(SocketConnection(local, ADB_SHELL_UID))
        assertEquals(listOf("$THREAD-in", "$THREAD-out"), liveThreadNames(THREAD))

        transport.close()

        assertTrue(eventually { liveThreadNames(THREAD).isEmpty() }, "threads left: ${liveThreadNames(THREAD)}")
        peer.soTimeout = 5_000
        assertEquals(-1, peer.getInputStream().read())
    }

    @Test
    fun `NFR-REL-01 a failed socket write closes the whole connection so the session ends`() {
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("Broken pipe")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("Broken pipe")
        }
        val connection = FakeConnection(output = failing)
        val transport = transportOf(connection)

        runIsolated { FrameWriter(transport.output).write(byteArrayOf(1)) }

        assertTrue(connection.closed.await(5, TimeUnit.SECONDS), "connection was not closed")
        runIsolated {
            assertNull(FrameReader(transport.input).read())
            assertFailsWith<Exception> { FrameWriter(transport.output).write(byteArrayOf(1)) }
        }
    }

    private companion object {
        const val THREAD = "adapter-test"
    }
}
