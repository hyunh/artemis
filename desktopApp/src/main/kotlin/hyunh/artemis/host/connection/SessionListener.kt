package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.host.adb.Device

/**
 * 연결된 세션으로 SDK에 요청(레이아웃 캡처 등)을 보낸다.
 *
 * 세션 하나에만 묶인다. 그 세션이 끝난 뒤에는 보내지 않고 `false`를 돌려주므로, 끊긴 동안 만든 요청이 다음
 * 세션으로 넘어가지 않는다. 막히지 않으므로 어느 스레드에서 불러도 된다.
 */
fun interface RequestSender {
    /** 보낼 큐에 넣었으면 `true`. 세션이 끝났거나 큐가 가득 찼으면 `false`. */
    fun send(message: Message): Boolean

    companion object {
        /** 아무것도 보내지 못한다. */
        val None = RequestSender { false }
    }
}

/**
 * 연결된 세션에서 일어나는 일을 받는다. [onSessionStarted], [onMessage] 여러 번, [onSessionEnded] 순서로
 * 불린다. 핸드셰이크에 이르지 못한 시도에는 아무것도 불리지 않는다.
 *
 * heartbeat 응답을 읽는 코루틴에서도 불리므로, 구현은 받은 것을 큐에 넘기고 바로 돌아와야 한다. 예외를
 * 던지면 세션이 끝난다.
 */
interface SessionListener {
    /**
     * @param requests 이 세션으로 SDK에 요청을 보내는 통로. 세션이 끝나면 더는 보내지 않는다
     * @param userId 연결된 앱의 Android 사용자 ID. 같은 패키지라도 사용자 공간(듀얼 앱, 업무 프로필)이 다르면 다른 앱이다
     */
    fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int = 0) {}

    /** 앱이 보낸 이벤트(네트워크 요청, 레이아웃 캡처 등) 하나. */
    fun onMessage(message: Message) {}

    /** 세션이 끝났다. 취소(기기 변경, Host 종료)로 끝난 때에도 불린다. */
    fun onSessionEnded() {}

    /** 아무것도 하지 않는다. */
    object None : SessionListener

    companion object {
        /** [listeners]에 차례로 알린다. */
        fun of(vararg listeners: SessionListener): SessionListener = Composite(listeners.toList())
    }

    private class Composite(private val listeners: List<SessionListener>) : SessionListener {
        override fun onSessionStarted(device: Device, app: AppInfo, requests: RequestSender, userId: Int) =
            listeners.forEach { it.onSessionStarted(device, app, requests, userId) }

        override fun onMessage(message: Message) = listeners.forEach { it.onMessage(message) }

        override fun onSessionEnded() = listeners.forEach { it.onSessionEnded() }
    }
}
