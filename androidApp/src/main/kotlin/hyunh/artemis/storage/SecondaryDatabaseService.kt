package hyunh.artemis.storage

import android.app.Service
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.IBinder
import android.util.Log

/**
 * Writes `secondary.db` with the framework's SQLite from the `:secondary` process, for as long as it is started. The
 * main process never opens this database, so the Host must find out from the framework that another process holds it.
 *
 * Each transaction adds ten Ledger rows and raises Counter by ten; the LedgerCheck view shows both in one row. When
 * stopped, it logs its commit and error counts and an integrity check under [DatabaseScenarios.TAG].
 */
class SecondaryDatabaseService : Service() {
    @Volatile
    private var running = false
    private var thread: Thread? = null

    private val helper by lazy {
        object : SQLiteOpenHelper(this, "secondary.db", null, 1) {
            override fun onConfigure(db: SQLiteDatabase) {
                db.enableWriteAheadLogging()
            }

            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE Ledger (id INTEGER PRIMARY KEY AUTOINCREMENT, amount INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE Counter (id INTEGER PRIMARY KEY, rows INTEGER NOT NULL)")
                db.execSQL("INSERT INTO Counter VALUES (1, 0)")
                db.execSQL(
                    "CREATE VIEW LedgerCheck AS SELECT (SELECT count(*) FROM Ledger) AS ledgerRows, rows AS counterRows FROM Counter WHERE id = 1",
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) {
            running = true
            thread = Thread({ write() }, "secondary-writer").apply { start() }
        }
        return START_NOT_STICKY
    }

    private fun write() {
        var commits = 0L
        var errors = 0L
        while (running) {
            try {
                val db = helper.writableDatabase
                db.beginTransaction()
                try {
                    repeat(10) { db.execSQL("INSERT INTO Ledger (amount) VALUES ($it)") }
                    db.execSQL("UPDATE Counter SET rows = rows + 10 WHERE id = 1")
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                commits++
            } catch (t: Throwable) {
                errors++
                Log.e(DatabaseScenarios.TAG, "secondary write failed", t)
            }
        }
        val integrity = runCatching {
            helper.readableDatabase.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst(); it.getString(0) }
        }.getOrElse { it.toString() }
        Log.i(DatabaseScenarios.TAG, "secondary writer commits=$commits errors=$errors integrity=$integrity")
    }

    override fun onDestroy() {
        running = false
        thread?.join(5_000)
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = null
}
