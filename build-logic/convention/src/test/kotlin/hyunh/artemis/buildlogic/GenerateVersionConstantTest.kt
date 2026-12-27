package hyunh.artemis.buildlogic

import kotlin.test.Test
import kotlin.test.assertEquals

class GenerateVersionConstantTest {
    @Test
    fun `writes an internal constant`() {
        assertEquals(
            "// Generated from VERSION_NAME in gradle.properties. Do not edit.\n" +
                "package hyunh.artemis.sdk.internal\n\n" +
                "internal const val SDK_VERSION = \"1.0.0-alpha03\"\n",
            GenerateVersionConstant.versionSource("hyunh.artemis.sdk.internal", "SDK_VERSION", internal = true, version = "1.0.0-alpha03"),
        )
    }

    @Test
    fun `writes a public constant`() {
        assertEquals(
            "// Generated from VERSION_NAME in gradle.properties. Do not edit.\n" +
                "package hyunh.artemis\n\n" +
                "const val HOST_VERSION = \"1.0.0\"\n",
            GenerateVersionConstant.versionSource("hyunh.artemis", "HOST_VERSION", internal = false, version = "1.0.0"),
        )
    }
}
