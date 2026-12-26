package hyunh.artemis

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
            val theme by themes.theme.collectAsState()
            val dark = theme.isDark()
            // The title bar of macOS follows the theme picked in the Host rather than the OS. Other systems ignore this.
            LaunchedEffect(dark) {
                window.rootPane.putClientProperty("apple.awt.windowAppearance", if (dark) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua")
            }
            HostApp(controller, network, layout, databases, preferences, languages, themes)
        }
    }
}
