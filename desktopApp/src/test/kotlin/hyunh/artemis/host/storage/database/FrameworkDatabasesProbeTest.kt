package hyunh.artemis.host.storage.database

import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.FrameworkPool
import hyunh.artemis.host.adb.Adb
import hyunh.artemis.host.adb.AdbClient
import hyunh.artemis.host.adb.AdbException
import hyunh.artemis.host.adb.AppProcess
import hyunh.artemis.host.adb.CommandResult
import hyunh.artemis.host.adb.DatabaseInfoDump
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.parseAppProcesses
import hyunh.artemis.host.storage.StorageSource
import kotlinx.coroutines.test.runTest
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class FrameworkDatabasesProbeTest {
    private val main = AppProcess(9896, "com.example")
    private val sync = AppProcess(9950, "com.example:sync")

    private val output = """
        ** Database info for pid 9896 [com.example] **
          Attached db: false
        Connection pool for /data/user/0/com.example/databases/app.db:
          Open: true
          Max connections: 4
          Configuration: openFlags=805306368, journalMode=WAL
          Available primary connection:
            Connection #0:
              Most recently executed operations:
                0: [12-13 03:11:00.129] [Pid:(9896)]execute took 0ms - succeeded, sql="COMMIT;"
        Connection pool for /data/user/0/com.example/databases/idle.db:
          Open: false
          Max connections: 1
        ** Database info for pid 9950 [com.example:sync] **
        Connection pool for /data/user/0/com.example/databases/sync.db:
          Open: true
    """.trimIndent()

    @Test
    fun `NFR-ISO-06 the framework's pools are read per process, with whether they are open`() {
        val framework = parseDatabaseInfo(DatabaseInfoDump(listOf(main, sync), output))
        assertEquals(
            FrameworkDatabases(
                known = true,
                pools = listOf(
                    FrameworkPool("/data/user/0/com.example/databases/app.db", true, "com.example", 9896),
                    FrameworkPool("/data/user/0/com.example/databases/idle.db", false, "com.example", 9896),
                    FrameworkPool("/data/user/0/com.example/databases/sync.db", true, "com.example:sync", 9950),
                ),
                listedPids = listOf(9896, 9950),
            ),
            framework,
        )
    }

    @Test
    fun `FR-STO-03 a process whose dump failed is not listed, so its pools count as unknown`() {
        val failed = """
            ** Database info for pid 9896 [com.example] **
            Failure while dumping the app: ProcessRecord{89059c1 9896:com.example/u0a35}
            ** Database info for pid 9950 [com.example:sync] **
            Connection pool for /data/user/0/com.example/databases/sync.db:
              Open: true
        """.trimIndent()
        val framework = parseDatabaseInfo(DatabaseInfoDump(listOf(main, sync), failed))
        assertEquals(listOf(9950), framework.listedPids)
        assertEquals(listOf(9950), framework.pools.map { it.pid })
    }

    @Test
    fun `FR-STO-03 a process that was not dumped at all is not listed`() {
        val partial = "No process found for: 9896\n" + output.substring(output.indexOf("** Database info for pid 9950"))
        val framework = parseDatabaseInfo(DatabaseInfoDump(listOf(main, sync), partial))
        assertEquals(listOf(9950), framework.listedPids)
    }

    @Test
    fun `NFR-ISO-06 sections of processes not asked for are ignored`() {
        val framework = parseDatabaseInfo(DatabaseInfoDump(listOf(sync), output))
        assertEquals(listOf(9950), framework.listedPids)
        assertEquals(listOf("/data/user/0/com.example/databases/sync.db"), framework.pools.map { it.path })
    }

    @Test
    fun `FR-STO-03 a pool without its open state makes the whole answer unknown`() {
        val changed = """
            ** Database info for pid 9896 [com.example] **
            Connection pool for /data/user/0/com.example/databases/app.db:
              State: active
        """.trimIndent()
        assertEquals(FrameworkDatabases.Unknown, parseDatabaseInfo(DatabaseInfoDump(listOf(main), changed)))
    }

    @Test
    fun `NFR-ISO-06 only the app's processes of the connected user are dumped`() {
        val ps = """
            9896 u0_a35       com.example
            9950 u0_a35       com.example:sync
            13786 u0_i2        com.example:sandboxed_process0
            16002 u95_a35      com.example
            17000 u0_a36       com.example.other
            garbage
        """.trimIndent()
        assertEquals(listOf(main, sync), parseAppProcesses(ps, "com.example", 0))
        assertEquals(listOf(AppProcess(16002, "com.example")), parseAppProcesses(ps, "com.example", 95))
    }

    @Test
    fun `NFR-ISO-06 the adb client dumps each process by pid in one shell`() = runTest {
        val commands = mutableListOf<List<String>>()
        val adb = AdbClient(locate = { Path.of("adb") }) { command ->
            commands += command
            when {
                "ps" in command -> CommandResult(0, "9896 u0_a35 com.example\n9950 u0_a35 com.example:sync\n", "")
                else -> CommandResult(0, output, "")
            }
        }
        val dump = adb.databaseInfo("R3CX", "com.example", 0)
        assertEquals(listOf(main, sync), dump.processes)
        assertEquals(listOf("adb", "-s", "R3CX", "shell", "dumpsys dbinfo 9896; dumpsys dbinfo 9950"), commands.last())
    }

    @Test
    fun `FR-STO-03 when adb fails the probe says unknown, never none`() = runTest {
        val failing = object : Adb {
            override suspend fun devices(): List<Device> = emptyList()
            override suspend fun listeningSockets(serial: String): List<String> = emptyList()
            override suspend fun forward(serial: String, socketName: String) = 0
            override suspend fun removeForward(serial: String, port: Int) = Unit
            override suspend fun removeForwards(serial: String, socketName: String) = Unit
            override suspend fun restartApp(serial: String, packageName: String, userId: Int) = Unit
            override suspend fun databaseInfo(serial: String, packageName: String, userId: Int): DatabaseInfoDump =
                throw AdbException.CommandFailed("device offline")
        }
        assertEquals(FrameworkDatabases.Unknown, FrameworkDatabasesProbe(failing).probe(StorageSource("R3CX", "com.example", 0)))
    }
}
