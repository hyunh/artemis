package hyunh.artemis.sdk.internal

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SDK 매니페스트가 지켜야 하는 초기화 전제를 고정한다.
 *
 * SDK는 앱 코드 없이 매니페스트에 선언한 provider로 시작하고, 그 provider는 프로세스를 지정하지 않아
 * 앱의 기본(메인) 프로세스에서만 생성된다. 실제 동작은 기기에서만 볼 수 있으므로, 여기서는 그 동작을
 * 만드는 선언이 바뀌지 않았는지 확인한다.
 */
class InitProviderManifestTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    // Android 단위 테스트의 작업 디렉터리는 모듈 디렉터리다.
    private val manifest: Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml"))
        .documentElement

    private val providers: List<Element> = manifest.getElementsByTagName("provider").let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private val initProvider: Element
        get() = providers.single { it.getAttributeNS(androidNs, "name") == ArtemisInitProvider::class.java.name }

    @Test
    fun `FR-SDK-01 의존성만 추가하면 SDK가 시작되도록 초기화 provider를 선언한다`() {
        assertTrue(
            providers.any { it.getAttributeNS(androidNs, "name") == ArtemisInitProvider::class.java.name },
            "SDK 매니페스트에 ${ArtemisInitProvider::class.java.simpleName} 선언이 없다",
        )
        // 앱마다 authority가 달라야 같은 기기의 여러 앱이 SDK를 함께 써도 설치가 충돌하지 않는다.
        assertEquals("\${applicationId}.artemis-init", initProvider.getAttributeNS(androidNs, "authorities"))
        // 다른 앱이 이 provider에 접근할 이유가 없다.
        assertEquals("false", initProvider.getAttributeNS(androidNs, "exported"))
    }

    @Test
    fun `FR-CON-08 초기화 provider는 프로세스를 지정하지 않아 메인 프로세스에서만 생성된다`() {
        assertFalse(initProvider.hasAttributeNS(androidNs, "process"), "provider에 android:process가 지정됐다")
        assertFalse(initProvider.hasAttributeNS(androidNs, "multiprocess"), "provider에 android:multiprocess가 지정됐다")
        val application = manifest.getElementsByTagName("application").item(0) as Element
        assertFalse(application.hasAttributeNS(androidNs, "process"), "SDK 매니페스트의 application에 android:process가 지정됐다")
    }
}
