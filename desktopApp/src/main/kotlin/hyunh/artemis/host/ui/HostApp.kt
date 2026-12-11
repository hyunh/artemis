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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
 * The left menu holds the connection state, the device/app info and the feature list, so they are always visible. The
 * selected feature fills the rest: its main screen in the middle and the details of what is selected on the right.
 * Until the first connection, the network feature shows connection guidance instead.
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
    val panes = remember { PaneWidths() }
    // Auto-refresh runs only while the layout screen is showing.
    LaunchedEffect(feature) { onLayoutVisible(feature == Feature.Layout) }
    SplitRow(
        side = PanelSide.Start,
        width = { panes.sidebar },
        onWidthChange = { panes.sidebar = it },
        limits = SIDEBAR_LIMITS,
        panel = {
            Sidebar(feature, { feature = it }) {
                ConnectionInfo(state, devices, target, onSelectDevice, apps, targetApp, onSelectApp)
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize()) {
            when (feature) {
                Feature.Network -> if (showsNetworkScreen(state, entries.isNotEmpty())) {
                    ProblemBanner(state)
                    NetworkScreen(entries, onClear, Modifier.fillMaxSize(), panes)
                } else {
                    StatusDetail(state, Modifier.fillMaxSize().padding(32.dp))
                }
                Feature.Layout -> {
                    ProblemBanner(state)
                    LayoutScreen(
                        layout, captureTimeout, onCapture, Modifier.fillMaxSize(),
                        onAutoRefreshChange, onCompositionChange, onRestartApp, panes,
                    )
                }
            }
        }
    }
}

/** The left menu: [connection] on top and the feature list below it. */
@Composable
private fun Sidebar(selected: Feature, onSelect: (Feature) -> Unit, connection: @Composable () -> Unit) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            connection()
            HorizontalDivider()
            Text(
                "기능",
                Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Feature.entries.forEach { feature -> FeatureItem(feature, feature == selected) { onSelect(feature) } }
        }
    }
}

@Composable
private fun FeatureItem(feature: Feature, selected: Boolean, onClick: () -> Unit) {
    Text(
        feature.label,
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
    )
}

/** The connection state, and the device and app it is about. Each is a menu when there is something to choose from. */
@Composable
private fun ConnectionInfo(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    onSelectDevice: (String) -> Unit,
    apps: List<SocketName>,
    targetApp: SocketName?,
    onSelectApp: (SocketName) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusIndicator(state)
        DeviceSelector(devices, target, onSelectDevice)
        AppSelector(state, apps, targetApp, onSelectApp)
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

/** A field name above its value in the left menu. */
@Composable
private fun Field(name: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** A value that opens a menu of [options] when clicked. */
@Composable
private fun <T> Picker(current: String, options: List<T>, label: (T) -> String, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { expanded = true }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                current,
                Modifier.weight(1f),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("▾", color = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun DeviceSelector(devices: List<Device>, target: Device?, onSelectDevice: (String) -> Unit) {
    val current = target?.displayName ?: if (devices.isNotEmpty()) "기기 선택" else "기기 없음"
    Field("기기") {
        if (showsDevicePicker(devices)) {
            Picker(current, devices, { it.menuLabel }) { onSelectDevice(it.serial) }
        } else {
            Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The target app and its info. If the device has apps embedding the SDK, one can be picked from a list. The list shows
 * the package name and user ID read from the socket name. The version is only known after connecting, so the version of
 * the connected or last connected app is shown below it.
 */
@Composable
private fun AppSelector(state: ConnectionState, apps: List<SocketName>, targetApp: SocketName?, onSelectApp: (SocketName) -> Unit) {
    val app = state.app
    val dimmed = state !is ConnectionState.Connected
    val dimColor = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
    Field("앱") {
        val info = if (showsAppPicker(apps)) {
            Picker(targetApp?.label ?: "앱 선택", apps, { it.label }, onSelectApp)
            app?.takeIf { it.packageName == targetApp?.packageName }
        } else {
            Text(app?.packageName ?: "—", color = dimColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            app
        }
        info?.let {
            Text(
                "${it.versionText} · SDK ${it.sdkVersion}",
                color = dimColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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

/** A banner above the feature screen telling the cause and next step while not connected. */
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
