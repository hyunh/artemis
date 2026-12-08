package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.LiveOptions
import hyunh.artemis.sdk.internal.layout.ChangeWatch.Decision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LiveRefreshTest {
    private val options = LiveOptions(afterFrame = 100, minIntervalMs = 500, settleMs = 300, maxWaitMs = 5_000)

    /** Feeds (time, frame) observations in order and returns the decision after each. */
    private fun ChangeWatch.run(vararg observations: Pair<Long, Long>): List<Decision> =
        observations.map { (time, frame) -> observe(time, frame) }

    @Test
    fun `FR-LAY-10 the first request captures the screen right away`() {
        val watch = ChangeWatch(options.copy(afterFrame = 0), startedAt = 0)
        assertEquals(Decision.Capture(7), watch.observe(0, 7))
    }

    @Test
    fun `FR-LAY-10 a screen that does not change is reported unchanged only when the wait runs out`() {
        val watch = ChangeWatch(options, startedAt = 1_000)
        val decisions = watch.run(1_000L to 100L, 3_000L to 100L, 5_999L to 100L, 6_000L to 100L)
        assertEquals(listOf(Decision.Wait, Decision.Wait, Decision.Wait, Decision.Unchanged), decisions)
    }

    @Test
    fun `FR-LAY-10 after a short change the final state is captured once drawing has paused for the settle time`() {
        val watch = ChangeWatch(options, startedAt = 0)
        // Drawn at 100ms and 200ms, then nothing: captured 300ms after the last drawing, with the last frame.
        val decisions = watch.run(50L to 100L, 100L to 101L, 200L to 102L, 450L to 102L, 500L to 102L)
        assertEquals(listOf(Decision.Wait, Decision.Wait, Decision.Wait, Decision.Wait, Decision.Capture(102)), decisions)
    }

    @Test
    fun `FR-LAY-10 a screen that keeps changing is still captured once the interval has passed since the change began`() {
        val watch = ChangeWatch(options, startedAt = 0)
        // A new frame every 50ms never settles; the capture comes 500ms after the change was first seen.
        val times = (0L..600L step 50L)
        val decisions = times.map { watch.observe(it, 1_000 + it) }
        val first = decisions.indexOfFirst { it is Decision.Capture }
        assertEquals(500L, times.elementAt(first))
        assertEquals(Decision.Capture(1_500), decisions[first])
    }

    @Test
    fun `FR-LAY-10 while no window is visible nothing is captured and the request ends as unchanged`() {
        val watch = ChangeWatch(options.copy(afterFrame = 0), startedAt = 0)
        assertEquals(Decision.Wait, watch.observe(0, NO_WINDOWS))
        assertEquals(Decision.Unchanged, watch.observe(5_000, NO_WINDOWS))

        // A change that disappears with the window is forgotten.
        val later = ChangeWatch(options, startedAt = 0)
        assertEquals(Decision.Wait, later.observe(0, 101))
        assertEquals(Decision.Wait, later.observe(400, NO_WINDOWS))
        assertEquals(Decision.Wait, later.observe(4_000, NO_WINDOWS))
    }

    @Test
    fun `FR-LAY-10 the frame marker changes when a window draws or a window opens and is never zero`() {
        val one = frameMarker(listOf(11 to 1_000L))
        assertNotEquals(one, frameMarker(listOf(11 to 1_016L)), "drawn again")
        assertNotEquals(one, frameMarker(listOf(11 to 1_000L, 22 to 1_000L)), "a dialog opened")
        assertEquals(one, frameMarker(listOf(11 to 1_000L)))
        assertEquals(NO_WINDOWS, frameMarker(emptyList()))
        assertTrue((0 until 10_000).none { frameMarker(listOf(it to it.toLong())) in setOf(0L, NO_WINDOWS) })
    }

    @Test
    fun `NFR-REL-01 out-of-range auto-refresh options are brought into range`() {
        val wild = sanitized(LiveOptions(afterFrame = 1, minIntervalMs = -1, settleMs = 1_000_000, maxWaitMs = Int.MAX_VALUE, screenshotScale = Float.NaN))
        assertEquals(LiveOptions(afterFrame = 1, minIntervalMs = 0, settleMs = 2_000, maxWaitMs = 5_000, screenshotScale = 0.5f), wild)
        assertEquals(1f, sanitized(LiveOptions(afterFrame = 1, screenshotScale = 3f)).screenshotScale)
        assertEquals(0f, sanitized(LiveOptions(afterFrame = 1, screenshotScale = -1f)).screenshotScale)
    }

    @Test
    fun `FR-LAY-11 View and Compose node keys never collide and are never zero`() {
        val keys = buildList {
            for (owner in 1..50) {
                add(viewNodeKey(owner))
                for (id in listOf(0, 1, 2, Int.MAX_VALUE, -1)) add(semanticsNodeKey(owner, id))
            }
        }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(0L !in keys)
        // The same View and the same semantics node always get the same key.
        assertEquals(viewNodeKey(3), viewNodeKey(3))
        assertEquals(semanticsNodeKey(3, 42), semanticsNodeKey(3, 42))
    }

    @Test
    fun `FR-LAY-10 auto-refresh screenshots are taken only from API 34`() {
        assertTrue(liveScreenshotsAvailable(34))
        assertTrue(!liveScreenshotsAvailable(33))
        assertTrue(!liveScreenshotsAvailable(24))
        assertTrue("33" in liveScreenshotNote(33))
    }

    @Test
    fun `FR-LAY-10 scaled screenshot sizes keep at least one pixel`() {
        assertEquals(720 to 1560, scaledSize(1440, 3120, 0.5f))
        assertEquals(1 to 1, scaledSize(1, 1, 0.1f))
    }
}
