package hyunh.artemis.sdk.internal.storage.preferences

import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceValue
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.storage.preferences.PreferencesContent
import hyunh.artemis.host.storage.preferences.StoredValue
import hyunh.artemis.host.storage.preferences.contentOf
import hyunh.artemis.sdk.internal.TestHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Reads the key-value stores of the app on a connected device the way the Host does, and records the results. Skipped
 * by the verification command (`check`), because it needs a device.
 *
 * ```
 * ./gradlew :artemis-sdk:testDebugUnitTest --tests "*PreferencesDeviceProbe" -Partemis.device=true
 * ```
 *
 * Run it with the sample app on screen, its sample files written, and the Host app closed (the app accepts only one
 * Host). Turn on the sample app's continuous counting to read while the app writes. It:
 *
 * - reads the list and every store once, interpreting DataStore files with the Host's code, and times each round trip
 * - reads the counters store again and again, checking that the `apply()` counter is never behind the `commit()` one
 *   (the file alone would lag behind values stored with `apply()`) and that no counter goes backwards
 * - compares the hashes of the app's files (other than the counters, which the app keeps writing) before and after
 *
 * The results go to `build/layout-probe/preferences-summary.txt`.
 */
class PreferencesDeviceProbe {
    private val adb = findAdb()
    private var port: Int? = null

    @AfterTest
    fun tearDown() {
        port?.let { runCatching { adb("forward", "--remove", "tcp:$it") } }
    }

    private fun appSocket(): SocketName = adb("shell", "cat", "/proc/net/unix").lineSequence()
        .mapNotNull { line -> line.trim().substringAfterLast(' ').takeIf { it.startsWith("@") }?.removePrefix("@") }
        .mapNotNull(SocketName::parse)
        .firstOrNull { it.userId == 0 }
        ?: error("no SDK-enabled app is running for the primary user on the device")

    /** SHA-256 of every file in the app's DataStore and SharedPreferences folders, by path. */
    private fun hashes(packageName: String): Map<String, String> = adb(
        "shell", "run-as", packageName, "sh", "-c",
        "'cd /data/data/$packageName && find files/datastore shared_prefs -type f -exec sha256sum {} +'",
    ).lines().filter { it.isNotBlank() }.associate { line -> line.substringAfter("  ").trim() to line.substringBefore(' ') }

    @Test
    fun `reads the key-value stores on a real device`() {
        assumeTrue(System.getProperty("artemis.device") == "true")
        val out = File(System.getProperty("artemis.device.out")).apply { mkdirs() }
        val summary = StringBuilder()
        val socket = appSocket()
        val before = hashes(socket.packageName)

        val localPort = adb("forward", "tcp:0", "localabstract:${socket.value}").trim().toInt().also { port = it }
        val requests = Channel<Message>(Channel.UNLIMITED)
        val received = Channel<Message>(Channel.UNLIMITED)
        TestHost(localPort).use { host ->
            val connected = CompletableDeferred<Unit>()
            host.startSession(onMessage = { received.send(it) }, outgoing = requests) { connected.complete(Unit) }
            host.run { connected.await() }
            var nextId = 1L

            /** Sends [build] with a new id and waits for its reply, returning it with the round trip in milliseconds. */
            fun ask(build: (Long) -> PreferencesMessage): Pair<PreferencesMessage, Long> {
                val id = nextId++
                val started = System.nanoTime()
                val reply = host.run(15.seconds) {
                    requests.send(build(id))
                    var message = received.receive()
                    while (!(message is PreferencesMessage && message.requestId == id)) message = received.receive()
                    message as PreferencesMessage
                }
                return reply to (System.nanoTime() - started) / 1_000_000
            }

            val (list, listMs) = ask { PreferencesMessage.ListRequest(it) }
            val files = (list as PreferencesMessage.FileList).files
            summary.appendLine("# List: ${files.size} stores in ${listMs}ms")
            for (file in files) {
                val (reply, ms) = ask { PreferencesMessage.FileRequest(it, file.kind, file.name) }
                val described = when (reply) {
                    is PreferencesMessage.DataStoreFile -> describe(contentOf(reply))
                    is PreferencesMessage.SharedPreferencesFile -> describe(contentOf(reply))
                    is PreferencesMessage.Failed -> "FAILED: ${reply.reason}"
                    else -> "unexpected $reply"
                }
                summary.appendLine("- ${file.kind} ${file.name} (${file.sizeBytes} B): ${ms}ms, $described")
            }

            // Read the counters while the app may be writing them.
            val counters = files.filter { it.name == "counters" || it.name == "counters.preferences_pb" }
            var lastApply = -1
            var lastDataStore = -1
            var reads = 0
            val times = mutableListOf<Long>()
            repeat(COUNTER_ROUNDS) {
                for (file in counters) {
                    val (reply, ms) = ask { PreferencesMessage.FileRequest(it, file.kind, file.name) }
                    times += ms
                    reads++
                    when (reply) {
                        is PreferencesMessage.SharedPreferencesFile -> {
                            val values = reply.entries.associate { it.key to (it.value as SharedPreferenceValue.IntValue).value }
                            val apply = values["apply_counter"] ?: 0
                            val commit = values["commit_counter"] ?: 0
                            assertTrue(apply == commit || apply == commit + 1, "apply() $apply and commit() $commit")
                            assertTrue(apply >= lastApply, "apply() counter went back from $lastApply to $apply")
                            lastApply = apply
                        }
                        is PreferencesMessage.DataStoreFile -> {
                            val entries = (contentOf(reply) as PreferencesContent.Entries).entries
                            val value = (entries.singleOrNull()?.value as? StoredValue.IntValue)?.value ?: 0
                            assertTrue(value >= lastDataStore, "DataStore counter went back from $lastDataStore to $value")
                            lastDataStore = value
                        }
                        else -> error("counters: $reply")
                    }
                }
            }
            times.sort()
            summary.appendLine(
                "# Counters: $reads reads, last apply() $lastApply, last DataStore $lastDataStore, " +
                    "round trip p50 ${times.getOrNull(times.size / 2)}ms, max ${times.lastOrNull()}ms",
            )
        }

        val after = hashes(socket.packageName)
        val stable = { path: String -> "counters" !in path }
        val changed = (before.keys + after.keys).filter(stable).filter { before[it] != after[it] }
        summary.appendLine("# Files: ${before.size} before, ${after.size} after, changed apart from the counters: $changed")
        File(out, "preferences-summary.txt").writeText(summary.toString())
        println(summary)
        assertEquals(emptyList(), changed)
    }

    private fun describe(content: PreferencesContent): String = when (content) {
        is PreferencesContent.Entries -> "${content.entries.size} of ${content.totalEntries} entries; first " +
            content.entries.take(3).joinToString { "${it.key}=${it.value.toString().take(60)}" } +
            content.entries.filter { (it.value as? StoredValue.Text)?.originalBytes != null }
                .joinToString(prefix = "; cut: ") { "${it.key} (${(it.value as StoredValue.Text).originalBytes} B)" }
        is PreferencesContent.ProtoFields -> "${content.rows.size} fields: " +
            content.rows.joinToString { "${it.path}=${it.readings.first()}".take(50) }
        is PreferencesContent.TooLarge -> "too large (${content.sizeBytes} B)"
        is PreferencesContent.Unreadable -> "unreadable (${content.sizeBytes} B)"
    }

    private fun adb(vararg args: String): String {
        val process = ProcessBuilder(adb, *args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) { "adb ${args.joinToString(" ")} failed: $output" }
        return output
    }

    private companion object {
        const val COUNTER_ROUNDS = 100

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
