package hyunh.artemis

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import hyunh.artemis.host.adb.AdbClient
import hyunh.artemis.host.adb.AdbLocator
import hyunh.artemis.host.adb.ProcessCommandRunner
import hyunh.artemis.host.connection.ConnectionController
import hyunh.artemis.host.connection.SessionListener
import hyunh.artemis.host.connection.TcpConnector
import hyunh.artemis.host.layout.AppRestarter
import hyunh.artemis.host.layout.LayoutStore
import hyunh.artemis.host.network.NetworkStore
import hyunh.artemis.host.storage.database.DatabaseStore
import hyunh.artemis.host.storage.database.FrameworkDatabasesProbe
import hyunh.artemis.host.storage.preferences.PreferencesStore
import hyunh.artemis.host.ui.AboutWindow
import hyunh.artemis.host.ui.HostApp
import hyunh.artemis.host.ui.LanguageSetting
import hyunh.artemis.host.ui.SettingStore
import hyunh.artemis.host.ui.ThemeSetting
import hyunh.artemis.host.ui.isDark
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

fun main() {
    // The name macOS shows in the menu bar and Dock. The installed app gets it from its bundle, but a run from the
    // build would show the main class name. Set before AWT starts, which reads it once.
    System.setProperty("apple.awt.application.name", "Artemis")
    val connector = TcpConnector()
    val locator = AdbLocator.system()
    val network = NetworkStore()
    val adb = AdbClient(locate = locator::locate, runner = ProcessCommandRunner())
    val layout = LayoutStore(restarter = AppRestarter(adb::restartApp))
    val databases = DatabaseStore(framework = FrameworkDatabasesProbe(adb)::probe)
    val preferences = PreferencesStore()
    val settings = SettingStore.system()
    val languages = LanguageSetting(settings)
    val themes = ThemeSetting(settings)
    val controller = ConnectionController(
        adb = adb,
        connector = connector,
        hostVersion = HOST_VERSION,
        listener = SessionListener.of(network, layout, databases, preferences),
    )
    // The connection loop swallows its own exceptions, but catch anything that slips out here so the Host does not die.
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            System.err.println("Artemis Host: unhandled error: $e")
        },
    )
    scope.launch { network.run() }
    // Run on the Default dispatcher so screenshots are decoded off the UI thread.
    scope.launch { layout.run() }
    scope.launch { databases.run() }
    scope.launch { preferences.run() }
    val connection = scope.launch { controller.run() }

    // Remove the adb forward we set up, both when the window closes and when the process ends on a signal.
    val shutDown = AtomicBoolean(false)
    val shutdown = {
        if (shutDown.compareAndSet(false, true)) {
            runBlocking { withTimeoutOrNull(3.seconds) { connection.cancelAndJoin() } }
            connector.close()
        }
    }
    Runtime.getRuntime().addShutdownHook(Thread { shutdown() })

    // The window icon on Windows and Linux; macOS shows the icon of the app bundle.
    val icon = object {}.javaClass.getResourceAsStream("/artemis.png")?.use { BitmapPainter(it.readBytes().decodeToImageBitmap()) }

    val onMac = System.getProperty("os.name").orEmpty().startsWith("Mac")

    // macOS's own About panel would show Java when run from the build, so the Host shows its own.
    val aboutOpen = mutableStateOf(false)
    if (onMac) {
        runCatching {
            val desktop = java.awt.Desktop.getDesktop()
            if (desktop.isSupported(java.awt.Desktop.Action.APP_ABOUT)) desktop.setAboutHandler { aboutOpen.value = true }
        }
    }

    application {
        Window(
            onCloseRequest = {
                shutdown()
                exitApplication()
            },
            title = "Artemis",
            icon = icon,
            state = rememberWindowState(width = 1440.dp, height = 860.dp),
        ) {
            // On macOS the Host draws under a transparent title bar, so the title bar takes the Host's colors and follows
            // its theme. The JDK has no way to set a window's light or dark appearance itself. The macOS title text is
            // hidden because it keeps the system's light color; the Host draws the title instead.
            if (onMac) {
                SideEffect {
                    window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
                    window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
                    window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
                }
            }
            HostApp(controller, network, layout, databases, preferences, languages, themes, titleBarHeight = if (onMac) MAC_TITLE_BAR else 0.dp)
        }
        if (aboutOpen.value) {
            val theme by themes.theme.collectAsState()
            AboutWindow(theme.isDark()) { aboutOpen.value = false }
        }
    }
}

/** Height of the macOS title bar, which the Host draws under. */
private val MAC_TITLE_BAR = 28.dp
