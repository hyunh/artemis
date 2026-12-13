package hyunh.artemis.host.storage.preferences

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The bytes are not a well-formed protobuf message. */
class WireFormatException(message: String) : Exception(message)

/** How a field's value is encoded on the wire. Groups (deprecated) are not supported. */
enum class WireType { Varint, Fixed64, LengthDelimited, Fixed32 }

/** One field read from the wire, before knowing its schema type. */
sealed interface WireField {
    val number: Int

    data class Varint(override val number: Int, val raw: Long) : WireField

    data class Fixed64(override val number: Int, val raw: Long) : WireField

    data class Fixed32(override val number: Int, val raw: Int) : WireField

    class LengthDelimited(override val number: Int, val bytes: ByteArray) : WireField {
        override fun equals(other: Any?) = other is LengthDelimited && number == other.number && bytes.contentEquals(other.bytes)

        override fun hashCode() = number * 31 + bytes.contentHashCode()

        override fun toString() = "LengthDelimited($number, ${bytes.size} bytes)"
    }
}

val WireField.wireType: WireType
    get() = when (this) {
        is WireField.Varint -> WireType.Varint
        is WireField.Fixed64 -> WireType.Fixed64
        is WireField.LengthDelimited -> WireType.LengthDelimited
        is WireField.Fixed32 -> WireType.Fixed32
    }

/**
 * Reads [bytes] as a protobuf message: fields one after another up to the end.
 *
 * @throws WireFormatException if the bytes are not a well-formed message
 */
fun readWireFields(bytes: ByteArray): List<WireField> {
    val reader = WireReader(bytes)
    val fields = mutableListOf<WireField>()
    while (!reader.atEnd) fields += reader.field()
    return fields
}

/** Whether [bytes] are a well-formed message, without keeping the fields. */
fun isWireMessage(bytes: ByteArray): Boolean = try {
    val reader = WireReader(bytes)
    while (!reader.atEnd) reader.field()
    true
} catch (_: WireFormatException) {
    false
}

/** The values, if [bytes] are a whole number of varints (a packed repeated field); `null` otherwise. */
fun readPackedVarints(bytes: ByteArray): List<Long>? = try {
    val reader = WireReader(bytes)
    buildList { while (!reader.atEnd) add(reader.varint()) }
} catch (_: WireFormatException) {
    null
}

/** [bytes] as text, if they are valid UTF-8 with no control characters other than tab and line breaks. */
fun printableText(bytes: ByteArray): String? {
    val text = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        return null
    }
    return text.takeIf { it.none { c -> c.isISOControl() && c != '\t' && c != '\n' && c != '\r' } }
}

/** The zigzag decoding of a varint, as used by `sint32` and `sint64`. */
fun Long.zigzag(): Long = (this ushr 1) xor -(this and 1)

private class WireReader(private val bytes: ByteArray) {
    private var position = 0

    val atEnd get() = position >= bytes.size

    fun field(): WireField {
        val tag = varint()
        if (tag ushr 32 != 0L) throw WireFormatException("Tag out of range at ${position}")
        val number = (tag ushr 3).toInt()
        if (number < 1 || number > MAX_FIELD_NUMBER) throw WireFormatException("Invalid field number $number")
        return when ((tag and 7).toInt()) {
            0 -> WireField.Varint(number, varint())
            1 -> WireField.Fixed64(number, fixed(8))
            2 -> {
                val length = varint()
                if (length < 0 || length > bytes.size - position) throw WireFormatException("Length $length past the end")
                WireField.LengthDelimited(number, bytes.copyOfRange(position, position + length.toInt()))
                    .also { position += length.toInt() }
            }
            5 -> WireField.Fixed32(number, fixed(4).toInt())
            else -> throw WireFormatException("Unsupported wire type ${tag and 7}")
        }
    }

    fun varint(): Long {
        var result = 0L
        for (shift in 0 until 64 step 7) {
            if (atEnd) throw WireFormatException("Varint past the end")
            val b = bytes[position++].toInt()
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
        }
        throw WireFormatException("Varint longer than 10 bytes")
    }

    private fun fixed(size: Int): Long {
        if (bytes.size - position < size) throw WireFormatException("Fixed value past the end")
        var result = 0L
        for (i in 0 until size) result = result or ((bytes[position + i].toLong() and 0xff) shl (8 * i))
        position += size
        return result
    }

    companion object {
        const val MAX_FIELD_NUMBER = (1 shl 29) - 1
    }
}
