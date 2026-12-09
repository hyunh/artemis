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
 *
 * With `-Partemis.device.composition=true` it reads the Composition tree too, the way the Host does: it turns recording
 * on with the restart marker, restarts the app (`am force-stop`, then the launcher activity), reconnects, turns
 * recording on again and captures. The Composable nodes go to `window-N-composables.txt`. At the end it turns recording
 * off, which removes the marker.
 *
 * `-Partemis.device.tap="Compose only,Lazy list"` then taps, in turn, the element whose text starts with each label
 * (found in the semantics of a capture, scrolling down when it is off screen) before capturing. Screens opened this way
 * are created after recording was turned on, so they are recorded.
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

    private class Connection(val host: TestHost, val requests: Channel<Message>, val received: Channel<Message>) {
        /** The next message of type [T], skipping network events and the like. */
        inline fun <reified T : Message> next(): T = host.run(15.seconds) {
            var message = received.receive()
            while (message !is T) message = received.receive()
            message
        }

        fun send(message: Message) = host.run { requests.send(message) }
    }

    private fun connect(): Connection {
        port?.let { runCatching { adb("forward", "--remove", "tcp:$it") } }
        val localPort = adb("forward", "tcp:0", "localabstract:${appSocket()}").trim().toInt().also { port = it }
        val host = TestHost(localPort)
        val requests = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        val connected = CompletableDeferred<Unit>()
        host.startSession(onMessage = { received.send(it) }, outgoing = requests) { connected.complete(Unit) }
        host.run { connected.await() }
        return Connection(host, requests, received)
    }

    /** Restarts the app as the Host does, and waits until its SDK listens again. */
    private fun restartApp(packageName: String) {
        adb("shell", "am", "force-stop", "--user", "0", packageName)
        val gone = System.nanoTime() + 10.seconds.inWholeNanoseconds
        while (runCatching { appSocket() }.isSuccess) {
            check(System.nanoTime() < gone) { "the app did not stop" }
            Thread.sleep(50)
        }
        // An implicit intent skips a force-stopped app, so the launcher activity is resolved first and started by name.
        val component = adb(
            "shell", "cmd", "package", "resolve-activity", "--brief", "--user", "0",
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", packageName,
        ).lines().last { '/' in it }.trim()
        adb("shell", "am", "start", "--user", "0", "-n", component)
        val deadline = System.nanoTime() + 10.seconds.inWholeNanoseconds
        while (runCatching { appSocket() }.isFailure) {
            check(System.nanoTime() < deadline) { "the app did not come back" }
            Thread.sleep(100)
        }
    }

    @Test
    fun `captures the layout on a real device`() {
        assumeTrue(System.getProperty("artemis.device") == "true")
        val out = File(System.getProperty("artemis.device.out")).apply { deleteRecursively(); mkdirs() }
        val summary = StringBuilder()
        val composition = System.getProperty("artemis.device.composition") == "true"
        if (composition) {
            val packageName = SocketName.parse(appSocket())!!.packageName
            val first = connect()
            first.send(Message.CompositionRecordingRequest(enabled = true, onRestart = true))
            summary.appendLine("Recording before restart: ${first.next<Message.CompositionRecordingState>()}")
            first.host.close()
            val restartStarted = System.nanoTime()
            restartApp(packageName)
            summary.appendLine("Restarted and listening after ${(System.nanoTime() - restartStarted) / 1_000_000}ms")
        }

        val connection = connect()
        connection.host.use { host ->
            val requests = connection.requests
            val received = connection.received
            if (composition) {
                connection.send(Message.CompositionRecordingRequest(enabled = true))
                summary.appendLine("Recording after restart: ${connection.next<Message.CompositionRecordingState>()}")
            }
            System.getProperty("artemis.device.tap").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { label ->
                tap(connection, label)
                summary.appendLine("Tapped \"$label\"")
            }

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
            if (composition) {
                connection.send(Message.CompositionRecordingRequest(enabled = false))
                summary.appendLine("Recording at the end: ${connection.next<Message.CompositionRecordingState>()}")
            }
            File(out, "summary.txt").writeText(summary.toString())
            println(summary)
        }
    }

    private fun describe(capture: Message.LayoutCapture, round: Int, out: File, summary: StringBuilder) {
        val bytes = hyunh.artemis.proto.ProtobufMessageCodec.encode(capture).size
        val screenshots = capture.windows.sumOf { it.screenshot?.jpeg?.size ?: 0 }
        summary.appendLine(
            "density=${capture.density}, ${capture.windows.size} windows, composition ${capture.composition}, " +
                "message ${bytes / 1024}KB (${(bytes - screenshots) / 1024}KB without screenshots)",
        )
        capture.notes.forEach { summary.appendLine("Note: $it") }
        capture.windows.forEachIndexed { index, window ->
            val views = window.nodes.count { it.kind == NodeKind.View }
            val compose = window.nodes.count { it.kind == NodeKind.Compose }
            val shot = window.screenshot
            summary.appendLine(
                "- ${window.title} ${window.bounds}: View $views, Compose $compose, " +
                    (shot?.let { "screenshot ${it.width}x${it.height} ${it.jpeg.size / 1024}KB scale=${it.scale}" } ?: "no screenshot") +
                    ", Composable ${window.composables.size} (app ${window.composables.count { it.composable?.library == false }})",
            )
            if (round == 0) {
                shot?.let { File(out, "window-$index.jpg").writeBytes(it.jpeg) }
                File(out, "window-$index-nodes.txt").writeText(window.nodes.joinToString("\n"))
                File(out, "window-$index-composables.txt").writeText(composableTree(window))
            }
        }
    }

    /** Taps the element whose text starts with [label], scrolling down until it is on screen. */
    private fun tap(connection: Connection, label: String) {
        repeat(8) { attempt ->
            connection.send(Message.LayoutCaptureRequest(TAP_REQUEST_ID + attempt))
            val capture = connection.next<Message.LayoutCapture>()
            val screen = capture.windows.maxOf { it.bounds.bottom }
            val node = capture.windows.flatMap { it.nodes }.lastOrNull { node ->
                node.semantics?.text.orEmpty().any { it.startsWith(label) }
            }
            if (node != null && (node.bounds.top + node.bounds.bottom) / 2 in 200 until screen - 200) {
                adb("shell", "input", "tap", "${(node.bounds.left + node.bounds.right) / 2}", "${(node.bounds.top + node.bounds.bottom) / 2}")
                Thread.sleep(2_000)
                return
            }
            adb("shell", "input", "swipe", "720", "${screen * 3 / 4}", "720", "${screen / 4}", "300")
            Thread.sleep(800)
        }
        error("no element with text \"$label\" on screen")
    }

    /** The Composable nodes indented by depth: name, call site, library flag, bounds, linked semantics node. */
    private fun composableTree(window: hyunh.artemis.core.WindowCapture): String {
        val depth = HashMap<Int, Int>()
        return window.composables.joinToString("\n") { node ->
            val level = (depth[node.parentId]?.plus(1) ?: 0).also { depth[node.id] = it }
            val attributes = node.composable
            "  ".repeat(level) + "${node.name} ${attributes?.file}:${attributes?.line}" +
                (if (attributes?.library == true) " [lib]" else "") + " ${node.bounds}" +
                (attributes?.semanticsNodeId?.takeIf { it != 0 }?.let { " → semantics $it" } ?: "") + " key=${node.key}"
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

        /** Request ids of the captures used to find what to tap, apart from the measured ones. */
        const val TAP_REQUEST_ID = 1_000L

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
