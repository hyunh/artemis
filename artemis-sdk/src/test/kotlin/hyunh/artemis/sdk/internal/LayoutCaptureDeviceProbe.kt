package hyunh.artemis.sdk.internal

import hyunh.artemis.core.Message
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.SocketName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * 연결된 기기의 앱에 레이아웃 캡처를 요청해 결과를 남긴다. 검증 명령(`check`)에서는 건너뛴다. 기기가 필요하기 때문이다.
 *
 * ```
 * ./gradlew :artemis-sdk:testDebugUnitTest --tests "*LayoutCaptureDeviceProbe" -Partemis.device=true
 * ```
 *
 * SDK를 붙인 앱을 화면에 띄우고 Host 앱은 끈 채로 돌린다(앱은 Host를 하나만 받는다). 캡처를 몇 번 요청해 Host에서 본
 * 왕복 시간, 창·노드 수, 참고 사항을 `build/layout-probe/summary.txt`에, 스크린샷을 같은 폴더에 남긴다. 앱 안의
 * 메인 스레드 점유 시간은 기기 로그(`adb logcat -s Artemis`)의 "레이아웃 캡처" 줄에 있다.
 */
class LayoutCaptureDeviceProbe {
    private val adb = findAdb()
    private var port: Int? = null

    @AfterTest
    fun tearDown() {
        port?.let { runCatching { adb("forward", "--remove", "tcp:$it") } }
    }

    /** 주 사용자(0)에서 SDK가 연 소켓. 듀얼 앱 등 다른 사용자 공간의 앱은 고르지 않는다. */
    private fun appSocket(): String = adb("shell", "cat", "/proc/net/unix").lineSequence()
        .mapNotNull { line -> line.trim().substringAfterLast(' ').takeIf { it.startsWith("@") }?.removePrefix("@") }
        .mapNotNull(SocketName::parse)
        .firstOrNull { it.userId == 0 }
        ?.value
        ?: error("기기의 주 사용자에서 SDK를 붙인 앱이 실행 중이 아니다")

    @Test
    fun `실기기에서 레이아웃을 캡처한다`() {
        assumeTrue(System.getProperty("artemis.device") == "true")
        val out = File(System.getProperty("artemis.device.out")).apply { deleteRecursively(); mkdirs() }
        val localPort = adb("forward", "tcp:0", "localabstract:${appSocket()}").trim().toInt().also { port = it }

        TestHost(localPort).use { host ->
            val requests = Channel<Message>(Channel.UNLIMITED)
            val received = Channel<Message>(Channel.UNLIMITED)
            val connected = CompletableDeferred<Unit>()
            host.startSession(onMessage = { received.send(it) }, outgoing = requests) { connected.complete(Unit) }
            host.run { connected.await() }

            val summary = StringBuilder()
            repeat(ROUNDS) { round ->
                val started = System.nanoTime()
                val reply = host.run(15.seconds) {
                    requests.send(Message.LayoutCaptureRequest(round.toLong()))
                    // 캡처 요청 전에 보낸 네트워크 이벤트 등은 건너뛴다.
                    var message = received.receive()
                    while (message !is Message.LayoutCapture && message !is Message.LayoutCaptureFailed) message = received.receive()
                    message
                }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                summary.appendLine("# 캡처 $round: 왕복 ${elapsedMs}ms")
                when (reply) {
                    is Message.LayoutCaptureFailed -> summary.appendLine("실패: ${reply.reason}")
                    is Message.LayoutCapture -> describe(reply, round, out, summary)
                    else -> Unit
                }
            }
            File(out, "summary.txt").writeText(summary.toString())
            println(summary)
        }
    }

    private fun describe(capture: Message.LayoutCapture, round: Int, out: File, summary: StringBuilder) {
        summary.appendLine("density=${capture.density}, 창 ${capture.windows.size}개")
        capture.notes.forEach { summary.appendLine("참고: $it") }
        capture.windows.forEachIndexed { index, window ->
            val views = window.nodes.count { it.kind == NodeKind.View }
            val compose = window.nodes.count { it.kind == NodeKind.Compose }
            val shot = window.screenshot
            summary.appendLine(
                "- ${window.title} ${window.bounds}: View $views, Compose $compose, " +
                    (shot?.let { "스크린샷 ${it.width}x${it.height} ${it.jpeg.size / 1024}KB scale=${it.scale}" } ?: "스크린샷 없음"),
            )
            if (round == 0) {
                shot?.let { File(out, "window-$index.jpg").writeBytes(it.jpeg) }
                File(out, "window-$index-nodes.txt").writeText(window.nodes.joinToString("\n"))
            }
        }
    }

    private fun adb(vararg args: String): String {
        val process = ProcessBuilder(adb, *args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) { "adb ${args.joinToString(" ")} 실패: $output" }
        return output
    }

    private companion object {
        const val ROUNDS = 10

        /** `ANDROID_HOME` 또는 저장소의 `local.properties`가 가리키는 SDK의 adb. 둘 다 없으면 PATH의 adb. */
        fun findAdb(): String {
            val sdk = System.getenv("ANDROID_HOME")
                ?: generateSequence(File("").absoluteFile) { it.parentFile }
                    .map { File(it, "local.properties") }
                    .firstOrNull { it.isFile }
                    ?.let { file -> Properties().apply { file.inputStream().use(::load) }.getProperty("sdk.dir") }
            return sdk?.let { File(it, "platform-tools/adb").path } ?: "adb"
        }
    }
}
