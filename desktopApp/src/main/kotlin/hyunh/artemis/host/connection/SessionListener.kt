package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Message
import hyunh.artemis.host.adb.Device

/**
 * 연결된 세션에서 일어나는 일을 받는다. [onSessionStarted], [onMessage] 여러 번, [onSessionEnded] 순서로
 * 불린다. 핸드셰이크에 이르지 못한 시도에는 아무것도 불리지 않는다.
 *
 * heartbeat 응답을 읽는 코루틴에서도 불리므로, 구현은 받은 것을 큐에 넘기고 바로 돌아와야 한다. 예외를
 * 던지면 세션이 끝난다.
 */
interface SessionListener {
    fun onSessionStarted(device: Device, app: AppInfo) {}

    /** 앱이 보낸 이벤트(네트워크 요청 등) 하나. */
    fun onMessage(message: Message) {}

    /** 세션이 끝났다. 취소(기기 변경, Host 종료)로 끝난 때에도 불린다. */
    fun onSessionEnded() {}

    /** 아무것도 하지 않는다. */
    object None : SessionListener
}
