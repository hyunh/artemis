package hyunh.artemis.host.connection

import hyunh.artemis.core.HostSession
import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec
import hyunh.artemis.core.SessionTimings
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.AdbException
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.proto.ProtobufMessageCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class ConnectionSettings(
    /** How long to wait before the next attempt after an attempt fails or the connection is lost. */
    val retryInterval: Duration = 1.seconds,
    /** Upper bound of the growing wait while attempts keep getting no response from the app. See [retryDelay]. */
    val maxUnresponsiveRetryInterval: Duration = 4.seconds,
    /** How often to re-read the device list while connected. */
    val devicePollInterval: Duration = 2.seconds,
    val sessionTimings: SessionTimings = SessionTimings(),
)

/**
 * Keeps the connection alive by repeating device discovery → port forward → connect → session.
 *
 * While [run] is running, it retries automatically on disconnect. Whatever exception an attempt throws is reflected in
 * the state as a [ConnectionProblem] and the next attempt follows. The loop itself ends only by cancellation.
 */
class ConnectionController(
    private val adb: Adb,
    private val connector: Connector,
    private val hostVersion: String,
    private val settings: ConnectionSettings = ConnectionSettings(),
    private val codec: MessageCodec = ProtobufMessageCodec,
    private val listener: SessionListener = SessionListener.None,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Waiting(null))
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _devices = MutableStateFlow<List<Device>>(emptyList())

    /** The device list read last. Used for device selection. */
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _target = MutableStateFlow<Device?>(null)

    /** The device being connected to (or connected). `null` if it cannot be determined. */
    val target: StateFlow<Device?> = _target.asStateFlow()

    private val _apps = MutableStateFlow<List<SocketName>>(emptyList())

    /**
     * Apps on the target device where the Artemis SDK has a socket open. The same app in a different user space is
     * listed separately. Used for app selection.
     */
    val apps: StateFlow<List<SocketName>> = _apps.asStateFlow()

    private val _targetApp = MutableStateFlow<SocketName?>(null)

    /** The app being connected to (or connected). `null` if it cannot be determined. */
    val targetApp: StateFlow<SocketName?> = _targetApp.asStateFlow()

    private val selectedSerial = MutableStateFlow<String?>(null)
    private val selectedApp = MutableStateFlow<SocketName?>(null)
    private val retarget = Channel<Unit>(Channel.CONFLATED)

    /**
     * Chooses the target device. If it differs from the current target, drops the ongoing connection and starts over
     * with the new device. The chosen app belongs to the previous device, so it is forgotten.
     */
    fun select(serial: String) {
        selectedSerial.value = serial
        if (_target.value?.serial != serial) {
            selectedApp.value = null
            retarget.trySend(Unit)
        }
    }

    /**
     * Chooses the target app. If it differs from the current target, drops the ongoing connection and starts over with
     * it.
     */
    fun selectApp(app: SocketName) {
        selectedApp.value = app
        if (_targetApp.value != app) retarget.trySend(Unit)
    }

    /** Runs until cancelled. On cancellation, removes the port forward it set up and then returns. */
    suspend fun run(): Unit = coroutineScope {
        while (true) {
            val loop = launch { connectLoop() }
            retarget.receive()
            loop.cancelAndJoin()
            _target.value = null
            _targetApp.value = null
            apply(ConnectionEvent.TargetChanged)
        }
    }

    private fun apply(event: ConnectionEvent) = _state.update { it.next(event) }

    private suspend fun connectLoop() {
        val forwarding = Forwarding()
        var unresponsiveInARow = 0
        try {
            while (true) {
                apply(ConnectionEvent.AttemptStarted)
                val problem = try {
                    attempt(forwarding)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AttemptAborted) {
                    e.problem.also { apply(ConnectionEvent.AttemptFailed(it)) }
                } catch (e: Exception) {
                    ConnectionProblem.Unexpected(e.toString()).also { apply(ConnectionEvent.AttemptFailed(it)) }
                }
                unresponsiveInARow = if (problem == ConnectionProblem.HandshakeTimeout) unresponsiveInARow + 1 else 0
                delay(settings.retryDelay(unresponsiveInARow))
            }
        } finally {
            withContext(NonCancellable) { forwarding.release() }
        }
    }

    /**
     * One connection attempt. If connected, returns when the session ends. Reflects why it ended in the state and
     * returns it.
     */
    private suspend fun attempt(forwarding: Forwarding): ConnectionProblem {
        val devices = adbCall { adb.devices() }
        _devices.value = devices
        val device = chooseTarget(devices)
        _target.value = device
        when (device.state) {
            DeviceState.Online -> Unit
            DeviceState.Unauthorized -> abort(ConnectionProblem.DeviceUnauthorized(device))
            else -> abort(ConnectionProblem.DeviceUnavailable(device))
        }

        val apps = adbCall { adb.listeningSockets(device.serial) }.mapNotNull(SocketName::parse).sortedWith(APP_ORDER)
        _apps.value = apps
        val socket = chooseApp(apps)
        _targetApp.value = socket

        val port = forwarding.portFor(device.serial, socket.value)
        val transport = try {
            connector.connect(port)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Forwards disappear when the adb server restarts. The next attempt sets up a new one.
            forwarding.release()
            abort(ConnectionProblem.ConnectFailed(e.toString()))
        }

        var connected = false
        // Created per session and closed when it ends, so requests made while disconnected do not carry over to the
        // next session.
        val requests = Channel<Message>(REQUEST_CAPACITY)
        try {
            val end = coroutineScope {
                val poll = launch { pollDevices(device) }
                HostSession(transport, codec, hostVersion, settings.sessionTimings, outgoing = requests)
                    .run(onMessage = { listener.onMessage(it) }) { app ->
                        connected = true
                        listener.onSessionStarted(device, app, requests = { requests.trySend(it).isSuccess }, userId = socket.userId)
                        apply(ConnectionEvent.HandshakeSucceeded(device, app))
                    }
                    .also { poll.cancel() }
            }
            val problem = end.toProblem()
            apply(if (connected) ConnectionEvent.SessionEnded(problem) else ConnectionEvent.AttemptFailed(problem))
            return problem
        } finally {
            requests.close()
            transport.close()
            if (connected) listener.onSessionEnded()
        }
    }

    private fun chooseTarget(devices: List<Device>): Device {
        if (devices.isEmpty()) noTarget(ConnectionProblem.NoDevice)
        selectedSerial.value?.let { selected ->
            return devices.find { it.serial == selected } ?: noTarget(ConnectionProblem.SelectedDeviceMissing(selected))
        }
        if (devices.size == 1) return devices.single()
        // If only one of several devices is usable, pick it. The user can choose another device at any time.
        return devices.singleOrNull { it.state == DeviceState.Online } ?: noTarget(ConnectionProblem.DeviceSelectionRequired)
    }

    private fun noTarget(problem: ConnectionProblem): Nothing {
        _target.value = null
        _targetApp.value = null
        abort(problem)
    }

    /**
     * Decides the target app: the chosen app if there is one, otherwise the only app. If there are several, waits for
     * the user to choose. If there are none, no app with the SDK is running.
     */
    private fun chooseApp(apps: List<SocketName>): SocketName {
        selectedApp.value?.let { selected ->
            return apps.find { it == selected } ?: noApp(ConnectionProblem.SelectedAppMissing(selected))
        }
        return when (apps.size) {
            0 -> noApp(ConnectionProblem.AppNotRunning)
            1 -> apps.single()
            else -> noApp(ConnectionProblem.AppSelectionRequired)
        }
    }

    private fun noApp(problem: ConnectionProblem): Nothing {
        _targetApp.value = null
        abort(problem)
    }

    /**
     * Refreshes the lists while connected so newly plugged-in devices and newly started apps appear in the selection.
     * Failures are retried on the next cycle.
     */
    private suspend fun pollDevices(device: Device) {
        while (true) {
            delay(settings.devicePollInterval)
            try {
                _devices.value = adb.devices()
                _apps.value = adb.listeningSockets(device.serial).mapNotNull(SocketName::parse).sortedWith(APP_ORDER)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    /** The current port forward. Reused across attempts for the same app socket on the same device. */
    private inner class Forwarding {
        private var serial: String? = null
        private var socket: String? = null
        private var port: Int = 0

        suspend fun portFor(target: String, socketName: String): Int {
            if (serial == target && socket == socketName) return port
            release()
            // A Host that was force-quit could not remove its forward, which then stays until the adb server restarts.
            // Remove any forward left to this socket on this device first. Removing a forward does not close
            // connections already made through it, so a Host still connected that way keeps its session.
            try {
                adb.removeForwards(target, socketName)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            port = try {
                adbCall { adb.forward(target, socketName) }
            } catch (e: CancellationException) {
                // We may have been cancelled after the adb server created the forward. Without the port we cannot
                // remove just that one, so find and remove every forward to this socket on this device. Other forwards
                // this Host set up on this device were already removed above.
                withContext(NonCancellable) {
                    try {
                        adb.removeForwards(target, socketName)
                    } catch (_: Exception) {
                    }
                }
                throw e
            }
            serial = target
            socket = socketName
            return port
        }

        /** Removes the forward. Cleanup failures do not affect the connection state, so they are ignored. */
        suspend fun release() {
            val current = serial ?: return
            serial = null
            try {
                adb.removeForward(current, port)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
}

/**
 * How long to wait before the next attempt. [unresponsiveInARow] is the number of consecutive attempts in which the app
 * did not answer the handshake.
 *
 * A common reason the app does not answer is that Android froze the app process after it went to the background. The
 * kernel still queues connections on a frozen app's socket, so retrying at the same interval piles up connections for
 * the app to handle when it is unfrozen. In that case the interval doubles up to
 * [ConnectionSettings.maxUnresponsiveRetryInterval]. Other failures, such as the app not running, keep using
 * [ConnectionSettings.retryInterval] so we attach as soon as the app starts.
 */
internal fun ConnectionSettings.retryDelay(unresponsiveInARow: Int): Duration {
    if (unresponsiveInARow <= 1) return retryInterval
    val doubled = retryInterval * (1L shl (unresponsiveInARow - 1).coerceAtMost(MAX_DOUBLINGS)).toDouble()
    return minOf(doubled, maxOf(retryInterval, maxUnresponsiveRetryInterval))
}

/** Upper bound on the number of doublings, to prevent overflow. The maximum interval is reached well before it. */
private const val MAX_DOUBLINGS = 20

/** Order of the app list: by package name, then user ID, so the same app's user spaces sit side by side. */
private val APP_ORDER = compareBy<SocketName>({ it.packageName }, { it.userId })

/** How many unsent requests one session can hold. Requests only come from user clicks, so it is kept small. */
private const val REQUEST_CAPACITY = 16

private class AttemptAborted(val problem: ConnectionProblem) : Exception()

private fun abort(problem: ConnectionProblem): Nothing = throw AttemptAborted(problem)

private suspend fun <T> adbCall(block: suspend () -> T): T = try {
    block()
} catch (_: AdbException.NotFound) {
    abort(ConnectionProblem.AdbNotFound)
} catch (e: AdbException.CommandFailed) {
    abort(ConnectionProblem.AdbFailed(e.message.orEmpty()))
}
