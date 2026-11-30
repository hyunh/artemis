package hyunh.artemis.host.layout

import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HitTestTest {
    private val root = view(1, 0, SCREEN)
    private val card = view(2, 1, Rect(100, 100, 900, 900))
    private val button = view(3, 2, Rect(200, 200, 400, 300))
    private val overlay = view(4, 1, Rect(100, 100, 900, 900)) // card와 같은 자리에 나중에 그려진 형제
    private val dot = view(5, 2, Rect(500, 500, 501, 501)) // 1×1

    private val tree = LayoutTree(listOf(window("Main", SCREEN, root, card, button, overlay, dot)))

    @Test
    fun `FR-LAY-04 누른 점의 가장 안쪽 노드를 먼저 고른다`() {
        assertEquals(NodeRef(0, 3), tree.nodesAt(250, 250).first())
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 깊이가 같으면 나중에 그려진 겹친 노드가 먼저다`() {
        assertEquals(listOf(3, 4, 2, 1), tree.nodesAt(250, 250).map { it.id })
        assertEquals(listOf(4, 2, 1), tree.nodesAt(800, 800).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 1픽셀짜리 노드도 고를 수 있다`() {
        assertEquals(NodeRef(0, 5), tree.nodesAt(500, 500).first())
        assertEquals(listOf(4, 2, 1), tree.nodesAt(501, 501).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 같은 노드들 위를 다시 누르면 다음 후보로 넘어가고 한 바퀴 돌면 처음으로 온다`() {
        val candidates = tree.nodesAt(250, 250)
        var pick = PointPick.next(candidates, null)
        val picked = mutableListOf(pick.selected?.id)
        repeat(4) {
            pick = PointPick.next(tree.nodesAt(250, 250), pick)
            picked += pick.selected?.id
        }
        assertEquals(listOf<Int?>(3, 4, 2, 1, 3), picked)

        // 다른 노드들 위를 누르면 다시 가장 안쪽부터 고른다.
        assertEquals(4, PointPick.next(tree.nodesAt(800, 800), pick).selected?.id)
    }

    @Test
    fun `FR-LAY-04 위의 창이 아래 창보다 먼저다`() {
        val dialog = window("Dialog", Rect(200, 200, 800, 800), view(1, 0, Rect(200, 200, 800, 800)))
        val layered = LayoutTree(listOf(window("Main", SCREEN, root, card, button), dialog))
        assertEquals(listOf(NodeRef(1, 1), NodeRef(0, 3), NodeRef(0, 2), NodeRef(0, 1)), layered.nodesAt(250, 250))
        assertEquals(listOf(NodeRef(0, 2), NodeRef(0, 1)), layered.nodesAt(150, 150))
    }

    @Test
    fun `FR-LAY-04 보이지 않는 노드와 그 자손은 고르지 않는다`() {
        val hidden = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    root,
                    view(2, 1, Rect(100, 100, 900, 900), visibility = Visibility.Invisible),
                    view(3, 2, Rect(200, 200, 400, 300)),
                    view(4, 1, Rect(100, 100, 900, 900), visibility = Visibility.Gone),
                ),
            ),
        )
        assertEquals(listOf(1), hidden.nodesAt(250, 250).map { it.id })
    }

    @Test
    fun `NFR-REL-05 창 밖의 좌표를 누르면 아무것도 고르지 않는다`() {
        assertEquals(emptyList(), tree.nodesAt(-5, 10))
        assertEquals(emptyList(), tree.nodesAt(Int.MAX_VALUE, Int.MIN_VALUE))
        assertNull(PointPick.next(emptyList(), PointPick.next(emptyList(), null)).selected)
    }
}
