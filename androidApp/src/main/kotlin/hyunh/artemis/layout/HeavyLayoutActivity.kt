package hyunh.artemis.layout

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import hyunh.artemis.R
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * 캡처 비용을 재기 위한 무거운 레이아웃 시나리오 화면. 한 번에 하나를 골라 보여 준다.
 *
 * - 깊은 View 트리: FrameLayout을 [DEPTH]단 중첩
 * - 깊은 Compose 트리: semantics가 있는 Box를 [DEPTH]단 중첩
 * - 긴 지연 목록: [LAZY_ROWS]행 LazyColumn. 보이는 행만 컴포지션에 있다
 * - 긴 일반 목록: [EAGER_ROWS]행 스크롤 Column. 화면 밖 행도 모두 컴포지션에 있다
 */
class HeavyLayoutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                HeavyLayoutScreen()
            }
        }
    }
}

private const val DEPTH = 40
private const val LAZY_ROWS = 1_000
private const val EAGER_ROWS = 500

private enum class HeavyCase(val label: String) {
    DeepViews("Deep views ($DEPTH)"),
    DeepCompose("Deep compose ($DEPTH)"),
    LazyList("Lazy list ($LAZY_ROWS)"),
    EagerList("Column ($EAGER_ROWS)"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeavyLayoutScreen() {
    var case by remember { mutableStateOf(HeavyCase.DeepViews) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Heavy screen", style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HeavyCase.entries.forEach { entry ->
                FilterChip(selected = case == entry, onClick = { case = entry }, label = { Text(entry.label) })
            }
        }
        when (case) {
            HeavyCase.DeepViews -> AndroidView(factory = ::deepViews, modifier = Modifier.fillMaxWidth().testTag("deep_views"))
            HeavyCase.DeepCompose -> DeepBoxes(DEPTH)
            HeavyCase.LazyList -> LazyColumn(Modifier.fillMaxSize().testTag("lazy_list")) {
                items(LAZY_ROWS) { index -> ListRow(index) }
            }
            HeavyCase.EagerList -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("eager_list")) {
                repeat(EAGER_ROWS) { index -> ListRow(index) }
            }
        }
    }
}

@Composable
private fun ListRow(index: Int) {
    Text(
        "Row $index",
        modifier = Modifier
            .fillMaxWidth()
            .background(if (index % 2 == 0) ComposeColor(0xFFE8EAF6) else ComposeColor(0xFFC5CAE9))
            .padding(12.dp)
            .testTag("row_$index"),
    )
}

/** [level]부터 [depth]단까지 Box를 중첩한다. 단마다 testTag가 있어 semantics 노드가 하나씩 생긴다. */
@Composable
private fun DeepBoxes(depth: Int, level: Int = 0) {
    if (level == depth) {
        Text("Leaf at depth $depth", modifier = Modifier.testTag("deep_leaf"))
        return
    }
    Box(
        Modifier
            .background(lerp(ComposeColor(0xFFE3F2FD), ComposeColor(0xFF1565C0), level / depth.toFloat()))
            .padding(2.dp)
            .testTag("deep_$level"),
    ) {
        DeepBoxes(depth, level + 1)
    }
}

/** FrameLayout을 [DEPTH]단 중첩하고 맨 안쪽에 TextView를 둔다. */
private fun deepViews(context: Context): FrameLayout {
    val pad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, context.resources.displayMetrics).toInt()
    val root = FrameLayout(context)
    var parent: ViewGroup = root
    for (level in 0 until DEPTH) {
        val child = FrameLayout(context).apply {
            setPadding(pad, pad, pad, pad)
            val shade = 0xF0 - level * 0xA0 / DEPTH
            setBackgroundColor(Color.rgb(shade, shade, 0xFF))
        }
        parent.addView(child, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        parent = child
    }
    parent.addView(
        TextView(context).apply {
            id = R.id.deep_view_leaf
            text = "Leaf at depth $DEPTH"
            setBackgroundColor(Color.WHITE)
        },
    )
    return root
}
