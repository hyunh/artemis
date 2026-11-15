package hyunh.artemis.sdk

import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * SDK 모듈의 테스트 파이프라인이 도는지 확인한다.
 * Phase 1 구현이 시작되면 요구사항 ID를 이름에 넣은 테스트들로 대체한다.
 */
class ArtemisTest {
    @Test
    fun `SDK 진입점에 접근할 수 있다`() {
        assertNotNull(Artemis)
    }
}
