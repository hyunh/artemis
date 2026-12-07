package hyunh.artemis.sdk.internal

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PeerPolicyTest {
    @Test
    fun `NFR-SEC-06 only connections through adb (shell, root) are allowed`() {
        assertTrue(PeerPolicy.isAllowed(2000), "shell")
        assertTrue(PeerPolicy.isAllowed(0), "root (adb root)")
    }

    @Test
    fun `NFR-SEC-06 UIDs of other apps and system processes are rejected`() {
        listOf(1000, 1001, 1999, 2001, 9999, 10000, 10123, 99999, -1).forEach { uid ->
            assertFalse(PeerPolicy.isAllowed(uid), "UID $uid")
        }
    }
}
