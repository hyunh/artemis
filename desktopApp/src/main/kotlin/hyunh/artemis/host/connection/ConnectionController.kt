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
    /** 시도가 실패하거나 연결을 잃은 뒤 다음 시도까지 기다리는 시간. */
    val retryInterval: Duration = 1.seconds,
    /** 앱이 응답하지 않는 시도가 이어질 때 늘려 가는 대기 시간의 상한. [retryDelay] 참조. */
    val maxUnresponsiveRetryInterval: Duration = 4.seconds,
    /** 연결된 동안 기기 목록을 다시 읽는 주기. */
    val devicePollInterval: Duration = 2.seconds,
    val sessionTimings: SessionTimings = SessionTimings(),
)

/**
 * 기기 탐지 → 포트 포워드 → 접속 → 세션을 반복하며 연결을 유지한다.
 *
 * [run]이 도는 동안 끊기면 자동으로 다시 시도한다. 시도 하나에서 무슨 예외가 나도 상태에
 * [ConnectionProblem]으로 반영하고 다음 시도로 넘어간다. 루프 자체는 취소로만 끝난다.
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

    /** 마지막으로 읽은 기기 목록. 기기 선택에 쓴다. */
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _target = MutableStateFlow<Device?>(null)

    /** 지금 연결하려는(또는 연결된) 기기. 정할 수 없으면 `null`. */
    val target: StateFlow<Device?> = _target.asStateFlow()

    private val _apps = MutableStateFlow<List<SocketName>>(emptyList())

    /** 대상 기기에서 Artemis SDK가 소켓을 열고 있는 앱들. 같은 앱이라도 사용자 공간이 다르면 따로 있다. 앱 선택에 쓴다. */
    val apps: StateFlow<List<SocketName>> = _apps.asStateFlow()

    private val _targetApp = MutableStateFlow<SocketName?>(null)

    /** 지금 연결하려는(또는 연결된) 앱. 정할 수 없으면 `null`. */
    val targetApp: StateFlow<SocketName?> = _targetApp.asStateFlow()

    private val selectedSerial = MutableStateFlow<String?>(null)
    private val selectedApp = MutableStateFlow<SocketName?>(null)
    private val retarget = Channel<Unit>(Channel.CONFLATED)

    /**
     * 대상 기기를 고른다. 지금 대상과 다르면 진행 중인 연결을 끊고 새 기기로 다시 시작한다. 고른 앱은 이전 기기의
     * 것이므로 잊는다.
     */
    fun select(serial: String) {
        selectedSerial.value = serial
        if (_target.value?.serial != serial) {
            selectedApp.value = null
            retarget.trySend(Unit)
        }
    }

    /** 대상 앱을 고른다. 지금 대상과 다르면 진행 중인 연결을 끊고 그 앱으로 다시 시작한다. */
    fun selectApp(app: SocketName) {
        selectedApp.value = app
        if (_targetApp.value != app) retarget.trySend(Unit)
    }

    /** 취소될 때까지 돈다. 취소되면 걸어 둔 포트 포워드를 지운 뒤 끝난다. */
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

    /** 연결 시도 하나. 연결됐다면 세션이 끝날 때 돌아온다. 끝난 이유를 상태에 반영하고 돌려준다. */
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
            // adb 서버가 재시작되면 포워드가 사라진다. 다음 시도에서 새로 건다.
            forwarding.release()
            abort(ConnectionProblem.ConnectFailed(e.toString()))
        }

        var connected = false
        // 세션마다 새로 만들어 세션이 끝나면 닫는다. 끊긴 동안 만든 요청이 다음 세션으로 넘어가지 않는다.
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
        // 여러 대 중 쓸 수 있는 기기가 하나뿐이면 그것으로 정한다. 사용자는 언제든 다른 기기를 고를 수 있다.
        return devices.singleOrNull { it.state == DeviceState.Online } ?: noTarget(ConnectionProblem.DeviceSelectionRequired)
    }

    private fun noTarget(problem: ConnectionProblem): Nothing {
        _target.value = null
        _targetApp.value = null
        abort(problem)
    }

    /**
     * 대상 앱을 정한다. 고른 앱이 있으면 그것, 없으면 하나뿐인 앱이다. 여러 개면 사용자가 고르기를 기다린다. 앱이 하나도
     * 없으면 SDK를 탑재한 앱이 실행 중이 아니다.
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
     * 연결된 동안 새로 꽂힌 기기와 새로 뜬 앱도 선택 목록에 보이도록 목록을 갱신한다. 실패는 다음 주기에 다시 본다.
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

    /** 지금 걸어 둔 포트 포워드. 같은 기기의 같은 앱 소켓이면 시도마다 재사용한다. */
    private inner class Forwarding {
        private var serial: String? = null
        private var socket: String? = null
        private var port: Int = 0

        suspend fun portFor(target: String, socketName: String): Int {
            if (serial == target && socket == socketName) return port
            release()
            port = try {
                adbCall { adb.forward(target, socketName) }
            } catch (e: CancellationException) {
                // adb 서버가 포워드를 만든 뒤에 취소됐을 수 있다. 포트를 받지 못해 하나만 지울 수 없으므로, 이 기기의
                // 이 소켓으로 가는 포워드를 찾아 모두 지운다. 이 Host가 이 기기에 건 다른 포워드는 위에서 이미 지웠다.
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

        /** 포워드를 지운다. 정리 실패는 연결 상태와 무관하므로 무시한다. */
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
 * 다음 시도까지 기다릴 시간. [unresponsiveInARow]는 앱이 핸드셰이크에 응답하지 않은 시도가 연달아 몇 번인지다.
 *
 * 앱이 응답하지 않는 흔한 이유는 Android가 백그라운드로 간 앱 프로세스를 정지시킨 것이다. 정지된 앱의 소켓도
 * 커널이 접속을 대기열에 받아 두므로, 같은 간격으로 계속 시도하면 앱이 풀릴 때 처리할 접속이 쌓인다. 그래서 이때는
 * 간격을 두 배씩 [ConnectionSettings.maxUnresponsiveRetryInterval]까지 늘린다. 앱이 실행 중이 아닌 경우 등 다른
 * 실패는 앱이 뜨자마자 붙도록 [ConnectionSettings.retryInterval]을 그대로 쓴다.
 */
internal fun ConnectionSettings.retryDelay(unresponsiveInARow: Int): Duration {
    if (unresponsiveInARow <= 1) return retryInterval
    val doubled = retryInterval * (1L shl (unresponsiveInARow - 1).coerceAtMost(MAX_DOUBLINGS)).toDouble()
    return minOf(doubled, maxOf(retryInterval, maxUnresponsiveRetryInterval))
}

/** 두 배로 늘리는 횟수의 상한. 넘침을 막는다. 상한 시간에는 그 전에 닿는다. */
private const val MAX_DOUBLINGS = 20

/** 앱 목록의 순서. 패키지명, 그다음 사용자 ID 순이라 같은 앱의 사용자 공간들이 나란히 온다. */
private val APP_ORDER = compareBy<SocketName>({ it.packageName }, { it.userId })

/** 세션 하나에서 아직 보내지 못한 요청을 쌓아 둘 수. 요청은 사용자가 누를 때만 생기므로 작게 둔다. */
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
