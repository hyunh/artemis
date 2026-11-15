package hyunh.artemis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Host 모듈의 테스트 파이프라인이 도는지만 확인하는 자리표다.
 * Host 로직이 생기면 삭제하고 요구사항 ID를 이름에 넣은 테스트로 대체한다.
 */
class TestPipelineSmokeTest {
    @Test
    fun `테스트 파이프라인이 동작한다`() {
        assertEquals(2, 1 + 1)
    }
}
