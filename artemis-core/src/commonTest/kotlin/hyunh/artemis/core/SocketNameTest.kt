package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SocketNameTest {
    @Test
    fun `FR-CON-06 socket name includes package name and user ID so it differs per user space`() {
        assertEquals("artemis_com.example.app_0", SocketName.forUid("com.example.app", 10_123).value)
        assertEquals("artemis_com.example.app_95", SocketName.forUid("com.example.app", 9_510_123).value)
        assertEquals("artemis_com.example.app_10", SocketName.forUid("com.example.app", 1_010_200).value)
    }

    @Test
    fun `FR-CON-06 package name and user ID are read back from the name`() {
        assertEquals(SocketName("com.example.app", 95), SocketName.parse("artemis_com.example.app_95"))
        // Even if the package name contains underscores, what follows the last underscore is the user ID.
        assertEquals(SocketName("com.my_company.app", 0), SocketName.parse("artemis_com.my_company.app_0"))
        val name = SocketName("com.example.app", 10)
        assertEquals(name, SocketName.parse(name.value))
    }

    @Test
    fun `FR-CON-06 names that are not Artemis sockets or are malformed are not parsed`() {
        assertNull(SocketName.parse("chrome_devtools_remote"))
        assertNull(SocketName.parse("artemis"))
        assertNull(SocketName.parse("artemis_com.example.app"))
        assertNull(SocketName.parse("artemis_com.example.app_x1"))
        assertNull(SocketName.parse("artemis__0"))
        assertNull(SocketName.parse("artemis_com.example.app_99999999999"))
    }

    @Test
    fun `FR-CON-06 long package name is trimmed to the length limit while keeping the user ID`() {
        val long = "com." + "a".repeat(200)
        val value = SocketName(long, 95).value
        assertEquals(SocketName.MAX_LENGTH, value.length)
        assertTrue(value.endsWith("_95"))
        assertEquals(95, SocketName.parse(value)?.userId)
    }
}
