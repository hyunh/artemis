package hyunh.artemis.buildlogic

import kotlin.test.Test
import kotlin.test.assertEquals

class ThirdPartyNoticesTest {
    private val jdkRelease = listOf("IMPLEMENTOR=\"Azul Systems, Inc.\"", "JAVA_VERSION=\"21.0.5\"", "no equals sign here")
    private val libraries = setOf(
        "org.jetbrains.skiko:skiko-awt:0.9.1",
        "org.jetbrains.skiko:skiko-awt-runtime-macos-arm64:0.9.1",
        "io.ktor:ktor-io:3.0.0",
    )
    private val notices = listOf(
        "Libraries:",
        "  org.jetbrains.skiko:skiko-awt",
        "  org.jetbrains.skiko:skiko-awt-runtime-*",
        "  io.ktor:ktor-io",
        "Skiko version: 0.9.1",
        "Java runtime: Azul Systems, Inc., Java 21",
    )

    @Test
    fun `notices that match the packaged libraries and runtime pass, with one entry for every Skiko runtime`() {
        assertEquals(emptyList(), ThirdPartyNotices.failures(notices, libraries, jdkRelease))
    }

    @Test
    fun `names libraries packaged but not listed, and listed but not packaged`() {
        val failures = ThirdPartyNotices.failures(
            notices + "  com.example:gone",
            libraries + "com.squareup.okio:okio:3.9.0",
            jdkRelease,
        )

        assertEquals(listOf("Packaged but not listed: com.squareup.okio:okio", "Listed but not packaged: com.example:gone"), failures)
    }

    @Test
    fun `asks for a review when Skiko or the Java runtime changes`() {
        val failures = ThirdPartyNotices.failures(
            notices,
            libraries.map { it.replace("0.9.1", "0.9.2") }.toSet(),
            listOf("IMPLEMENTOR=\"Eclipse Adoptium\"", "JAVA_VERSION=\"21.0.5\""),
        )

        assertEquals(
            listOf(
                "Missing line (review the notices of that component): Skiko version: 0.9.2",
                "Missing line (review the notices of that component): Java runtime: Eclipse Adoptium, Java 21",
            ),
            failures,
        )
    }
}
