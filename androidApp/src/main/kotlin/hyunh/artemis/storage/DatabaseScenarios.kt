package hyunh.artemis.storage

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import androidx.room.ExperimentalRoomApi
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * The database scenarios of the sample app, for the Host's database screen and for checking on a device that reading
 * never harms the app's data.
 *
 * Each scenario is a command, run in turn on one background thread. The screen's buttons run them, and so can a test
 * from the PC, through [StorageCommandActivity]:
 *
 * ```
 * adb shell am start -n hyunh.artemis/.storage.StorageCommandActivity --es command seed
 * ```
 *
 * Results and the writers' statistics go to logcat under the tag [TAG].
 */
object DatabaseScenarios {
    const val TAG = "ArtemisSample"

    /** Every command, in the order the screen offers them. */
    val commands = listOf(
        "seed", "big", "write-start", "write-stop", "bundled-open", "bundled-write-start", "bundled-write-stop",
        "bundled-late-create", "bundled-late-open", "autoclose-open", "many", "secondary-start", "secondary-stop",
        "integrity", "stats",
    )

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "sample-database") }

    private var sample: SampleDatabase? = null
    private var bundled: SampleDatabase? = null
    private var bundledLate: SampleDatabase? = null
    private var autoClose: SampleDatabase? = null
    private var legacy: SQLiteOpenHelper? = null

    private val writers = mutableMapOf<String, Writer>()

    /** The last thing a command reported, shown on the screen. */
    @Volatile
    var status: String = "Ready."
        private set

    fun run(context: Context, command: String) {
        val app = context.applicationContext
        worker.execute {
            try {
                report("$command: " + execute(app, command))
            } catch (t: Throwable) {
                Log.e(TAG, "$command failed", t)
                status = "$command failed: $t"
            }
        }
    }

    private fun report(message: String) {
        Log.i(TAG, message)
        status = message
    }

    @OptIn(ExperimentalRoomApi::class) // setAutoCloseTimeout
    private fun execute(context: Context, command: String): String = when (command) {
        "seed" -> seed(context)
        "big" -> big(context)
        "write-start" -> startWriter("sample", sample(context))
        "write-stop" -> stopWriter("sample")
        "bundled-open" -> {
            val database = bundled ?: open(context, "bundled.db", bundledDriver = true).also { bundled = it }
            database.dao().insertCounter(Counter(1, 0))
            "bundled.db open with the bundled SQLite"
        }
        "bundled-write-start" -> startWriter("bundled", bundled ?: error("run bundled-open first"))
        "bundled-write-stop" -> stopWriter("bundled")
        "bundled-late-create" -> {
            // Created with the bundled SQLite, then closed: the file exists but nothing holds it.
            open(context, "bundled-late.db", bundledDriver = true).apply {
                dao().insertCounter(Counter(1, 0))
                close()
            }
            "bundled-late.db created and closed"
        }
        "bundled-late-open" -> {
            val database = bundledLate ?: open(context, "bundled-late.db", bundledDriver = true).also { bundledLate = it }
            database.dao().insertCounter(Counter(1, 0))
            "bundled-late.db open with the bundled SQLite"
        }
        "autoclose-open" -> {
            // The framework closes this pool after a second without use.
            val database = autoClose ?: Room.databaseBuilder(context, SampleDatabase::class.java, "autoclose.db")
                .setAutoCloseTimeout(1, TimeUnit.SECONDS)
                .build()
                .also { autoClose = it }
            database.dao().insertCounter(Counter(1, 0))
            "autoclose.db open, closes after a second idle"
        }
        "many" -> {
            (1..8).forEach { index ->
                SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("extra-$index.db"), null).use { db ->
                    db.execSQL("CREATE TABLE IF NOT EXISTS Entry (id INTEGER PRIMARY KEY, value TEXT)")
                    db.execSQL("INSERT INTO Entry (value) VALUES ('entry $index')")
                }
            }
            "extra-1.db to extra-8.db created and closed"
        }
        "secondary-start" -> {
            context.startService(Intent(context, SecondaryDatabaseService::class.java))
            "secondary.db writer starting in the :secondary process"
        }
        "secondary-stop" -> {
            context.stopService(Intent(context, SecondaryDatabaseService::class.java))
            "secondary.db writer stopping (its results are logged by that process)"
        }
        "integrity" -> listOfNotNull(
            sample?.let { "sample.db ${it.dao().integrityCheck()}" },
            bundled?.let { "bundled.db ${it.dao().integrityCheck()}" },
            bundledLate?.let { "bundled-late.db ${it.dao().integrityCheck()}" },
            autoClose?.let { "autoclose.db ${it.dao().integrityCheck()}" },
            legacy?.readableDatabase?.let { db -> "legacy.db " + db.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst(); it.getString(0) } },
        ).joinToString("; ") + "; files " + files(context)
        "stats" -> stats()
        else -> error("unknown command $command")
    }

    private fun open(context: Context, name: String, bundledDriver: Boolean): SampleDatabase =
        Room.databaseBuilder(context, SampleDatabase::class.java, name)
            .apply { if (bundledDriver) setDriver(BundledSQLiteDriver()) }
            .build()

    private fun sample(context: Context): SampleDatabase = sample ?: open(context, "sample.db", bundledDriver = false).also { sample = it }

    /** A Room database with every kind of table, a database made without Room, and a file that is not SQLite. */
    private fun seed(context: Context): String {
        val dao = sample(context).dao()
        dao.insertCounter(Counter(1, 0))
        if (dao.userCount() == 0L) {
            val random = Random(1)
            dao.insertUsers(
                List(1000) { index ->
                    User(
                        name = if (index % 50 == 0) "" else "User $index \"한글\" <tag> & 'quote'",
                        nickname = if (index % 3 == 0) null else "nick$index",
                        active = index % 2 == 0,
                        joinedAt = if (index % 7 == 0) null else Date(1_700_000_000_000L + index * 86_400_000L),
                        avatar = if (index % 5 == 0) null else random.nextBytes(32 + index % 64),
                        score = if (index % 4 == 0) null else index / 7.0,
                    )
                },
            )
            dao.insertNotes(List(1000) { Note(body = "Note $it about storage inspectors and SQLite") })
        }
        val helper = legacy ?: object : SQLiteOpenHelper(context, "legacy.db", null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE Entry (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, body TEXT, created INTEGER)")
                repeat(20) { db.execSQL("INSERT INTO Entry (title, body, created) VALUES ('Entry $it', ${if (it % 2 == 0) "NULL" else "'body $it'"}, $it)") }
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }.also { legacy = it }
        helper.readableDatabase
        val encrypted = context.getDatabasePath("encrypted.db")
        if (!encrypted.exists()) encrypted.writeBytes(Random(2).nextBytes(8192))
        return "sample.db ${dao.userCount()} users, legacy.db and encrypted.db ready"
    }

    /** A million rows and large BLOBs. */
    private fun big(context: Context): String {
        val dao = sample(context).dao()
        if (dao.itemCount() < 1_000_000) {
            val start = dao.itemCount()
            (start until 1_000_000L step 10_000).forEach { from ->
                dao.insertItems((from until minOf(from + 10_000, 1_000_000L)).map { Item(it, "item $it") })
                status = "big: ${from + 10_000} of 1,000,000 rows"
            }
        }
        if (dao.blobCount() == 0L) {
            val random = Random(3)
            repeat(300) { dao.insertBlob(BlobRow(data = random.nextBytes(200 * 1024))) }
            dao.insertBlob(BlobRow(data = random.nextBytes(3 * 1024 * 1024)))
        }
        return "sample.db ${dao.itemCount()} items, ${dao.blobCount()} blobs"
    }

    private fun startWriter(name: String, database: SampleDatabase): String {
        if (writers[name]?.running == true) return "$name writer already running"
        database.dao().insertCounter(Counter(1, 0))
        writers[name] = Writer(name, database).also { it.start() }
        return "$name writer started"
    }

    private fun stopWriter(name: String): String {
        val writer = writers[name] ?: return "$name writer not running"
        writer.stop()
        return writer.summary()
    }

    private fun stats() = writers.values.joinToString("; ") { it.summary() }.ifEmpty { "no writers" }

    /** The files in the databases folder with their sizes, and whether any was renamed aside as corrupt. */
    private fun files(context: Context): String {
        val folder = File(context.applicationInfo.dataDir, "databases")
        val names = folder.listFiles().orEmpty().sortedBy { it.name }
        val corrupt = names.count { it.name.endsWith(".corrupt") }
        return names.joinToString(", ") { "${it.name}=${it.length()}" } + " (corrupt files: $corrupt)"
    }

    /** Commits ten ledger rows and the counter in one transaction, over and over, counting failures. */
    private class Writer(private val name: String, private val database: SampleDatabase) {
        @Volatile
        var running = false
            private set
        private val commits = AtomicLong()
        private val errors = AtomicLong()

        @Volatile
        private var lastError: String? = null
        private var thread: Thread? = null

        fun start() {
            running = true
            thread = Thread({
                while (running) {
                    try {
                        database.dao().writeLedger(10)
                        commits.incrementAndGet()
                    } catch (t: Throwable) {
                        errors.incrementAndGet()
                        lastError = t.toString()
                        Log.e(TAG, "$name write failed", t)
                    }
                }
            }, "sample-writer-$name").apply { start() }
        }

        fun stop() {
            running = false
            thread?.join(5_000)
        }

        fun summary(): String {
            val check = runCatching { database.dao().ledgerCheck() }.getOrNull()
            return "$name writer commits=${commits.get()} errors=${errors.get()} lastError=${lastError ?: "none"} " +
                "check=${check?.let { "${it.ledgerRows}/${it.counterRows}" }}"
        }
    }
}
