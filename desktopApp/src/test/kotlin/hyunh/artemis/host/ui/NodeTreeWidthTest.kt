package hyunh.artemis.host.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NodeTreeWidthTest {
    @Test
    fun `FR-LAY-05 얕은 트리는 패널 폭 그대로다`() {
        assertEquals(treeContentWidth(0), treeContentWidth(2))
    }

    @Test
    fun `FR-LAY-05 깊은 트리는 이름 칸이 줄지 않도록 내용 폭이 넓어진다`() {
        val deep = treeContentWidth(40)
        // 가장 깊은 행에서도 들여쓰기와 접기 칸을 뺀 이름 칸이 일정 폭 이상 남는다.
        assertTrue(deep - indentOf(40) - 20.dp >= 280.dp)
        assertTrue(deep > treeContentWidth(0))
    }

    @Test
    fun `FR-LAY-05 들여쓰기는 상한보다 깊어지지 않는다`() {
        assertEquals(indentOf(40), indentOf(400))
        assertEquals(indentOf(0), indentOf(-1))
    }
}
