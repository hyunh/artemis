package hyunh.artemis.sdk.internal.storage.database

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.Message
import hyunh.artemis.core.SocketName
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.host.adb.AdbClient
import hyunh.artemis.host.adb.ProcessCommandRunner
import hyunh.artemis.host.storage.StorageSource
import hyunh.artemis.host.storage.database.FrameworkDatabasesProbe
import hyunh.artemis.sdk.internal.TestHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Checks on a connected device that reading the sample app's databases picks the right SQLite and never harms them,
 * with the app writing at the same time. Skipped by the verification command (`check`), because it needs a device.
 *
 * ```
 * ./gradlew :artemis-sdk:testDebugUnitTest --tests "*DatabaseDeviceProbe" -Partemis.device=true \
 *     -Partemis.device.database=T1,T2
 * ```
 *
 * Install the sample app's debug build first and close the Host (the app accepts one Host). The probe clears the app's
 * data, drives its database scenarios through `StorageCommandActivity`, and asks for databases the way the Host does,
 * including `dumpsys dbinfo` before each round. It writes what it saw to `build/layout-probe/database-summary.txt`
 * and fails at the first sign of damage: a writer error, a half-applied transaction, a failed integrity check, a file
 * renamed as corrupt, or a file that changed when it should not have.
 */
class DatabaseDeviceProbe {
    private val adbPath = findAdb()
    private val summary = StringBuilder()
    private var port: Int? = null
    private var host: TestHost? = null
    private var received = Channel<Message>(Channel.UNLIMITED)
    private var outgoing = Channel<Message>(Channel.UNLIMITED)
    private var nextId = 1L
    private val probe = FrameworkDatabasesProbe(AdbClient(locate = { Path.of(adbPath) }, runner = ProcessCommandRunner()))
    private val serial by lazy { adb("get-serialno").trim() }

    @Volatile
    private var waking = true
    private val waker = Thread {
        while (waking) {
            runCatching { adb("shell", "input", "keyevent", "KEYCODE_WAKEUP") }
            Thread.sleep(10_000)
        }
    }.apply { isDaemon = true }

    @AfterTest
    fun tearDown() {
        waking = false
        disconnect()
        val out = File(System.getProperty("artemis.device.out")).apply { mkdirs() }
        File(out, "database-summary.txt").writeText(summary.toString())
    }

    @Test
    fun `reads the sample app's databases on a real device without harming them`() {
        assumeTrue(System.getProperty("artemis.device") == "true")
        val selected = System.getProperty("artemis.device.database").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        fun runs(name: String) = selected.isEmpty() || name in selected
        waker.start()
        note("# Device ${adb("shell", "getprop", "ro.product.model").trim()}, API ${adb("shell", "getprop", "ro.build.version.sdk").trim()}")
        if (runs("T1")) t1()
        if (runs("T2")) t2()
        if (runs("T3")) t3()
        if (runs("T4")) t4()
        if (runs("T5")) t5()
        if (runs("T6")) t6()
        if (runs("T7")) t7()
        if (runs("T8")) t8()
        if (runs("T9")) t9()
        if (runs("T13")) t13()
        if (runs("SINGLE")) single()
    }

    /** Room with the framework's SQLite, written without pause, read over and over. */
    private fun t1() {
        note("\n## T1 framework database, written while read")
        fresh()
        command("seed")
        command("big", timeoutSeconds = 900)
        val steady = hashes("encrypted.db", "legacy.db")
        command("write-start")
        connect()
        hammer(seconds = 60, targets = mapOf("sample.db" to SqliteEngine.Framework))
        timings()
        finishWriters("write-stop")
        integrity(expect = listOf("sample.db ok", "legacy.db ok"))
        unchanged(steady)
    }

    /** A bundled database and a framework database written side by side. */
    private fun t2() {
        note("\n## T2 bundled and framework databases written side by side")
        fresh()
        command("seed")
        command("bundled-open")
        command("bundled-write-start")
        command("write-start")
        connect()
        hammer(seconds = 60, targets = mapOf("sample.db" to SqliteEngine.Framework, "bundled.db" to SqliteEngine.Bundled))
        finishWriters("write-stop", "bundled-write-stop")
        integrity(expect = listOf("sample.db ok", "bundled.db ok"))
    }

    /** The bundled SQLite loaded, and a database no one holds: not read until the app opens it. */
    private fun t3() {
        note("\n## T3 bundled database not opened yet")
        fresh()
        command("bundled-late-create")
        connect()
        expect(list(), "bundled-late.db", SqliteEngine.None, DatabaseProblem.NotOpen)
        command("bundled-late-open")
        expect(list(), "bundled-late.db", SqliteEngine.Bundled)
        checkLedger(page("bundled-late.db", "LedgerCheck"), "bundled-late.db")
        integrity(expect = listOf("bundled-late.db ok"))
    }

    /** The Host could not tell which databases the framework holds. */
    private fun t4() {
        note("\n## T4 framework pools unknown")
        fresh()
        command("seed")
        command("bundled-open")
        connect()
        val withBundled = list(FrameworkDatabases.Unknown)
        withBundled.databases.forEach { check(it.problem == DatabaseProblem.EngineUnknown) { "T4 ${it.name} was read: $it" } }
        note("with the bundled SQLite: ${withBundled.databases.joinToString { "${it.name}=${it.problem}" }}")
        fresh()
        command("seed")
        connect()
        val frameworkOnly = list(FrameworkDatabases.Unknown)
        expect(frameworkOnly, "sample.db", SqliteEngine.Framework)
        note("framework only: ${frameworkOnly.databases.joinToString { "${it.name}=${it.engine}/${it.problem}" }}")
    }

    /** A Room database whose framework pool closes when idle. */
    private fun t5() {
        note("\n## T5 framework pool closed for idleness")
        fresh()
        command("bundled-open")
        command("autoclose-open")
        connect()
        val busy = framework()
        val busyOpen = busy.pools.firstOrNull { it.path.endsWith("/autoclose.db") }?.open
        val first = list(busy)
        note("right after use: dbinfo open=$busyOpen, read as ${state(first, "autoclose.db")}")
        Thread.sleep(3_000)
        val idle = framework()
        val idleOpen = idle.pools.firstOrNull { it.path.endsWith("/autoclose.db") }?.open
        val later = list(idle)
        note("after 3s idle: dbinfo open=$idleOpen, read as ${state(later, "autoclose.db")}")
        val database = later.databases.single { it.name == "autoclose.db" }
        if (idleOpen == false) check(database.engine != SqliteEngine.Bundled) { "T5 a closed framework pool was read with the bundled SQLite" }
        integrity(expect = listOf("autoclose.db ok"))
    }

    /** The same app in the dual-app user (95) must not mix into user 0's answer. */
    private fun t6() {
        note("\n## T6 dual app")
        fresh()
        command("seed")
        val users = adb("shell", "pm", "list", "users")
        val dual = Regex("""UserInfo\{(\d+):""").findAll(users).map { it.groupValues[1].toInt() }
            .firstOrNull { it != 0 && "package:$PACKAGE\n" in adb("shell", "pm", "list", "packages", "--user", "$it", PACKAGE) + "\n" }
        if (dual == null) {
            note("skipped: no second user with the app installed")
            return
        }
        adb("shell", "am", "start", "--user", "$dual", "-n", "$PACKAGE/.storage.StorageCommandActivity", "--es", "command", "seed")
        Thread.sleep(3_000)
        command("bundled-open")
        val framework = framework()
        note("user $dual processes running: ${adb("shell", "ps", "-A", "-o", "PID=,USER=,NAME=").lines().filter { PACKAGE in it }.joinToString(" | ") { it.trim() }}")
        note("pools for user 0: ${framework.pools.joinToString { "${it.pid}:${it.path}" }}")
        check(framework.pools.all { it.path.startsWith("/data/user/0/") || it.path.startsWith("/data/data/") }) { "T6 another user's pool was included" }
        connect()
        expect(list(framework), "sample.db", SqliteEngine.Framework)
        adb("shell", "am", "force-stop", "--user", "$dual", PACKAGE)
    }

    /** The framework reporting /data/data paths while the SDK sees /data/user/0. */
    private fun t7() {
        note("\n## T7 /data/data and /data/user/0")
        fresh()
        command("seed")
        command("bundled-open")
        connect()
        val reported = framework()
        val other = reported.copy(pools = reported.pools.map { it.copy(path = it.path.replace("/data/user/0/", "/data/data/")) })
        note("paths sent: ${other.pools.joinToString { it.path }}")
        expect(list(other), "sample.db", SqliteEngine.Framework)
        integrity(expect = listOf("sample.db ok"))
    }

    /** A database the :secondary process writes with the framework, read from the main process. */
    private fun t8() {
        note("\n## T8 database of the :secondary process")
        fresh()
        command("bundled-open")
        command("secondary-start")
        Thread.sleep(2_000)
        connect()
        hammer(seconds = 30, targets = mapOf("secondary.db" to SqliteEngine.Framework))
        adb("logcat", "-c")
        command("secondary-stop")
        val result = awaitLog("secondary writer commits=")
        note(result)
        check("errors=0 " in result && "integrity=ok" in result) { "T8 secondary writer: $result" }
    }

    /** Files that are not SQLite, or whose header was overwritten, are never opened or moved. */
    private fun t9() {
        note("\n## T9 files that are not SQLite")
        fresh()
        command("seed")
        runAs("sh", "-c", "'cp databases/legacy.db databases/damaged.db && dd if=/dev/zero of=databases/damaged.db bs=1 count=100 conv=notrunc'")
        val before = hashes("encrypted.db", "damaged.db")
        connect()
        repeat(3) {
            val databases = list()
            expect(databases, "encrypted.db", SqliteEngine.None, DatabaseProblem.NotSqlite)
            expect(databases, "damaged.db", SqliteEngine.None, DatabaseProblem.NotSqlite)
        }
        val failed = page("damaged.db", "Entry")
        note("page of damaged.db: $failed")
        check(failed is DatabaseMessage.Failed) { "T9 damaged.db was read" }
        unchanged(before)
        command("bundled-open")
        val withBundled = list()
        note("with the bundled SQLite: ${withBundled.databases.joinToString { "${it.name}=${it.engine}/${it.problem}" }}")
        unchanged(before)
        check(files().none { it.endsWith(".corrupt") }) { "T9 a file was renamed as corrupt" }
    }

    /** Round trips with dbinfo, with a dozen databases. */
    private fun t13() {
        note("\n## T13 round trip with a dozen databases")
        fresh()
        command("seed")
        command("many")
        command("bundled-open")
        command("autoclose-open")
        connect()
        val probeMs = mutableListOf<Long>()
        val listMs = mutableListOf<Long>()
        var count = 0
        repeat(20) {
            val started = System.nanoTime()
            val framework = framework()
            val probed = System.nanoTime()
            count = list(framework).databases.size
            val done = System.nanoTime()
            probeMs += (probed - started) / 1_000_000
            listMs += (done - probed) / 1_000_000
        }
        note("$count databases, 20 rounds. dbinfo ${stats(probeMs)}; list ${stats(listMs)}; total ${stats(probeMs.zip(listMs) { a, b -> a + b })}")
    }

    /** One list and page of each database in the current app state, without resetting it (for manual checks). */
    private fun single() {
        note("\n## single read")
        connect()
        val databases = list()
        databases.databases.forEach { note("${it.name} ${it.sizeBytes}B ${it.engine} ${it.problem} ${it.detail} tables=${it.tables.size}") }
    }

    // ---- Reading, the way the Host does

    private fun framework(): FrameworkDatabases = runBlocking { probe.probe(StorageSource(serial, PACKAGE, 0)) }

    private fun request(message: Message): Message {
        val connection = checkNotNull(host)
        return connection.run(20.seconds) {
            outgoing.send(message)
            var reply = received.receive()
            while (reply !is DatabaseMessage || reply.requestId != (message as DatabaseMessage).requestId) reply = received.receive()
            reply
        }
    }

    private fun list(framework: FrameworkDatabases = framework()): DatabaseMessage.Databases =
        when (val reply = request(DatabaseMessage.ListRequest(nextId++, framework))) {
            is DatabaseMessage.Databases -> reply
            else -> error("list failed: $reply")
        }

    private fun page(database: String, table: String, offset: Long = 0, framework: FrameworkDatabases = framework()): Message =
        request(DatabaseMessage.PageRequest(nextId++, database, table, offset, 100, framework))

    /**
     * Reads the list and every target's LedgerCheck view (both sides of the writers' invariant in one row) for
     * [seconds], and pages of the Ledger table, checking the engine each time.
     */
    private fun hammer(seconds: Int, targets: Map<String, SqliteEngine>) {
        class Count(var reads: Int = 0, var mismatches: Int = 0, var failures: Int = 0, val ms: MutableList<Long> = mutableListOf())
        val counts = targets.keys.associateWith { Count() }
        var lists = 0
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < deadline) {
            val framework = framework()
            val databases = list(framework)
            lists++
            targets.forEach { (name, engine) -> expect(databases, name, engine) }
            repeat(5) {
                targets.keys.forEach { name ->
                    val count = counts.getValue(name)
                    val started = System.nanoTime()
                    val check = page(name, "LedgerCheck", framework = framework)
                    count.ms += (System.nanoTime() - started) / 1_000_000
                    count.reads++
                    when (check) {
                        is DatabaseMessage.Page -> {
                            check(check.engine == targets.getValue(name)) { "$name read with ${check.engine}" }
                            if (!checkLedger(check, name, fail = false)) count.mismatches++
                        }
                        else -> count.failures++
                    }
                    val ledger = page(name, "Ledger", offset = (count.reads * 977L) % 5_000, framework = framework)
                    if (ledger !is DatabaseMessage.Page) count.failures++
                }
            }
        }
        note("$lists list reads in ${seconds}s")
        counts.forEach { (name, count) ->
            note("$name: ${count.reads} LedgerCheck reads (+ as many Ledger pages), mismatches ${count.mismatches}, failures ${count.failures}, LedgerCheck page ${stats(count.ms)}")
            check(count.mismatches == 0 && count.failures == 0) { "$name: a read was inconsistent or failed" }
        }
    }

    /** Whether the LedgerCheck row shows both sides of the invariant equal. */
    private fun checkLedger(reply: Message, name: String, fail: Boolean = true): Boolean {
        val row = (reply as? DatabaseMessage.Page)?.rows?.singleOrNull()
        val values = row?.map { (it as? SqlValue.Integer)?.value }
        val ok = values != null && values.size == 2 && values[0] == values[1]
        if (!ok && fail) error("$name LedgerCheck: $reply")
        return ok
    }

    private fun timings() {
        val framework = framework()
        for ((table, offset) in listOf("Item" to 0L, "Item" to 500L, "Item" to 999_900L, "BlobRow" to 0L, "BlobRow" to 250L, "User" to 0L, "Note" to 0L, "ActiveUser" to 0L)) {
            val ms = mutableListOf<Long>()
            var last: Message? = null
            repeat(5) {
                val started = System.nanoTime()
                last = page("sample.db", table, offset, framework)
                ms += (System.nanoTime() - started) / 1_000_000
            }
            val page = last as? DatabaseMessage.Page
            note("page $table@$offset: ${stats(ms)}, rows ${page?.rows?.size} of ${page?.totalRows}, shortened ${page?.shortened}")
        }
    }

    private fun expect(list: DatabaseMessage.Databases, name: String, engine: SqliteEngine, problem: DatabaseProblem = DatabaseProblem.None) {
        val database = list.databases.firstOrNull { it.name == name } ?: error("$name not listed: ${list.databases.map { it.name }}")
        check(database.engine == engine && database.problem == problem) { "$name: expected $engine/$problem, got $database" }
    }

    private fun state(list: DatabaseMessage.Databases, name: String) =
        list.databases.firstOrNull { it.name == name }?.let { "${it.engine}/${it.problem}" } ?: "not listed"

    // ---- Driving the sample app

    /** Clears the app's data and starts it, so each check begins without databases and without the bundled SQLite. */
    private fun fresh() {
        disconnect()
        adb("shell", "pm", "clear", "--user", "0", PACKAGE)
        adb("shell", "am", "start", "--user", "0", "-n", "$PACKAGE/.MainActivity")
        waitFor("the app's socket") { runCatching { appSocket() }.isSuccess }
    }

    private fun command(command: String, timeoutSeconds: Int = 60): String {
        adb("logcat", "-c")
        adb("shell", "am", "start", "--user", "0", "-n", "$PACKAGE/.storage.StorageCommandActivity", "--es", "command", command)
        val line = awaitLog("$command: ", "$command failed", timeoutSeconds = timeoutSeconds)
        note("> $line")
        check("$command failed" !in line) { line }
        return line
    }

    private fun awaitLog(vararg marks: String, timeoutSeconds: Int = 60): String {
        val deadline = System.nanoTime() + timeoutSeconds * 1_000_000_000L
        while (System.nanoTime() < deadline) {
            val line = adb("logcat", "-d", "-s", "ArtemisSample:*").lines().firstOrNull { line -> marks.any { it in line } }
            if (line != null) return line.substringAfter("ArtemisSample: ").trim()
            Thread.sleep(200)
        }
        error("no log line with ${marks.toList()} within ${timeoutSeconds}s")
    }

    private fun finishWriters(vararg stops: String) {
        stops.forEach { stop ->
            val line = command(stop)
            check(" errors=0 " in line) { "writer errors: $line" }
            val check = Regex("check=(\\d+)/(\\d+)").find(line)
            check(check != null && check.groupValues[1] == check.groupValues[2]) { "writer invariant: $line" }
        }
    }

    private fun integrity(expect: List<String>) {
        val line = command("integrity")
        expect.forEach { check(it in line) { "integrity: expected '$it' in $line" } }
        check("(corrupt files: 0)" in line) { "a file was renamed as corrupt: $line" }
    }

    private fun runAs(vararg command: String) = adb("shell", "run-as", PACKAGE, *command)

    private fun files(): List<String> = runAs("ls", "databases").lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun hashes(vararg names: String): Map<String, String> = names.associateWith { name -> runAs("sha256sum", "databases/$name").substringBefore(' ').trim() }

    private fun unchanged(before: Map<String, String>) {
        val after = hashes(*before.keys.toTypedArray())
        note("hashes unchanged: ${before == after} (${before.keys.joinToString()})")
        check(before == after) { "files changed: $before -> $after" }
    }

    private fun appSocket(): String = adb("shell", "cat", "/proc/net/unix").lineSequence()
        .mapNotNull { line -> line.trim().substringAfterLast(' ').takeIf { it.startsWith("@") }?.removePrefix("@") }
        .mapNotNull(SocketName::parse)
        .firstOrNull { it.userId == 0 && it.packageName == PACKAGE }
        ?.value
        ?: error("the sample app is not listening for user 0")

    private fun connect() {
        disconnect()
        val localPort = adb("forward", "tcp:0", "localabstract:${appSocket()}").trim().toInt().also { port = it }
        val connection = TestHost(localPort)
        received = Channel(Channel.UNLIMITED)
        outgoing = Channel(Channel.UNLIMITED)
        val connected = CompletableDeferred<Unit>()
        val inbox = received
        connection.startSession(onMessage = { inbox.send(it) }, outgoing = outgoing) { connected.complete(Unit) }
        connection.run(10.seconds) { connected.await() }
        host = connection
    }

    private fun disconnect() {
        host?.close()
        host = null
        port?.let { runCatching { adb("forward", "--remove", "tcp:$it") } }
        port = null
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            Thread.sleep(200)
        }
    }

    private fun stats(values: List<Long>): String {
        if (values.isEmpty()) return "-"
        val sorted = values.sorted()
        return "median ${sorted[sorted.size / 2]}ms, max ${sorted.last()}ms (n=${sorted.size})"
    }

    private fun note(line: String) {
        summary.appendLine(line)
        println(line)
    }

    private fun adb(vararg args: String): String {
        val process = ProcessBuilder(adbPath, *args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "adb ${args.joinToString(" ")} failed: $output" }
        return output
    }

    private companion object {
        const val PACKAGE = "hyunh.artemis"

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
