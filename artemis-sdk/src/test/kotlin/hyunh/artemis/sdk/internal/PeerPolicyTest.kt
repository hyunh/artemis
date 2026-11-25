package hyunh.artemis.sdk.internal

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PeerPolicyTest {
    @Test
    fun `NFR-SEC-06 adb를 거친 접속(shell, root)만 허용한다`() {
        assertTrue(PeerPolicy.isAllowed(2000), "shell")
        assertTrue(PeerPolicy.isAllowed(0), "root (adb root)")
    }

    @Test
    fun `NFR-SEC-06 다른 앱과 시스템 프로세스의 UID는 거부한다`() {
        listOf(1000, 1001, 1999, 2001, 9999, 10000, 10123, 99999, -1).forEach { uid ->
            assertFalse(PeerPolicy.isAllowed(uid), "UID $uid")
        }
    }
}
