package hyunh.artemis.host.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class PanesTest {
    private val limits = PanelLimits(default = 300.dp, min = 200.dp, max = 600.dp, minRest = 400.dp)

    @Test
    fun `FR-GUI-01 a panel is drawn at the width the user dragged it to while it fits`() {
        assertEquals(350.dp, limits.fit(350.dp, available = 1200.dp))
    }

    @Test
    fun `FR-GUI-01 a panel stays within its minimum and maximum width`() {
        assertEquals(200.dp, limits.fit(50.dp, available = 1200.dp))
        assertEquals(600.dp, limits.fit(900.dp, available = 1200.dp))
    }

    @Test
    fun `FR-GUI-01 a panel narrows to leave room for the main screen when the window is small`() {
        assertEquals(300.dp, limits.fit(500.dp, available = 700.dp))
        // When there is not even room for both, the panel keeps its minimum width.
        assertEquals(200.dp, limits.fit(500.dp, available = 450.dp))
    }

    @Test
    fun `FR-GUI-01 the default widths fit the default window`() {
        val window = 1440.dp
        val content = window - SIDEBAR_LIMITS.fit(SIDEBAR_LIMITS.default, window)
        assertEquals(SIDEBAR_LIMITS.default, SIDEBAR_LIMITS.fit(SIDEBAR_LIMITS.default, window))
        assertEquals(DETAIL_LIMITS.default, DETAIL_LIMITS.fit(DETAIL_LIMITS.default, content))
    }
}
