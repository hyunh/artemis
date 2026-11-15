package hyunh.artemis.proto

import com.google.protobuf.ByteString
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * protobuf lite 런타임이 테스트 런타임에도 올라오는지 확인한다.
 * `.proto`가 생겨 생성 코드가 나오면 실제 메시지 테스트로 대체한다.
 */
class ProtoRuntimeTest {
    @Test
    fun `protobuf lite 런타임을 사용할 수 있다`() {
        assertEquals(7, ByteString.copyFromUtf8("artemis").size())
    }
}
