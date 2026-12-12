package hyunh.artemis.sdk.internal

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.core.SessionTimings
import hyunh.artemis.sdk.internal.layout.CompositionRecorder
import hyunh.artemis.sdk.internal.layout.LayoutCapturer
import hyunh.artemis.sdk.internal.layout.LayoutRequests
import hyunh.artemis.sdk.internal.layout.ScreenWatcher
import hyunh.artemis.sdk.internal.storage.DatabaseReader
import hyunh.artemis.sdk.internal.storage.PreferencesReader
import hyunh.artemis.sdk.internal.storage.StorageRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicReference

/**
 * Waits for the Host to connect and runs one [AppSession] per connection.
 *
 * Threads:
 * - While waiting, there is just one `artemis-accept` thread blocked in `accept()`.
 * - Each session uses three more: one running the session logic and the two pumps of [StreamTransport].
 *   All three end when the session ends.
 *
 * Only one session is open at a time. A connection arriving during a session is closed right away to protect the one
 * connected first. Even a session left over abnormally ends within the heartbeat timeout, so a reconnecting Host gets
 * connected after that.
 *
 * Once the handshake is done, the session's [EventBuffer] is attached to the [EventCollector] to receive events. When
 * the session ends, it is detached and the remaining events are discarded.
 *
 * When the Host requests a layout capture, it is captured with [layout] and sent through the same buffer. Captures run
 * on a session-only `artemis-layout` thread, created on the session's first capture and ended with the session.
 * Storage requests (databases, preferences) are answered the same way on a session-only `artemis-storage` thread.
 *
 * No failure reaches the app. If startup (reading app info, binding) or `accept()` fails, it only logs and quietly
 * disables itself. A session failure ends only that session.
 */
internal class ArtemisServer(
    private val binder: EndpointBinder,
    private val appInfo: () -> AppInfo,
    private val codec: MessageCodec,
    private val log: ArtemisLog,
    private val collector: EventCollector,
    private val timings: SessionTimings = SessionTimings(),
    private val layout: LayoutCapturer = LayoutCapturer.Unsupported,
    /** User settings. Checked on every request for whether layout capture is allowed. */
    private val settings: SettingsStore = SettingsStore(),
    /** Watches the screen for the Host's auto-refresh requests. */
    private val watcher: ScreenWatcher = ScreenWatcher.Static,
    /** Turns Composition tree recording on and off as the Host asks. Turned off when a session ends. */
    private val recorder: CompositionRecorder = CompositionRecorder.Unsupported,
    /** Reads the app's databases as the Host asks. */
    private val databases: DatabaseReader = DatabaseReader.Unsupported,
    /** Reads the app's key-value stores as the Host asks. */
    private val preferences: PreferencesReader = PreferencesReader.Unsupported,
) {
    /** Transport of the ongoing session. A new session opens only when this is empty. */
    private val session = AtomicReference<StreamTransport?>(null)

    @Volatile private var endpoint: ServerEndpoint? = null

    @Volatile private var stopped = false

    /** Starts the accept thread and returns right away. Never throws. `null` if it could not start. */
    fun start(): Thread? = try {
        artemisThread("artemis-accept", log, ::serve).also { it.start() }
    } catch (t: Throwable) {
        runCatching { log.warn("Failed to start the Artemis thread. Disabling Artemis", t) }
        null
    }

    /**
     * Ends waiting and the ongoing session. Not called while the app runs (the server lives as long as the process).
     *
     * A real local socket's `accept()` does not wake up on close, so this method reliably ends the waiting thread only
     * with test endpoints.
     */
    fun close() {
        stopped = true
        endpoint?.close()
        session.get()?.close()
    }

    private fun serve() {
        val info = try {
            appInfo()
        } catch (t: Throwable) {
            log.warn("Failed to read app info. Disabling Artemis", t)
            return
        }
        val server = try {
            binder.bind()
        } catch (t: Throwable) {
            // Typically another app (or another process of the same app) is already using the same socket name.
            log.warn("Failed to open the socket. Disabling Artemis", t)
            return
        }
        endpoint = server
        if (stopped) {
            server.close()
            return
        }
        log.info("Waiting for the Host to connect")

        try {
            while (true) {
                handle(server.accept(), info)
            }
        } catch (t: Throwable) {
            if (!stopped) log.warn("Failed to accept a connection. Disabling Artemis", t)
        } finally {
            server.close()
        }
    }

    private fun handle(connection: PeerConnection, info: AppInfo) {
        val uid = runCatching { connection.peerUid() }.getOrNull()
        if (uid == null || !PeerPolicy.isAllowed(uid)) {
            connection.close()
            log.warn("Rejected a connection from a non-adb peer (UID $uid)")
            return
        }

        val transport = StreamTransport(connection, "artemis-session", log)
        if (!session.compareAndSet(null, transport)) {
            connection.close()
            log.info("Already connected to a Host; closed the new connection")
            return
        }
        try {
            startSession(transport, info)
        } catch (t: Throwable) {
            endSession(transport)
            log.warn("Failed to start the session", t)
        }
    }

    private fun startSession(transport: StreamTransport, info: AppInfo) {
        val dispatcher = sessionExecutor("artemis-session").asCoroutineDispatcher()
        val handler = CoroutineExceptionHandler { _, e -> log.warn("Session ended with an exception", e) }

        try {
            CoroutineScope(dispatcher + handler).launch {
                try {
                    transport.start()
                    val end = runSession(transport, info)
                    log.info("Connection to the Host ended: $end")
                } catch (t: Throwable) {
                    log.warn("Session ended with an exception", t)
                } finally {
                    endSession(transport)
                    dispatcher.close()
                }
            }
        } catch (t: Throwable) {
            dispatcher.close()
            throw t
        }
    }

    /**
     * A single session-only thread. The executor must be schedulable so delays and timeouts run on this thread;
     * otherwise kotlinx-coroutines falls back to the default timer thread shared with the app.
     * The thread is created when the first task arrives.
     */
    private fun sessionExecutor(name: String): ScheduledThreadPoolExecutor =
        ScheduledThreadPoolExecutor(1) { task -> artemisThread(name, log, task::run) }.apply {
            // Keep cancelled timeouts from staying in the queue, and keep leftover delayed tasks from keeping the
            // thread alive once the session ends and the executor is shut down.
            removeOnCancelPolicy = true
            executeExistingDelayedTasksAfterShutdownPolicy = false
        }

    private suspend fun runSession(transport: StreamTransport, info: AppInfo): SessionEnd {
        // Only capture work moves to this dispatcher. Waiting for requests happens on the session thread, so a session
        // that never receives a capture request never creates this thread. Closed after all coroutines finish (if
        // resumption is rejected by a closed executor, kotlinx-coroutines hands it to the global thread pool).
        // The same goes for storage reads.
        val layoutDispatcher = sessionExecutor("artemis-layout").asCoroutineDispatcher()
        val storageDispatcher = sessionExecutor("artemis-storage").asCoroutineDispatcher()
        try {
            return runSession(transport, info, layoutDispatcher, storageDispatcher)
        } finally {
            layoutDispatcher.close()
            storageDispatcher.close()
        }
    }

    private suspend fun runSession(
        transport: StreamTransport,
        info: AppInfo,
        layoutDispatcher: CoroutineDispatcher,
        storageDispatcher: CoroutineDispatcher,
    ): SessionEnd = coroutineScope {
        val events = EventBuffer()
        // A channel with no capacity. Events not yet sent stay in the bounded events buffer.
        val outgoing = Channel<Message>()
        // Runs on the session thread, so serialization and sending happen outside the app's request path.
        val forwarder = launch {
            try {
                events.forwardTo(outgoing)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.warn("Failed to forward events", t)
            }
        }
        val layoutRequests =
            LayoutRequests(layout, events, log, layoutDispatcher, enabled = { settings.current.layout }, watcher = watcher)
        val layoutWorker = launch {
            try {
                layoutRequests.run()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.warn("Failed to handle layout capture requests", t)
            }
        }
        val storageRequests =
            StorageRequests(databases, preferences, events, log, storageDispatcher, enabled = { settings.current.storage })
        val storageWorker = launch {
            try {
                storageRequests.run()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.warn("Failed to handle storage requests", t)
            }
        }
        try {
            AppSession(transport, codec, info, timings, outgoing).run(
                onMessage = { message -> receive(message, events, layoutRequests, storageRequests) },
            ) {
                collector.attach(events)
                recorder.onHostConnected()
                log.info("Connected to the Host")
            }
        } finally {
            collector.detach(events)
            events.close()
            forwarder.cancel()
            layoutWorker.cancel()
            storageWorker.cancel()
            recorder.onSessionEnded()
        }
    }

    /** A message from the Host. Called where the session reads, so it only hands work over. Never throws. */
    private fun receive(message: Message, events: EventBuffer, layoutRequests: LayoutRequests, storageRequests: StorageRequests) {
        if (message is Message.CompositionRecordingRequest) {
            // Only flips a flag and touches one small file, so it is handled right here.
            events.offer(recorder.request(message.enabled, message.onRestart, allowed = settings.current.layout))
        } else if (!storageRequests.submit(message)) {
            layoutRequests.submit(message)
        }
    }

    private fun endSession(transport: StreamTransport) {
        transport.close()
        session.compareAndSet(transport, null)
    }
}
