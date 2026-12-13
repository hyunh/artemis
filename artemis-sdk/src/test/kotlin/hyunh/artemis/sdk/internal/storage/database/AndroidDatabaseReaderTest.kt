package hyunh.artemis.sdk.internal.storage.database

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.FrameworkPool
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.sdk.internal.storage.StorageReadException
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AndroidDatabaseReaderTest {
    private val dir = createTempDirectory("databases").toFile()
    private val header = "SQLite format 3\u0000".toByteArray() + ByteArray(84)

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun file(name: String, bytes: ByteArray = header) = File(dir, name).apply { writeBytes(bytes) }

    private val opened = mutableListOf<Pair<String, EngineChoice>>()
    private val connections = mutableListOf<FakeSqlConnection>()

    private fun reader(
        libraries: SqliteLibraries = SqliteLibraries(bundled = false, others = emptyList()),
        open: Set<String>? = emptySet(),
        answer: (String) -> List<List<Any?>> = { sql ->
            when {
                sql.startsWith("SELECT type") -> listOf(listOf("table", "User", "CREATE TABLE User(id INTEGER)"))
                sql.startsWith("PRAGMA") -> listOf(listOf(0L, "id", "INTEGER", 0L, null, 1L))
                sql.startsWith("SELECT count(*)") -> listOf(listOf(1L))
                else -> listOf(listOf(1L, 1L, 7L))
            }
        },
    ) = AndroidDatabaseReader(
        directory = { dir },
        libraries = { libraries },
        openFiles = { open },
        myPid = 1,
        opener = { path, choice ->
            opened += File(path).name to choice
            FakeSqlConnection(answer).also { connections += it }
        },
        bundledUsable = { true },
        canonical = { File(it).canonicalPath },
    )

    private fun list(reader: AndroidDatabaseReader, framework: FrameworkDatabases = FrameworkDatabases.Unknown) =
        (reader.read(DatabaseMessage.ListRequest(1, framework)) as DatabaseMessage.Databases).databases

    @Test
    fun `FR-STO-01 every database in the folder is listed, without the files kept beside it`() {
        listOf("app.db", "app.db-wal", "app.db-shm", "app.db-journal", "room.db.lck", "old.db.corrupt", "app.db-mj1A2B3C4D", "cache")
            .forEach { file(it) }
        File(dir, "subfolder").mkdir()
        assertEquals(listOf("app.db", "cache"), list(reader()).map { it.name })
    }

    @Test
    fun `FR-STO-10 a readable database is listed with its tables and the SQLite it was read with`() {
        file("app.db")
        val database = list(reader()).single()
        assertEquals(SqliteEngine.Framework, database.engine)
        assertEquals(DatabaseProblem.None, database.problem)
        assertEquals(listOf("User"), database.tables.map { it.name })
        assertTrue(connections.single().closed)
    }

    @Test
    fun `FR-STO-03 a file that is not SQLite is listed as unreadable and never opened`() {
        val bytes = ByteArray(1024) { (it * 7).toByte() }
        val encrypted = file("secret.db", bytes)
        val database = list(reader()).single()
        assertEquals(DatabaseProblem.NotSqlite, database.problem)
        assertEquals(SqliteEngine.None, database.engine)
        assertEquals(emptyList<Pair<String, EngineChoice>>(), opened)
        assertEquals(bytes.toList(), encrypted.readBytes().toList())
        assertTrue(File(dir, "secret.db").exists() && !File(dir, "secret.db.corrupt").exists())
    }

    @Test
    fun `FR-STO-03 a file held open in this process is not read by the SDK, only by SQLite`() {
        // Its first bytes are not SQLite's, but the SDK must not read it: closing a handle drops this process's locks.
        val held = file("held.db", ByteArray(16))
        reader(open = setOf(held.canonicalPath + "-wal")).read(DatabaseMessage.ListRequest(1))
        assertEquals(listOf<Pair<String, EngineChoice>>("held.db" to EngineChoice.Framework), opened)
    }

    @Test
    fun `FR-STO-03 SQLite saying the file is not a database lists it as not SQLite`() {
        val held = file("held.db", ByteArray(16))
        val reader = reader(open = setOf(held.canonicalPath)) { throw RuntimeException("file is not a database (code 26 SQLITE_NOTADB)") }
        assertEquals(DatabaseProblem.NotSqlite, list(reader).single().problem)
    }

    @Test
    fun `FR-STO-03 a database that fails to read is listed with the reason`() {
        file("app.db")
        val database = list(reader { throw RuntimeException("disk I/O error") }).single()
        assertEquals(DatabaseProblem.ReadFailed, database.problem)
        assertEquals("RuntimeException: disk I/O error", database.detail)
    }

    @Test
    fun `FR-STO-03 no database is opened while another SQLite library is loaded`() {
        file("a.db")
        file("b.db")
        val databases = list(reader(libraries = SqliteLibraries(bundled = false, others = listOf("libsqlcipher.so"))))
        assertEquals(listOf(DatabaseProblem.OtherSqliteLibrary, DatabaseProblem.OtherSqliteLibrary), databases.map { it.problem })
        assertEquals("libsqlcipher.so", databases.first().detail)
        assertEquals(emptyList<Pair<String, EngineChoice>>(), opened)
    }

    @Test
    fun `NFR-ISO-06 with the bundled SQLite loaded each database is opened with the copy that holds it`() {
        val bundled = file("bundled.db")
        val framework = file("framework.db")
        file("closed.db")
        val reader = reader(
            libraries = SqliteLibraries(bundled = true, others = emptyList()),
            open = setOf(bundled.canonicalPath, framework.canonicalPath),
        )
        val pools = FrameworkDatabases(true, listOf(FrameworkPool(framework.path, true, "com.example", 1)), listOf(1))
        val databases = list(reader, pools).associate { it.name to (it.engine to it.problem) }
        assertEquals(SqliteEngine.Bundled to DatabaseProblem.None, databases["bundled.db"])
        assertEquals(SqliteEngine.Framework to DatabaseProblem.None, databases["framework.db"])
        assertEquals(SqliteEngine.None to DatabaseProblem.NotOpen, databases["closed.db"])
        assertEquals(listOf<Pair<String, EngineChoice>>("bundled.db" to EngineChoice.Bundled, "framework.db" to EngineChoice.Framework), opened)
    }

    @Test
    fun `FR-STO-03 with the bundled SQLite loaded, a file no one holds that is not SQLite says so`() {
        file("encrypted.db", ByteArray(512) { 7 })
        file("closed.db")
        val reader = reader(libraries = SqliteLibraries(bundled = true, others = emptyList()))
        val problems = list(reader, FrameworkDatabases(true, listedPids = listOf(1))).associate { it.name to it.problem }
        assertEquals(mapOf("closed.db" to DatabaseProblem.NotOpen, "encrypted.db" to DatabaseProblem.NotSqlite), problems)
        assertEquals(emptyList<Pair<String, EngineChoice>>(), opened)
    }

    @Test
    fun `FR-STO-11 a page is read from the named database with the chosen SQLite`() {
        file("app.db")
        val page = reader().read(DatabaseMessage.PageRequest(3, "app.db", "User", 0, 100)) as DatabaseMessage.Page
        assertEquals(3, page.requestId)
        assertEquals(SqliteEngine.Framework, page.engine)
        assertEquals(1L, page.totalRows)
        assertTrue(connections.single().closed)
    }

    @Test
    fun `FR-STO-03 a page of a database that must not be opened fails with the reason`() {
        file("closed.db")
        val reader = reader(libraries = SqliteLibraries(bundled = true, others = emptyList()))
        val failure = assertFailsWith<StorageReadException> {
            reader.read(DatabaseMessage.PageRequest(3, "closed.db", "User", 0, 100, FrameworkDatabases(true, listedPids = listOf(1))))
        }
        assertTrue("has not opened this database" in failure.message.orEmpty(), failure.message)
        assertEquals(emptyList<Pair<String, EngineChoice>>(), opened)
    }

    @Test
    fun `NFR-ISO-06 a page can only name a database in the folder`() {
        file("app.db")
        assertFailsWith<StorageReadException> {
            reader().read(DatabaseMessage.PageRequest(3, "../shared_prefs/settings.xml", "User", 0, 100))
        }
        assertEquals(emptyList<Pair<String, EngineChoice>>(), opened)
    }
}
