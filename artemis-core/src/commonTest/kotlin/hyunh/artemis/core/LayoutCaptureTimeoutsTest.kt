package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertTrue

class LayoutCaptureTimeoutsTest {
    @Test
    fun `FR-LAY-01 Host waits longer than the SDK capture limit so it does not discard a capture the SDK sent`() {
        assertTrue(LayoutCaptureTimeouts.RESPONSE > LayoutCaptureTimeouts.CAPTURE)
    }

    @Test
    fun `FR-LAY-10 Host waits for an auto-refresh reply longer than the SDK waits for a change and then captures`() {
        assertTrue(
            LayoutCaptureTimeouts.LIVE_RESPONSE >
                LayoutCaptureTimeouts.LIVE_MAX_WAIT + LayoutCaptureTimeouts.LIVE_MAX_DELAY + LayoutCaptureTimeouts.CAPTURE,
        )
        val defaults = LiveOptions(afterFrame = 0)
        assertTrue(defaults.maxWaitMs <= LayoutCaptureTimeouts.LIVE_MAX_WAIT.inWholeMilliseconds)
        assertTrue(maxOf(defaults.minIntervalMs, defaults.settleMs) <= LayoutCaptureTimeouts.LIVE_MAX_DELAY.inWholeMilliseconds)
    }
}
