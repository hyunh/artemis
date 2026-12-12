package hyunh.artemis.sdk.internal.storage

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.StorageTimeouts
import hyunh.artemis.sdk.internal.ArtemisLog
import hyunh.artemis.sdk.internal.EventSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration

/**
 * Handles one session's storage requests (databases and preferences).
 *
 * - [submit] is called from the coroutine where the session reads Host messages. It only hands the request over and
 *   returns right away
 * - The coroutine running [run] handles the requests one at a time, in the order they arrived, on [workContext]. Reads
 *   happen only when the Host asks; nothing is read, watched or kept between requests
 * - A request arriving while [MAX_PENDING] are already waiting is answered with a failure right away, so requests do
 *   not pile up
 * - Every reply goes to [sink] (the session's event buffer). No exception from a reader escapes; each becomes the
 *   area's failure reply
 */
internal class StorageRequests(
    private val databases: DatabaseReader,
    private val preferences: PreferencesReader,
    private val sink: EventSink,
    private val log: ArtemisLog,
    /** Where reads run. Waiting for requests happens where [run] was called. */
    private val workContext: CoroutineContext = EmptyCoroutineContext,
    private val timeout: Duration = StorageTimeouts.READ,
    /** Whether reading is allowed. Checked on every request. When off, nothing is read and the reply is [DISABLED]. */
    private val enabled: () -> Boolean = { true },
) {
    private val pending = Channel<Message>(MAX_PENDING)

    /**
     * One message from the Host. Returns `false` if it is not a storage request, leaving it to other handlers. Never
     * throws.
     */
    fun submit(message: Message): Boolean {
        if (message !is DatabaseMessage && message !is PreferencesMessage) return false
        try {
            when {
                !enabled() -> sink.offer(failure(message, DISABLED))
                pending.trySend(message).isFailure -> sink.offer(failure(message, BUSY))
            }
        } catch (t: Throwable) {
            runCatching { log.warn("Failed to accept a storage request", t) }
        }
        return true
    }

    /** Handles requests in turn. Does not return until cancelled. */
    suspend fun run() {
        for (request in pending) sink.offer(handle(request))
    }

    private suspend fun handle(request: Message): Message = try {
        // runInterruptible so that a timeout interrupts a read waiting on I/O. A read that ignores the interrupt still
        // ends with a failure reply once it returns.
        withTimeoutOrNull(timeout) { runInterruptible(workContext) { read(request) } }
            ?: failure(request, "The read did not finish within ${timeout.inWholeSeconds} seconds")
    } catch (e: CancellationException) {
        // If cancelled because the session ended, just end. Otherwise reply with a failure.
        currentCoroutineContext().ensureActive()
        failure(request, e)
    } catch (t: Throwable) {
        failure(request, t)
    }

    private fun read(request: Message): Message = when (request) {
        is DatabaseMessage -> databases.read(request)
        is PreferencesMessage -> preferences.read(request)
        else -> throw IllegalArgumentException("Not a storage request: ${request::class.simpleName}")
    }

    private fun failure(request: Message, t: Throwable): Message {
        runCatching { log.warn("Failed to read storage", t) }
        val reason = (t as? StorageReadException)?.message
            ?: "${t::class.java.simpleName}: ${t.message.orEmpty()}".trimEnd(' ', ':')
        return failure(request, reason)
    }

    private fun failure(request: Message, reason: String): Message = when (request) {
        is DatabaseMessage -> DatabaseMessage.Failed(request.requestId, reason)
        is PreferencesMessage -> PreferencesMessage.Failed(request.requestId, reason)
        else -> throw IllegalArgumentException("Not a storage request: ${request::class.simpleName}")
    }

    companion object {
        /** Requests that may wait behind the one being handled. The Host sends one per area at a time. */
        const val MAX_PENDING = 8

        const val BUSY = "Too many storage requests are waiting. Try again in a moment"

        const val DISABLED = "Storage reading is turned off in the app settings (Artemis.configure)"
    }
}
