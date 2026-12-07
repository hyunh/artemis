package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import kotlin.test.Test

/**
 * Checks by actually drawing that the Material3 and Compose foundation versions match.
 *
 * If they mismatch, it compiles but the app dies with `AbstractMethodError` the moment a component is drawn. Other
 * tests that do not show a screen cannot catch this, so a text field is drawn into an offscreen scene.
 */
class Material3RenderTest {
    @Test
    fun `FR-NET-09 drawing the Material3 text field used for search input does not crash the app`() {
        ImageComposeScene(width = 400, height = 200).use { scene ->
            scene.setContent { MaterialTheme { OutlinedTextField(value = "abc", onValueChange = {}) } }
            scene.render()
        }
    }
}
