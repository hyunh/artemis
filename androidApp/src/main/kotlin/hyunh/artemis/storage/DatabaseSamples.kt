package hyunh.artemis.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Databases for the Host's database screen. Each button runs one of [DatabaseScenarios]' commands:
 *
 * - seed: a Room database with many column types, a view and a full-text table; a database made without Room; and a
 *   file named like a database that is not SQLite
 * - big: a million rows and large BLOBs
 * - write-start / write-stop: a writer that keeps committing transactions, to compare the Host's reads with
 * - bundled-…: databases opened with the SQLite the app bundles instead of Android's
 * - integrity / stats: check the databases and report the writers' counts
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DatabaseSamples() {
    val context = LocalContext.current
    var status by remember { mutableStateOf(DatabaseScenarios.status) }
    LaunchedEffect(Unit) {
        while (true) {
            status = DatabaseScenarios.status
            delay(500)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DatabaseScenarios.commands.forEach { command ->
                OutlinedButton(onClick = { DatabaseScenarios.run(context, command) }) { Text(command) }
            }
        }
        Text(status, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
}
