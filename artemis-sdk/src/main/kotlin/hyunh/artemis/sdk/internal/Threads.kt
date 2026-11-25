package hyunh.artemis.sdk.internal

/** SDK 내부 로그. 테스트에서 Android 프레임워크 없이 바꿔 끼울 수 있게 인터페이스로 둔다. */
internal interface ArtemisLog {
    fun info(message: String)

    fun warn(message: String, error: Throwable? = null)
}

/**
 * SDK 전용 스레드를 만든다 (시작은 호출한 쪽이 한다).
 *
 * 본문의 모든 예외를 여기서 삼킨다. 스레드에서 빠져나간 예외는 앱의 기본 uncaught 핸들러로 가서
 * 앱을 죽이기 때문이다. 앱 전역 핸들러를 바꾸지 않고, 이 스레드에만 핸들러를 따로 건다.
 * 데몬 스레드라 프로세스 종료를 막지 않는다.
 */
internal fun artemisThread(name: String, log: ArtemisLog, body: () -> Unit): Thread =
    Thread({
        try {
            body()
        } catch (t: Throwable) {
            runCatching { log.warn("$name 스레드가 예외로 끝났다", t) }
        }
    }, name).apply {
        isDaemon = true
        uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> }
    }

/** [block]의 예외를 삼키고 기록만 한다. 앱이 직접 호출하는 SDK 진입 지점을 감쌀 때 쓴다. */
internal inline fun runSafely(log: ArtemisLog, what: String, block: () -> Unit) {
    try {
        block()
    } catch (t: Throwable) {
        runCatching { log.warn("$what 실패. Artemis를 비활성화한다", t) }
    }
}
