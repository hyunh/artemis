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
 * Requests layout captures from the app on a connected device and records the results. Skipped by the verification
 * command (`check`), because it needs a device.
 *
 * ```
 * ./gradlew :artemis-sdk:testDebugUnitTest --tests "*LayoutCaptureDeviceProbe" -Partemis.device=true
 * ```
 *
 * Run it with an SDK-enabled app on screen and the Host app closed (the app accepts only one Host). It requests a few
 * captures and writes the round-trip time seen from the Host, window and node counts and notes to
 * `build/layout-probe/summary.txt`, and the screenshots to the same folder. The main thread time inside the app is in
 * the "Layout capture" lines of the device log (`adb logcat -s Artemis`).
 */
class LayoutCaptureDeviceProbe {
    private val adb = findAdb()
    private var port: Int? = null

    @AfterTest
    fun tearDown() {
        port?.let { runCatching { adb("forward", "--remove", "tcp:$it") } }
    }

    /** Socket opened by the SDK for the primary user (0). Apps in other user profiles, such as dual apps, are not picked. */
    private fun appSocket(): String = adb("shell", "cat", "/proc/net/unix").lineSequence()
        .mapNotNull { line -> line.trim().substringAfterLast(' ').takeIf { it.startsWith("@") }?.removePrefix("@") }
        .mapNotNull(SocketName::parse)
        .firstOrNull { it.userId == 0 }
        ?.value
        ?: error("no SDK-enabled app is running for the primary user on the device")

    @Test
    fun `captures the layout on a real device`() {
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
                    // Skip network events and the like sent before the capture request.
                    var message = received.receive()
                    while (message !is Message.LayoutCapture && message !is Message.LayoutCaptureFailed) message = received.receive()
                    message
                }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                summary.appendLine("# Capture $round: round trip ${elapsedMs}ms")
                when (reply) {
                    is Message.LayoutCaptureFailed -> summary.appendLine("Failed: ${reply.reason}")
                    is Message.LayoutCapture -> describe(reply, round, out, summary)
                    else -> Unit
                }
            }
            File(out, "summary.txt").writeText(summary.toString())
            println(summary)
        }
    }

    private fun describe(capture: Message.LayoutCapture, round: Int, out: File, summary: StringBuilder) {
        summary.appendLine("density=${capture.density}, ${capture.windows.size} windows")
        capture.notes.forEach { summary.appendLine("Note: $it") }
        capture.windows.forEachIndexed { index, window ->
            val views = window.nodes.count { it.kind == NodeKind.View }
            val compose = window.nodes.count { it.kind == NodeKind.Compose }
            val shot = window.screenshot
            summary.appendLine(
                "- ${window.title} ${window.bounds}: View $views, Compose $compose, " +
                    (shot?.let { "screenshot ${it.width}x${it.height} ${it.jpeg.size / 1024}KB scale=${it.scale}" } ?: "no screenshot"),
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
        check(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0) { "adb ${args.joinToString(" ")} failed: $output" }
        return output
    }

    private companion object {
        const val ROUNDS = 10

        /** adb of the SDK that `ANDROID_HOME` or the repository's `local.properties` points to. Without either, adb on PATH. */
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
