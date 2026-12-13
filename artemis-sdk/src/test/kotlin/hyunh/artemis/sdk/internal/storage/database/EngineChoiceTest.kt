package hyunh.artemis.sdk.internal.storage.database

import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.FrameworkPool
import kotlin.test.Test
import kotlin.test.assertEquals

class EngineChoiceTest {
    private val me = 100
    private val other = 200
    private val db = "/data/user/0/com.example/databases/app.db"

    /** `/data/data/…` is the same folder as `/data/user/0/…` on the device. */
    private val canonical: (String) -> String = { it.replace("/data/data/", "/data/user/0/") }

    private val frameworkOnly = SqliteLibraries(bundled = false, others = emptyList())
    private val withBundled = SqliteLibraries(bundled = true, others = emptyList())

    private fun listed(vararg pools: FrameworkPool, pids: List<Int> = listOf(me, other)) = FrameworkDatabases(true, pools.toList(), pids)

    private fun pool(path: String = db, open: Boolean = true, pid: Int = me) = FrameworkPool(path, open, "com.example", pid)

    private fun choose(
        framework: FrameworkDatabases,
        libraries: SqliteLibraries,
        openHere: Boolean?,
        bundledUsable: Boolean = true,
    ) = EngineContext(framework, libraries, me) { bundledUsable }.choose(db, canonical, openHere)

    @Test
    fun `NFR-ISO-06 without a second SQLite in the process every database is read with the framework`() {
        for (framework in listOf(FrameworkDatabases.Unknown, listed(), listed(pool()))) {
            for (openHere in listOf(true, false, null)) {
                assertEquals(EngineChoice.Framework, choose(framework, frameworkOnly, openHere))
            }
        }
    }

    @Test
    fun `FR-STO-03 another SQLite library keeps every database closed, whatever else is known`() {
        val libraries = SqliteLibraries(bundled = true, others = listOf("libsqlcipher.so"))
        for (framework in listOf(FrameworkDatabases.Unknown, listed(pool()))) {
            for (openHere in listOf(true, false, null)) {
                assertEquals(
                    EngineChoice.Unreadable(DatabaseProblem.OtherSqliteLibrary, "libsqlcipher.so"),
                    choose(framework, libraries, openHere),
                )
            }
        }
    }

    @Test
    fun `FR-STO-03 with the bundled SQLite loaded, nothing is opened when the Host could not list the pools`() {
        assertEquals(EngineChoice.Unreadable(DatabaseProblem.EngineUnknown), choose(FrameworkDatabases.Unknown, withBundled, openHere = true))
        assertEquals(EngineChoice.Unreadable(DatabaseProblem.EngineUnknown), choose(FrameworkDatabases.Unknown, withBundled, openHere = false))
    }

    @Test
    fun `FR-STO-03 with the bundled SQLite loaded, nothing is opened when this process's pools were not listed`() {
        // The Host listed only the other process; this one may hold framework pools nobody knows of.
        val framework = listed(pool(pid = other), pids = listOf(other))
        assertEquals(EngineChoice.Unreadable(DatabaseProblem.EngineUnknown), choose(framework, withBundled, openHere = true))
    }

    @Test
    fun `NFR-ISO-06 a database the framework holds in this process is read with the framework`() {
        assertEquals(EngineChoice.Framework, choose(listed(pool()), withBundled, openHere = true))
        // The framework reported the /data/data path; the database file is the same.
        assertEquals(EngineChoice.Framework, choose(listed(pool("/data/data/com.example/databases/app.db")), withBundled, openHere = true))
    }

    @Test
    fun `NFR-ISO-06 a database held in this process but not by the framework is read with the bundled SQLite`() {
        assertEquals(EngineChoice.Bundled, choose(listed(), withBundled, openHere = true))
        // A pool closed for idleness no longer holds the file; whoever holds it now is the bundled copy.
        assertEquals(EngineChoice.Bundled, choose(listed(pool(open = false)), withBundled, openHere = true))
        // Even when another process holds it with the framework: in this process the bundled copy does.
        assertEquals(EngineChoice.Bundled, choose(listed(pool(pid = other)), withBundled, openHere = true))
    }

    @Test
    fun `FR-STO-03 a database for the bundled SQLite is not opened when its driver cannot be used`() {
        assertEquals(
            EngineChoice.Unreadable(DatabaseProblem.EngineUnavailable),
            choose(listed(), withBundled, openHere = true, bundledUsable = false),
        )
    }

    @Test
    fun `FR-STO-03 with the bundled SQLite loaded, a database no one holds is not opened`() {
        assertEquals(EngineChoice.Unreadable(DatabaseProblem.NotOpen), choose(listed(), withBundled, openHere = false))
        assertEquals(EngineChoice.Unreadable(DatabaseProblem.NotOpen), choose(listed(pool(open = false)), withBundled, openHere = false))
    }

    @Test
    fun `NFR-ISO-06 a database only another process holds with the framework is read with the framework`() {
        assertEquals(EngineChoice.Framework, choose(listed(pool(pid = other)), withBundled, openHere = false))
    }

    @Test
    fun `FR-STO-03 with the bundled SQLite loaded, nothing is opened when the open files could not be listed`() {
        assertEquals(EngineChoice.Unreadable(DatabaseProblem.EngineUnknown), choose(listed(), withBundled, openHere = null))
        // Unless the framework is known to hold it in this process.
        assertEquals(EngineChoice.Framework, choose(listed(pool()), withBundled, openHere = null))
    }
}
