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
import hyunh.artemis.core.SocketName
import hyunh.artemis.proto.ProtobufMessageCodec
import hyunh.artemis.sdk.Artemis
import hyunh.artemis.sdk.internal.layout.AndroidLayoutCapturer

/**
 * 앱 시작 시 SDK를 띄우는 provider. 사용자 앱이 직접 쓰는 클래스가 아니다.
 *
 * 프레임워크가 메인 스레드에서 `Application.onCreate()`보다 먼저 [onCreate]를 부른다.
 * 앱 시작을 늦추지 않도록 여기서는 SDK 스레드를 띄우는 것만 하고, 앱 정보 조회와 소켓 바인드는
 * 그 스레드에서 한다.
 */
class ArtemisInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        runSafely(AndroidLog, "Artemis 시작") {
            val context = checkNotNull(context).let { it.applicationContext ?: it }
            ArtemisServer(
                // Host가 `adb forward tcp:0 localabstract:<이름>`으로 접속한다. 사용자 공간마다 이름이 다르다.
                binder = LocalSocketBinder(SocketName.forUid(context.packageName, Process.myUid()).value),
                appInfo = { readAppInfo(context) },
                codec = ProtobufMessageCodec,
                log = AndroidLog,
                collector = Artemis.collector,
                layout = AndroidLayoutCapturer(AndroidLog, context.packageName),
                settings = Artemis.settings,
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

/** 기기에 설치된 이 앱의 정보. 빌드 설정이 아니라 PackageManager에서 읽는다. */
internal fun readAppInfo(context: Context): AppInfo {
    val packageName = context.packageName
    @Suppress("DEPRECATION") // 플래그 객체를 받는 오버로드는 API 33부터다.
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
    )
}

/** logcat 출력. 로그 실패가 앱으로 번지지 않게 모든 호출을 감싼다. */
internal object AndroidLog : ArtemisLog {
    private const val TAG = "Artemis"

    override fun info(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    override fun warn(message: String, error: Throwable?) {
        runCatching { Log.w(TAG, message, error) }
    }
}
