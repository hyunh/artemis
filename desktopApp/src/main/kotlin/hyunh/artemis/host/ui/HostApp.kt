package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.LaunchedEffect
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
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.connection.ConnectionController
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.LayoutStore
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.NetworkStore
import kotlin.time.Duration

@Composable
fun HostApp(controller: ConnectionController, network: NetworkStore, layout: LayoutStore) {
    val state by controller.state.collectAsState()
    val devices by controller.devices.collectAsState()
    val target by controller.target.collectAsState()
    val apps by controller.apps.collectAsState()
    val targetApp by controller.targetApp.collectAsState()
    val entries by network.entries.collectAsState()
    val layoutState by layout.state.collectAsState()
    HostScreen(
        state = state,
        devices = devices,
        target = target,
        apps = apps,
        targetApp = targetApp,
        entries = entries,
        layout = layoutState,
        captureTimeout = layout.timeout,
        onSelectDevice = controller::select,
        onSelectApp = controller::selectApp,
        onClear = network::clear,
        onCapture = layout::capture,
        onAutoRefreshChange = layout::setAutoRefresh,
        onLayoutVisible = layout::setVisible,
        onCompositionChange = layout::setComposition,
        onRestartApp = layout::restartApp,
    )
}

/** The feature areas the main body switches between. */
enum class Feature(val label: String) {
    Network("네트워크"),
    Layout("레이아웃"),
}

/**
 * The connection state and device/app info are always visible in the top bar. Tabs below it choose the feature area.
 * Until the first connection, the network screen shows connection guidance instead.
 */
@Composable
fun HostScreen(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    entries: List<NetworkEntry>,
    layout: LayoutState,
    captureTimeout: Duration,
    onSelectDevice: (String) -> Unit,
    onClear: () -> Unit,
    onCapture: () -> Unit,
    initialFeature: Feature = Feature.Network,
    apps: List<SocketName> = emptyList(),
    targetApp: SocketName? = null,
    onSelectApp: (SocketName) -> Unit = {},
    onAutoRefreshChange: (Boolean) -> Unit = {},
    onLayoutVisible: (Boolean) -> Unit = {},
    onCompositionChange: (Boolean) -> Unit = {},
    onRestartApp: () -> Unit = {},
) {
    var feature by remember { mutableStateOf(initialFeature) }
    // Auto-refresh runs only while the layout screen is showing.
    LaunchedEffect(feature) { onLayoutVisible(feature == Feature.Layout) }
    Column(Modifier.fillMaxSize()) {
        StatusBar(state, devices, target, onSelectDevice, apps, targetApp, onSelectApp)
        HorizontalDivider()
        FeatureTabs(feature, onSelect = { feature = it })
        HorizontalDivider()
        when (feature) {
            Feature.Network -> if (showsNetworkScreen(state, entries.isNotEmpty())) {
                ProblemBanner(state)
                NetworkScreen(entries, onClear, Modifier.fillMaxSize())
            } else {
                StatusDetail(state, Modifier.fillMaxSize().padding(32.dp))
            }
            Feature.Layout -> {
                ProblemBanner(state)
                LayoutScreen(layout, captureTimeout, onCapture, Modifier.fillMaxSize(), onAutoRefreshChange, onCompositionChange, onRestartApp)
            }
        }
    }
}

@Composable
private fun FeatureTabs(selected: Feature, onSelect: (Feature) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Feature.entries.forEach { feature ->
            val active = feature == selected
            Column(
                Modifier.clickable { onSelect(feature) }.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    feature.label,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier.width(32.dp).height(2.dp)
                        .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun StatusBar(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    onSelectDevice: (String) -> Unit,
    apps: List<SocketName>,
    targetApp: SocketName?,
    onSelectApp: (SocketName) -> Unit,
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            StatusIndicator(state)
            DeviceSelector(devices, target, onSelectDevice)
            AppSelector(state, apps, targetApp, onSelectApp)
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

/**
 * The target app and its info. If the device has apps embedding the SDK, one can be picked from a list. The list shows
 * the package name and user ID read from the socket name. The version is only known after connecting, so the version of
 * the connected or last connected app is appended.
 */
@Composable
private fun AppSelector(state: ConnectionState, apps: List<SocketName>, targetApp: SocketName?, onSelectApp: (SocketName) -> Unit) {
    val app = state.app
    val dimmed = state !is ConnectionState.Connected
    val dimColor = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("앱", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        if (showsAppPicker(apps)) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { expanded = true }) { Text("${targetApp?.label ?: "앱 선택"} ▾") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    apps.forEach { candidate ->
                        DropdownMenuItem(
                            text = { Text(candidate.label) },
                            onClick = {
                                expanded = false
                                onSelectApp(candidate)
                            },
                        )
                    }
                }
            }
            app?.takeIf { it.packageName == targetApp?.packageName }?.let {
                Text("${it.versionText} · SDK ${it.sdkVersion}", color = dimColor)
            }
        } else {
            Text(
                text = app?.let { "${it.packageName} · ${it.versionText} · SDK ${it.sdkVersion}" } ?: "—",
                color = dimColor,
            )
        }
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

/** A banner above the network screen telling the cause and next step while not connected. */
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
