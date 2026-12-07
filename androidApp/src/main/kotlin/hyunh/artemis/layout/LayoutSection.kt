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

/** Buttons leading to the layout scenario screens. Open a screen, then capture it from the Host. */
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

    // Layout switch of the configuration API (same check as SMP-NET-07). When off, Host captures fail with a disabled
    // reason.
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
