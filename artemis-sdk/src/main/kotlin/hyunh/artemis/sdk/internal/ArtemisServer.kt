package hyunh.artemis.sdk.internal

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.AppSession
import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.core.SessionTimings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicReference

/**
 * Host의 접속을 기다리고, 접속마다 [AppSession]을 하나씩 돌린다.
 *
 * 스레드 구성:
 * - 대기 중에는 `artemis-accept` 스레드 하나가 `accept()`에 블록되어 있을 뿐이다.
 * - 세션 하나에 세 개를 더 쓴다. 세션 로직을 돌리는 스레드와 [StreamTransport]의 펌프 두 개다.
 *   세션이 끝나면 셋 다 종료된다.
 *
 * 세션은 한 번에 하나만 연다. 세션 중에 온 접속은 먼저 연결된 쪽을 지키기 위해 바로 닫는다.
 * 비정상적으로 남은 세션도 heartbeat 타임아웃 안에 끝나므로, Host가 재접속하면 그 뒤에 연결된다.
 *
 * 핸드셰이크를 마친 동안에는 세션의 [EventBuffer]를 [EventCollector]에 붙여 이벤트를 받는다. 세션이 끝나면
 * 떼고 남은 이벤트를 버린다.
 *
 * 어떤 실패도 앱으로 나가지 않는다. 시작 단계(앱 정보 조회, 바인드)나 `accept()`가 실패하면
 * 기록만 남기고 조용히 비활성화한다. 세션의 실패는 그 세션만 끝낸다.
 */
internal class ArtemisServer(
    private val binder: EndpointBinder,
    private val appInfo: () -> AppInfo,
    private val codec: MessageCodec,
    private val log: ArtemisLog,
    private val collector: EventCollector,
    private val timings: SessionTimings = SessionTimings(),
) {
    /** 진행 중인 세션의 전송. 비어 있어야 새 세션을 연다. */
    private val session = AtomicReference<StreamTransport?>(null)

    @Volatile private var endpoint: ServerEndpoint? = null

    @Volatile private var stopped = false

    /** accept 스레드를 띄우고 바로 돌아온다. 예외를 던지지 않는다. 시작하지 못하면 `null`. */
    fun start(): Thread? = try {
        artemisThread("artemis-accept", log, ::serve).also { it.start() }
    } catch (t: Throwable) {
        runCatching { log.warn("Artemis 스레드를 시작하지 못했다. Artemis를 비활성화한다", t) }
        null
    }

    /**
     * 대기와 진행 중인 세션을 끝낸다. 앱 실행 중에는 부르지 않는다 (서버는 프로세스와 수명을 같이한다).
     *
     * 실제 로컬 소켓의 `accept()`는 닫아도 깨어나지 않으므로, 이 메서드는 테스트용 엔드포인트에서만
     * 대기 스레드를 확실히 끝낸다.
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
            log.warn("앱 정보를 읽지 못했다. Artemis를 비활성화한다", t)
            return
        }
        val server = try {
            binder.bind()
        } catch (t: Throwable) {
            // 같은 소켓 이름을 다른 앱(또는 같은 앱의 다른 프로세스)이 이미 쓰고 있는 경우가 대표적이다.
            log.warn("소켓을 열지 못했다. Artemis를 비활성화한다", t)
            return
        }
        endpoint = server
        if (stopped) {
            server.close()
            return
        }
        log.info("Host의 접속을 기다린다")

        try {
            while (true) {
                handle(server.accept(), info)
            }
        } catch (t: Throwable) {
            if (!stopped) log.warn("접속을 받지 못했다. Artemis를 비활성화한다", t)
        } finally {
            server.close()
        }
    }

    private fun handle(connection: PeerConnection, info: AppInfo) {
        val uid = runCatching { connection.peerUid() }.getOrNull()
        if (uid == null || !PeerPolicy.isAllowed(uid)) {
            connection.close()
            log.warn("adb가 아닌 상대(UID $uid)의 접속을 거부했다")
            return
        }

        val transport = StreamTransport(connection, "artemis-session", log)
        if (!session.compareAndSet(null, transport)) {
            connection.close()
            log.info("이미 Host와 연결되어 있어 새 접속을 닫았다")
            return
        }
        try {
            startSession(transport, info)
        } catch (t: Throwable) {
            endSession(transport)
            log.warn("세션을 시작하지 못했다", t)
        }
    }

    private fun startSession(transport: StreamTransport, info: AppInfo) {
        // 세션 전용 스레드 하나. 스케줄 가능한 executor라야 세션의 delay·타임아웃이 이 스레드에서 돈다.
        // 그렇지 않으면 kotlinx-coroutines가 앱과 공유하는 기본 타이머 스레드를 쓰게 된다.
        val executor = ScheduledThreadPoolExecutor(1) { task -> artemisThread("artemis-session", log, task::run) }
        // 취소된 타임아웃이 큐에 남지 않게 하고, 세션이 끝나 executor를 닫으면 남은 지연 작업 때문에
        // 스레드가 살아 있지 않게 한다.
        executor.removeOnCancelPolicy = true
        executor.executeExistingDelayedTasksAfterShutdownPolicy = false
        val dispatcher = executor.asCoroutineDispatcher()
        val handler = CoroutineExceptionHandler { _, e -> log.warn("세션이 예외로 끝났다", e) }

        try {
            CoroutineScope(dispatcher + handler).launch {
                try {
                    transport.start()
                    val end = runSession(transport, info)
                    log.info("Host와의 연결이 끝났다: $end")
                } catch (t: Throwable) {
                    log.warn("세션이 예외로 끝났다", t)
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

    private suspend fun runSession(transport: StreamTransport, info: AppInfo): SessionEnd = coroutineScope {
        val events = EventBuffer()
        // 용량이 없는 채널이다. 보내지 못한 이벤트는 상한이 있는 events에 남는다.
        val outgoing = Channel<Message>()
        // 세션 스레드에서 돈다. 그래서 직렬화와 전송이 앱의 요청 경로 밖에서 일어난다.
        val forwarder = launch {
            try {
                events.forwardTo(outgoing)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                log.warn("이벤트를 넘기지 못했다", t)
            }
        }
        try {
            AppSession(transport, codec, info, timings, outgoing).run {
                collector.attach(events)
                log.info("Host와 연결됐다")
            }
        } finally {
            collector.detach(events)
            events.close()
            forwarder.cancel()
        }
    }

    private fun endSession(transport: StreamTransport) {
        transport.close()
        session.compareAndSet(transport, null)
    }
}
