package hyunh.artemis.sdk.internal.layout

import android.content.Context
import android.os.Handler
import android.os.Looper
import hyunh.artemis.core.Message
import hyunh.artemis.sdk.internal.ArtemisLog
import hyunh.artemis.sdk.internal.artemisThread
import java.io.File
import java.io.IOException

/**
 * Whether the Composition tree is being recorded, as the Host asked.
 *
 * Recording is off by default and only the Host turns it on; app code cannot keep it on. While on, Compose keeps extra
 * records for every screen created from then on (a few hundred KB, slightly slower first composition of heavy screens),
 * whether or not a Host is connected, so it is turned off as soon as the session ends.
 */
internal interface CompositionRecorder {
    /** Whether captures read the Composition tree. */
    val recording: Boolean

    /**
     * Handles the Host's [Message.CompositionRecordingRequest] and returns the resulting state. [allowed] is `false`
     * when the app's settings turned layout capture off, in which case recording is not turned on. Never throws.
     */
    fun request(enabled: Boolean, onRestart: Boolean, allowed: Boolean): Message.CompositionRecordingState

    /** A Host connected (the handshake succeeded). */
    fun onHostConnected()

    /** The session ended. Screens created from now on are not recorded. */
    fun onSessionEnded()

    companion object {
        /** For environments without Compose (tests, etc.): never records. */
        val Unsupported = object : CompositionRecorder {
            override val recording = false

            override fun request(enabled: Boolean, onRestart: Boolean, allowed: Boolean) =
                Message.CompositionRecordingState(enabled = false, onRestart = false, reason = if (enabled) NO_COMPOSE else null)

            override fun onHostConnected() = Unit

            override fun onSessionEnded() = Unit
        }

        const val NO_COMPOSE = "The app has no Compose, so there is no Composition tree to record"
    }
}

/** Compose's recording switch. */
internal interface RecordingSwitch {
    /** Whether the app has Compose. */
    val available: Boolean

    /**
     * Turns recording on or off. Takes effect right away on the main thread, otherwise shortly after. Turning off only
     * undoes what [set] turned on, so recording another tool (Android Studio) turned on is left alone.
     */
    fun set(on: Boolean)
}

/**
 * The marker in the app's storage that turns recording on when the app starts, so a restarted app records its first
 * screen before the Host reconnects.
 */
internal interface RecordingMarker {
    fun exists(): Boolean

    /** @throws IOException */
    fun create()

    fun delete()
}

/**
 * [CompositionRecorder] of the app.
 *
 * - The Host turns recording on and off ([request]). It is also turned off when the session ends
 * - When the Host is about to restart the app, it asks for the marker as well ([RecordingMarker]). The marker stays
 *   until the Host turns recording off, and while it exists every app start records from the first screen
 *   ([startFromMarker])
 * - A start that recorded because of the marker turns it off again, and removes the marker, if no Host connects within
 *   [hostWaitMillis]. Otherwise a marker left behind by a Host that has since quit would keep the app recording
 * - Turning off only applies to screens created afterwards: Compose cannot stop recording a screen that already records
 *
 * @param schedule runs a task after a delay, off the main thread
 */
internal class CompositionRecording(
    private val switch: RecordingSwitch,
    private val marker: RecordingMarker,
    private val log: ArtemisLog,
    private val hostWaitMillis: Long = HOST_WAIT_MILLIS,
    private val schedule: (delayMillis: Long, task: () -> Unit) -> Unit = { delay, task -> scheduleOnThread(log, delay, task) },
) : CompositionRecorder {
    private val lock = Any()

    @Volatile override var recording = false
        private set

    private var hostConnected = false

    /** Called once when the app starts, on the main thread. Turns recording on if the marker is there. Never throws. */
    fun startFromMarker() {
        try {
            if (!marker.exists() || !switch.available) return
            synchronized(lock) {
                switch.set(true)
                recording = true
            }
            log.info("Recording the Composition tree from app start, as the Host asked before restarting the app")
            schedule(hostWaitMillis) {
                synchronized(lock) {
                    if (hostConnected) return@synchronized
                    log.info("No Host connected within ${hostWaitMillis / 1000}s. Stopped recording the Composition tree")
                    turnOff()
                    deleteMarker()
                }
            }
        } catch (t: Throwable) {
            runCatching { log.warn("Failed to start recording the Composition tree", t) }
        }
    }

    override fun request(enabled: Boolean, onRestart: Boolean, allowed: Boolean): Message.CompositionRecordingState = try {
        synchronized(lock) {
            when {
                !enabled -> {
                    turnOff()
                    deleteMarker()
                    state(reason = null)
                }
                !switch.available -> state(CompositionRecorder.NO_COMPOSE)
                !allowed -> {
                    turnOff()
                    state(LayoutRequests.DISABLED)
                }
                else -> {
                    if (!recording) log.info("Recording the Composition tree of screens created from now on")
                    switch.set(true)
                    recording = true
                    val reason = if (onRestart) {
                        try {
                            marker.create()
                            null
                        } catch (e: Exception) {
                            log.warn("Failed to write the marker that records the Composition tree at app start", e)
                            "Could not write the marker file that keeps recording on across the restart: ${e.message.orEmpty()}".trimEnd(' ', ':')
                        }
                    } else {
                        null
                    }
                    state(reason)
                }
            }
        }
    } catch (t: Throwable) {
        runCatching { log.warn("Failed to change Composition tree recording", t) }
        Message.CompositionRecordingState(recording, onRestart = false, reason = "Could not change the recording setting: ${t::class.java.simpleName}")
    }

    override fun onHostConnected() {
        synchronized(lock) { hostConnected = true }
    }

    override fun onSessionEnded() {
        try {
            synchronized(lock) { turnOff() }
        } catch (t: Throwable) {
            runCatching { log.warn("Failed to stop recording the Composition tree", t) }
        }
    }

    private fun turnOff() {
        if (!recording) return
        switch.set(false)
        recording = false
    }

    private fun deleteMarker() {
        runCatching { marker.delete() }.onFailure { log.warn("Failed to remove the Composition tree marker", it) }
    }

    private fun state(reason: String?) =
        Message.CompositionRecordingState(recording, onRestart = runCatching { marker.exists() }.getOrDefault(false), reason = reason)

    companion object {
        /**
         * How long a start that recorded because of the marker waits for a Host. Once the app is unfrozen, the Host
         * reconnects within about 4 seconds; this leaves room on top.
         */
        const val HOST_WAIT_MILLIS = 10_000L

        private fun scheduleOnThread(log: ArtemisLog, delayMillis: Long, task: () -> Unit) {
            artemisThread("artemis-recording", log) {
                Thread.sleep(delayMillis)
                task()
            }.start()
        }
    }
}

/** Compose's switch, flipped on the main thread. */
internal class ComposeRecordingSwitch : RecordingSwitch {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Whether this switch turned recording on. Main thread only. */
    private var owned = false

    override val available: Boolean get() = ComposeSupport.available

    override fun set(on: Boolean) {
        val apply = Runnable {
            if (on && !ComposeInspection.enabled) {
                ComposeInspection.enabled = true
                owned = true
            } else if (!on && owned) {
                ComposeInspection.enabled = false
                owned = false
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) apply.run() else main.post(apply)
    }
}

/** The marker as a file in the app's no-backup storage. */
internal class FileRecordingMarker(context: Context) : RecordingMarker {
    private val file by lazy { File(context.noBackupFilesDir, "artemis-composition-recording") }

    override fun exists(): Boolean = file.exists()

    override fun create() {
        if (!file.exists() && !file.createNewFile() && !file.exists()) throw IOException("could not create ${file.name}")
    }

    override fun delete() {
        file.delete()
    }
}
