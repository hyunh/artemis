package hyunh.artemis.host.storage.database

import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.FrameworkPool
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.DatabaseInfoDump
import hyunh.artemis.host.storage.StorageSource
import kotlin.coroutines.cancellation.CancellationException

/**
 * Finds out which databases the framework's SQLite holds in the app's processes, just before a database request is
 * sent. The SDK needs it to read each database with the same SQLite the app holds it with.
 *
 * Any failure gives [FrameworkDatabases.Unknown], which the SDK treats as "cannot tell", never as "none".
 */
class FrameworkDatabasesProbe(private val adb: Adb) {
    suspend fun probe(source: StorageSource): FrameworkDatabases = try {
        parseDatabaseInfo(adb.databaseInfo(source.serial, source.packageName, source.userId))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        FrameworkDatabases.Unknown
    }
}

private val SECTION = Regex("""^\*\* Database info for pid (\d+) \[(.*)] \*\*\s*$""")
private val POOL = Regex("""^Connection pool for (.+):\s*$""")
private val OPEN = Regex("""^\s+Open: (true|false)\s*$""")

/**
 * Reads the framework's connection pools from `dumpsys dbinfo <pid>` sections.
 *
 * ```
 * ** Database info for pid 9896 [com.example] **
 *   Attached db: false
 * Connection pool for /data/user/0/com.example/databases/app.db:
 *   Open: true
 *   Max connections: 4
 *   …
 * ** Database info for pid 9950 [com.example:sync] **
 * Failure while dumping the app: ProcessRecord{89059c1 9950:com.example:sync/u0a35}
 * ```
 *
 * A process is listed only when its section came without a failure (the dump fails, for example, while the process is
 * frozen in the background); the SDK then knows its pools may be missing. Sections of processes not asked for are
 * ignored. A pool without its `Open:` line means the format is not what this reads, and gives
 * [FrameworkDatabases.Unknown]: guessing could make the SDK open a database with the wrong SQLite.
 */
internal fun parseDatabaseInfo(dump: DatabaseInfoDump): FrameworkDatabases {
    val asked = dump.processes.map { it.pid }.toSet()
    val pools = mutableListOf<FrameworkPool>()
    val listed = mutableListOf<Int>()
    var pid: Int? = null
    var process = ""
    var failed = false
    var poolPath: String? = null
    var unreadable = false

    fun endPool() {
        if (poolPath != null && !failed) unreadable = true
        poolPath = null
    }

    fun endSection() {
        endPool()
        val current = pid ?: return
        if (failed) pools.removeAll { it.pid == current } else listed += current
    }

    for (line in dump.output.lines()) {
        val section = SECTION.matchEntire(line)
        if (section != null) {
            endSection()
            pid = section.groupValues[1].toInt().takeIf { it in asked }
            process = section.groupValues[2]
            failed = false
            continue
        }
        val current = pid ?: continue
        val pool = POOL.matchEntire(line)
        val open = OPEN.matchEntire(line)
        when {
            line.startsWith("Failure while dumping") -> failed = true
            pool != null -> {
                endPool()
                poolPath = pool.groupValues[1]
            }
            open != null && poolPath != null -> {
                pools += FrameworkPool(poolPath!!, open = open.groupValues[1] == "true", process = process, pid = current)
                poolPath = null
            }
        }
    }
    endSection()
    if (unreadable) return FrameworkDatabases.Unknown
    return FrameworkDatabases(known = true, pools = pools, listedPids = listed)
}
