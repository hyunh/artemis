package hyunh.artemis.host.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import hyunh.artemis.HOST_VERSION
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
    themes: ThemeSetting,
    titleBarHeight: Dp = 0.dp,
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
    val theme by themes.theme.collectAsState()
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
        theme = theme,
        onThemeChange = themes::set,
        database = databaseState,
        databaseActions = databases,
        preferences = preferencesState,
        preferencesActions = preferences,
        titleBarHeight = titleBarHeight,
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
    theme: Theme = Theme.Light,
    onThemeChange: (Theme) -> Unit = {},
    titleBarHeight: Dp = 0.dp,
) {
    CompositionLocalProvider(LocalStrings provides language.strings) {
        HostTheme(theme.isDark()) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    if (titleBarHeight > 0.dp) TitleBar(titleBarHeight)
                    Box(Modifier.weight(1f)) {
                        HostLayout(
                            state, devices, target, entries, layout, captureTimeout, onSelectDevice, onClear, onCapture, initialFeature,
                            apps, targetApp, onSelectApp, onAutoRefreshChange, onLayoutVisible, onCompositionChange, onRestartApp,
                            language, onLanguageChange, theme, onThemeChange, database, databaseActions, preferences, preferencesActions,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The strip under a transparent title bar (macOS), in the Host's colors so the title bar follows its theme. The system
 * draws the window buttons over its left end and moves the window when it is dragged, so it holds nothing to click.
 */
@Composable
private fun TitleBar(height: Dp) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
            Text(
                "Artemis",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
    theme: Theme,
    onThemeChange: (Theme) -> Unit,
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
            Sidebar(feature, { feature = it }, language, onLanguageChange, theme, onThemeChange) {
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

/** The left menu: the app's name, then [connection], the feature list below it, and the theme and language at the bottom. */
@Composable
private fun Sidebar(
    selected: Feature,
    onSelect: (Feature) -> Unit,
    language: Language,
    onLanguageChange: (Language) -> Unit,
    theme: Theme,
    onThemeChange: (Theme) -> Unit,
    connection: @Composable () -> Unit,
) {
    val strings = LocalStrings.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxSize()) {
        // At least as tall as the panel, so the settings sit at the bottom; scrolls when the panel is shorter.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)) {
                Brand()
                connection()
                Text(
                    strings.features,
                    Modifier.padding(start = 18.dp, top = 18.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Feature.entries.forEach { feature -> FeatureItem(feature, feature == selected) { onSelect(feature) } }
                Spacer(Modifier.weight(1f))
                Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Picker(strings.theme(theme), Theme.entries, strings::theme, onThemeChange, HostIcons.Theme, strings.theme)
                    Picker(language.nativeName, Language.entries, { it.nativeName }, onLanguageChange, HostIcons.Language, strings.language)
                }
            }
        }
    }
}

/**
 * The Host's About window, opened from the application menu on macOS: its icon, name and full version. The system's
 * own panel would show Java when run from the build, and only the numeric part of the version when installed.
 */
@Composable
fun AboutWindow(dark: Boolean, onClose: () -> Unit) {
    DialogWindow(
        onCloseRequest = onClose,
        title = "",
        resizable = false,
        state = rememberDialogState(width = 280.dp, height = 230.dp),
    ) {
        // Like the main window: the title bar is transparent so it takes the theme's background.
        SideEffect {
            window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
            window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
            window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
        }
        HostTheme(dark) {
            Surface(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    rememberLogo()?.let { Image(it, null, Modifier.size(72.dp)) }
                    Spacer(Modifier.height(12.dp))
                    Text("Artemis", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(HOST_VERSION, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun rememberLogo(): BitmapPainter? = remember {
    object {}.javaClass.getResourceAsStream("/artemis.png")?.use {
        BitmapPainter(it.readBytes().decodeToImageBitmap(), filterQuality = FilterQuality.High)
    }
}

/** The icon, name and version of the Host. */
@Composable
private fun Brand() {
    val logo = rememberLogo()
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        logo?.let { Image(it, null, Modifier.size(28.dp)) }
        Column {
            Text("Artemis", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(
                HOST_VERSION,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val Feature.icon: ImageVector
    get() = when (this) {
        Feature.Network -> HostIcons.Network
        Feature.Layout -> HostIcons.Layout
        Feature.Database -> HostIcons.Database
        Feature.Preferences -> HostIcons.Preferences
    }

@Composable
private fun FeatureItem(feature: Feature, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 1.dp)
            .clip(CONTROL_SHAPE)
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(feature.icon, null, Modifier.size(18.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
        Text(
            LocalStrings.current.feature(feature),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) colors.onSecondaryContainer else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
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
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusIndicator(state)
            ConnectionGuide(state)
            DeviceSelector(devices, target, onSelectDevice)
            AppSelector(state, apps, targetApp, onSelectApp)
        }
    }
}

@Composable
private fun StatusIndicator(state: ConnectionState) {
    val color = when (state) {
        is ConnectionState.Connected -> hostColors.success
        is ConnectionState.Waiting -> hostColors.neutral
        is ConnectionState.Disconnected -> hostColors.danger
        is ConnectionState.Reconnecting -> hostColors.warning
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(16.dp).background(color.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
        }
        Text(LocalStrings.current.state(state), style = MaterialTheme.typography.titleSmall, color = color)
    }
}

/** A field name above its value in the left menu. */
@Composable
private fun Field(name: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

/** A value that opens a menu of [options] when clicked, with [name] for screen readers if there is an [icon]. */
@Composable
private fun <T> Picker(
    current: String,
    options: List<T>,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    icon: ImageVector? = null,
    name: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .height(CONTROL_HEIGHT)
                .clip(CONTROL_SHAPE)
                .background(colors.surface)
                .border(1.dp, colors.outlineVariant, CONTROL_SHAPE)
                .clickable(role = Role.DropdownList) { expanded = true }
                .padding(start = 10.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icon?.let { Icon(it, name, Modifier.size(16.dp), tint = colors.onSurfaceVariant) }
            Text(
                current,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(HostIcons.ChevronDown, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, shape = RoundedCornerShape(10.dp)) {
            options.forEach { option ->
                DropdownMenuItem(
                    modifier = Modifier.height(MENU_ITEM_HEIGHT),
                    text = { Text(label(option), style = MaterialTheme.typography.bodyMedium) },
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
            Picker(current, devices, strings::menuLabel, onSelect = { onSelectDevice(it.serial) })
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
    } else {
        ProblemBanner(message)
    }
}
