package hyunh.artemis.core

/**
 * Messages of the preferences inspector: the Host reads the app's key-value stores (Preferences DataStore, Proto
 * DataStore and SharedPreferences) through the SDK.
 *
 * Every message carries the [requestId] of the request it belongs to; replies use the id of their request. The codec
 * puts all of them into the area's single envelope field, so new messages are added here and in the area's codec only.
 */
sealed interface PreferencesMessage : Message {
    val requestId: Long

    /** Host → SDK. Asks for the app's key-value stores. */
    data class ListRequest(override val requestId: Long) : PreferencesMessage

    /** SDK → Host. The request could not be handled, for [reason] (shown in the Host as is). */
    data class Failed(override val requestId: Long, val reason: String) : PreferencesMessage, Reply

    /** SDK → Host. Reply to [ListRequest]: the key-value stores in the app's default locations. */
    data class FileList(override val requestId: Long, val files: List<PreferencesFileInfo>) : PreferencesMessage, Reply {
        override val sizeBytes: Long get() = files.sumOf { it.name.length.toLong() * 3 + 16 }
    }

    /** Host → SDK. Asks for the content of one store from the list. */
    data class FileRequest(override val requestId: Long, val kind: PreferencesKind, val name: String) : PreferencesMessage

    /**
     * SDK → Host. Reply to [FileRequest] for a DataStore: the file's bytes, which the Host interprets.
     *
     * @property sizeBytesOnDevice size of the file on the device
     * @property content the whole file, or empty if it is larger than the limit and was not read ([tooLarge])
     */
    class DataStoreFile(
        override val requestId: Long,
        val kind: PreferencesKind,
        val name: String,
        val sizeBytesOnDevice: Long,
        val content: ByteArray,
        val tooLarge: Boolean,
    ) : PreferencesMessage, Reply {
        override val sizeBytes: Long get() = content.size.toLong()

        // ByteArray compares by reference, not content, so implement these by hand instead of using a data class.
        override fun equals(other: Any?): Boolean = other is DataStoreFile && requestId == other.requestId &&
            kind == other.kind && name == other.name && sizeBytesOnDevice == other.sizeBytesOnDevice &&
            content.contentEquals(other.content) && tooLarge == other.tooLarge

        override fun hashCode(): Int = (requestId.hashCode() * 31 + name.hashCode()) * 31 + content.contentHashCode()

        override fun toString(): String =
            "DataStoreFile(requestId=$requestId, kind=$kind, name=$name, size=$sizeBytesOnDevice, content=${content.size} bytes, tooLarge=$tooLarge)"
    }

    /**
     * SDK → Host. Reply to [FileRequest] for SharedPreferences: the values the app reads now, sorted by key.
     *
     * @property entries entries up to the reply's size limit
     * @property totalEntries number of entries in the store; larger than [entries] if the size limit cut the rest
     */
    data class SharedPreferencesFile(
        override val requestId: Long,
        val name: String,
        val entries: List<SharedPreferenceEntry>,
        val totalEntries: Int,
    ) : PreferencesMessage, Reply {
        override val sizeBytes: Long get() = entries.sumOf { it.sizeBytes }
    }
}

/** The kinds of key-value stores. */
enum class PreferencesKind { PreferencesDataStore, ProtoDataStore, SharedPreferences }

/**
 * A key-value store in the app.
 *
 * @property name DataStore: the file name. SharedPreferences: the name the app opens it by (the file name without ".xml")
 * @property sizeBytes size of the file on the device
 */
data class PreferencesFileInfo(val kind: PreferencesKind, val name: String, val sizeBytes: Long)

/** One SharedPreferences entry. */
data class SharedPreferenceEntry(val key: String, val value: SharedPreferenceValue) {
    /** Rough size of the entry in a message, for size limits. */
    val sizeBytes: Long get() = key.length.toLong() * 3 + value.sizeBytes + 16
}

/** A SharedPreferences value, with its type. */
sealed interface SharedPreferenceValue {
    /** Rough size of the value in a message, for size limits. */
    val sizeBytes: Long

    /**
     * @property originalBytes the value's size in UTF-8 bytes if it was cut at the value limit; `null` if complete
     */
    data class Text(val value: String, val originalBytes: Long? = null) : SharedPreferenceValue {
        override val sizeBytes: Long get() = value.length.toLong() * 3
    }

    data class IntValue(val value: Int) : SharedPreferenceValue {
        override val sizeBytes: Long get() = 5
    }

    data class LongValue(val value: Long) : SharedPreferenceValue {
        override val sizeBytes: Long get() = 10
    }

    data class FloatValue(val value: Float) : SharedPreferenceValue {
        override val sizeBytes: Long get() = 4
    }

    data class BooleanValue(val value: Boolean) : SharedPreferenceValue {
        override val sizeBytes: Long get() = 1
    }

    /**
     * @property originalBytes the total size of the items in UTF-8 bytes if they were cut at the value limit; `null` if
     *   complete
     * @property originalItems the number of items if some were dropped at the value limit; `null` if all are here
     */
    data class StringSet(
        val items: List<String>,
        val originalBytes: Long? = null,
        val originalItems: Int? = null,
    ) : SharedPreferenceValue {
        override val sizeBytes: Long get() = items.sumOf { it.length.toLong() * 3 + 2 }
    }
}

/** Size limits of the preferences inspector, shared so the SDK and the Host cut values the same way. */
object PreferencesLimits {
    /** The largest string, string set or byte array shown for one value, in bytes (UTF-8 for strings). */
    const val VALUE_BYTES: Int = 64 * 1024

    /** The largest SharedPreferences reply, in UTF-8 bytes of keys and values. */
    const val REPLY_BYTES: Int = 4 * 1024 * 1024

    /** The largest DataStore file the SDK reads. Larger ones are listed with their size but not read. */
    const val DATA_STORE_FILE_BYTES: Int = 4 * 1024 * 1024
}

/** Size of this string in UTF-8. An unpaired surrogate counts as the 3 bytes of a replacement character. */
fun String.utf8Size(): Long {
    var size = 0L
    var i = 0
    while (i < length) {
        val pair = this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()
        size += utf8Bytes(this[i], pair)
        i += if (pair) 2 else 1
    }
    return size
}

/**
 * The longest beginning of this string that fits in [maxBytes] of UTF-8, never splitting a surrogate pair, and the
 * string's full size in UTF-8 if it was cut (`null` if it fits).
 */
fun String.cutUtf8(maxBytes: Int): Pair<String, Long?> {
    // Even at 4 bytes per character it fits.
    if (length.toLong() * 4 <= maxBytes) return this to null
    val total = utf8Size()
    if (total <= maxBytes) return this to null
    var size = 0L
    var i = 0
    while (i < length) {
        val pair = this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()
        val bytes = utf8Bytes(this[i], pair)
        if (size + bytes > maxBytes) break
        size += bytes
        i += if (pair) 2 else 1
    }
    return substring(0, i) to total
}

/**
 * A string set whose items are cut to [maxBytes] of UTF-8 in total: the first items whole, the next one cut, the rest
 * left out.
 */
fun stringSetWithin(items: List<String>, maxBytes: Int): SharedPreferenceValue.StringSet {
    val total = items.sumOf { it.utf8Size() }
    if (total <= maxBytes) return SharedPreferenceValue.StringSet(items)
    val kept = mutableListOf<String>()
    var left = maxBytes.toLong()
    for (item in items) {
        if (left <= 0) break
        val (cut, _) = item.cutUtf8(left.toInt())
        kept += cut
        left -= cut.utf8Size()
    }
    return SharedPreferenceValue.StringSet(kept, originalBytes = total, originalItems = items.size.takeIf { it > kept.size })
}

private fun utf8Bytes(c: Char, surrogatePair: Boolean): Int = when {
    c.code < 0x80 -> 1
    c.code < 0x800 -> 2
    surrogatePair -> 4
    else -> 3
}
