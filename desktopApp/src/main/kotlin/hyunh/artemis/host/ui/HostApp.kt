package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import hyunh.artemis.core.AppInfo
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.ConnectionController
import hyunh.artemis.host.connection.ConnectionState

@Composable
fun HostApp(controller: ConnectionController) {
    val state by controller.state.collectAsState()
    val devices by controller.devices.collectAsState()
    val target by controller.target.collectAsState()
    HostScreen(state, devices, target, onSelectDevice = controller::select)
}

/**
 * 연결 상태와 기기·앱 정보는 상단 막대에 늘 보인다. 이후 기능 화면은 그 아래 본문 자리에 들어간다.
 */
@Composable
fun HostScreen(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    onSelectDevice: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        StatusBar(state, devices, target, onSelectDevice)
        HorizontalDivider()
        StatusDetail(state, Modifier.fillMaxSize().padding(32.dp))
    }
}

@Composable
private fun StatusBar(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    onSelectDevice: (String) -> Unit,
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            StatusIndicator(state)
            DeviceSelector(devices, target, onSelectDevice)
            AppSummary(state)
        }
    }
}

@Composable
private fun StatusIndicator(state: ConnectionState) {
    val color = when (state) {
        is ConnectionState.Connected -> Color(0xFF2E7D32)
        is ConnectionState.Waiting -> Color(0xFF9E9E9E)
        is ConnectionState.Disconnected -> Color(0xFFC62828)
        is ConnectionState.Reconnecting -> Color(0xFFEF8F00)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(state.label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DeviceSelector(devices: List<Device>, target: Device?, onSelectDevice: (String) -> Unit) {
    val current = target?.displayName ?: if (devices.isNotEmpty()) "기기 선택" else "기기 없음"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("기기", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        if (showsDevicePicker(devices)) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { expanded = true }) { Text("$current ▾") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    devices.forEach { device ->
                        DropdownMenuItem(
                            text = { Text(device.menuLabel) },
                            onClick = {
                                expanded = false
                                onSelectDevice(device.serial)
                            },
                        )
                    }
                }
            }
        } else {
            Text(current)
        }
    }
}

@Composable
private fun AppSummary(state: ConnectionState) {
    val app = state.app
    val dimmed = state !is ConnectionState.Connected
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("앱", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            text = app?.let { "${it.packageName} · ${it.versionText} · SDK ${it.sdkVersion}" } ?: "—",
            color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        )
    }
}

@Composable
private fun StatusDetail(state: ConnectionState, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            is ConnectionState.Connected -> {
                Text("앱과 연결되었습니다.", style = MaterialTheme.typography.titleLarge)
                AppDetails(state.app, state.device)
            }
            else -> {
                val message = state.problem?.toMessage()
                if (message == null) {
                    Text("기기를 찾고 있습니다…", style = MaterialTheme.typography.titleLarge)
                } else {
                    Text(message.cause, style = MaterialTheme.typography.titleLarge)
                    Text(message.action, style = MaterialTheme.typography.bodyLarge)
                }
                state.app?.let { app ->
                    Spacer(Modifier.height(12.dp))
                    Text("마지막으로 연결된 앱", style = MaterialTheme.typography.titleSmall)
                    AppDetails(app, device = null)
                }
            }
        }
    }
}

@Composable
private fun AppDetails(app: AppInfo, device: Device?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DetailRow("패키지명", app.packageName)
        DetailRow("앱 버전", app.versionText)
        DetailRow("SDK 버전", app.sdkVersion)
        device?.let { DetailRow("기기", it.displayName) }
    }
}

@Composable
private fun DetailRow(name: String, value: String) {
    Row {
        Text(name, Modifier.width(96.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}
