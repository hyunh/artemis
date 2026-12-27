package hyunh.artemis.buildlogic

import hyunh.artemis.buildlogic.RequirementTrace.TestFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RequirementTraceTest {
    private val functional = listOf(
        "| ID | Priority | Requirement |",
        "|---|---|---|",
        "| FR-CON-01 | P1 | Connects |",
        "| FR-CON-02 | P1 | Reconnects |",
        "| FR-LAY-09 | P3 | Recomposition |",
        "| FR-NET-01 | P2 | Lists requests |",
        "Text mentioning FR-CON-99 outside a table row is not a definition",
    )
    private val nonFunctional = listOf("| NFR-PERF-01 | Fast |")

    private fun trace(
        tests: List<TestFile>,
        manual: Set<String> = emptySet(),
        deferred: Set<String> = emptySet(),
        priorities: Set<String> = setOf("P1"),
    ) = RequirementTrace.evaluate(listOf(functional, nonFunctional), tests, manual, deferred, priorities)

    private fun test(vararg lines: String) = TestFile("SomeTest.kt", lines.toList())

    @Test
    fun `reads IDs from the first column of table rows only`() {
        assertEquals(sortedSetOf("FR-CON-01", "FR-CON-02", "FR-LAY-09", "FR-NET-01", "NFR-PERF-01"), trace(emptyList()).defined)
    }

    @Test
    fun `passes when every requirement of an enforced priority has a test`() {
        val result = trace(listOf(test("fun `FR-CON-01 connects`() {}", "fun `FR-CON-02 and more`() {}")))

        assertEquals(emptyList(), result.failures)
        assertEquals("Of 5 requirements, 2 have tests and 3 do not", result.report.first())
        assertTrue("  No tests FR-NET: 01" in result.report, result.report.toString())
    }

    @Test
    fun `an enforced requirement without a test fails`() {
        val result = trace(listOf(test("fun `FR-CON-01 connects`() {}")))

        assertEquals(listOf("P1 requirements without tests: FR-CON-02"), result.failures)
    }

    @Test
    fun `only backtick test names count, with where they are`() {
        val result = trace(listOf(test("// FR-CON-01 in a comment", "fun plainName() {} // FR-CON-02", "", "fun `FR-XYZ-01 typo`() {}")))

        assertEquals(
            listOf("Tests use IDs that are not in the requirement documents:\n  FR-XYZ-01 — SomeTest.kt:4", "P1 requirements without tests: FR-CON-01 FR-CON-02"),
            result.failures,
        )
    }

    @Test
    fun `manual and postponed entries excuse an enforced requirement`() {
        val result = trace(emptyList(), manual = setOf("FR-CON-01"), deferred = setOf("FR-CON-02"))

        assertEquals(emptyList(), result.failures)
        assertEquals("  Postponed requirements (not enforced): FR-CON-02", result.report.last())
    }

    @Test
    fun `entries that gained a test or are not enforced must leave the exception lists`() {
        val result = trace(listOf(test("fun `FR-CON-01 connects`() {}")), manual = setOf("FR-CON-01", "FR-CON-02"), deferred = setOf("FR-LAY-09"))

        assertEquals(
            listOf(
                "Unneeded entries in the manual verification list (they have tests or are not enforced): FR-CON-01",
                "Unneeded entries in the postponed requirement list (they have tests or are not enforced): FR-LAY-09",
            ),
            result.failures,
        )
    }

    @Test
    fun `an entry in both exception lists fails`() {
        val result = trace(listOf(test("fun `FR-CON-01 connects`() {}")), manual = setOf("FR-CON-02"), deferred = setOf("FR-CON-02"))

        assertEquals(listOf("In both the manual verification and postponed lists; must be in only one: FR-CON-02"), result.failures)
    }
}
