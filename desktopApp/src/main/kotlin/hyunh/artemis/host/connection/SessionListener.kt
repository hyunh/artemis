package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.host.adb.Device

/**
 * Sends requests (layout capture, etc.) to the SDK over a connected session.
 *
 * Bound to a single session. After that session ends it sends nothing and returns `false`, so a request made while
 * disconnected does not carry over to the next session. It never blocks, so it may be called from any thread.
 */
fun interface RequestSender {
    /** `true` if the message was queued for sending; `false` if the session has ended or the queue is full. */
    fun send(message: Message): Boolean

    companion object {
        /** Sends nothing. */
        val None = RequestSender { false }
    }
}

/**
 * Receives what happens on a connected session. Called in the order [onSessionStarted], [onMessage] any number of
 * times, then [onSessionEnded]. Nothing is called for an attempt that never reaches the handshake.
 *
 * It is also called from the coroutine that reads heartbeat replies, so implementations must hand what they receive
 * to a queue and return right away. Throwing an exception ends the session.
 */
interface SessionListener {
    /**
     * @param requests channel for sending requests to the SDK over this session. Sends nothing once the session ends
     * @param userId Android user ID of the connected app. The same package in a different user space (dual app, work
     *   profile) is a different app
     */
    fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int = 0) {}

    /** One event sent by the app (network request, layout capture, etc.). */
    fun onMessage(message: Message) {}

    /** The session has ended. Also called when it ended by cancellation (device change, Host shutdown). */
    fun onSessionEnded() {}

    /** Does nothing. */
    object None : SessionListener

    companion object {
        /** Notifies [listeners] in order. */
        fun of(vararg listeners: SessionListener): SessionListener = Composite(listeners.toList())
    }

    private class Composite(private val listeners: List<SessionListener>) : SessionListener {
        override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) =
            listeners.forEach { it.onSessionStarted(device, app, requests, userId) }

        override fun onMessage(message: Message) = listeners.forEach { it.onMessage(message) }

        override fun onSessionEnded() = listeners.forEach { it.onSessionEnded() }
    }
}
