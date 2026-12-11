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

/** Timing constants of a session. */
data class SessionTimings(
    /** How long to wait for the peer's handshake message. */
    val handshakeTimeout: Duration = 5.seconds,
    /** Interval at which the Host sends a Ping. */
    val pingInterval: Duration = 2.seconds,
    /**
     * How long the Host waits for the Pong to a single Ping. If no byte arrives from the SDK during this time, the
     * connection is judged lost. The wait is extended while bytes keep arriving, because a Pong queues behind large
     * events sent before it and, on a slow connection, can be delayed until those events have been fully received.
     */
    val pongTimeout: Duration = 5.seconds,
    /**
     * How long the SDK waits without exchanging any byte with the Host. Once exceeded, the Host is considered gone.
     * While the SDK is sending a large event, the Host sends no Ping because it is waiting for the Pong queued behind
     * that event, so outgoing bytes draining out also count as a sign of life.
     */
    val idleTimeout: Duration = 10.seconds,
) {
    init {
        require(idleTimeout > pingInterval + pongTimeout) {
            "idleTimeout must be longer than pingInterval + pongTimeout so that a healthy connection is not dropped"
        }
    }
}

/** Why a session ended. A session ends with this value instead of an exception. */
sealed interface SessionEnd {
    /** The stream ended before the handshake reply. On the Host side this means the target app is not running. */
    data object AppNotRunning : SessionEnd

    /** The peer did not send its handshake message within the allotted time. */
    data object HandshakeTimeout : SessionEnd

    /** Not connected because the protocol versions differ. */
    data class VersionMismatch(val localVersion: Int, val remoteVersion: Int) : SessionEnd

    /** After connecting, the peer did not respond within the allotted time. */
    data object HeartbeatTimeout : SessionEnd

    /** The peer closed the connection. */
    data object Closed : SessionEnd

    /** The peer violated the protocol (corrupted frame, undecodable message, out-of-order message). */
    data class ProtocolError(val reason: String) : SessionEnd

    /** An unexpected internal error. */
    data class Failed(val cause: Throwable) : SessionEnd
}

/**
 * Host-side session. [HostSession.run] sends [Message.HostHello], waits for [Message.AppHello], then runs the
 * heartbeat and sends the requests from [outgoing] to the SDK until the connection ends.
 *
 * Closing the [Transport] is the caller's responsibility.
 *
 * @param outgoing Requests to send to the SDK while connected (layout capture, etc.). Read only after the handshake
 *   completes, and no longer read once the session ends. Closing the channel is the caller's responsibility, and
 *   closing it does not end the session
 */
class HostSession(
    transport: Transport,
    codec: MessageCodec,
    private val hostVersion: String,
    private val timings: SessionTimings = SessionTimings(),
    private val outgoing: ReceiveChannel<Message>? = null,
) {
    /** Signal that bytes arrived from the SDK. Conflated: only one is kept, not queued. */
    private val activity = Channel<Unit>(Channel.CONFLATED)
    private val io = MessageIO(transport, codec, onProgress = { activity.trySend(Unit) })

    /**
     * Runs until the connection ends and returns why it ended. Throws nothing except cancellation.
     *
     * @param onMessage Called for each event the SDK sends after connecting (network requests, etc.). It is called on
     *   the coroutine that reads heartbeat replies, so holding it long delays Pongs and can get the connection judged
     *   lost. Hand off what was received to a queue and return immediately. An exception thrown here ends the session
     *   with [SessionEnd.Failed]
     * @param onConnected Called once with the peer app's info when the handshake succeeds. Being the last parameter,
     *   a trailing lambda such as `run { app -> … }` binds to it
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
            else -> return@guarded SessionEnd.ProtocolError("Received ${message::class.simpleName} instead of AppHello")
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
                        Message.Unknown -> Unit // Ignore events from a newer SDK that this side does not know.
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
                    // Wait for the Pong. If bytes arrive meanwhile (a large event is being received), the peer is
                    // alive, so wait again. A late Pong for an earlier Ping also counts as arrival, so wait again.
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
                // Requests and Pings go out on the same stream, but FrameWriter serializes them frame by frame.
                outgoing?.let { channel -> for (request in channel) io.send(request) }
                awaitCancellation()
            },
        )
    }
}

/**
 * SDK-side session. [AppSession.run] waits for [Message.HostHello] and replies with [Message.AppHello], then answers
 * Pings with Pongs and sends the events from [outgoing] to the Host until the connection ends.
 *
 * Closing the [Transport] is the caller's responsibility.
 *
 * @param outgoing Events to send to the Host while connected. Read only after the handshake completes, and no longer
 *   read once the session ends. Closing the channel, as well as choosing its buffer size and overflow policy, is the
 *   caller's responsibility. Closing the channel does not end the session
 */
class AppSession(
    transport: Transport,
    codec: MessageCodec,
    private val appInfo: AppInfo,
    private val timings: SessionTimings = SessionTimings(),
    private val outgoing: ReceiveChannel<Message>? = null,
) {
    /** Signal that bytes were exchanged with the Host (both received and sent). Conflated: only one is kept. */
    private val activity = Channel<Unit>(Channel.CONFLATED)
    private val io = MessageIO(transport, codec, onProgress = { activity.trySend(Unit) }, onSendProgress = { activity.trySend(Unit) })

    /**
     * Runs until the connection ends and returns why it ended. Throws nothing except cancellation.
     *
     * @param onMessage Called for each request the Host sends after connecting (layout capture, etc.). The session
     *   answers Pings itself. It is called on the coroutine that reads the heartbeat, so holding it long delays Pongs.
     *   Hand off what was received and return immediately. An exception thrown here ends the session with
     *   [SessionEnd.Failed]
     * @param onConnected Called once when the handshake succeeds. Being the last parameter, a trailing lambda binds
     *   to it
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
            else -> return@guarded SessionEnd.ProtocolError("Received ${message::class.simpleName} instead of HostHello")
        }

        // Send AppHello even if the versions differ, so the Host can show both versions to the user.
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
                        Message.Unknown -> Unit // Ignore requests from a newer Host that this side does not know.
                        else -> onMessage(message)
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                SessionEnd.Closed
            },
            {
                // If idleTimeout passes without exchanging any byte with the Host, the Host is considered gone.
                while (true) {
                    withTimeoutOrNull(timings.idleTimeout) { activity.receive() } ?: return@race SessionEnd.HeartbeatTimeout
                }
                @Suppress("UNREACHABLE_CODE")
                SessionEnd.Closed
            },
            {
                // Events and Pongs go out on the same stream, but FrameWriter serializes them frame by frame.
                outgoing?.let { channel -> for (event in channel) io.send(event) }
                awaitCancellation()
            },
        )
    }
}

/** Box that distinguishes a `withTimeoutOrNull` timeout (null) from the end of the stream (null message). */
private class Received(val message: Message?)

/**
 * Combines framing and the codec to exchange whole messages.
 *
 * @param onProgress Called whenever bytes are received from the peer (see [FrameReader])
 * @param onSendProgress Called whenever a chunk of an outgoing frame drains out (see [FrameWriter])
 */
private class MessageIO(
    transport: Transport,
    private val codec: MessageCodec,
    onProgress: () -> Unit = {},
    onSendProgress: () -> Unit = {},
) {
    private val reader = FrameReader(transport.input, onProgress = onProgress)
    private val writer = FrameWriter(transport.output, onSendProgress)

    /** The next message, or `null` if the stream ends at a frame boundary. */
    suspend fun receive(): Message? {
        val frame = try {
            reader.read()
        } catch (e: FramingException) {
            throw ProtocolViolation(e.message ?: "Frame error")
        } ?: return null
        return try {
            codec.decode(frame)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw ProtocolViolation("Cannot decode message: ${e.message}")
        }
    }

    /** The next message, skipping [Message.Unknown]. */
    suspend fun receiveKnown(): Message? {
        while (true) {
            val message = receive() ?: return null
            if (message != Message.Unknown) return message
        }
    }

    suspend fun send(message: Message) {
        val bytes = codec.encode(message)
        // A message built by this side exceeding the limit is an internal error, not the peer leaving. Check before
        // writing so that it does not get mixed into the write-failure handling (PeerClosed) below.
        check(bytes.size <= Framing.MAX_FRAME_SIZE) {
            "Message to send exceeds the frame limit: ${bytes.size} bytes (limit ${Framing.MAX_FRAME_SIZE})"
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

/** Turns exceptions from the session body into a [SessionEnd]. Cancellation propagates as is. */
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

/** Returns the result of whichever block finishes first and cancels the rest. */
private suspend fun CoroutineScope.race(vararg blocks: suspend () -> SessionEnd): SessionEnd {
    val racers = blocks.map { block -> async { guarded { block() } } }
    val winner = select { racers.forEach { racer -> racer.onAwait { it } } }
    coroutineContext.cancelChildren()
    return winner
}
