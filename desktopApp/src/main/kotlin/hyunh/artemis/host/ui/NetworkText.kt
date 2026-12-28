package hyunh.artemis.host.ui

import hyunh.artemis.core.HttpBody
import hyunh.artemis.host.network.BodyContent
import hyunh.artemis.host.network.CapturedBody
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.TextKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val NONE = "—"

/** Maximum length of the URL drawn in the list. The full URL is in the details. */
private const val MAX_ROW_URL = 1_000

/** The strings shown in one list row. */
data class RowSummary(
    val time: String,
    val method: String,
    val url: String,
    val status: String,
    val duration: String,
    val size: String,
)

fun NetworkEntry.summary(strings: Strings, zone: ZoneId = ZoneId.systemDefault()) = RowSummary(
    time = timeText(startTimeMs, zone),
    method = method,
    url = url.take(MAX_ROW_URL),
    status = strings.outcome(outcome),
    duration = outcome.durationMs?.let(::durationText) ?: NONE,
    size = (outcome as? Outcome.Completed)?.body?.let { strings.sizeText(it) } ?: NONE,
)

val Outcome.durationMs: Long?
    get() = when (this) {
        is Outcome.Completed -> durationMs
        is Outcome.Failed -> durationMs
        Outcome.Pending, Outcome.Interrupted -> null
    }

private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

fun timeText(epochMs: Long, zone: ZoneId): String = TIME_FORMAT.format(Instant.ofEpochMilli(epochMs).atZone(zone))

fun durationText(ms: Long): String = when {
    ms < 0 -> NONE
    ms < 1_000 -> "$ms ms"
    ms < 60_000 -> String.format(Locale.ROOT, "%.2f s", ms / 1_000.0)
    else -> String.format(Locale.ROOT, "%dm %02ds", ms / 60_000, ms % 60_000 / 1_000)
}

fun byteText(bytes: Long): String = when {
    bytes < 1_024 -> "$bytes B"
    bytes < 1_024 * 1_024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1_024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1_024.0 * 1_024))
}

/**
 * The original size of the body. If unknown and truncated, we only know it is at least the received size. If nothing
 * was received either, it is unknown.
 */
fun Strings.sizeText(body: CapturedBody): String = when {
    body.totalSize != HttpBody.UNKNOWN_SIZE && body.totalSize >= 0 -> byteText(body.totalSize)
    body.truncated && body.capturedSize == 0 -> unknownSize
    body.truncated -> "≥ ${byteText(body.capturedSize.toLong())}"
    else -> byteText(body.capturedSize.toLong())
}

/** The notice shown above the body. The first line is the size and kind. */
fun Strings.bodyNotes(body: CapturedBody?, content: BodyContent, mimeType: String?): List<String> = buildList {
    if (body == null) {
        add(noBody)
        return@buildList
    }
    add(listOfNotNull(sizeText(body), mimeType).joinToString(" · "))
    // A body with nothing received is reported separately below.
    if (body.truncated && body.capturedSize > 0) {
        val captured = byteText(body.capturedSize.toLong())
        if (body.totalSize >= 0) {
            add(truncated(byteText(body.totalSize), captured))
        } else {
            // A body of unknown length: the app closed it before reading to the end, or it hit the body limit, and the
            // SDK does not know whether anything was left. Do not claim it was truncated.
            add(receivedOfUnknownLength(captured))
        }
    }
    when (content) {
        BodyContent.None, BodyContent.Empty -> add(emptyBody)
        BodyContent.NotCaptured -> add(bodyNotCaptured)
        is BodyContent.SizeOnly -> add(bodySizeOnly)
        BodyContent.Discarded -> add(bodyDiscarded)
        is BodyContent.Binary -> add(bodyNotText)
        is BodyContent.Text -> when (content.kind) {
            TextKind.InvalidJson -> add(invalidJson)
            TextKind.UnformattedJson -> add(unformattedJson)
            TextKind.Json, TextKind.Plain -> Unit
        }
    }
}

/** What to tell the user after copying a body: whether all of it was copied. */
fun Strings.bodyCopyNote(body: CapturedBody): String = when {
    !body.truncated -> copied
    body.totalSize >= 0 -> copiedPart(byteText(body.totalSize), byteText(body.capturedSize.toLong()))
    else -> copiedOfUnknownLength(byteText(body.capturedSize.toLong()))
}

