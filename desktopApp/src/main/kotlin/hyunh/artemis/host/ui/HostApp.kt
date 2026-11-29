package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.ConnectionController
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.NetworkStore

@Composable
fun HostApp(controller: ConnectionController, network: NetworkStore) {
    val state by controller.state.collectAsState()
    val devices by controller.devices.collectAsState()
    val target by controller.target.collectAsState()
    val entries by network.entries.collectAsState()
    HostScreen(state, devices, target, entries, onSelectDevice = controller::select, onClear = network::clear)
}

/**
 * 연결 상태와 기기·앱 정보는 상단 막대에 늘 보인다. 본문은 한 번 연결되기 전에는 연결 안내, 그 뒤에는
 * 네트워크 화면이다.
 */
@Composable
fun HostScreen(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    entries: List<NetworkEntry>,
    onSelectDevice: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        StatusBar(state, devices, target, onSelectDevice)
        HorizontalDivider()
        if (showsNetworkScreen(state, entries.isNotEmpty())) {
            ProblemBanner(state)
            NetworkScreen(entries, onClear, Modifier.fillMaxSize())
        } else {
            StatusDetail(state, Modifier.fillMaxSize().padding(32.dp))
        }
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
        val message = state.problem?.toMessage()
        if (message == null) {
            Text("기기를 찾고 있습니다…", style = MaterialTheme.typography.titleLarge)
        } else {
            Text(message.cause, style = MaterialTheme.typography.titleLarge)
            Text(message.action, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** 연결되지 않은 동안 네트워크 화면 위에 원인과 다음 조치를 알리는 띠. */
@Composable
private fun ProblemBanner(state: ConnectionState) {
    if (state is ConnectionState.Connected) return
    val message = state.problem?.toMessage()
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            message?.let { "${it.cause} ${it.action}" } ?: "기기를 찾고 있습니다…",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}
