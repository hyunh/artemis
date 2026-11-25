package hyunh.artemis

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException

/**
 * 메인과 다른 프로세스(`:secondary`)에서 도는 서비스.
 *
 * 앱이 여러 프로세스로 동작할 때 Artemis는 그중 하나만 관측한다. 관측 대상이 아닌 프로세스도
 * 정상 동작해야 하므로, 이 서비스가 ping에 자기 pid로 답하는 것으로 그 프로세스가 살아 있음을
 * 메인 화면에서 확인한다.
 */
class SecondaryProcessService : Service() {
    private val messenger = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            if (message.what == MSG_PING) {
                val reply = Message.obtain(null, MSG_PONG, Process.myPid(), 0)
                try {
                    message.replyTo?.send(reply)
                } catch (_: RemoteException) {
                    // 요청한 쪽 프로세스가 이미 사라졌다. 답할 상대가 없으므로 버린다.
                }
            }
            true
        },
    )

    override fun onBind(intent: Intent): IBinder = messenger.binder

    companion object {
        const val MSG_PING = 1
        const val MSG_PONG = 2
    }
}
