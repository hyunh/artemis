package hyunh.artemis.host.storage

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.supports
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.connection.SessionListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/** Why a storage request failed. */
sealed interface StorageFailure {
    /** The request could not be sent because no app is connected. */
    data object NotConnected : StorageFailure

    /** No reply arrived within the set time. */
    data object TimedOut : StorageFailure

    /** The connection dropped while waiting for the reply. */
    data object Disconnected : StorageFailure

    /** The app replied that it could not read, for [reason] (sent by the SDK, shown as is). */
    data class Rejected(val reason: String) : StorageFailure

    /** The app's SDK, version [sdkVersion], is older than [feature]. Nothing was sent. */
    data class NeedsNewerSdk(val feature: SdkFeature, val sdkVersion: String) : StorageFailure
}

/** The progress of a storage area's request. */
sealed interface StorageStatus {
    /** No request in flight. The last one succeeded, or none has been made yet. */
    data object Idle : StorageStatus

    data class Reading(val requestId: Long) : StorageStatus

    data class Failed(val failure: StorageFailure) : StorageStatus
}

/**
 * What every storage screen shows above its content.
 *
 * @property readAtMs when the last successful reply arrived, by the Host's clock; `null` before the first one
 */
data class StorageHeader(val status: StorageStatus = StorageStatus.Idle, val readAtMs: Long? = null)

/** What the user can do on every storage screen. */
interface StorageActions {
    /** Reads again what the screen shows. */
    fun refresh() {}

    /** The screen became visible or hidden. Its first appearance in a session reads it. */
    fun setVisible(visible: Boolean) {}
}

/** The app a storage area read from. Reading from another app or device drops what was read. */
data class StorageSource(val serial: String, val packageName: String, val userId: Int)

/**
 * The common part of a storage area's store: sending requests, matching replies, the timeout, and the session.
 *
 * Reads happen only when the user asks: when the area's screen first appears in a session ([setVisible]) and on
 * [refresh]. Nothing is read in between, and what was read is kept in memory only.
 *
 * Only one request is in flight per area. A newer request replaces it, and a late reply to the replaced one is ignored.
 * The receiving functions only enqueue and return right away; the area's state is changed only by the single coroutine
 * running [run].
 *
 * @param timeout how long to wait for a reply after sending a request
 * @param clock the Host's clock, for [StorageHeader.readAtMs]
 */
abstract class StorageStore(
    private val timeout: Duration,
    private val clock: () -> Long,
) : SessionListener, StorageActions {
    private val queue = Channel<CoroutineScope.() -> Unit>(Channel.UNLIMITED)
    private var nextId = 1L
    private var pendingId: Long? = null
    private var timer: Job? = null
    private var visible = false

    /** Whether something was read, or asked to be read, in this session. */
    private var requested = false

    private var status: StorageStatus = StorageStatus.Idle
    private var readAtMs: Long? = null

    /** The connected session; `null` while disconnected. */
    protected var sender: RequestSender? = null
        private set

    /** The app connected now, or last connected. */
    protected var source: StorageSource? = null
        private set

    /** The connected app; `null` while disconnected. */
    private var app: AppInfo? = null

    /** The SDK feature this area reads with. An app whose SDK lacks it is not asked. */
    protected abstract val feature: SdkFeature

    /** Whether [message] is one of this area's replies. Others are ignored. */
    protected abstract fun accepts(message: Message): Boolean

    /** The request id a reply of this area answers. */
    protected abstract fun requestIdOf(reply: Message): Long

    /** The reason, if [reply] is this area's failure reply; `null` otherwise. */
    protected abstract fun failureReason(reply: Message): String?

    /** The request [refresh] sends. Areas that show more than a list send the rest once the list arrives. */
    protected abstract fun refreshRequest(requestId: Long): Message

    /** A successful reply to the request in flight. Runs on the store's coroutine. */
    protected abstract fun CoroutineScope.receive(reply: Message)

    /** Another app or device connected: drop what was read from the previous one. */
    protected abstract fun clear()

    /** Publishes the area's state. Called on the store's coroutine after every change. */
    protected abstract fun publish()

    /** The common part of the area's state. */
    protected fun header() = StorageHeader(status, readAtMs)

    final override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) = enqueue {
        sender = requests
        this@StorageStore.app = app
        val next = StorageSource(device.serial, app.packageName, userId)
        if (source != null && source != next) {
            clear()
            readAtMs = null
        }
        source = next
        // Failures of the previous session do not apply to the new one.
        cancelPending()
        status = StorageStatus.Idle
        requested = false
        if (visible) request(::refreshRequest)
        publish()
    }

    final override fun onMessage(message: Message) {
        if (!accepts(message)) return
        enqueue {
            if (requestIdOf(message) != pendingId) return@enqueue
            cancelPending()
            val reason = failureReason(message)
            if (reason != null) {
                status = StorageStatus.Failed(StorageFailure.Rejected(reason))
            } else {
                status = StorageStatus.Idle
                readAtMs = clock()
                receive(message)
            }
            publish()
        }
    }

    final override fun onSessionEnded() = enqueue {
        sender = null
        app = null
        if (pendingId != null) {
            cancelPending()
            status = StorageStatus.Failed(StorageFailure.Disconnected)
        }
        publish()
    }

    override fun refresh() = enqueue {
        request(::refreshRequest)
        publish()
    }

    override fun setVisible(visible: Boolean) = enqueue {
        this@StorageStore.visible = visible
        if (visible && !requested && sender != null) {
            request(::refreshRequest)
            publish()
        }
    }

    /**
     * Adds what only the Host knows to [message] just before it is sent, such as the output of an adb command. Runs off
     * the store's coroutine, counts toward the request's timeout, and is cancelled when a newer request replaces this
     * one. If it throws, [message] is sent as it is.
     */
    protected open suspend fun complete(message: Message, source: StorageSource): Message = message

    /**
     * Sends the request [build] makes with a new id, replacing the one in flight. Fails as not connected if no app is
     * connected, or if the session turns out to have ended when the request is handed to it. Fails without sending if
     * the app's SDK lacks [feature].
     *
     * @return the id of the request, or `null` if no app is connected or its SDK lacks [feature]
     */
    protected fun CoroutineScope.request(build: (Long) -> Message): Long? {
        cancelPending()
        requested = true
        val id = nextId++
        val requests = sender
        val from = source
        val connected = app
        if (requests == null || from == null || connected == null) {
            status = StorageStatus.Failed(StorageFailure.NotConnected)
            return null
        }
        if (!connected.supports(feature)) {
            status = StorageStatus.Failed(StorageFailure.NeedsNewerSdk(feature, connected.sdkVersion))
            return null
        }
        val message = build(id)
        pendingId = id
        status = StorageStatus.Reading(id)
        timer = launch {
            val sent = withTimeoutOrNull(timeout) {
                val completed = try {
                    complete(message, from)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    message
                }
                if (!requests.send(completed)) return@withTimeoutOrNull false
                awaitCancellation()
            }
            enqueue {
                if (pendingId == id) {
                    pendingId = null
                    timer = null
                    status = StorageStatus.Failed(if (sent == false) StorageFailure.NotConnected else StorageFailure.TimedOut)
                    publish()
                }
            }
        }
        return id
    }

    /** Runs [task] on the store's coroutine. */
    protected fun enqueue(task: CoroutineScope.() -> Unit) {
        queue.trySend(task)
    }

    /** Handles events in turn. Does not return until cancelled. */
    suspend fun run(): Unit = coroutineScope {
        for (task in queue) task()
    }

    private fun cancelPending() {
        pendingId = null
        timer?.cancel()
        timer = null
    }
}
