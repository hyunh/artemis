package hyunh.artemis.sdk.internal

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.SocketName
import hyunh.artemis.proto.ProtobufMessageCodec
import hyunh.artemis.sdk.Artemis
import hyunh.artemis.sdk.internal.layout.AndroidLayoutCapturer
import hyunh.artemis.sdk.internal.layout.AndroidScreenWatcher
import hyunh.artemis.sdk.internal.layout.ComposeRecordingSwitch
import hyunh.artemis.sdk.internal.layout.CompositionRecording
import hyunh.artemis.sdk.internal.layout.FileRecordingMarker
import hyunh.artemis.sdk.internal.storage.database.AndroidDatabaseReader
import hyunh.artemis.sdk.internal.storage.preferences.androidPreferencesReader

/**
 * Provider that starts the SDK when the app starts. Not a class the user's app uses directly.
 *
 * The framework calls [onCreate] on the main thread before `Application.onCreate()`.
 * To avoid slowing app startup, this only starts the SDK thread; reading app info and binding the socket happen
 * on that thread.
 */
public class ArtemisInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        runSafely(AndroidLog, "Starting Artemis") {
            val context = checkNotNull(context).let { it.applicationContext ?: it }
            // Before the first screen is created, so a restart the Host asked for records from the first screen.
            val recording = CompositionRecording(ComposeRecordingSwitch(), FileRecordingMarker(context), AndroidLog)
                .also { it.startFromMarker() }
            ArtemisServer(
                // The Host connects with `adb forward tcp:0 localabstract:<name>`. The name differs per user profile.
                binder = LocalSocketBinder(SocketName.forUid(context.packageName, Process.myUid()).value),
                appInfo = { readAppInfo(context) },
                codec = ProtobufMessageCodec,
                log = AndroidLog,
                collector = Artemis.collector,
                layout = AndroidLayoutCapturer(AndroidLog, context.packageName, recording),
                settings = Artemis.settings,
                watcher = AndroidScreenWatcher(),
                recorder = recording,
                databases = AndroidDatabaseReader.create(context),
                preferences = androidPreferencesReader(context),
            ).start()
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}

/** Info about this app as installed on the device. Read from PackageManager, not from the build configuration. */
internal fun readAppInfo(context: Context): AppInfo {
    val packageName = context.packageName
    @Suppress("DEPRECATION") // The overload taking a flags object is API 33+.
    val info = context.packageManager.getPackageInfo(packageName, 0)
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        info.versionCode.toLong()
    }
    return AppInfo(
        packageName = packageName,
        versionName = info.versionName.orEmpty(),
        versionCode = versionCode,
        sdkVersion = Artemis.VERSION,
        features = SdkFeature.allWireNames,
    )
}

/** logcat output. Every call is wrapped so a logging failure does not spread to the app. */
internal object AndroidLog : ArtemisLog {
    private const val TAG = "Artemis"

    override fun info(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    override fun warn(message: String, error: Throwable?) {
        runCatching { Log.w(TAG, message, error) }
    }
}
