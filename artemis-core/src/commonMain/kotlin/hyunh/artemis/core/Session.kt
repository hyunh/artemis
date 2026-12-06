package hyunh.artemis.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** 세션의 시간 상수. */
data class SessionTimings(
    /** 상대의 핸드셰이크 메시지를 기다리는 시간. */
    val handshakeTimeout: Duration = 5.seconds,
    /** Host가 Ping을 보내는 주기. */
    val pingInterval: Duration = 2.seconds,
    /**
     * Host가 Ping 하나에 대한 Pong을 기다리는 시간. 이 시간 동안 SDK에게서 아무 바이트도 오지 않으면 끊김으로 판정한다.
     * 바이트가 오는 동안에는 기다림을 연장한다. Pong은 앞서 보낸 큰 이벤트 뒤에 줄을 서므로, 느린 연결에서는 그
     * 이벤트를 다 받을 때까지 늦을 수 있기 때문이다.
     */
    val pongTimeout: Duration = 5.seconds,
    /**
     * SDK가 Host와 아무 바이트도 주고받지 못한 채 기다리는 시간. 넘기면 Host가 사라진 것으로 본다. SDK가 큰 이벤트를
     * 보내는 동안에는 Host가 그 뒤에 줄 선 Pong을 기다리느라 Ping을 보내지 않으므로, 보낸 바이트가 빠져나가는 것도
     * 살아 있는 것으로 센다.
     */
    val idleTimeout: Duration = 10.seconds,
) {
    init {
        require(idleTimeout > pingInterval + pongTimeout) {
            "idleTimeout은 pingInterval + pongTimeout보다 길어야 정상 연결을 끊지 않는다"
        }
    }
}

/** 세션이 끝난 이유. 세션은 예외 대신 이 값으로 끝난다. */
sealed interface SessionEnd {
    /** 핸드셰이크 응답 전에 스트림이 끝났다. Host 쪽에서는 대상 앱이 실행 중이 아니라는 뜻이다. */
    data object AppNotRunning : SessionEnd

    /** 상대가 정해진 시간 안에 핸드셰이크 메시지를 보내지 않았다. */
    data object HandshakeTimeout : SessionEnd

    /** 프로토콜 버전이 달라 연결하지 않았다. */
    data class VersionMismatch(val localVersion: Int, val remoteVersion: Int) : SessionEnd

    /** 연결된 뒤 상대가 정해진 시간 안에 응답하지 않았다. */
    data object HeartbeatTimeout : SessionEnd

    /** 상대가 연결을 닫았다. */
    data object Closed : SessionEnd

    /** 상대가 프로토콜을 어겼다 (손상된 프레임, 해석할 수 없는 메시지, 순서에 맞지 않는 메시지). */
    data class ProtocolError(val reason: String) : SessionEnd

    /** 예상하지 못한 내부 오류. */
    data class Failed(val cause: Throwable) : SessionEnd
}

/**
 * Host 쪽 세션. [HostSession.run]은 [Message.HostHello]를 보내고 [Message.AppHello]를 기다린 뒤,
 * 연결이 끝날 때까지 heartbeat를 돌리고 [outgoing]의 요청을 SDK로 보낸다.
 *
 * [Transport]를 닫는 것은 호출한 쪽의 몫이다.
 *
 * @param outgoing 연결된 동안 SDK로 보낼 요청(레이아웃 캡처 등). 핸드셰이크가 끝난 뒤부터 읽고, 세션이 끝나면
 *   더 읽지 않는다. 채널을 닫는 것은 호출한 쪽의 몫이며, 닫혀도 세션은 끝나지 않는다
 */
class HostSession(
    transport: Transport,
    codec: MessageCodec,
    private val hostVersion: String,
    private val timings: SessionTimings = SessionTimings(),
    private val outgoing: ReceiveChannel<Message>? = null,
) {
    /** SDK에게서 바이트가 들어왔다는 신호. 쌓지 않고 하나만 남긴다. */
    private val activity = Channel<Unit>(Channel.CONFLATED)
    private val io = MessageIO(transport, codec, onProgress = { activity.trySend(Unit) })

    /**
     * 연결이 끝날 때까지 돌고, 끝난 이유를 돌려준다. 취소 외에는 예외를 던지지 않는다.
     *
     * @param onMessage 연결된 뒤 SDK가 보낸 이벤트(네트워크 요청 등)마다 불린다. heartbeat 응답을 읽는
     *   코루틴에서 불리므로 오래 붙잡으면 Pong이 늦어 끊김으로 판정될 수 있다. 받은 것을 큐에 넘기고 바로
     *   돌아와야 한다. 여기서 던진 예외는 세션을 [SessionEnd.Failed]로 끝낸다
     * @param onConnected 핸드셰이크가 성공하면 상대 앱 정보와 함께 한 번 불린다. 마지막 인자라
     *   `run { app -> … }`처럼 뒤따르는 람다로 넘기면 이 인자가 된다
     */
    suspend fun run(
        onMessage: suspend (Message) -> Unit = {},
        onConnected: suspend (AppInfo) -> Unit = {},
    ): SessionEnd = guarded {
        try {
            io.send(Message.HostHello(ArtemisProtocol.VERSION, hostVersion))
        } catch (_: PeerClosed) {
            return@guarded SessionEnd.AppNotRunning
        }

        val reply = withTimeoutOrNull(timings.handshakeTimeout) { Received(io.receiveKnown()) }
            ?: return@guarded SessionEnd.HandshakeTimeout
        val hello = when (val message = reply.message) {
            null -> return@guarded SessionEnd.AppNotRunning
            is Message.AppHello -> message
            else -> return@guarded SessionEnd.ProtocolError("AppHello 대신 ${message::class.simpleName}을(를) 받았다")
        }
        if (hello.protocolVersion != ArtemisProtocol.VERSION) {
            return@guarded SessionEnd.VersionMismatch(ArtemisProtocol.VERSION, hello.protocolVersion)
        }

        onConnected(hello.appInfo)
        heartbeat(onMessage)
    }

    private suspend fun heartbeat(onMessage: suspend (Message) -> Unit): SessionEnd = coroutineScope {
        val pongs = Channel<Long>(Channel.UNLIMITED)
        race(
            {
                while (true) {
                    when (val message = io.receive() ?: return@race SessionEnd.Closed) {
                        is Message.Pong -> pongs.send(message.sequence)
                        Message.Unknown -> Unit // 새 버전의 SDK가 보낸, 이쪽이 모르는 이벤트는 무시한다.
                        else -> onMessage(message)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                SessionEnd.Closed
            },
            {
                var sequence = 0L
                while (true) {
                    sequence++
                    io.send(Message.Ping(sequence))
                    // Pong을 기다린다. 그사이 바이트가 들어오면(큰 이벤트를 받는 중) 상대가 살아 있으므로 다시 기다린다.
                    // 이전 Ping에 대한 늦은 Pong도 들어온 것이므로 다시 기다린다.
                    while (true) {
                        val answered = withTimeoutOrNull(timings.pongTimeout) {
                            select<Boolean> {
                                pongs.onReceive { it == sequence }
                                activity.onReceive { false }
                            }
                        } ?: return@race SessionEnd.HeartbeatTimeout
                        if (answered) break
                    }
                    delay(timings.pingInterval)
                }
                @Suppress("UNREACHABLE_CODE")
                SessionEnd.Closed
            },
            {
                // 요청과 Ping이 같은 스트림으로 나가지만 FrameWriter가 프레임 단위로 직렬화한다.
                outgoing?.let { channel -> for (request in channel) io.send(request) }
                awaitCancellation()
            },
        )
    }
}

/**
 * SDK 쪽 세션. [AppSession.run]은 [Message.HostHello]를 기다려 [Message.AppHello]로 답한 뒤,
 * Ping에 Pong으로 답하고 [outgoing]의 이벤트를 Host로 보내며 연결이 끝날 때까지 돈다.
 *
 * [Transport]를 닫는 것은 호출한 쪽의 몫이다.
 *
 * @param outgoing 연결된 동안 Host로 보낼 이벤트. 핸드셰이크가 끝난 뒤부터 읽고, 세션이 끝나면 더 읽지
 *   않는다. 채널을 닫는 것도, 버퍼 크기와 넘칠 때의 정책을 정하는 것도 호출한 쪽의 몫이다. 채널이 닫혀도
 *   세션은 끝나지 않는다
 */
class AppSession(
    transport: Transport,
    codec: MessageCodec,
    private val appInfo: AppInfo,
    private val timings: SessionTimings = SessionTimings(),
    private val outgoing: ReceiveChannel<Message>? = null,
) {
    /** Host와 바이트를 주고받았다는 신호(받은 것과 보낸 것 모두). 쌓지 않고 하나만 남긴다. */
    private val activity = Channel<Unit>(Channel.CONFLATED)
    private val io = MessageIO(transport, codec, onProgress = { activity.trySend(Unit) }, onSendProgress = { activity.trySend(Unit) })

    /**
     * 연결이 끝날 때까지 돌고, 끝난 이유를 돌려준다. 취소 외에는 예외를 던지지 않는다.
     *
     * @param onMessage 연결된 뒤 Host가 보낸 요청(레이아웃 캡처 등)마다 불린다. Ping은 세션이 직접 답한다.
     *   heartbeat를 읽는 코루틴에서 불리므로 오래 붙잡으면 Pong이 늦는다. 받은 것을 넘기고 바로 돌아와야 한다.
     *   여기서 던진 예외는 세션을 [SessionEnd.Failed]로 끝낸다
     * @param onConnected 핸드셰이크가 성공하면 한 번 불린다. 마지막 인자라 뒤따르는 람다로 넘기면 이 인자가 된다
     */
    suspend fun run(
        onMessage: suspend (Message) -> Unit = {},
        onConnected: suspend () -> Unit = {},
    ): SessionEnd = guarded {
        val first = withTimeoutOrNull(timings.handshakeTimeout) { Received(io.receiveKnown()) }
            ?: return@guarded SessionEnd.HandshakeTimeout
        val hello = when (val message = first.message) {
            null -> return@guarded SessionEnd.Closed
            is Message.HostHello -> message
            else -> return@guarded SessionEnd.ProtocolError("HostHello 대신 ${message::class.simpleName}을(를) 받았다")
        }

        // 버전이 달라도 AppHello는 보낸다. 그래야 Host가 양쪽 버전을 사용자에게 보여줄 수 있다.
        io.send(Message.AppHello(ArtemisProtocol.VERSION, appInfo))
        if (hello.protocolVersion != ArtemisProtocol.VERSION) {
            return@guarded SessionEnd.VersionMismatch(ArtemisProtocol.VERSION, hello.protocolVersion)
        }

        onConnected()
        connected(onMessage)
    }

    private suspend fun connected(onMessage: suspend (Message) -> Unit): SessionEnd = coroutineScope {
        race(
            {
                while (true) {
                    when (val message = io.receive() ?: return@race SessionEnd.Closed) {
                        is Message.Ping -> io.send(Message.Pong(message.sequence))
                        Message.Unknown -> Unit // 새 버전의 Host가 보낸, 이쪽이 모르는 요청은 무시한다.
                        else -> onMessage(message)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                SessionEnd.Closed
            },
            {
                // Host와 바이트를 주고받지 못한 채 idleTimeout이 지나면 Host가 사라진 것으로 본다.
                while (true) {
                    withTimeoutOrNull(timings.idleTimeout) { activity.receive() } ?: return@race SessionEnd.HeartbeatTimeout
                }
                @Suppress("UNREACHABLE_CODE")
                SessionEnd.Closed
            },
            {
                // 이벤트와 Pong이 같은 스트림으로 나가지만 FrameWriter가 프레임 단위로 직렬화한다.
                outgoing?.let { channel -> for (event in channel) io.send(event) }
                awaitCancellation()
            },
        )
    }
}

/** `withTimeoutOrNull`의 시간 초과(null)와 스트림 끝(null 메시지)을 구분하기 위한 상자. */
private class Received(val message: Message?)

/**
 * 프레임과 코덱을 묶어 메시지 단위로 주고받는다.
 *
 * @param onProgress 상대에게서 바이트를 받을 때마다 불린다([FrameReader] 참조)
 * @param onSendProgress 보내는 프레임의 조각이 빠져나갈 때마다 불린다([FrameWriter] 참조)
 */
private class MessageIO(
    transport: Transport,
    private val codec: MessageCodec,
    onProgress: () -> Unit = {},
    onSendProgress: () -> Unit = {},
) {
    private val reader = FrameReader(transport.input, onProgress = onProgress)
    private val writer = FrameWriter(transport.output, onSendProgress)

    /** 다음 메시지. 스트림이 프레임 경계에서 끝나면 `null`. */
    suspend fun receive(): Message? {
        val frame = try {
            reader.read()
        } catch (e: FramingException) {
            throw ProtocolViolation(e.message ?: "프레임 오류")
        } ?: return null
        return try {
            codec.decode(frame)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw ProtocolViolation("메시지를 해석할 수 없다: ${e.message}")
        }
    }

    /** [Message.Unknown]을 건너뛴 다음 메시지. */
    suspend fun receiveKnown(): Message? {
        while (true) {
            val message = receive() ?: return null
            if (message != Message.Unknown) return message
        }
    }

    suspend fun send(message: Message) {
        val bytes = codec.encode(message)
        // 이쪽이 만든 메시지가 상한을 넘는 것은 상대가 떠난 것이 아니라 내부 오류다. 아래의 쓰기 실패
        // 처리(PeerClosed)에 섞이지 않도록 쓰기 전에 확인한다.
        check(bytes.size <= Framing.MAX_FRAME_SIZE) {
            "보낼 메시지가 프레임 상한을 넘는다: ${bytes.size}바이트 (상한 ${Framing.MAX_FRAME_SIZE})"
        }
        try {
            writer.write(bytes)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw PeerClosed()
        }
    }
}

private class ProtocolViolation(val reason: String) : Exception(reason)

private class PeerClosed : Exception()

/** 세션 본문의 예외를 [SessionEnd]로 바꾼다. 취소는 그대로 전파한다. */
private suspend inline fun guarded(block: () -> SessionEnd): SessionEnd = try {
    block()
} catch (e: ProtocolViolation) {
    SessionEnd.ProtocolError(e.reason)
} catch (_: PeerClosed) {
    SessionEnd.Closed
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    SessionEnd.Failed(e)
}

/** 먼저 끝나는 쪽의 결과를 돌려주고 나머지는 취소한다. */
private suspend fun CoroutineScope.race(vararg blocks: suspend () -> SessionEnd): SessionEnd {
    val racers = blocks.map { block -> async { guarded { block() } } }
    val winner = select { racers.forEach { racer -> racer.onAwait { it } } }
    coroutineContext.cancelChildren()
    return winner
}
