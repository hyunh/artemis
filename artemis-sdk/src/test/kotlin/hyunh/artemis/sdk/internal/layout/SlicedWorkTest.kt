package hyunh.artemis.sdk.internal.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SlicedWorkTest {
    /** 노드 하나를 읽는 데 [perNode]씩 걸리는 시계. */
    private class FakeClock(private val perNode: Long) {
        var now = 0L
        fun read() = now
        fun visit() {
            now += perNode
        }
    }

    /** [count]개 노드를 차례로 읽는 작업. 노드마다 checkpoint를 부른다. */
    private suspend fun Checkpoint.visitAll(clock: FakeClock, count: Int, visited: MutableList<Int>): Int {
        for (i in 0 until count) {
            checkpoint()
            clock.visit()
            visited += i
        }
        return visited.size
    }

    @Test
    fun `NFR-PERF-03 조각 시간을 넘기면 멈추고 다음 조각에 멈춘 곳부터 이어 한다`() {
        val clock = FakeClock(perNode = 3)
        val visited = mutableListOf<Int>()
        val work = SlicedWork(sliceNanos = 8, clock = clock::read) { visitAll(clock, 10, visited) }

        // 한 조각에 노드 셋(0, 3, 6 시점에는 8이 안 지났다)을 읽고, 넷째 노드 앞에서 멈춘다.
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
        // 끝난 뒤에 다시 불러도 끝난 상태다.
        assertTrue(work.step())
    }

    @Test
    fun `NFR-PERF-03 조각 시간 안에 끝나면 멈추지 않는다`() {
        val clock = FakeClock(perNode = 1)
        val work = SlicedWork(sliceNanos = 100, clock = clock::read) { visitAll(clock, 50, mutableListOf()) }
        assertTrue(work.step())
        assertEquals(50, work.result())
        assertEquals(0, work.pauses)
    }

    @Test
    fun `NFR-REL-01 작업의 예외는 조각을 부른 쪽이 아니라 결과를 꺼낼 때 던진다`() {
        val clock = FakeClock(perNode = 5)
        val work = SlicedWork<Int>(sliceNanos = 8, clock = clock::read) {
            visitAll(clock, 3, mutableListOf())
            error("읽다 실패")
        }
        while (!work.step()) Unit
        assertEquals("읽다 실패", assertFailsWith<IllegalStateException> { work.result() }.message)
    }

    @Test
    fun `NFR-REL-01 끝나기 전에 결과를 꺼내면 실패한다`() {
        val clock = FakeClock(perNode = 10)
        val work = SlicedWork(sliceNanos = 8, clock = clock::read) { visitAll(clock, 5, mutableListOf()) }
        work.step()
        assertFailsWith<IllegalStateException> { work.result() }
    }
}
