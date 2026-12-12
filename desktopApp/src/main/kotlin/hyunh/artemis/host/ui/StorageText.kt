package hyunh.artemis.host.ui

import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")

/** The line beside the refresh button: reading, when it was last read, or nothing before the first read. */
fun Strings.storageStatusText(header: StorageHeader, zone: ZoneId = ZoneId.systemDefault()): String? = when {
    header.status is StorageStatus.Reading -> reading
    header.readAtMs != null -> readAt(CLOCK_FORMAT.format(Instant.ofEpochMilli(header.readAtMs).atZone(zone)))
    else -> null
}

/**
 * [bytes] as hexadecimal, 16 bytes per line with the offset in front, as in `0000  00 01 02 …`. If they are only the
 * beginning of a value of [totalSize] bytes, a last line says so.
 */
fun Strings.hexText(bytes: ByteArray, totalSize: Long = bytes.size.toLong()): String = buildString {
    bytes.toList().chunked(16).forEachIndexed { line, chunk ->
        if (line > 0) append('\n')
        append("%04x ".format(line * 16))
        chunk.forEach { append(" %02x".format(it)) }
    }
    if (totalSize > bytes.size) {
        if (isNotEmpty()) append('\n')
        append(truncated(byteText(totalSize), byteText(bytes.size.toLong())))
    }
}
