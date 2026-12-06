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
 * 연결에서 받은 것을 [NetworkLog]에 반영하고 화면에 목록을 내보낸다.
 *
 * 받는 쪽 함수는 큐에 넣기만 하고 바로 돌아온다. 목록은 [run]을 돌리는 코루틴 하나만 고치므로, 세션
 * 시작·이벤트·비우기가 들어온 순서대로 적용된다.
 *
 * @param publishInterval 목록을 내보내는 최소 간격. 이벤트가 몰려도 화면을 그만큼만 다시 그린다
 */
class NetworkStore(
    private val log: NetworkLog = NetworkLog(),
    private val publishInterval: Duration = 100.milliseconds,
) : SessionListener {
    private val queue = Channel<NetworkLog.() -> Unit>(Channel.UNLIMITED)
    private val _entries = MutableStateFlow<List<NetworkEntry>>(emptyList())

    /** 받은 순서(오래된 것이 앞)의 목록. */
    val entries: StateFlow<List<NetworkEntry>> = _entries.asStateFlow()

    override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) =
        enqueue { sessionStarted(device.serial, app.packageName, userId) }

    override fun onMessage(message: Message) = enqueue { receive(message) }

    override fun onSessionEnded() = enqueue { sessionEnded() }

    /** 목록을 비운다. */
    fun clear() = enqueue { clear() }

    /** 취소될 때까지 큐를 처리한다. */
    suspend fun run() {
        for (first in queue) {
            apply(first)
            // 밀린 것을 한꺼번에 처리하고 한 번만 내보낸다. 끝없이 들어와도 화면은 갱신되도록 묶음을 제한한다.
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
            // 이벤트 하나를 처리하지 못해도 이후 이벤트는 계속 받는다.
            System.err.println("Artemis Host: 네트워크 이벤트를 처리하지 못했다: $e")
        }
    }

    private companion object {
        const val MAX_BATCH = 5_000
    }
}
