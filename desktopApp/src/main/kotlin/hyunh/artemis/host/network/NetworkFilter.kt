package hyunh.artemis.host.network

/** 상태로 거를 때 고르는 묶음. */
enum class StatusGroup(val label: String) {
    Success("2xx"),
    Redirect("3xx"),
    ClientError("4xx"),
    ServerError("5xx"),

    /** 응답을 받지 못한 요청. 중단된 요청도 포함한다. */
    Failed("실패"),
    Pending("진행 중"),
    ;

    fun matches(outcome: Outcome): Boolean = when (this) {
        Success -> outcome.statusIn(200..299)
        Redirect -> outcome.statusIn(300..399)
        ClientError -> outcome.statusIn(400..499)
        ServerError -> outcome.statusIn(500..599)
        Failed -> outcome is Outcome.Failed || outcome == Outcome.Interrupted
        Pending -> outcome == Outcome.Pending
    }

    private fun Outcome.statusIn(range: IntRange) = this is Outcome.Completed && statusCode in range
}

/**
 * 목록 필터. 같은 항목 안에서는 하나라도 맞으면 되고(OR), 항목끼리는 모두 맞아야 한다(AND).
 * 비어 있는 항목은 거르지 않는다.
 *
 * @property url URL에 포함된 문자열. 대소문자를 가리지 않는다
 * @property methods 대문자 메서드 이름
 * @property statusCode 정확한 상태 코드. [statuses]와 같은 '상태' 항목이다
 */
data class NetworkFilter(
    val url: String = "",
    val methods: Set<String> = emptySet(),
    val statuses: Set<StatusGroup> = emptySet(),
    val statusCode: String = "",
) {
    val isActive: Boolean
        get() = url.isNotBlank() || methods.isNotEmpty() || statuses.isNotEmpty() || statusCode.isNotBlank()

    fun matches(entry: NetworkEntry): Boolean = matchesUrl(entry) && matchesMethod(entry) && matchesStatus(entry.outcome)

    fun apply(entries: List<NetworkEntry>): List<NetworkEntry> = if (isActive) entries.filter(::matches) else entries

    private fun matchesUrl(entry: NetworkEntry) = url.isBlank() || entry.url.contains(url.trim(), ignoreCase = true)

    private fun matchesMethod(entry: NetworkEntry) = methods.isEmpty() || entry.method.uppercase() in methods

    private fun matchesStatus(outcome: Outcome): Boolean {
        val code = statusCode.trim()
        if (statuses.isEmpty() && code.isEmpty()) return true
        return statuses.any { it.matches(outcome) } || (outcome is Outcome.Completed && outcome.statusCode.toString() == code)
    }
}

/** 메서드 선택지. 목록에 나온 메서드와, 목록에서 사라졌어도 골라 둔 메서드다. */
fun methodOptions(entries: List<NetworkEntry>, selected: Set<String>): List<String> =
    entries.mapTo(sortedSetOf()) { it.method.uppercase() }.apply { addAll(selected) }.toList()
