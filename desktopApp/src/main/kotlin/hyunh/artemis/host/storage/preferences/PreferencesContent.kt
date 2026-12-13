package hyunh.artemis.host.storage.preferences

import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesLimits
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceValue
import hyunh.artemis.core.cutUtf8
import hyunh.artemis.core.stringSetWithin

/** A key-value store in the list, by what identifies it across reads. */
data class StoreRef(val kind: PreferencesKind, val name: String)

/** A value of a Preferences DataStore or SharedPreferences, with its type. Long values are cut ([PreferencesLimits]). */
sealed interface StoredValue {
    data class BooleanValue(val value: Boolean) : StoredValue

    data class IntValue(val value: Int) : StoredValue

    data class LongValue(val value: Long) : StoredValue

    data class FloatValue(val value: Float) : StoredValue

    data class DoubleValue(val value: Double) : StoredValue

    /** @property originalBytes the size in UTF-8 if [value] is only its beginning; `null` if complete */
    data class Text(val value: String, val originalBytes: Long? = null) : StoredValue

    /**
     * @property originalBytes the total size of the items in UTF-8 if they were cut; `null` if complete
     * @property originalItems the number of items if some were left out; `null` if all are here
     */
    data class TextSet(val items: List<String>, val originalBytes: Long? = null, val originalItems: Int? = null) : StoredValue

    /** @property originalSize the size of the value; larger than [bytes] if they are only its beginning */
    class Bytes(val bytes: ByteArray, val originalSize: Long = bytes.size.toLong()) : StoredValue {
        override fun equals(other: Any?) = other is Bytes && bytes.contentEquals(other.bytes) && originalSize == other.originalSize

        override fun hashCode() = bytes.contentHashCode() * 31 + originalSize.hashCode()

        override fun toString() = "Bytes(${bytes.size} of $originalSize)"
    }

    /** A value of a type this Host does not know, held in [field] of a newer DataStore's value message. */
    data class Unknown(val field: Int) : StoredValue
}

data class KeyValueEntry(val key: String, val value: StoredValue)

/**
 * How a field of a Proto DataStore can be read without its schema. A field usually has more than one; the first is
 * shown as its value and the rest beside it.
 */
sealed interface ProtoReading {
    /** A number or truth value, with the protobuf type it reads as ([type] such as `int`, `sint`, `double`). */
    data class Scalar(val type: String, val value: String) : ProtoReading

    /** @property originalBytes the size in UTF-8 if [value] is only its beginning; `null` if complete */
    data class Text(val value: String, val originalBytes: Long? = null) : ProtoReading

    /** A nested message of [fieldCount] fields. When it is the field's first reading, its fields follow as rows. */
    data class Message(val fieldCount: Int) : ProtoReading

    /** A packed repeated field of varints. [values] are the first of [count]. */
    data class PackedVarints(val values: List<Long>, val count: Int) : ProtoReading

    data class Bytes(val size: Int) : ProtoReading
}

/**
 * One field of a Proto DataStore. Nested messages are flattened: their fields follow the field that holds them, one
 * [depth] deeper.
 *
 * @property id unique in the file, and the same for the same place after reading again: each field's number from the
 *   top, with its occurrence among fields of the same number, as in `4.1` or `3#1`
 * @property path the field numbers from the top, as in `4.1`
 * @property bytes the value's bytes if it is length-delimited (up to the value limit), for showing as hexadecimal
 * @property size the value's size in bytes if it is length-delimited
 */
data class ProtoRow(
    val id: String,
    val path: String,
    val depth: Int,
    val wireType: WireType,
    val readings: List<ProtoReading>,
    val bytes: StoredValue.Bytes? = null,
)

/** What the content area shows for the selected store. */
sealed interface PreferencesContent {
    val ref: StoreRef

    /**
     * Keys and values of a Preferences DataStore or SharedPreferences, sorted by key.
     *
     * @property totalEntries the number of entries in the store; larger than [entries] if the reply was cut at its limit
     */
    data class Entries(override val ref: StoreRef, val entries: List<KeyValueEntry>, val totalEntries: Int = entries.size) :
        PreferencesContent

    /** The fields of a Proto DataStore. [truncated] if there were more than the rows shown. */
    data class ProtoFields(override val ref: StoreRef, val rows: List<ProtoRow>, val truncated: Boolean = false) : PreferencesContent

    /** The file is larger than the SDK reads; only its size is known. */
    data class TooLarge(override val ref: StoreRef, val sizeBytes: Long) : PreferencesContent

    /** The file does not have the format of its kind, so its content is not shown. */
    data class Unreadable(override val ref: StoreRef, val sizeBytes: Long) : PreferencesContent
}

/** The content of the store a reply carries. Never throws: a file that does not parse becomes [PreferencesContent.Unreadable]. */
fun contentOf(reply: PreferencesMessage.DataStoreFile): PreferencesContent {
    val ref = StoreRef(reply.kind, reply.name)
    if (reply.tooLarge) return PreferencesContent.TooLarge(ref, reply.sizeBytesOnDevice)
    return try {
        when (reply.kind) {
            PreferencesKind.PreferencesDataStore -> PreferencesContent.Entries(ref, readPreferenceMap(reply.content))
            PreferencesKind.ProtoDataStore -> readProtoFields(ref, reply.content)
            PreferencesKind.SharedPreferences -> PreferencesContent.Unreadable(ref, reply.sizeBytesOnDevice)
        }
    } catch (_: WireFormatException) {
        PreferencesContent.Unreadable(ref, reply.sizeBytesOnDevice)
    }
}

fun contentOf(reply: PreferencesMessage.SharedPreferencesFile): PreferencesContent.Entries = PreferencesContent.Entries(
    StoreRef(PreferencesKind.SharedPreferences, reply.name),
    reply.entries.map { entry ->
        val value = when (val v = entry.value) {
            is SharedPreferenceValue.Text -> StoredValue.Text(v.value, v.originalBytes)
            is SharedPreferenceValue.IntValue -> StoredValue.IntValue(v.value)
            is SharedPreferenceValue.LongValue -> StoredValue.LongValue(v.value)
            is SharedPreferenceValue.FloatValue -> StoredValue.FloatValue(v.value)
            is SharedPreferenceValue.BooleanValue -> StoredValue.BooleanValue(v.value)
            is SharedPreferenceValue.StringSet -> StoredValue.TextSet(v.items, v.originalBytes, v.originalItems)
        }
        KeyValueEntry(entry.key, value)
    },
    reply.totalEntries,
)

/**
 * The entries of a Preferences DataStore file, sorted by key. The file is DataStore's `PreferenceMap`:
 * `map<string, Value> preferences = 1`, where `Value` is a oneof of boolean 1, float 2, integer 3, long 4, string 5,
 * string_set 6 (`repeated string strings = 1`), double 7 and bytes 8.
 *
 * @throws WireFormatException if the bytes are not such a file
 */
fun readPreferenceMap(bytes: ByteArray): List<KeyValueEntry> {
    // A key stored twice keeps the last value, as when protobuf reads a map.
    val entries = linkedMapOf<String, StoredValue>()
    for (field in readWireFields(bytes)) {
        if (field !is WireField.LengthDelimited || field.number != 1) throw WireFormatException("Not a preferences map")
        var key = ""
        var value: StoredValue? = null
        for (part in readWireFields(field.bytes)) {
            when {
                part.number == 1 && part is WireField.LengthDelimited -> key = part.bytes.decodeToString()
                part.number == 2 && part is WireField.LengthDelimited -> value = readPreferenceValue(part.bytes)
                part.number == 1 || part.number == 2 -> throw WireFormatException("Unexpected map entry field")
            }
        }
        entries[key] = value ?: StoredValue.Unknown(0)
    }
    return entries.map { (key, value) -> KeyValueEntry(key, value) }.sortedBy { it.key }
}

private fun readPreferenceValue(bytes: ByteArray): StoredValue {
    var value: StoredValue = StoredValue.Unknown(0)
    // The oneof keeps the last field set.
    for (field in readWireFields(bytes)) {
        value = when (field.number) {
            1 -> StoredValue.BooleanValue(field.varint() != 0L)
            2 -> StoredValue.FloatValue(Float.fromBits(field.fixed32()))
            3 -> StoredValue.IntValue(field.varint().toInt())
            4 -> StoredValue.LongValue(field.varint())
            5 -> field.lengthDelimited().decodeToString().cutUtf8(PreferencesLimits.VALUE_BYTES)
                .let { (text, original) -> StoredValue.Text(text, original) }
            6 -> {
                val items = readWireFields(field.lengthDelimited())
                    .filter { it.number == 1 }
                    .map { it.lengthDelimited().decodeToString() }
                    .sorted()
                stringSetWithin(items, PreferencesLimits.VALUE_BYTES)
                    .let { StoredValue.TextSet(it.items, it.originalBytes, it.originalItems) }
            }
            7 -> StoredValue.DoubleValue(Double.fromBits(field.fixed64()))
            8 -> field.lengthDelimited().let { StoredValue.Bytes(it.copyOf(minOf(it.size, PreferencesLimits.VALUE_BYTES)), it.size.toLong()) }
            else -> StoredValue.Unknown(field.number)
        }
    }
    return value
}

private fun WireField.varint() = (this as? WireField.Varint)?.raw ?: throw WireFormatException("Field $number is not a varint")

private fun WireField.fixed32() = (this as? WireField.Fixed32)?.raw ?: throw WireFormatException("Field $number is not fixed32")

private fun WireField.fixed64() = (this as? WireField.Fixed64)?.raw ?: throw WireFormatException("Field $number is not fixed64")

private fun WireField.lengthDelimited() =
    (this as? WireField.LengthDelimited)?.bytes ?: throw WireFormatException("Field $number is not length-delimited")

/** The most rows of a Proto DataStore shown, so a huge file cannot flood the screen. */
const val MAX_PROTO_ROWS = 10_000

/** Nested messages deeper than this are shown as bytes. */
const val MAX_PROTO_DEPTH = 32

/** Packed values kept for showing. */
private const val MAX_PACKED_VALUES = 1_000

/**
 * The fields of a Proto DataStore file, read without its schema.
 *
 * @throws WireFormatException if the bytes are not a protobuf message
 */
fun readProtoFields(ref: StoreRef, bytes: ByteArray): PreferencesContent.ProtoFields {
    val rows = mutableListOf<ProtoRow>()
    val complete = addRows(rows, readWireFields(bytes), idPrefix = "", pathPrefix = "", depth = 0)
    return PreferencesContent.ProtoFields(ref, rows, truncated = !complete)
}

/** Adds the rows of [fields] and their nested fields. Returns `false` if it stopped at [MAX_PROTO_ROWS]. */
private fun addRows(rows: MutableList<ProtoRow>, fields: List<WireField>, idPrefix: String, pathPrefix: String, depth: Int): Boolean {
    val seen = mutableMapOf<Int, Int>()
    for (field in fields) {
        if (rows.size >= MAX_PROTO_ROWS) return false
        val occurrence = seen.merge(field.number, 1, Int::plus)!! - 1
        val id = idPrefix + field.number + (if (occurrence > 0) "#$occurrence" else "")
        val path = pathPrefix + field.number
        when (field) {
            is WireField.Varint -> rows += ProtoRow(id, path, depth, WireType.Varint, varintReadings(field.raw))
            is WireField.Fixed64 -> rows += ProtoRow(id, path, depth, WireType.Fixed64, fixed64Readings(field.raw))
            is WireField.Fixed32 -> rows += ProtoRow(id, path, depth, WireType.Fixed32, fixed32Readings(field.raw))
            is WireField.LengthDelimited -> {
                val bytes = field.bytes
                val shown = StoredValue.Bytes(bytes.copyOf(minOf(bytes.size, PreferencesLimits.VALUE_BYTES)), bytes.size.toLong())
                val text = printableText(bytes)
                val nested = if (depth + 1 < MAX_PROTO_DEPTH && bytes.isNotEmpty()) {
                    try {
                        readWireFields(bytes)
                    } catch (_: WireFormatException) {
                        null
                    }
                } else {
                    null
                }
                val readings = buildList {
                    when {
                        text != null -> {
                            val (cut, original) = text.cutUtf8(PreferencesLimits.VALUE_BYTES)
                            add(ProtoReading.Text(cut, original))
                            if (nested != null) add(ProtoReading.Message(nested.size))
                        }
                        nested != null -> add(ProtoReading.Message(nested.size))
                        else -> readPackedVarints(bytes)?.takeIf { it.isNotEmpty() }?.let {
                            add(ProtoReading.Bytes(bytes.size))
                            add(ProtoReading.PackedVarints(it.take(MAX_PACKED_VALUES), it.size))
                        }
                    }
                    if (none { it is ProtoReading.Bytes }) add(ProtoReading.Bytes(bytes.size))
                }
                rows += ProtoRow(id, path, depth, WireType.LengthDelimited, readings, shown)
                // Only a field that does not read as text is unfolded, so text that happens to parse is not split up.
                if (text == null && nested != null) {
                    if (!addRows(rows, nested, "$id.", "$path.", depth + 1)) return false
                }
            }
        }
    }
    return true
}

private fun varintReadings(raw: Long) = buildList {
    add(ProtoReading.Scalar("int", raw.toString()))
    if (raw < 0) add(ProtoReading.Scalar("uint64", raw.toULong().toString()))
    if (raw != 0L) add(ProtoReading.Scalar("sint", raw.zigzag().toString()))
    if (raw == 0L || raw == 1L) add(ProtoReading.Scalar("bool", (raw == 1L).toString()))
}

private fun fixed64Readings(raw: Long) = buildList {
    add(ProtoReading.Scalar("int64", raw.toString()))
    if (raw < 0) add(ProtoReading.Scalar("uint64", raw.toULong().toString()))
    add(ProtoReading.Scalar("double", Double.fromBits(raw).toString()))
}

private fun fixed32Readings(raw: Int) = buildList {
    add(ProtoReading.Scalar("int32", raw.toString()))
    if (raw < 0) add(ProtoReading.Scalar("uint32", raw.toUInt().toString()))
    add(ProtoReading.Scalar("float", Float.fromBits(raw).toString()))
}
