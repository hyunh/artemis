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
import hyunh.artemis.storage.StorageSection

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
     * Kills all of the app's processes. The task is removed first so it is not restored from the recents list, and
     * relaunching is left to the user via the launcher. This is for checking, on the Host, the app-stopped state and
     * reconnection after a relaunch.
     *
     * Why the secondary process is killed too: leaving it would keep the app partly alive, and if that process was the
     * observed one, the Host could not see the app stop. This process is killed last.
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

/**
 * Values a person compares with the app info shown on the Host. They are build-time values, from a different source
 * than what the SDK reads on the device.
 */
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
            // Ask the artifact actually bundled instead of guessing from the build type. debug contains the SDK and
            // release the no-op, so the device directly shows whether the SDK was left out of the release APK.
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

        HorizontalDivider()

        Section("Storage") {
            StorageSection()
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
