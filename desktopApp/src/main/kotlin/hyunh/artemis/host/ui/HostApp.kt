package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import hyunh.artemis.host.storage.database.DatabaseActions
import hyunh.artemis.host.storage.database.DatabaseState
import hyunh.artemis.host.storage.database.DatabaseStore
import hyunh.artemis.host.storage.preferences.PreferencesActions
import hyunh.artemis.host.storage.preferences.PreferencesState
import hyunh.artemis.host.storage.preferences.PreferencesStore
import kotlin.time.Duration

@Composable
fun HostApp(
    controller: ConnectionController,
    network: NetworkStore,
    layout: LayoutStore,
    databases: DatabaseStore,
    preferences: PreferencesStore,
    languages: LanguageSetting,
) {
    val state by controller.state.collectAsState()
    val devices by controller.devices.collectAsState()
    val target by controller.target.collectAsState()
    val apps by controller.apps.collectAsState()
    val targetApp by controller.targetApp.collectAsState()
    val entries by network.entries.collectAsState()
    val layoutState by layout.state.collectAsState()
    val databaseState by databases.state.collectAsState()
    val preferencesState by preferences.state.collectAsState()
    val language by languages.language.collectAsState()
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
        language = language,
        onLanguageChange = languages::set,
        database = databaseState,
        databaseActions = databases,
        preferences = preferencesState,
        preferencesActions = preferences,
    )
}

/** The feature areas the main body switches between. */
enum class Feature {
    Network,
    Layout,
    Database,
    Preferences,
}

/**
 * The left menu holds the connection state, why it is not connected and what to do, the device/app info and the
 * feature list, so they are always visible whichever feature is shown. The selected feature fills the rest: its main
 * screen in the middle and the details of what is selected on the right.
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
    language: Language = Language.DEFAULT,
    onLanguageChange: (Language) -> Unit = {},
    database: DatabaseState = DatabaseState(),
    databaseActions: DatabaseActions = DatabaseActions.None,
    preferences: PreferencesState = PreferencesState(),
    preferencesActions: PreferencesActions = PreferencesActions.None,
) {
    CompositionLocalProvider(LocalStrings provides language.strings) {
        HostLayout(
            state, devices, target, entries, layout, captureTimeout, onSelectDevice, onClear, onCapture, initialFeature,
            apps, targetApp, onSelectApp, onAutoRefreshChange, onLayoutVisible, onCompositionChange, onRestartApp,
            language, onLanguageChange, database, databaseActions, preferences, preferencesActions,
        )
    }
}

@Composable
private fun HostLayout(
    state: ConnectionState,
    devices: List<Device>,
    target: Device?,
    entries: List<NetworkEntry>,
    layout: LayoutState,
    captureTimeout: Duration,
    onSelectDevice: (String) -> Unit,
    onClear: () -> Unit,
    onCapture: () -> Unit,
    initialFeature: Feature,
    apps: List<SocketName>,
    targetApp: SocketName?,
    onSelectApp: (SocketName) -> Unit,
    onAutoRefreshChange: (Boolean) -> Unit,
    onLayoutVisible: (Boolean) -> Unit,
    onCompositionChange: (Boolean) -> Unit,
    onRestartApp: () -> Unit,
    language: Language,
    onLanguageChange: (Language) -> Unit,
    database: DatabaseState,
    databaseActions: DatabaseActions,
    preferences: PreferencesState,
    preferencesActions: PreferencesActions,
) {
    var feature by remember { mutableStateOf(initialFeature) }
    val panes = remember { PaneWidths() }
    // Auto-refresh runs only while the layout screen is showing. A storage screen reads when it first shows.
    LaunchedEffect(feature) {
        onLayoutVisible(feature == Feature.Layout)
        databaseActions.setVisible(feature == Feature.Database)
        preferencesActions.setVisible(feature == Feature.Preferences)
    }
    SplitRow(
        side = PanelSide.Start,
        width = { panes.sidebar },
        onWidthChange = { panes.sidebar = it },
        limits = SIDEBAR_LIMITS,
        panel = {
            Sidebar(feature, { feature = it }, language, onLanguageChange) {
                ConnectionInfo(state, devices, target, onSelectDevice, apps, targetApp, onSelectApp)
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        when (feature) {
            Feature.Network -> NetworkScreen(entries, onClear, Modifier.fillMaxSize(), panes)
            Feature.Layout -> LayoutScreen(
                layout, captureTimeout, onCapture, Modifier.fillMaxSize(),
                onAutoRefreshChange, onCompositionChange, onRestartApp, panes,
            )
            Feature.Database -> DatabaseScreen(database, databaseActions, panes, Modifier.fillMaxSize())
            Feature.Preferences -> PreferencesScreen(preferences, preferencesActions, panes, Modifier.fillMaxSize())
        }
    }
}

/** The left menu: [connection] on top, the feature list below it, and the language at the bottom. */
@Composable
private fun Sidebar(
    selected: Feature,
    onSelect: (Feature) -> Unit,
    language: Language,
    onLanguageChange: (Language) -> Unit,
    connection: @Composable () -> Unit,
) {
    val strings = LocalStrings.current
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxSize()) {
        // At least as tall as the panel, so the language sits at the bottom; scrolls when the panel is shorter.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)) {
                connection()
                HorizontalDivider()
                Text(
                    strings.features,
                    Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Feature.entries.forEach { feature -> FeatureItem(feature, feature == selected) { onSelect(feature) } }
                Spacer(Modifier.weight(1f))
                HorizontalDivider()
                Column(Modifier.padding(16.dp)) {
                    Field(strings.language) {
                        Picker(language.nativeName, Language.entries, { it.nativeName }, onLanguageChange)
                    }
                }
            }
        }
    }
}

@Composable
private fun FeatureItem(feature: Feature, selected: Boolean, onClick: () -> Unit) {
    Text(
        LocalStrings.current.feature(feature),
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
        ConnectionGuide(state)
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
        Text(LocalStrings.current.state(state), fontWeight = FontWeight.SemiBold)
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
    val strings = LocalStrings.current
    val current = target?.let(strings::deviceName) ?: if (devices.isNotEmpty()) strings.selectDevice else strings.noDevice
    Field(strings.device) {
        if (showsDevicePicker(devices)) {
            Picker(current, devices, strings::menuLabel) { onSelectDevice(it.serial) }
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
    val strings = LocalStrings.current
    Field(strings.app) {
        val info = if (showsAppPicker(apps)) {
            Picker(targetApp?.let(strings::app) ?: strings.selectApp, apps, strings::app, onSelectApp)
            app?.takeIf { it.packageName == targetApp?.packageName }
        } else {
            Text(app?.packageName ?: "—", color = dimColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            app
        }
        info?.let {
            Text(
                "${strings.versionText(it)} · SDK ${it.sdkVersion}",
                color = dimColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * While not connected, why and what to do, right under the connection state. Shown the same way for every feature, so
 * the features need not show it themselves.
 */
@Composable
private fun ConnectionGuide(state: ConnectionState) {
    if (state is ConnectionState.Connected) return
    val strings = LocalStrings.current
    val message = state.problem?.let(strings::problem)
    if (message == null) {
        Text(strings.searchingForDevices, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    message.cause,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(message.action, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}
