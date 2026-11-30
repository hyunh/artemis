package hyunh.artemis

import androidx.compose.material3.MaterialTheme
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
import hyunh.artemis.host.layout.LayoutStore
import hyunh.artemis.host.network.NetworkStore
import hyunh.artemis.host.ui.HostApp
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

/** 핸드셰이크에서 SDK에 알리는 Host 자신의 버전. */
const val HOST_VERSION = "0.1.0"

fun main() {
    val connector = TcpConnector()
    val locator = AdbLocator.system()
    val network = NetworkStore()
    val layout = LayoutStore()
    val controller = ConnectionController(
        adb = AdbClient(locate = locator::locate, runner = ProcessCommandRunner()),
        connector = connector,
        hostVersion = HOST_VERSION,
        listener = SessionListener.of(network, layout),
    )
    // 연결 루프는 스스로 예외를 삼키지만, 만에 하나 새어 나와도 Host가 죽지 않도록 여기서 받는다.
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            System.err.println("Artemis Host: 처리되지 않은 오류: $e")
        },
    )
    scope.launch { network.run() }
    // 스크린샷 해석을 UI 스레드 밖에서 하도록 Default 디스패처에서 돌린다.
    scope.launch { layout.run() }
    val connection = scope.launch { controller.run() }

    // 창을 닫을 때와 프로세스가 신호로 끝날 때 모두, 걸어 둔 adb forward를 지운다.
    val shutDown = AtomicBoolean(false)
    val shutdown = {
        if (shutDown.compareAndSet(false, true)) {
            runBlocking { withTimeoutOrNull(3.seconds) { connection.cancelAndJoin() } }
            connector.close()
        }
    }
    Runtime.getRuntime().addShutdownHook(Thread { shutdown() })

    application {
        Window(
            onCloseRequest = {
                shutdown()
                exitApplication()
            },
            title = "Artemis",
            state = rememberWindowState(width = 1200.dp, height = 760.dp),
        ) {
            MaterialTheme {
                HostApp(controller, network, layout)
            }
        }
    }
}
