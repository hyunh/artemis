package hyunh.artemis.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Cross-checks requirement IDs against test names.
 *
 * - Requirements: `FR-*` / `NFR-*` IDs defined in the first column of the tables in the requirement documents
 * - Tests: IDs contained in backtick function names (`fun `FR-CON-03 ...``)
 *
 * Fails when:
 * - A test uses an ID that is not in the documents (a typo or a removed requirement)
 * - A functional requirement of a completed priority ([enforcedPriorities]) has no test.
 *   Requirements that cannot be checked by automated tests and are verified by a person go in [manuallyVerified];
 *   requirements whose implementation was postponed go in [deferred]
 *
 * The requirement documents are not checked into the repository. If none of them exist (a fresh clone), the check
 * cannot be done, so it is skipped and only that fact is reported. If only some exist, the state is invalid and the
 * task fails.
 *
 * Other requirements without tests (priorities still in progress, non-functional ones) may not be implemented yet, so
 * they are only listed.
 */
@DisableCachingByDefault(because = "Produces no output; it only passes or fails")
abstract class RequirementTraceTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val requirementDocs: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val testSources: ConfigurableFileCollection

    /**
     * Enforced requirements allowed to have no test. Only those verified by a person because automated tests cannot
     * check them.
     */
    @get:Input
    abstract val manuallyVerified: SetProperty<String>

    /**
     * Enforced requirements allowed to have no test because their implementation was postponed. They are not
     * implemented, so they do not belong in the manual verification list. Remove them from this list once they have a
     * test.
     */
    @get:Input
    abstract val deferred: SetProperty<String>

    /** Priorities of functional requirements that must have tests. Added when the corresponding phase is completed. */
    @get:Input
    abstract val enforcedPriorities: SetProperty<String>

    @TaskAction
    fun trace() {
        val docs = requirementDocs.files
        val missing = docs.filterNot { it.isFile }
        if (missing.size == docs.size) {
            logger.lifecycle("Requirement documents not found, skipping the trace: ${docs.joinToString { it.name }}")
            return
        }
        if (missing.isNotEmpty()) throw GradleException("Some requirement documents are missing: ${missing.joinToString { it.name }}")

        val trace = RequirementTrace.evaluate(
            docs = docs.map { it.readLines() },
            tests = testSources.files.map { RequirementTrace.TestFile(it.name, it.readLines()) },
            manuallyVerified = manuallyVerified.get(),
            deferred = deferred.get(),
            enforcedPriorities = enforcedPriorities.get(),
        )
        if (trace.defined.isEmpty()) throw GradleException("No requirement IDs defined in the requirement documents: $docs")

        trace.report.forEach { logger.lifecycle(it) }
        if (trace.failures.isNotEmpty()) throw GradleException(trace.failures.joinToString("\n"))
    }
}

internal object RequirementTrace {
    class TestFile(val name: String, val lines: List<String>)

    /**
     * @property defined every requirement ID the documents define
     * @property report lines to print whether or not the trace fails
     * @property failures the reasons the trace fails; empty when it passes
     */
    class Result(val defined: Set<String>, val report: List<String>, val failures: List<String>)

    private val idPattern = Regex("""\bN?FR-[A-Z]+-\d+\b""")
    private val definitionRow = Regex("""^\|\s*(N?FR-[A-Z]+-\d+)\s*\|""")

    // In the functional requirement table, the second column is the priority: | FR-CON-01 | P1 | ... |
    private val priorityRow = Regex("""^\|\s*(FR-[A-Z]+-\d+)\s*\|\s*(P\d)\s*\|""")
    private val backtickFun = Regex("""fun\s+`([^`]*)`""")

    fun evaluate(
        docs: List<List<String>>,
        tests: List<TestFile>,
        manuallyVerified: Set<String>,
        deferred: Set<String>,
        enforcedPriorities: Set<String>,
    ): Result {
        val defined = docs.flatMap { lines -> lines.mapNotNull { definitionRow.find(it)?.groupValues?.get(1) } }.toSortedSet()
        val enforced = docs.flatMap { lines ->
            lines.mapNotNull { line -> priorityRow.find(line)?.groupValues?.takeIf { it[2] in enforcedPriorities }?.get(1) }
        }.toSortedSet()

        // ID -> locations of tests whose names contain that ID
        val tested = sortedMapOf<String, MutableList<String>>()
        tests.forEach { file ->
            file.lines.forEachIndexed { index, line ->
                backtickFun.findAll(line).forEach { match ->
                    idPattern.findAll(match.groupValues[1]).forEach { id ->
                        tested.getOrPut(id.value) { mutableListOf() } += "${file.name}:${index + 1}"
                    }
                }
            }
        }

        val unknown = tested.filterKeys { it !in defined }
        val untested = defined.filter { it !in tested }

        val report = buildList {
            add("Of ${defined.size} requirements, ${defined.size - untested.size} have tests and ${untested.size} do not")
            untested.groupBy { it.substringBeforeLast('-') }.forEach { (area, ids) ->
                add("  No tests $area: ${ids.joinToString(" ") { it.substringAfterLast('-') }}")
            }
            if (deferred.isNotEmpty()) add("  Postponed requirements (not enforced): ${deferred.sorted().joinToString(" ")}")
        }

        val staleManual = manuallyVerified.filter { it !in enforced || it in tested }
        val staleDeferred = deferred.filter { it !in enforced || it in tested }
        val overlap = manuallyVerified.intersect(deferred)
        val untestedEnforced = enforced.filter { it !in tested && it !in manuallyVerified && it !in deferred }

        val failures = buildList {
            if (unknown.isNotEmpty()) {
                val detail = unknown.entries.joinToString("\n") { (id, locations) -> "  $id — ${locations.joinToString(", ")}" }
                add("Tests use IDs that are not in the requirement documents:\n$detail")
            }
            if (untestedEnforced.isNotEmpty()) {
                add("${enforcedPriorities.sorted().joinToString("·")} requirements without tests: ${untestedEnforced.joinToString(" ")}")
            }
            if (staleManual.isNotEmpty()) {
                // Entries that gained a test or are no longer enforced must leave the exception list; otherwise
                // exceptions pile up silently.
                add("Unneeded entries in the manual verification list (they have tests or are not enforced): ${staleManual.joinToString(" ")}")
            }
            if (staleDeferred.isNotEmpty()) {
                // Keeping an entry that was implemented and gained a test would hide its test disappearing later.
                add("Unneeded entries in the postponed requirement list (they have tests or are not enforced): ${staleDeferred.joinToString(" ")}")
            }
            if (overlap.isNotEmpty()) {
                add("In both the manual verification and postponed lists; must be in only one: ${overlap.sorted().joinToString(" ")}")
            }
        }
        return Result(defined, report, failures)
    }
}
