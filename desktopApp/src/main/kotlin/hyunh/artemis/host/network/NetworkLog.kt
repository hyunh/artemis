package hyunh.artemis.host.network

import hyunh.artemis.core.Message
import java.util.TreeSet

/** Upper bound on the number of rows kept in the list. */
const val MAX_ENTRIES = 10_000

/** Upper bound on body bytes held by the whole list (provisional). */
const val MAX_TOTAL_BODY_BYTES = 256L * 1024 * 1024

/**
 * Pairs network events into rows and keeps them in memory only. Nothing is written to disk.
 *
 * - When rows exceed [maxEntries], the oldest rows are dropped first
 * - When the body total exceeds [maxBodyBytes], only the bodies of the oldest rows are dropped; rows and headers stay
 * - Pairing happens only within the same session
 * - Connecting to another device or app clears the previous app's rows. The same package in a different user space is
 *   a different app. Reconnecting to the same app keeps them
 *
 * Not thread-safe. Use from a single coroutine only.
 */
class NetworkLog(
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxBodyBytes: Long = MAX_TOTAL_BODY_BYTES,
) {
    private data class Source(val serial: String, val packageName: String, val userId: Int)

    /** Sequence number → row. Keeps insertion order; updating a row does not move it. */
    private val entries = LinkedHashMap<Long, NetworkEntry>()

    /** Requests awaiting an outcome in the current session: SDK id → sequence number. */
    private val pending = HashMap<Long, Long>()

    /** Sequence numbers of rows holding bodies not yet discarded. Oldest first. */
    private val withBody = TreeSet<Long>()
    private var bodyBytes = 0L
    private var nextKey = 1L
    private var source: Source? = null

    /** A copy of the current list, in order received. */
    fun snapshot(): List<NetworkEntry> = ArrayList(entries.values)

    fun sessionStarted(serial: String, packageName: String, userId: Int = 0) {
        interruptPending()
        val next = Source(serial, packageName, userId)
        if (source != null && source != next) clear()
        source = next
    }

    fun sessionEnded() = interruptPending()

    /** Drops messages that are not network events, and responses or failures with no matching request. */
    fun receive(message: Message) {
        when (message) {
            is Message.NetworkRequest -> add(message)
            is Message.NetworkResponse -> finish(message.id) {
                Outcome.Completed(
                    statusCode = message.statusCode,
                    headers = message.headers,
                    body = message.body?.let(CapturedBody::of),
                    durationMs = message.durationMs,
                )
            }
            is Message.NetworkFailure -> finish(message.id) { Outcome.Failed(message.reason, message.durationMs) }
            else -> Unit
        }
    }

    fun clear() {
        entries.clear()
        pending.clear()
        withBody.clear()
        bodyBytes = 0
    }

    private fun add(request: Message.NetworkRequest) {
        // If the same id comes again, the earlier request can no longer be paired.
        pending.remove(request.id)?.let(::interrupt)
        val entry = NetworkEntry(
            key = nextKey++,
            requestId = request.id,
            startTimeMs = request.startTimeMs,
            method = request.method,
            url = request.url,
            requestHeaders = request.headers,
            requestBody = request.body?.let(CapturedBody::of),
        )
        entries[entry.key] = entry
        pending[request.id] = entry.key
        account(entry.key, entry.requestBody)
        while (entries.size > maxEntries) removeOldest()
        trimBodies()
    }

    private inline fun finish(requestId: Long, outcome: () -> Outcome) {
        val key = pending.remove(requestId) ?: return
        val entry = entries[key] ?: return
        val result = outcome()
        entries[key] = entry.copy(outcome = result)
        account(key, (result as? Outcome.Completed)?.body)
        trimBodies()
    }

    private fun interruptPending() {
        pending.values.forEach(::interrupt)
        pending.clear()
    }

    private fun interrupt(key: Long) {
        entries[key]?.let { entries[key] = it.copy(outcome = Outcome.Interrupted) }
    }

    private fun removeOldest() {
        val iterator = entries.values.iterator()
        val oldest = iterator.next()
        iterator.remove()
        pending.remove(oldest.requestId, oldest.key)
        withBody.remove(oldest.key)
        bodyBytes -= oldest.heldBodyBytes()
    }

    private fun account(key: Long, body: CapturedBody?) {
        val size = body?.data?.size ?: 0
        if (size == 0) return
        bodyBytes += size
        withBody.add(key)
    }

    private fun trimBodies() {
        while (bodyBytes > maxBodyBytes) {
            val key = withBody.pollFirst() ?: return
            val entry = entries[key] ?: continue
            bodyBytes -= entry.heldBodyBytes()
            val outcome = entry.outcome
            entries[key] = entry.copy(
                requestBody = entry.requestBody?.discard(),
                outcome = if (outcome is Outcome.Completed) outcome.copy(body = outcome.body?.discard()) else outcome,
            )
        }
    }

    private fun NetworkEntry.heldBodyBytes(): Long =
        (requestBody?.data?.size ?: 0).toLong() + ((outcome as? Outcome.Completed)?.body?.data?.size ?: 0)
}
