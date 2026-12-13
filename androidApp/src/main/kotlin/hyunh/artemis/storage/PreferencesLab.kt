package hyunh.artemis.storage

import android.annotation.SuppressLint
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.dataStoreFile
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.first
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * The key-value stores the Host's preferences screen reads: Preferences DataStore, Proto DataStore and
 * SharedPreferences, written the way an app would.
 *
 * A DataStore must be created once per file in a process, so the instances live here for the whole process.
 */
class PreferencesLab private constructor(private val context: Context) {
    private fun preferences(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.preferencesDataStoreFile(name) })

    private val settings = preferences("settings")
    private val bigValue = preferences("big_value")
    private val manyKeys = preferences("many_keys")
    private val counterStore = preferences("counters")
    private val profile = DataStoreFactory.create(serializer = RawBytesSerializer, produceFile = { context.dataStoreFile("profile.pb") })

    private val samplePrefs get() = context.getSharedPreferences("sample_prefs", Context.MODE_PRIVATE)
    private val bigPrefs get() = context.getSharedPreferences("big_prefs", Context.MODE_PRIVATE)
    private val counterPrefs get() = context.getSharedPreferences("counters", Context.MODE_PRIVATE)

    /** Writes every sample store. Call off the main thread; it writes a few megabytes. */
    @SuppressLint("ApplySharedPref") // Written at once, off the main thread, so the files are complete when it returns.
    suspend fun writeSamples() {
        // Preferences DataStore with all eight value types (SMP-STO-10).
        settings.edit {
            it[booleanPreferencesKey("boolean")] = true
            it[floatPreferencesKey("float")] = 1.25f
            it[intPreferencesKey("int")] = -42
            it[longPreferencesKey("long")] = Long.MIN_VALUE
            it[stringPreferencesKey("string")] = "한글과 \"따옴표\", <xml> & 'quotes'"
            it[stringPreferencesKey("empty_string")] = ""
            it[stringPreferencesKey("multiline")] = "first line\nsecond line"
            it[stringSetPreferencesKey("string_set")] = setOf("alpha", "beta", "감마")
            it[doublePreferencesKey("double")] = 0.1
            it[byteArrayPreferencesKey("bytes")] = ByteArray(32) { i -> (i * 7).toByte() }
        }
        // A value over the Host's value limit (1MB), and a store with 2,000 keys.
        bigValue.edit { it[stringPreferencesKey("one_megabyte")] = "0123456789abcdef".repeat(65_536) }
        manyKeys.edit { prefs -> repeat(2_000) { prefs[stringPreferencesKey("key_%04d".format(it))] = "value $it" } }

        // Proto DataStore written without a protobuf runtime (SMP-STO-11).
        profile.updateData { sampleProfile() }

        // SharedPreferences with all six value types, an empty string and XML special characters (SMP-STO-12).
        samplePrefs.edit()
            .putString("string", "<tag attr=\"v\"> & 'apostrophe' 한글")
            .putString("empty_string", "")
            .putInt("int", -7)
            .putLong("long", Long.MAX_VALUE)
            .putFloat("float", 3.5f)
            .putBoolean("boolean", true)
            .putStringSet("string_set", setOf("one", "two", "three"))
            .commit()
        // 5,000 keys, about 1MB.
        bigPrefs.edit().apply {
            repeat(5_000) { putString("key_%04d".format(it), "v".repeat(200) + it) }
        }.commit()
        writeUnusedPrefs()
    }

    /**
     * A SharedPreferences file the app never opens: written as XML directly, so the framework does not load it into this
     * process until something reads it through the framework.
     */
    private fun writeUnusedPrefs() {
        val file = File(context.dataDir, "shared_prefs/unused_prefs.xml")
        file.parentFile?.mkdirs()
        file.writeText(
            buildString {
                append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n")
                append("    <string name=\"note\">The app never opens this file</string>\n")
                repeat(5_000) { append("    <string name=\"key_%04d\">%s</string>\n".format(it, "u".repeat(200))) }
                append("</map>\n")
            },
        )
    }

    /** The counters on screen, as the app reads them now. */
    suspend fun counters(): Counters = Counters(
        apply = counterPrefs.getInt("apply_counter", 0),
        commit = counterPrefs.getInt("commit_counter", 0),
        dataStore = counterStore.data.first()[COUNTER] ?: 0,
    )

    /**
     * Adds one to each counter: with `apply()` (written to disk later), with `commit()` (written now) and in DataStore
     * (SMP-STO-13). Call off the main thread.
     */
    @SuppressLint("ApplySharedPref") // The scenario compares commit() with apply(). Runs off the main thread.
    suspend fun count() {
        val prefs = counterPrefs
        prefs.edit().putInt("apply_counter", prefs.getInt("apply_counter", 0) + 1).apply()
        prefs.edit().putInt("commit_counter", prefs.getInt("commit_counter", 0) + 1).commit()
        counterStore.edit { it[COUNTER] = (it[COUNTER] ?: 0) + 1 }
    }

    data class Counters(val apply: Int, val commit: Int, val dataStore: Int)

    companion object {
        private val COUNTER = intPreferencesKey("counter")

        // Holds only the application context, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: PreferencesLab? = null

        fun get(context: Context): PreferencesLab =
            instance ?: synchronized(this) { instance ?: PreferencesLab(context.applicationContext).also { instance = it } }
    }
}

/** Keeps a Proto DataStore's content as its encoded bytes, so no protobuf runtime is needed. */
private object RawBytesSerializer : Serializer<ByteArray> {
    override val defaultValue: ByteArray = ByteArray(0)

    override suspend fun readFrom(input: InputStream): ByteArray = input.readBytes()

    override suspend fun writeTo(t: ByteArray, output: OutputStream) = output.write(t)
}

/**
 * A profile message encoded by hand, as protobuf generated code would encode this schema:
 *
 * ```proto
 * message Profile {
 *   string name = 1;            // "Hyun"
 *   sint32 age_delta = 2;       // -19
 *   repeated string tags = 3;   // "tag1", "tag2"
 *   Address address = 4;        // { string city = 1; sint32 zip = 2; } = { "Seoul", -123 }
 *   double ratio = 5;           // 0.5
 *   float scale = 6;            // 1.25
 *   bool active = 7;            // true
 *   bytes avatar = 8;           // 16 bytes
 *   int64 balance = 9;          // -1
 *   Level level = 10;           // enum value 2
 *   repeated int32 scores = 11; // packed [1, 2, 300]
 *   string note = 12;           // "" (written although proto3 would skip it)
 * }
 * ```
 */
private fun sampleProfile(): ByteArray = WireWriter().apply {
    string(1, "Hyun")
    varint(2, zigzag(-19))
    string(3, "tag1")
    string(3, "tag2")
    bytes(4, WireWriter().apply { string(1, "Seoul"); varint(2, zigzag(-123)) }.toByteArray())
    fixed64(5, 0.5.toRawBits())
    fixed32(6, 1.25f.toRawBits())
    varint(7, 1)
    bytes(8, ByteArray(16) { it.toByte() })
    varint(9, -1)
    varint(10, 2)
    bytes(11, WireWriter().apply { rawVarint(1); rawVarint(2); rawVarint(300) }.toByteArray())
    string(12, "")
}.toByteArray()

private fun zigzag(value: Int): Long = ((value shl 1) xor (value shr 31)).toLong() and 0xffffffffL

/** Writes protobuf wire format: tags, varints, fixed values and length-delimited values. */
private class WireWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long) {
        tag(field, 0)
        rawVarint(value)
    }

    fun fixed64(field: Int, value: Long) {
        tag(field, 1)
        repeat(8) { out.write((value ushr (8 * it)).toInt() and 0xff) }
    }

    fun fixed32(field: Int, value: Int) {
        tag(field, 5)
        repeat(4) { out.write((value ushr (8 * it)) and 0xff) }
    }

    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        rawVarint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray())

    fun rawVarint(value: Long) {
        var v = value
        while (v and 0x7fL.inv() != 0L) {
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wireType: Int) = rawVarint(((field shl 3) or wireType).toLong())

    fun toByteArray(): ByteArray = out.toByteArray()
}
