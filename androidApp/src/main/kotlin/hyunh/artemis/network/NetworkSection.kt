package hyunh.artemis.network

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private const val BURST_COUNT = 10_000
private const val RECENT_RESULTS = 6

/** Network scenario buttons and results. Results are shown for comparison with the Host list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkSection() {
    val lab = remember { NetworkLab() }
    var ready by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateListOf<ScenarioResult>() }
    fun record(result: ScenarioResult) {
        results.add(0, result)
        while (results.size > RECENT_RESULTS) results.removeAt(results.lastIndex)
    }

    LaunchedEffect(lab) {
        lab.start()
        ready = true
    }
    DisposableEffect(lab) { onDispose { lab.close() } }

    Text(
        "Every request goes to a server inside this app on 127.0.0.1, so results do not depend on the internet.",
        style = MaterialTheme.typography.bodySmall,
    )

    NetworkLab.scenarios.groupBy { it.group }.forEach { (group, scenarios) ->
        Text(group, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            scenarios.forEach { scenario ->
                OutlinedButton(enabled = ready, onClick = { scope.launch { record(lab.run(scenario)) } }) {
                    Text(scenario.label)
                }
            }
        }
    }

    SettingsControls(onChange = lab::applySettings)
    BurstControls(enabled = ready, onRun = { onProgress -> lab.burst(BURST_COUNT, onProgress = onProgress) }, onDone = ::record)

    Text("Recent results", style = MaterialTheme.typography.labelLarge)
    if (results.isEmpty()) Text("—", style = MaterialTheme.typography.bodySmall)
    results.forEach { ResultRow(it) }
}

@Composable
private fun SettingsControls(onChange: (network: Boolean, maskApiKey: Boolean, smallBodyLimit: Boolean) -> Unit) {
    var network by remember { mutableStateOf(true) }
    var maskApiKey by remember { mutableStateOf(false) }
    var smallBodyLimit by remember { mutableStateOf(false) }
    fun apply() = onChange(network, maskApiKey, smallBodyLimit)

    Text("Artemis settings (no effect in release)", style = MaterialTheme.typography.labelLarge)
    SwitchRow("Capture network", network) { network = it; apply() }
    SwitchRow("Mask ${NetworkLab.API_KEY_HEADER}", maskApiKey) { maskApiKey = it; apply() }
    SwitchRow("Body limit ${NetworkLab.SMALL_BODY_LIMIT} bytes", smallBodyLimit) { smallBodyLimit = it; apply() }
}

@Composable
private fun BurstControls(enabled: Boolean, onRun: suspend ((Int) -> Unit) -> ScenarioResult, onDone: (ScenarioResult) -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }

    Text("Bulk", style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            enabled = enabled && !running,
            onClick = {
                running = true
                progress = 0
                scope.launch {
                    try {
                        onDone(onRun { progress = it })
                    } finally {
                        running = false
                    }
                }
            },
        ) { Text("Send $BURST_COUNT requests") }
        // A constantly running animation, to see by eye whether the screen stutters (jank) during a burst of requests.
        if (running) CircularProgressIndicator(modifier = Modifier.size(24.dp))
    }
    if (running) {
        LinearProgressIndicator(progress = { progress / BURST_COUNT.toFloat() }, modifier = Modifier.fillMaxWidth())
        Text("$progress / $BURST_COUNT", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ResultRow(result: ScenarioResult) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(result.label, style = MaterialTheme.typography.bodySmall)
        Text(result.summary, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
    }
}
