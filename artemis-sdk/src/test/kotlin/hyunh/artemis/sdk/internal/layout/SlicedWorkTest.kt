package hyunh.artemis.sdk.internal.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SlicedWorkTest {
    /** Clock where reading one node takes [perNode]. */
    private class FakeClock(private val perNode: Long) {
        var now = 0L
        fun read() = now
        fun visit() {
            now += perNode
        }
    }

    /** Work that reads [count] nodes in turn, calling checkpoint for each node. */
    private suspend fun Checkpoint.visitAll(clock: FakeClock, count: Int, visited: MutableList<Int>): Int {
        for (i in 0 until count) {
            checkpoint()
            clock.visit()
            visited += i
        }
        return visited.size
    }

    @Test
    fun `NFR-PERF-03 exceeding the slice time pauses and the next slice resumes where it stopped`() {
        val clock = FakeClock(perNode = 3)
        val visited = mutableListOf<Int>()
        val work = SlicedWork(sliceNanos = 8, clock = clock::read) { visitAll(clock, 10, visited) }

        // One slice reads three nodes (8 has not passed at times 0, 3 and 6) and pauses before the fourth.
        val slices = mutableListOf<List<Int>>()
        var done: Boolean
        do {
            val before = visited.size
            done = work.step()
            slices += visited.subList(before, visited.size).toList()
        } while (!done)

        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8), listOf(9)), slices)
        assertEquals(10, work.result())
        assertEquals(3, work.pauses)
        // Calling again after finishing still reports finished.
        assertTrue(work.step())
    }

    @Test
    fun `NFR-PERF-03 work finishing within the slice time does not pause`() {
        val clock = FakeClock(perNode = 1)
        val work = SlicedWork(sliceNanos = 100, clock = clock::read) { visitAll(clock, 50, mutableListOf()) }
        assertTrue(work.step())
        assertEquals(50, work.result())
        assertEquals(0, work.pauses)
    }

    @Test
    fun `NFR-REL-01 an exception from the work is thrown when taking the result, not to the slice caller`() {
        val clock = FakeClock(perNode = 5)
        val work = SlicedWork<Int>(sliceNanos = 8, clock = clock::read) {
            visitAll(clock, 3, mutableListOf())
            error("read failed")
        }
        while (!work.step()) Unit
        assertEquals("read failed", assertFailsWith<IllegalStateException> { work.result() }.message)
    }

    @Test
    fun `NFR-REL-01 taking the result before the work finishes fails`() {
        val clock = FakeClock(perNode = 10)
        val work = SlicedWork(sliceNanos = 8, clock = clock::read) { visitAll(clock, 5, mutableListOf()) }
        work.step()
        assertFailsWith<IllegalStateException> { work.result() }
    }
}
