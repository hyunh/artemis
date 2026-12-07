package hyunh.artemis.host.network

/** The groups to choose from when filtering by status. */
enum class StatusGroup(val label: String) {
    Success("2xx"),
    Redirect("3xx"),
    ClientError("4xx"),
    ServerError("5xx"),

    /** Requests that got no response, including interrupted ones. */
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
 * The list filter. Within one field any value may match (OR); across fields all must match (AND). An empty field does
 * not filter.
 *
 * @property url a string contained in the URL. Case-insensitive
 * @property methods uppercase method names
 * @property statusCode an exact status code. Part of the same 'status' field as [statuses]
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

/** The method choices: methods in the list, plus selected methods even if they are gone from the list. */
fun methodOptions(entries: List<NetworkEntry>, selected: Set<String>): List<String> =
    entries.mapTo(sortedSetOf()) { it.method.uppercase() }.apply { addAll(selected) }.toList()
