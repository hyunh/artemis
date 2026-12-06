package hyunh.artemis.host.ui

import hyunh.artemis.core.HttpBody
import hyunh.artemis.host.connection.ConnectionState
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

/** 목록에 그리는 URL의 길이 상한. 전체 URL은 상세 화면에 있다. */
private const val MAX_ROW_URL = 1_000

/** 목록 한 행에 보일 문자열. */
data class RowSummary(
    val time: String,
    val method: String,
    val url: String,
    val status: String,
    val duration: String,
    val size: String,
)

fun NetworkEntry.summary(zone: ZoneId = ZoneId.systemDefault()) = RowSummary(
    time = timeText(startTimeMs, zone),
    method = method,
    url = url.take(MAX_ROW_URL),
    status = outcome.statusText,
    duration = outcome.durationMs?.let(::durationText) ?: NONE,
    size = (outcome as? Outcome.Completed)?.body?.sizeText ?: NONE,
)

val Outcome.statusText: String
    get() = when (this) {
        Outcome.Pending -> "진행 중"
        is Outcome.Completed -> statusCode.toString()
        is Outcome.Failed -> "실패"
        Outcome.Interrupted -> "중단"
    }

val Outcome.durationMs: Long?
    get() = when (this) {
        is Outcome.Completed -> durationMs
        is Outcome.Failed -> durationMs
        Outcome.Pending, Outcome.Interrupted -> null
    }

/** 상태 아래에 덧붙이는 설명. 설명할 것이 없으면 `null`. */
val Outcome.explanation: String?
    get() = when (this) {
        Outcome.Pending -> "응답을 기다리는 중입니다."
        is Outcome.Completed -> null
        is Outcome.Failed -> "실패 사유: $reason"
        Outcome.Interrupted -> "결과를 받기 전에 연결이 끊겼습니다. 앱에서 요청이 어떻게 됐는지는 알 수 없습니다."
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

/** 바디의 원래 크기. 알 수 없는데 잘렸으면 받은 크기 이상이라는 것만 안다. 받은 것도 없으면 모른다. */
val CapturedBody.sizeText: String
    get() = when {
        totalSize != HttpBody.UNKNOWN_SIZE && totalSize >= 0 -> byteText(totalSize)
        truncated && capturedSize == 0 -> "알 수 없음"
        truncated -> "≥ ${byteText(capturedSize.toLong())}"
        else -> byteText(capturedSize.toLong())
    }

/** 바디 위에 보일 안내. 첫 줄은 크기와 종류다. */
fun bodyNotes(body: CapturedBody?, content: BodyContent, mimeType: String?): List<String> = buildList {
    if (body == null) {
        add("바디 없음")
        return@buildList
    }
    add(listOfNotNull(body.sizeText, mimeType).joinToString(" · "))
    // 하나도 받지 못한 바디는 아래에서 따로 알린다.
    if (body.truncated && body.capturedSize > 0) {
        val captured = byteText(body.capturedSize.toLong())
        if (body.totalSize >= 0) {
            add("잘림: 전체 ${byteText(body.totalSize)} 중 앞 ${captured}만 받았습니다.")
        } else {
            // 길이를 모르는 바디다. 앱이 끝까지 읽기 전에 닫았거나 바디 상한에 닿은 경우로, SDK도 뒤에 남은 것이
            // 있었는지 모른다. 잘렸다고 단정하지 않는다.
            add("앞 ${captured}까지 받았습니다. 전체 크기를 알 수 없어 뒤에 내용이 더 있었는지는 모릅니다(앱이 끝까지 읽기 전에 닫았거나 바디 상한에 닿음).")
        }
    }
    when (content) {
        BodyContent.None, BodyContent.Empty -> add("빈 바디")
        BodyContent.NotCaptured ->
            add("내용을 받지 못했습니다. 바디 상한이 0이거나, 앱이 읽지 않았거나, 다시 읽을 수 없는 바디입니다.")
        is BodyContent.SizeOnly -> add("이미지 같은 바이너리 바디는 내용 없이 크기만 받습니다.")
        BodyContent.Discarded -> add("Host의 메모리 상한 때문에 바디를 버렸습니다.")
        is BodyContent.Binary -> add("텍스트가 아니어서 내용을 표시하지 않습니다.")
        is BodyContent.Text -> when (content.kind) {
            TextKind.InvalidJson -> add("JSON 형식이 올바르지 않아 원문을 표시합니다.")
            TextKind.UnformattedJson -> add("JSON이 너무 복잡해 정렬하지 않고 원문을 표시합니다.")
            TextKind.Json, TextKind.Plain -> Unit
        }
    }
}

/**
 * 본문에 네트워크 화면을 보일지. 아직 한 번도 연결되지 않았고 보일 목록도 없으면 연결 안내를 보인다.
 */
fun showsNetworkScreen(state: ConnectionState, hasEntries: Boolean): Boolean = hasEntries || state.app != null

/** 표시 중인 건수. 필터로 거른 때에는 전체 건수도 함께 보인다. */
fun countText(shown: Int, total: Int, filtered: Boolean): String = if (filtered) "$shown / ${total}건" else "${total}건"
