package hyunh.artemis.buildlogic

import hyunh.artemis.buildlogic.ReleaseClasses.Entry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseClassesTest {
    private val app = Entry("hyunh/artemis/MainActivity.class", "classes", 1000)
    private val noop = Entry("hyunh/artemis/sdk/Artemis.class", "noop.jar", 300)

    private fun check(vararg classes: Entry, max: Long = 1024) = ReleaseClasses.check(
        classes = classes.toList(),
        forbiddenPrefixes = listOf("hyunh/artemis/sdk/internal/", "com/google/protobuf/"),
        artemisPrefix = "hyunh/artemis/sdk/",
        maxArtemisBytes = max,
        requiredClass = "hyunh/artemis/MainActivity.class",
    )

    @Test
    fun `reports the classes checked and the size of the no-op`() {
        val result = check(app, noop, Entry("hyunh/artemis/sdk/ArtemisConfig.class", "noop.jar", 200))

        assertNull(result.failure)
        assertEquals("Checked 3 classes, no forbidden prefixes\n2 Artemis classes, 500 bytes (limit 1024 bytes, uncompressed .class)\n", result.report)
    }

    @Test
    fun `fails when the app's own class is missing, as the input is then wired wrong`() {
        assertEquals(
            "hyunh/artemis/MainActivity.class not found among release classes. The check input may be wired incorrectly.",
            check(noop).failure,
        )
    }

    @Test
    fun `names each forbidden prefix found, with where it came from`() {
        val result = check(
            app,
            noop,
            Entry("hyunh/artemis/sdk/internal/Server.class", "sdk.jar", 10),
            Entry("hyunh/artemis/sdk/internal/Buffer.class", "sdk.jar", 10),
            Entry("com/google/protobuf/Any.class", "protobuf.jar", 10),
        )

        assertEquals(
            "The release output contains Artemis classes:\n" +
                "  hyunh/artemis/sdk/internal/ — 2 classes (from: sdk.jar), e.g. hyunh/artemis/sdk/internal/Server.class\n" +
                "  com/google/protobuf/ — 1 classes (from: protobuf.jar), e.g. com/google/protobuf/Any.class",
            result.failure,
        )
    }

    @Test
    fun `fails when no no-op class is there`() {
        assertEquals(
            "No classes under hyunh/artemis/sdk/ found among release classes. The no-op is not attached or the prefix is wrong.",
            check(app).failure,
        )
    }

    @Test
    fun `fails over the size limit, naming the largest classes`() {
        assertEquals(
            "Artemis classes add 300 bytes to release, over the limit of 299 bytes (NFR-ISO-02). Largest: hyunh/artemis/sdk/Artemis.class 300B",
            check(app, noop, max = 299).failure,
        )
    }
}
