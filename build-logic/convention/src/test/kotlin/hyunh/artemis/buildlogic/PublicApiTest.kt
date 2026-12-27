package hyunh.artemis.buildlogic

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PublicApiTest {
    private val testClasses = File(PublicApiTest::class.java.protectionDomain.codeSource.location.toURI())
    private val sample = "hyunh/artemis/buildlogic/fixture/api/Sample"

    @Test
    fun `reads public and protected members with their nullability and leaves out the rest`() {
        val api = PublicApi.read(testClasses, "hyunh/artemis/buildlogic/fixture/api")

        assertEquals(
            sortedSetOf(
                "class $sample : java/lang/Object []",
                "method $sample.<init>(Ljava/lang/String;)V params 0:NotNull",
                "method $sample.getName()Ljava/lang/String; returns NotNull",
                "method $sample.getNote()Ljava/lang/String; returns Nullable",
                "method $sample.setNote(Ljava/lang/String;)V params 0:Nullable",
                "method $sample.greet(Ljava/lang/String;)Ljava/lang/String; returns NotNull params 0:Nullable",
                "method $sample.guarded()V",
            ),
            api,
        )
    }

    @Test
    fun `a package without classes has no API`() {
        assertEquals(emptySet(), PublicApi.read(testClasses, "hyunh/artemis/buildlogic/fixture/none"))
    }

    @Test
    fun `the same API in the SDK and the no-op is no difference`() {
        assertNull(PublicApi.sdkNoopDifference(setOf("a", "b"), setOf("b", "a")))
    }

    @Test
    fun `names what only the SDK or only the no-op has`() {
        val difference = PublicApi.sdkNoopDifference(setOf("a", "b"), setOf("b", "c"))!!

        assertTrue("  only in SDK:   a" in difference, difference)
        assertTrue("  only in no-op: c" in difference, difference)
        assertTrue("b" !in difference.lines().drop(1).joinToString(), difference)
    }

    @Test
    fun `blank lines of the accepted API do not count`() {
        assertNull(PublicApi.baselineDifference(setOf("a", "b"), listOf("a", "", "b", " "), "artemis-sdk.api"))
    }

    @Test
    fun `shows removed and added lines against the accepted API and how to accept them`() {
        val difference = PublicApi.baselineDifference(setOf("a", "c"), listOf("a", "b"), "artemis-sdk.api")!!

        assertEquals(
            "The public API of artemis-sdk differs from the accepted API in artemis-sdk.api:\n  - b\n  + c\n" +
                "If the change is intended, run ./gradlew updateSdkApi and commit the file.",
            difference,
        )
    }
}
