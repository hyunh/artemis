package hyunh.artemis.storage

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.DatabaseView
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.RoomRawQuery
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import java.util.Date

/** Columns of many kinds: nullable, Boolean (stored as 0/1), a date through a converter, a BLOB and a real. */
@Entity
data class User(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val nickname: String?,
    val active: Boolean,
    val joinedAt: Date?,
    val avatar: ByteArray?,
    val score: Double?,
)

/** Rows a writer adds ten at a time, in the same transaction that raises [Counter.rows] by ten. */
@Entity
data class Ledger(@PrimaryKey(autoGenerate = true) val id: Long = 0, val amount: Long)

/** How many [Ledger] rows were committed. Always equal to the row count of Ledger, in any committed state. */
@Entity
data class Counter(@PrimaryKey val id: Int, val rows: Long)

/** The large table: a million short rows. */
@Entity
data class Item(@PrimaryKey val id: Long, val value: String)

/** Large values: 200KB BLOBs and one of 3MB. */
@Entity
data class BlobRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val data: ByteArray)

/** A full-text search table; SQLite keeps its data in shadow tables (Note_content, Note_segdir, …). */
@Fts4
@Entity
data class Note(@PrimaryKey @ColumnInfo(name = "rowid") val rowid: Int = 0, val body: String)

@DatabaseView("SELECT id, name, joinedAt FROM User WHERE active = 1")
data class ActiveUser(val id: Long, val name: String, val joinedAt: Date?)

/**
 * Both sides of the writer's invariant in one row. Reading it is one statement, so the two numbers must always match;
 * a mismatch would show a half-applied transaction.
 */
@DatabaseView("SELECT (SELECT count(*) FROM Ledger) AS ledgerRows, rows AS counterRows FROM Counter WHERE id = 1")
data class LedgerCheck(val ledgerRows: Long, val counterRows: Long)

class Converters {
    @TypeConverter
    fun fromDate(date: Date?): Long? = date?.time

    @TypeConverter
    fun toDate(time: Long?): Date? = time?.let(::Date)
}

@Dao
abstract class SampleDao {
    @Insert
    abstract fun insertUsers(users: List<User>)

    @Insert
    abstract fun insertNotes(notes: List<Note>)

    @Insert
    abstract fun insertItems(items: List<Item>)

    @Insert
    abstract fun insertBlob(blob: BlobRow)

    @Insert
    abstract fun insertLedger(rows: List<Ledger>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract fun insertCounter(counter: Counter)

    @Query("UPDATE Counter SET rows = rows + :count WHERE id = 1")
    abstract fun raiseCounter(count: Int)

    @Query("SELECT count(*) FROM User")
    abstract fun userCount(): Long

    @Query("SELECT count(*) FROM Item")
    abstract fun itemCount(): Long

    @Query("SELECT count(*) FROM BlobRow")
    abstract fun blobCount(): Long

    @Query("SELECT * FROM LedgerCheck")
    abstract fun ledgerCheck(): LedgerCheck?

    @RawQuery
    abstract fun text(query: RoomRawQuery): String

    /** Adds [count] ledger rows and raises the counter by as much, in one transaction. */
    @Transaction
    open fun writeLedger(count: Int) {
        insertLedger(List(count) { Ledger(amount = it.toLong()) })
        raiseCounter(count)
    }

    /** `ok`, or what SQLite found wrong. */
    fun integrityCheck(): String = text(RoomRawQuery("PRAGMA integrity_check"))
}

@Database(
    entities = [User::class, Ledger::class, Counter::class, Item::class, BlobRow::class, Note::class],
    views = [ActiveUser::class, LedgerCheck::class],
    version = 1,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class SampleDatabase : RoomDatabase() {
    abstract fun dao(): SampleDao
}
