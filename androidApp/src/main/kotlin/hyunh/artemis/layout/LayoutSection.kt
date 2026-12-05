package hyunh.artemis.layout

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import hyunh.artemis.sdk.Artemis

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

    // 설정 API의 레이아웃 스위치(SMP-NET-07과 같은 확인). 끄면 Host의 캡처가 꺼져 있다는 사유로 실패한다.
    var capture by remember { mutableStateOf(true) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Capture layout (no effect in release)", style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = capture,
            onCheckedChange = {
                capture = it
                Artemis.configure { layout = it }
            },
        )
    }
}

private val scenarios: List<Pair<String, Class<out Activity>>> = listOf(
    "Views only" to ViewLayoutActivity::class.java,
    "Compose only" to ComposeLayoutActivity::class.java,
    "Mixed" to MixedLayoutActivity::class.java,
    "Heavy" to HeavyLayoutActivity::class.java,
)
