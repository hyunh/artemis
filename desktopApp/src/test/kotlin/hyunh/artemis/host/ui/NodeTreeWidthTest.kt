package hyunh.artemis.host.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NodeTreeWidthTest {
    @Test
    fun `FR-LAY-05 a shallow tree keeps the panel width`() {
        assertEquals(340.dp, treeContentWidth(0, 340.dp))
        assertEquals(340.dp, treeContentWidth(2, 340.dp))
    }

    @Test
    fun `FR-LAY-05 a deep tree widens its content so the name column does not shrink`() {
        val deep = treeContentWidth(40, 340.dp)
        // Even on the deepest row, the name column left after indent and collapse toggle keeps a minimum width.
        assertTrue(deep - indentOf(40) - 20.dp >= 280.dp)
        assertTrue(deep > treeContentWidth(0, 340.dp))
    }

    @Test
    fun `FR-LAY-05 indentation does not go deeper than the cap`() {
        assertEquals(indentOf(40), indentOf(400))
        assertEquals(indentOf(0), indentOf(-1))
    }
}
