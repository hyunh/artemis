package hyunh.artemis

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException

/** Result of checking the secondary process. */
sealed interface SecondaryProcessResult {
    data object Waiting : SecondaryProcessResult
    data class Replied(val pid: Int) : SecondaryProcessResult
    data class Failed(val reason: String) : SecondaryProcessResult
}

/**
 * Binds to [SecondaryProcessService], sends a ping and passes the reply to [onResult].
 * The callback is called on the main thread.
 */
class SecondaryProcessClient(
    private val context: Context,
    private val onResult: (SecondaryProcessResult) -> Unit,
) : ServiceConnection {
    private val replies = Messenger(
        Handler(Looper.getMainLooper()) { message ->
            if (message.what == SecondaryProcessService.MSG_PONG) {
                onResult(SecondaryProcessResult.Replied(pid = message.arg1))
            }
            true
        },
    )
    private var service: Messenger? = null
    private var bound = false

    /** Binds first if not bound, and sends a ping as soon as it is connected. */
    fun ping() {
        onResult(SecondaryProcessResult.Waiting)
        if (!bound) {
            bound = context.bindService(
                Intent(context, SecondaryProcessService::class.java),
                this,
                Context.BIND_AUTO_CREATE,
            )
            if (!bound) onResult(SecondaryProcessResult.Failed("bindService returned false"))
            return
        }
        sendPing()
    }

    fun close() {
        if (bound) {
            context.unbindService(this)
            bound = false
        }
        service = null
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        service = Messenger(binder)
        sendPing()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        service = null
        onResult(SecondaryProcessResult.Failed("secondary process disconnected"))
    }

    private fun sendPing() {
        val target = service ?: return
        val message = Message.obtain(null, SecondaryProcessService.MSG_PING).apply { replyTo = replies }
        try {
            target.send(message)
        } catch (e: RemoteException) {
            onResult(SecondaryProcessResult.Failed(e.toString()))
        }
    }
}
