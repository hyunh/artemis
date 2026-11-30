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
    private val dot = view(4, 2, Rect(500, 500, 501, 501)) // 1×1
    private val badge = view(5, 1, Rect(350, 250, 450, 350)) // card 뒤에 그려진 형제. button 일부를 덮는다

    private val tree = LayoutTree(listOf(window("Main", SCREEN, root, card, button, dot, badge)))

    @Test
    fun `FR-LAY-04 누른 점의 가장 안쪽 노드를 먼저 고른다`() {
        assertEquals(listOf(3, 2, 1), tree.nodesAt(250, 250).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 겹친 곳에서는 위에 그려진 노드가 그 아래의 더 깊은 노드보다 먼저다`() {
        assertEquals(listOf(5, 3, 2, 1), tree.nodesAt(380, 280).map { it.id })

        // 목록 항목(깊이 4) 위에 떠 있는 FAB(깊이 1)를 누르면 FAB를 고른다.
        val withFab = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    view(1, 0, SCREEN),
                    view(2, 1, SCREEN, name = "RecyclerView"),
                    view(3, 2, Rect(0, 1800, 1080, 2400)),
                    view(4, 3, Rect(0, 1800, 1080, 2400)),
                    view(5, 4, Rect(0, 1800, 1080, 2400), name = "TextView"),
                    view(6, 1, Rect(880, 2200, 1040, 2360), name = "FloatingActionButton"),
                ),
            ),
        )
        assertEquals(listOf(6, 5, 4, 3, 2, 1), withFab.nodesAt(900, 2300).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 1픽셀짜리 노드도 고를 수 있다`() {
        assertEquals(NodeRef(0, 4), tree.nodesAt(500, 500).first())
        assertEquals(listOf(2, 1), tree.nodesAt(501, 501).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 스크롤해서 부모 밖으로 나간 자식은 고르지 않는다`() {
        val scrolled = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    view(1, 0, SCREEN),
                    view(2, 1, Rect(0, 0, 1080, 150), name = "Toolbar"),
                    view(3, 1, Rect(0, 150, 1080, 2400), name = "ScrollView"),
                    view(4, 3, Rect(0, -200, 1080, 300), name = "Header"), // 위로 스크롤되어 툴바 아래에 걸쳐 있다
                ),
            ),
        )
        assertEquals(listOf(2, 1), scrolled.nodesAt(500, 100).map { it.id })
        assertEquals(listOf(4, 3, 1), scrolled.nodesAt(500, 200).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 같은 노드들 위를 다시 누르면 다음 후보로 넘어가고 한 바퀴 돌면 처음으로 온다`() {
        var pick = PointPick.next(tree.nodesAt(380, 280), null)
        val picked = mutableListOf(pick.selected?.id)
        repeat(4) {
            pick = PointPick.next(tree.nodesAt(380, 280), pick)
            picked += pick.selected?.id
        }
        assertEquals(listOf<Int?>(5, 3, 2, 1, 5), picked)

        // 다른 노드들 위를 누르면 다시 맨 위부터 고른다.
        assertEquals(3, PointPick.next(tree.nodesAt(250, 250), pick).selected?.id)
    }

    @Test
    fun `FR-LAY-04 위의 창이 아래 창보다 먼저다`() {
        val dialog = window("Dialog", Rect(200, 200, 800, 800), view(1, 0, Rect(200, 200, 800, 800)))
        val layered = LayoutTree(listOf(window("Main", SCREEN, root, card, button), dialog))
        assertEquals(listOf(NodeRef(1, 1), NodeRef(0, 3), NodeRef(0, 2), NodeRef(0, 1)), layered.nodesAt(250, 250))
        assertEquals(listOf(NodeRef(0, 2), NodeRef(0, 1)), layered.nodesAt(150, 150))
    }

    @Test
    fun `FR-LAY-04 창 밖으로 나간 노드는 고르지 않는다`() {
        val dialog = window("Dialog", Rect(200, 200, 800, 800), view(1, 0, Rect(0, 0, 1000, 1000)))
        assertEquals(emptyList(), LayoutTree(listOf(dialog)).nodesAt(100, 100))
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
    fun `NFR-REL-05 부모 없는 노드와 순환 노드도 고를 수 있고 창 밖 좌표는 아무것도 고르지 않는다`() {
        val messy = LayoutTree(listOf(window("Main", SCREEN, view(1, 99, SCREEN), view(2, 3, SCREEN), view(3, 2, SCREEN))))
        assertEquals(listOf(3, 2, 1), messy.nodesAt(10, 10).map { it.id })

        assertEquals(emptyList(), tree.nodesAt(-5, 10))
        assertEquals(emptyList(), tree.nodesAt(Int.MAX_VALUE, Int.MIN_VALUE))
        assertNull(PointPick.next(emptyList(), PointPick.next(emptyList(), null)).selected)
    }
}
