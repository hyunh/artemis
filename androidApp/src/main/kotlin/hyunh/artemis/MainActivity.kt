package hyunh.artemis

import android.app.ActivityManager
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import hyunh.artemis.layout.LayoutSection
import hyunh.artemis.network.NetworkSection
import hyunh.artemis.sdk.Artemis

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                SampleApp(
                    appInfo = AppInfo.current(),
                    onTerminateProcess = ::terminateProcess,
                )
            }
        }
    }

    /**
     * 앱의 모든 프로세스를 종료한다. 태스크를 먼저 정리해 최근 앱 목록에서 복원되지 않게 하고,
     * 다시 띄우는 것은 사용자가 런처에서 한다. 앱이 꺼진 상태와 재실행 후 재연결을 Host에서
     * 확인하기 위한 것이다.
     *
     * 보조 프로세스까지 끄는 이유: 남겨 두면 앱이 일부 살아 있는 상태가 되어, 그 프로세스가 관측
     * 대상이었을 경우 Host가 앱이 꺼진 것을 볼 수 없다. 자기 프로세스는 마지막에 끈다.
     */
    private fun terminateProcess() {
        finishAndRemoveTask()
        val myPid = Process.myPid()
        val myUid = Process.myUid()
        getSystemService(ActivityManager::class.java)?.runningAppProcesses
            ?.filter { it.pid != myPid && it.uid == myUid }
            ?.forEach { Process.killProcess(it.pid) }
        Process.killProcess(myPid)
    }
}

/** Host에 표시되는 앱 정보와 사람이 대조할 값. 빌드 시점 값이라 SDK가 기기에서 읽은 값과 출처가 다르다. */
data class AppInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Int,
    val artemisIncluded: Boolean,
) {
    companion object {
        fun current() = AppInfo(
            packageName = BuildConfig.APPLICATION_ID,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            // 빌드 타입으로 추정하지 않고, 실제로 탑재된 아티팩트에 묻는다. debug에는 SDK, release에는
            // no-op이 들어가므로 release APK에서 SDK가 빠졌는지를 기기에서 바로 확인할 수 있다.
            artemisIncluded = Artemis.isEnabled,
        )
    }
}

@Composable
fun SampleApp(appInfo: AppInfo, onTerminateProcess: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Artemis sample app", style = MaterialTheme.typography.headlineSmall)

        Section("App info") {
            InfoRow("Package", appInfo.packageName)
            InfoRow("Version name", appInfo.versionName)
            InfoRow("Version code", appInfo.versionCode.toString())
            InfoRow("Artemis SDK", if (appInfo.artemisIncluded) "included" else "not included")
            InfoRow("SDK version", artemisSdkVersion ?: "—")
        }

        HorizontalDivider()

        Section("Process") {
            Text(
                "Kills every process of this app. Relaunch from the launcher to check reconnection.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = onTerminateProcess) { Text("Terminate process") }
        }

        HorizontalDivider()

        Section("Secondary process") {
            SecondaryProcessCheck()
        }

        HorizontalDivider()

        Section("Network") {
            NetworkSection()
        }

        HorizontalDivider()

        Section("Layout") {
            LayoutSection()
        }
    }
}

@Composable
private fun SecondaryProcessCheck() {
    val context = LocalContext.current.applicationContext
    var result by remember { mutableStateOf<SecondaryProcessResult?>(null) }
    val client = remember(context) { SecondaryProcessClient(context) { result = it } }
    DisposableEffect(client) {
        onDispose { client.close() }
    }

    Text(
        "Pings a service running in the \":secondary\" process.",
        style = MaterialTheme.typography.bodySmall,
    )
    Button(onClick = client::ping) { Text("Ping secondary process") }
    InfoRow("Main pid", Process.myPid().toString())
    InfoRow(
        "Secondary",
        when (val r = result) {
            null -> "not checked"
            SecondaryProcessResult.Waiting -> "waiting…"
            is SecondaryProcessResult.Replied -> "replied, pid ${r.pid}"
            is SecondaryProcessResult.Failed -> "failed: ${r.reason}"
        },
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}

@Preview
@Composable
fun SampleAppPreview() {
    MaterialTheme {
        SampleApp(
            appInfo = AppInfo(
                packageName = "hyunh.artemis",
                versionName = "1.0",
                versionCode = 1,
                artemisIncluded = true,
            ),
            onTerminateProcess = {},
        )
    }
}
