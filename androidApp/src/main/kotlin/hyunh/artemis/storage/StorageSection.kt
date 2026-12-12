package hyunh.artemis.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/** Storage scenarios: data for the Host's database and preferences screens to read. */
@Composable
fun StorageSection() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Databases", style = MaterialTheme.typography.titleSmall)
        DatabaseSamples()
        Text("DataStore and SharedPreferences", style = MaterialTheme.typography.titleSmall)
        PreferencesSamples()
    }
}
