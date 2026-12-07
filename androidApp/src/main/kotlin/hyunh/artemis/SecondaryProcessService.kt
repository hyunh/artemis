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
 * A service running in a process other than the main one (`:secondary`).
 *
 * When an app runs in several processes, Artemis observes only one of them. Processes not being observed must also
 * work normally, so the main screen confirms that this process is alive by having this service answer a ping with
 * its own pid.
 */
class SecondaryProcessService : Service() {
    private val messenger = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            if (message.what == MSG_PING) {
                val reply = Message.obtain(null, MSG_PONG, Process.myPid(), 0)
                try {
                    message.replyTo?.send(reply)
                } catch (_: RemoteException) {
                    // The requesting process is already gone. There is no one to answer, so drop it.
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
