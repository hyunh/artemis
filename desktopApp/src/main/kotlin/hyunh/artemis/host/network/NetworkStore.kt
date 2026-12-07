package hyunh.artemis.host.network

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.connection.SessionListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Applies what arrives on the connection to a [NetworkLog] and publishes the list to the screen.
 *
 * The receiving functions only enqueue and return right away. The list is changed only by the single coroutine running
 * [run], so session starts, events and clears are applied in the order they came in.
 *
 * @param publishInterval minimum interval between publishing the list. Even under a burst of events, the screen is
 *   redrawn no more often than this
 */
class NetworkStore(
    private val log: NetworkLog = NetworkLog(),
    private val publishInterval: Duration = 100.milliseconds,
) : SessionListener {
    private val queue = Channel<NetworkLog.() -> Unit>(Channel.UNLIMITED)
    private val _entries = MutableStateFlow<List<NetworkEntry>>(emptyList())

    /** The list in order received (oldest first). */
    val entries: StateFlow<List<NetworkEntry>> = _entries.asStateFlow()

    override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) =
        enqueue { sessionStarted(device.serial, app.packageName, userId) }

    override fun onMessage(message: Message) = enqueue { receive(message) }

    override fun onSessionEnded() = enqueue { sessionEnded() }

    /** Clears the list. */
    fun clear() = enqueue { clear() }

    /** Processes the queue until cancelled. */
    suspend fun run() {
        for (first in queue) {
            apply(first)
            // Process the backlog together and publish once. The batch is capped so the screen still updates under an
            // endless stream.
            var applied = 1
            while (applied++ < MAX_BATCH) apply(queue.tryReceive().getOrNull() ?: break)
            _entries.value = log.snapshot()
            delay(publishInterval)
        }
    }

    private fun enqueue(command: NetworkLog.() -> Unit) {
        queue.trySend(command)
    }

    private fun apply(command: NetworkLog.() -> Unit) {
        try {
            log.command()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Even if one event cannot be processed, later events keep coming in.
            System.err.println("Artemis Host: failed to process network event: $e")
        }
    }

    private companion object {
        const val MAX_BATCH = 5_000
    }
}
