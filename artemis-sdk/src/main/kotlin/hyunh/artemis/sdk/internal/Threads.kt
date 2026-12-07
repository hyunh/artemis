package hyunh.artemis.sdk.internal

/** SDK internal log. An interface so tests can swap it in without the Android framework. */
internal interface ArtemisLog {
    fun info(message: String)

    fun warn(message: String, error: Throwable? = null)
}

/**
 * Creates an SDK-only thread (the caller starts it).
 *
 * Every exception from the body is swallowed here, because an exception escaping a thread goes to the app's default
 * uncaught handler and kills the app. The app-wide handler is left alone; a separate handler is set on this thread only.
 * It is a daemon thread, so it does not keep the process from exiting.
 */
internal fun artemisThread(name: String, log: ArtemisLog, body: () -> Unit): Thread =
    Thread({
        try {
            body()
        } catch (t: Throwable) {
            runCatching { log.warn("$name thread ended with an exception", t) }
        }
    }, name).apply {
        isDaemon = true
        uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> }
    }

/** Swallows and only logs exceptions from [block]. Used to wrap SDK entry points the app calls directly. */
internal inline fun runSafely(log: ArtemisLog, what: String, block: () -> Unit) {
    try {
        block()
    } catch (t: Throwable) {
        runCatching { log.warn("$what failed. Disabling Artemis", t) }
    }
}
