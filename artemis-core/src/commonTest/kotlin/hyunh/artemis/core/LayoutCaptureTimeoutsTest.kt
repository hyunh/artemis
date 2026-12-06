package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertTrue

class LayoutCaptureTimeoutsTest {
    @Test
    fun `FR-LAY-01 Host는 SDK의 캡처 상한보다 오래 기다려 SDK가 보낸 캡처를 버리지 않는다`() {
        assertTrue(LayoutCaptureTimeouts.RESPONSE > LayoutCaptureTimeouts.CAPTURE)
    }
}
