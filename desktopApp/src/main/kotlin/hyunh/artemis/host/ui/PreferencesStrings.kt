package hyunh.artemis.host.ui

import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.host.storage.preferences.ProtoReading
import hyunh.artemis.host.storage.preferences.StoredValue
import hyunh.artemis.host.storage.preferences.WireType

/**
 * The texts of the preferences screen, in each language. Kept apart from [Strings] so the screen's texts live with the
 * screen; [Strings] includes them, so a text missing in one language still fails to compile.
 *
 * Names from Android and protobuf (DataStore, SharedPreferences, value types such as `Set<String>`, wire types such as
 * `varint`, and readings such as `sint`) are the same in every language, like attribute names in the layout screen.
 */
interface PreferencesStrings {
    val noPreferenceFiles: String
    val selectPreferenceFile: String
    val noKeySelected: String

    /** A group in the list of stores that has nothing in it. */
    val noStoresInGroup: String

    /** The selected store has not been read, for instance because reading it failed. */
    val storeNotRead: String
    val noKeys: String
    val noFields: String

    /** The reply was cut at its size limit. */
    fun keysCut(shown: Int, total: Int): String
    fun fieldsCut(shown: Int): String

    /** What the Proto DataStore view shows, since it is read without the schema. */
    val protoNote: String

    /** The file is larger than the app sends ([limit]), so it was not read. */
    fun tooLarge(size: String, limit: String): String

    /** The file does not have the format of its [kind]. */
    fun unreadable(kind: PreferencesKind, size: String): String

    val keyColumn: String
    val typeColumn: String
    val valueColumn: String
    val fieldColumn: String
    val wireTypeColumn: String
    val otherReadingsColumn: String

    /** A value of a type this Host does not know, in [field] of the DataStore's value message. */
    fun unknownType(field: Int): String

    /** A nested message of [fieldCount] fields. */
    fun protoMessage(fieldCount: Int): String

    /** A length-delimited value as plain bytes. */
    fun protoBytes(size: Int): String

    /** Some of a string set's items were left out at the value limit. */
    fun itemsCut(shown: Int, total: Int): String
}

object EnglishPreferencesStrings : PreferencesStrings {
    override val noPreferenceFiles = "No DataStore or SharedPreferences files."
    override val selectPreferenceFile = "Select a file on the left to see its keys and values."
    override val noKeySelected = "Select a key to see its value."
    override val noStoresInGroup = "None"
    override val storeNotRead = "This file has not been read. Refresh to read it."
    override val noKeys = "No keys."
    override val noFields = "No fields."
    override fun keysCut(shown: Int, total: Int) = "Showing the first $shown of $total keys. The rest did not fit in one reply."
    override fun fieldsCut(shown: Int) = "Showing the first $shown fields."
    override val protoNote =
        "Read without the schema: field numbers and raw values. A value that can be read more than one way lists the other readings."
    override fun tooLarge(size: String, limit: String) = "This file is $size, over the $limit the app sends, so its content is not shown."
    override fun unreadable(kind: PreferencesKind, size: String) = when (kind) {
        PreferencesKind.PreferencesDataStore -> "This file ($size) cannot be read as a Preferences DataStore file."
        PreferencesKind.ProtoDataStore -> "This file ($size) cannot be read as a protobuf message."
        PreferencesKind.SharedPreferences -> "This file ($size) cannot be read."
    }
    override val keyColumn = "Key"
    override val typeColumn = "Type"
    override val valueColumn = "Value"
    override val fieldColumn = "Field"
    override val wireTypeColumn = "Wire type"
    override val otherReadingsColumn = "Other readings"
    override fun unknownType(field: Int) = "Unknown (field $field)"
    override fun protoMessage(fieldCount: Int) = if (fieldCount == 1) "message (1 field)" else "message ($fieldCount fields)"
    override fun protoBytes(size: Int) = if (size == 1) "1 byte" else "$size bytes"
    override fun itemsCut(shown: Int, total: Int) = "Showing $shown of $total items."
}

object KoreanPreferencesStrings : PreferencesStrings {
    override val noPreferenceFiles = "DataStore와 SharedPreferences 파일이 없습니다."
    override val selectPreferenceFile = "왼쪽에서 파일을 고르면 키와 값이 보입니다."
    override val noKeySelected = "키를 고르면 값이 보입니다."
    override val noStoresInGroup = "없음"
    override val storeNotRead = "이 파일을 아직 읽지 못했습니다. 새로고침하면 읽습니다."
    override val noKeys = "키가 없습니다."
    override val noFields = "필드가 없습니다."
    override fun keysCut(shown: Int, total: Int) = "키 ${total}개 중 앞 ${shown}개를 보입니다. 나머지는 한 번의 응답에 담기지 않았습니다."
    override fun fieldsCut(shown: Int) = "앞 ${shown}개 필드를 보입니다."
    override val protoNote =
        "스키마 없이 읽었습니다. 필드 번호와 원시 값을 보이며, 여러 가지로 읽힐 수 있는 값은 다른 해석을 함께 보입니다."
    override fun tooLarge(size: String, limit: String) = "이 파일은 ${size}로, 앱이 보내는 상한 ${limit}보다 커서 내용을 보이지 않습니다."
    override fun unreadable(kind: PreferencesKind, size: String) = when (kind) {
        PreferencesKind.PreferencesDataStore -> "이 파일($size)은 Preferences DataStore 파일로 읽을 수 없습니다."
        PreferencesKind.ProtoDataStore -> "이 파일($size)은 protobuf 메시지로 읽을 수 없습니다."
        PreferencesKind.SharedPreferences -> "이 파일($size)은 읽을 수 없습니다."
    }
    override val keyColumn = "키"
    override val typeColumn = "타입"
    override val valueColumn = "값"
    override val fieldColumn = "필드"
    override val wireTypeColumn = "wire 타입"
    override val otherReadingsColumn = "다른 해석"
    override fun unknownType(field: Int) = "알 수 없음 (필드 $field)"
    override fun protoMessage(fieldCount: Int) = "message (필드 ${fieldCount}개)"
    override fun protoBytes(size: Int) = "${size}바이트"
    override fun itemsCut(shown: Int, total: Int) = "항목 ${total}개 중 ${shown}개를 보입니다."
}

/** The name of a value's type, as in Kotlin. */
fun PreferencesStrings.typeName(value: StoredValue): String = when (value) {
    is StoredValue.BooleanValue -> "Boolean"
    is StoredValue.IntValue -> "Int"
    is StoredValue.LongValue -> "Long"
    is StoredValue.FloatValue -> "Float"
    is StoredValue.DoubleValue -> "Double"
    is StoredValue.Text -> "String"
    is StoredValue.TextSet -> "Set<String>"
    is StoredValue.Bytes -> "ByteArray"
    is StoredValue.Unknown -> unknownType(value.field)
}

/** The kind of a DataStore, beside its name in the list. */
fun preferencesKindLabel(kind: PreferencesKind): String = when (kind) {
    PreferencesKind.PreferencesDataStore -> "Preferences"
    PreferencesKind.ProtoDataStore -> "Proto"
    PreferencesKind.SharedPreferences -> "SharedPreferences"
}

/** The name of a protobuf wire type. */
fun wireTypeName(type: WireType): String = when (type) {
    WireType.Varint -> "varint"
    WireType.Fixed64 -> "fixed64"
    WireType.LengthDelimited -> "length-delimited"
    WireType.Fixed32 -> "fixed32"
}

/** Longest text drawn in one table cell. The details panel shows the whole value. */
private const val CELL_CHARS = 300

/** A value on one line, for a table cell. */
fun cellText(value: StoredValue): String = when (value) {
    is StoredValue.BooleanValue -> value.value.toString()
    is StoredValue.IntValue -> value.value.toString()
    is StoredValue.LongValue -> value.value.toString()
    is StoredValue.FloatValue -> value.value.toString()
    is StoredValue.DoubleValue -> value.value.toString()
    is StoredValue.Text -> oneLine(value.value)
    is StoredValue.TextSet -> oneLine(value.items.joinToString(", ", "[", "]"))
    is StoredValue.Bytes -> value.bytes.take(32).joinToString(" ") { "%02x".format(it) } + if (value.originalSize > 32) " …" else ""
    is StoredValue.Unknown -> ""
}

/** A Proto DataStore reading on one line: its value only for the field's value column, with its type for the others. */
fun PreferencesStrings.readingText(reading: ProtoReading, withType: Boolean): String = when (reading) {
    is ProtoReading.Scalar -> if (withType) "${reading.type} ${reading.value}" else reading.value
    is ProtoReading.Text -> (if (withType) "string " else "") + "\"" + oneLine(reading.value) + "\""
    is ProtoReading.Message -> protoMessage(reading.fieldCount)
    is ProtoReading.PackedVarints ->
        "packed " + reading.values.take(16).joinToString(", ", "[", if (reading.count > 16) ", …]" else "]")
    is ProtoReading.Bytes -> protoBytes(reading.size)
}

private fun oneLine(text: String): String {
    val head = if (text.length > CELL_CHARS) text.take(CELL_CHARS) + "…" else text
    return head.replace("\r\n", "↵").replace('\n', '↵').replace('\r', '↵')
}
