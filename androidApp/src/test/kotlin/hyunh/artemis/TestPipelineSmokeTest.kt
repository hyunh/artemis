package hyunh.artemis

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 샘플 앱 모듈의 테스트 파이프라인이 도는지만 확인하는 자리표다.
 * 안드로이드 application 모듈은 library 모듈과 테스트 구성이 달라 별도로 확인한다.
 */
class TestPipelineSmokeTest {
    @Test
    fun `테스트 파이프라인이 동작한다`() {
        assertEquals(2, 1 + 1)
    }
}
