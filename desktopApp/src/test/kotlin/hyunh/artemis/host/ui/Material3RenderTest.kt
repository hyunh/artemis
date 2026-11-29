package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import kotlin.test.Test

/**
 * Material3와 Compose foundation의 버전이 서로 맞는지 실제로 그려서 확인한다.
 *
 * 둘이 어긋나면 컴파일은 되지만 컴포넌트를 그리는 순간 `AbstractMethodError`로 앱이 죽는다. 화면을 띄우지
 * 않는 다른 테스트로는 드러나지 않으므로, 화면 밖 장면에 텍스트 입력칸을 그려 본다.
 */
class Material3RenderTest {
    @Test
    fun `FR-NET-09 검색 입력에 쓰는 Material3 텍스트 필드를 그려도 앱이 죽지 않는다`() {
        ImageComposeScene(width = 400, height = 200).use { scene ->
            scene.setContent { MaterialTheme { OutlinedTextField(value = "abc", onValueChange = {}) } }
            scene.render()
        }
    }
}
