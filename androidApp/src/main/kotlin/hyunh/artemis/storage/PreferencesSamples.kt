package hyunh.artemis.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DataStore and SharedPreferences files for the Host's preferences screen:
 *
 * - "Write sample files" writes the Preferences DataStore, Proto DataStore and SharedPreferences samples
 * - The counters go up with `apply()`, `commit()` and DataStore, once per tap or continuously, and show the values the
 *   app reads, to compare with what the Host shows after refreshing
 */
@Composable
fun PreferencesSamples() {
    val lab = PreferencesLab.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Not written in this run.") }
    var counters by remember { mutableStateOf<PreferencesLab.Counters?>(null) }
    var counting by remember { mutableStateOf(false) }

    suspend fun readCounters() {
        counters = withContext(Dispatchers.IO) { lab.counters() }
    }

    LaunchedEffect(Unit) { readCounters() }
    LaunchedEffect(counting) {
        while (counting && isActive) {
            withContext(Dispatchers.IO) { lab.count() }
            readCounters()
            delay(100)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    status = "Writing…"
                    status = try {
                        withContext(Dispatchers.IO) { lab.writeSamples() }
                        "Written: settings, big_value, many_keys, counters, profile.pb (DataStore); " +
                            "sample_prefs, big_prefs, unused_prefs, counters (SharedPreferences)."
                    } catch (e: Exception) {
                        "Failed: $e"
                    }
                }
            }) { Text("Write sample files") }
        }
        Text(status)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { lab.count() }
                    readCounters()
                }
            }) { Text("Count +1") }
            OutlinedButton(onClick = { counting = !counting }) { Text(if (counting) "Stop counting" else "Keep counting") }
        }
        val current = counters
        Text(
            if (current == null) {
                "Counters: reading…"
            } else {
                "Counters: apply() ${current.apply} · commit() ${current.commit} · DataStore ${current.dataStore}"
            },
        )
    }
}
