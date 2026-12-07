package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertTrue

class LayoutCaptureTimeoutsTest {
    @Test
    fun `FR-LAY-01 Host waits longer than the SDK capture limit so it does not discard a capture the SDK sent`() {
        assertTrue(LayoutCaptureTimeouts.RESPONSE > LayoutCaptureTimeouts.CAPTURE)
    }
}
