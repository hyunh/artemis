package hyunh.artemis.sdk.internal

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins down the initialization premises the SDK manifest must keep.
 *
 * The SDK starts without app code through a provider declared in the manifest, and since that provider specifies no
 * process, it is created only in the app's default (main) process. The actual behavior can only be observed on a
 * device, so this checks that the declarations producing it have not changed.
 */
class InitProviderManifestTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    // The working directory of Android unit tests is the module directory.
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
    fun `FR-SDK-01 an init provider is declared so the SDK starts by just adding the dependency`() {
        assertTrue(
            providers.any { it.getAttributeNS(androidNs, "name") == ArtemisInitProvider::class.java.name },
            "SDK manifest does not declare ${ArtemisInitProvider::class.java.simpleName}",
        )
        // The authority must differ per app so several apps using the SDK on the same device do not conflict on install.
        assertEquals("\${applicationId}.artemis-init", initProvider.getAttributeNS(androidNs, "authorities"))
        // Other apps have no reason to access this provider.
        assertEquals("false", initProvider.getAttributeNS(androidNs, "exported"))
    }

    @Test
    fun `FR-CON-08 the init provider specifies no process, so it is created only in the main process`() {
        assertFalse(initProvider.hasAttributeNS(androidNs, "process"), "provider has android:process set")
        assertFalse(initProvider.hasAttributeNS(androidNs, "multiprocess"), "provider has android:multiprocess set")
        val application = manifest.getElementsByTagName("application").item(0) as Element
        assertFalse(application.hasAttributeNS(androidNs, "process"), "application in the SDK manifest has android:process set")
    }
}
