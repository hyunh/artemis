package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SocketNameTest {
    @Test
    fun `FR-CON-06 소켓 이름에 패키지명과 사용자 ID를 넣어 사용자 공간마다 다르게 한다`() {
        assertEquals("artemis_com.example.app_0", SocketName.forUid("com.example.app", 10_123).value)
        assertEquals("artemis_com.example.app_95", SocketName.forUid("com.example.app", 9_510_123).value)
        assertEquals("artemis_com.example.app_10", SocketName.forUid("com.example.app", 1_010_200).value)
    }

    @Test
    fun `FR-CON-06 이름에서 패키지명과 사용자 ID를 다시 읽는다`() {
        assertEquals(SocketName("com.example.app", 95), SocketName.parse("artemis_com.example.app_95"))
        // 패키지명에 밑줄이 있어도 마지막 밑줄 뒤를 사용자 ID로 본다.
        assertEquals(SocketName("com.my_company.app", 0), SocketName.parse("artemis_com.my_company.app_0"))
        val name = SocketName("com.example.app", 10)
        assertEquals(name, SocketName.parse(name.value))
    }

    @Test
    fun `FR-CON-06 Artemis 소켓이 아니거나 형식이 다르면 읽지 않는다`() {
        assertNull(SocketName.parse("chrome_devtools_remote"))
        assertNull(SocketName.parse("artemis"))
        assertNull(SocketName.parse("artemis_com.example.app"))
        assertNull(SocketName.parse("artemis_com.example.app_x1"))
        assertNull(SocketName.parse("artemis__0"))
        assertNull(SocketName.parse("artemis_com.example.app_99999999999"))
    }

    @Test
    fun `FR-CON-06 긴 패키지명은 길이 상한에 맞춰 자르고 사용자 ID는 남긴다`() {
        val long = "com." + "a".repeat(200)
        val value = SocketName(long, 95).value
        assertEquals(SocketName.MAX_LENGTH, value.length)
        assertTrue(value.endsWith("_95"))
        assertEquals(95, SocketName.parse(value)?.userId)
    }
}
