package hyunh.artemis.sdk.internal.storage

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.sdk.internal.EventSink
import hyunh.artemis.sdk.internal.RecordingLog
import hyunh.artemis.sdk.internal.runIsolated
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.milliseconds

class StorageRequestsTest {
    private val sent = Channel<Message>(Channel.UNLIMITED)
    private val sink = EventSink { sent.trySend(it) }
    private val log = RecordingLog()

    @Test
    fun `each area's request goes to that area's reader and the reply is sent`() = runIsolated {
        val requests = StorageRequests(
            databases = { DatabaseMessage.Failed(it.requestId, "database reader") },
            preferences = { PreferencesMessage.Failed(it.requestId, "preferences reader") },
            sink = sink,
            log = log,
        )
        val worker = launch { requests.run() }

        assertTrue(requests.submit(DatabaseMessage.ListRequest(1)))
        assertTrue(requests.submit(PreferencesMessage.ListRequest(2)))

        assertEquals(DatabaseMessage.Failed(1, "database reader"), sent.receive())
        assertEquals(PreferencesMessage.Failed(2, "preferences reader"), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `messages other than storage requests are left to other handlers`() {
        val requests = StorageRequests(DatabaseReader.Unsupported, PreferencesReader.Unsupported, sink, log)

        assertFalse(requests.submit(Message.LayoutCaptureRequest(1)))
        assertTrue(sent.tryReceive().isFailure)
    }

    @Test
    fun `NFR-REL-01 a failing reader becomes the area's failure reply with the reason`() = runIsolated {
        val requests = StorageRequests(
            databases = { throw StorageReadException("not a SQLite file") },
            preferences = { error("boom") },
            sink = sink,
            log = log,
        )
        val worker = launch { requests.run() }

        requests.submit(DatabaseMessage.ListRequest(1))
        requests.submit(PreferencesMessage.ListRequest(2))

        assertEquals(DatabaseMessage.Failed(1, "not a SQLite file"), sent.receive())
        assertEquals(PreferencesMessage.Failed(2, "IllegalStateException: boom"), sent.receive())
        worker.cancelAndJoin()
    }

    @Test
    fun `FR-SDK-03 with storage off nothing is read and the reply says disabled`() = runIsolated {
        var reads = 0
        var enabled = false
        val requests = StorageRequests(
            databases = { reads++; DatabaseMessage.Failed(it.requestId, "read") },
            preferences = PreferencesReader.Unsupported,
            sink = sink,
            log = log,
            enabled = { enabled },
        )
        val worker = launch { requests.run() }

        requests.submit(DatabaseMessage.ListRequest(1))
        assertEquals(DatabaseMessage.Failed(1, StorageRequests.DISABLED), sent.receive())
        assertEquals(0, reads)

        enabled = true
        requests.submit(DatabaseMessage.ListRequest(2))
        assertEquals(DatabaseMessage.Failed(2, "read"), sent.receive())
        assertEquals(1, reads)
        worker.cancelAndJoin()
    }

    @Test
    fun `requests beyond the waiting limit are answered with a failure right away`() = runIsolated {
        val requests = StorageRequests(DatabaseReader.Unsupported, PreferencesReader.Unsupported, sink, log)
        // Nothing takes requests yet, so they all wait.
        repeat(StorageRequests.MAX_PENDING) { requests.submit(DatabaseMessage.ListRequest(it.toLong())) }

        requests.submit(DatabaseMessage.ListRequest(99))

        assertEquals(DatabaseMessage.Failed(99, StorageRequests.BUSY), sent.receive())
    }

    @Test
    fun `NFR-REL-01 a read over the time limit is answered with a failure`() {
        // Reads run on their own thread, as on the session's storage thread, so the waiting side can time out.
        val work = Executors.newSingleThreadExecutor { Thread(it, "test-storage").apply { isDaemon = true } }
        try {
            runIsolated {
                val requests = StorageRequests(
                    databases = { Thread.sleep(10_000); DatabaseMessage.Failed(it.requestId, "late") },
                    preferences = PreferencesReader.Unsupported,
                    sink = sink,
                    log = log,
                    workContext = work.asCoroutineDispatcher(),
                    timeout = 100.milliseconds,
                )
                val worker = launch { requests.run() }

                requests.submit(DatabaseMessage.ListRequest(1))

                // Thread.sleep reacts to the interrupt, so the failure comes right after the limit.
                val reply = sent.receive() as DatabaseMessage.Failed
                assertTrue("did not finish" in reply.reason, reply.reason)
                worker.cancelAndJoin()
            }
        } finally {
            work.shutdownNow()
        }
    }
}
