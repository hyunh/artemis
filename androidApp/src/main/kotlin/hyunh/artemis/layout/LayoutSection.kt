package hyunh.artemis.layout

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** 레이아웃 시나리오 화면으로 가는 버튼들. 화면을 띄운 뒤 Host에서 캡처한다. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LayoutSection() {
    val context = LocalContext.current
    Text(
        "Opens a screen to capture from the Host. This screen itself is the typical case.",
        style = MaterialTheme.typography.bodySmall,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        scenarios.forEach { (label, activity) ->
            OutlinedButton(onClick = { context.startActivity(Intent(context, activity)) }) { Text(label) }
        }
    }
}

private val scenarios: List<Pair<String, Class<out Activity>>> = listOf(
    "Views only" to ViewLayoutActivity::class.java,
    "Compose only" to ComposeLayoutActivity::class.java,
    "Mixed" to MixedLayoutActivity::class.java,
    "Heavy" to HeavyLayoutActivity::class.java,
)
