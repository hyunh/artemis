package hyunh.artemis.layout

import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import hyunh.artemis.R

/**
 * Layout scenario screen mixing View and Compose.
 *
 * Nesting goes View hierarchy → ComposeView → AndroidView (LinearLayout) → a TextView and another ComposeView, so it
 * contains embedding in both directions.
 */
class MixedLayoutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mixed_layout)

        findViewById<ComposeView>(R.id.mixed_compose).setContent {
            MaterialTheme {
                var taps by remember { mutableIntStateOf(0) }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("compose_in_view"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Compose inside a View", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { taps++ }, modifier = Modifier.testTag("compose_button")) { Text("Tapped $taps") }
                    AndroidView(
                        factory = { context -> embeddedViews(context) },
                        modifier = Modifier.fillMaxWidth().testTag("android_view"),
                    )
                    Text("Compose below the AndroidView", modifier = Modifier.testTag("compose_footer"))
                }
            }
        }
    }

    /** Views placed inside Compose, with Compose placed inside them again. */
    private fun embeddedViews(context: android.content.Context) = LinearLayout(context).apply {
        id = R.id.embedded_container
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.rgb(0xFF, 0xF3, 0xE0))
        setPadding(dp(8), dp(8), dp(8), dp(8))

        addView(
            TextView(context).apply {
                id = R.id.embedded_text
                text = "View inside Compose"
            },
        )
        addView(
            ComposeView(context).apply {
                id = R.id.embedded_compose
                setContent {
                    MaterialTheme {
                        Text("Compose inside View inside Compose", modifier = Modifier.testTag("nested_compose_text"))
                    }
                }
            },
        )
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
