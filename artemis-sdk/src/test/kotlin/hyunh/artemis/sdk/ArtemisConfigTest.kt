package hyunh.artemis.sdk

import hyunh.artemis.sdk.internal.Settings
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArtemisConfigTest {
    private val current: Settings get() = Artemis.settings.current

    @AfterTest
    fun reset() {
        Artemis.settings.current = Settings()
    }

    @Test
    fun `NFR-SEC-03 FR-NET-06 설정하지 않아도 민감 헤더 4종은 대소문자와 관계없이 마스킹 대상이다`() {
        listOf("Authorization", "Cookie", "Set-Cookie", "Proxy-Authorization", "AUTHORIZATION", "set-cookie").forEach {
            assertTrue(current.isMasked(it), "$it 이(가) 기본 마스킹 대상이 아니다")
        }
        assertFalse(current.isMasked("Content-Type"))
    }

    @Test
    fun `FR-NET-06 FR-SDK-03 마스킹 대상을 추가하고 기본 대상도 해제할 수 있다`() {
        Artemis.configure {
            maskHeader("X-Api-Key")
            unmaskHeader("COOKIE")
        }
        assertTrue(current.isMasked("x-api-key"))
        assertFalse(current.isMasked("Cookie"))
        assertTrue(current.isMasked("Authorization"), "해제하지 않은 기본 대상은 남아 있어야 한다")
    }

    @Test
    fun `FR-SDK-03 네트워크와 레이아웃을 따로 켜고 끈다`() {
        assertTrue(current.network && current.layout, "기본은 둘 다 켜져 있다")
        Artemis.configure { layout = false }
        assertFalse(current.layout)
        assertTrue(current.network, "레이아웃을 꺼도 네트워크는 그대로다")
        Artemis.configure { network = false; layout = true }
        assertTrue(current.layout)
        assertFalse(current.network)
    }

    @Test
    fun `FR-SDK-03 설정은 누적되고 다시 부르면 이전 설정 위에 바뀐다`() {
        Artemis.configure { maxBodyBytes = 1_000 }
        Artemis.configure { network = false }
        assertEquals(1_000, current.maxBodyBytes)
        assertFalse(current.network)
    }

    @Test
    fun `FR-NET-04 바디 상한의 기본값이 있고 음수는 0으로 본다`() {
        assertEquals(Settings.DEFAULT_MAX_BODY_BYTES, current.maxBodyBytes)
        Artemis.configure { maxBodyBytes = -1 }
        assertEquals(0, current.maxBodyBytes)
    }

    @Test
    fun `FR-SDK-03 설정 블록이 예외를 던지면 설정은 바뀌지 않는다`() {
        Artemis.configure { maxBodyBytes = 1_000 }
        assertFailsWith<IllegalStateException> {
            Artemis.configure {
                maxBodyBytes = 5
                error("앱 코드의 실패")
            }
        }
        assertEquals(1_000, current.maxBodyBytes)
    }

    @Test
    fun `FR-SDK-02 동작하는 SDK는 자신이 켜져 있다고 알린다`() {
        // release용 no-op은 같은 속성에서 false를 돌려준다. 앱은 이 값으로 Artemis가 동작하는 빌드인지 안다.
        assertTrue(Artemis.isEnabled)
    }

    @Test
    fun `NFR-SEC-05 가린 헤더 값은 원래 값과 무관한 고정 문자열이다`() {
        // 원래 값의 길이 등을 드러내지 않으려면 치환 결과가 입력에 따라 달라지면 안 된다.
        assertEquals("<masked>", Settings.MASKED_VALUE)
    }
}
