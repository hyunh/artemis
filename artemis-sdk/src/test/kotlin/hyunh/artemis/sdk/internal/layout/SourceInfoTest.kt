package hyunh.artemis.sdk.internal.layout

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Strings below are copied from what the Compose compiler (Kotlin 2.4) wrote into the sample app and Compose 1.12. */
class SourceInfoTest {
    @Test
    fun `FR-LAY-07 a Composable function body gives its name, call lines, file and package hash`() {
        val info = SourceInfo.parse("C(ComposeLayoutScreen)77@3108L34,78@3164L34,87@3470L1174,80@3204L1440:ComposeLayoutActivity.kt#p3hoab")

        assertTrue(info.isCall)
        assertEquals("ComposeLayoutScreen", info.name)
        assertContentEquals(intArrayOf(77, 78, 87, 80), info.lines)
        assertEquals("ComposeLayoutActivity.kt", info.file)
        assertEquals("p3hoab", info.packageHash)
    }

    @Test
    fun `FR-LAY-07 inline calls and parameter names are read, and lambdas have no name`() {
        val column = SourceInfo.parse("CC(Column)N(modifier,verticalArrangement,horizontalAlignment,content)87@4443L61,88@4509L134:Column.kt#2w3rfo")
        assertEquals("Column", column.name)
        assertContentEquals(intArrayOf(87, 88), column.lines)
        assertEquals("Column.kt", column.file)

        val remember = SourceInfo.parse("CC(remember):ComposeLayoutActivity.kt#9igjgp")
        assertEquals("remember", remember.name)
        assertEquals(0, remember.lines.size)

        val lambda = SourceInfo.parse("CN(padding)92@3663L975,88@3491L1147:ComposeLayoutActivity.kt#p3hoab")
        assertTrue(lambda.isCall)
        assertNull(lambda.name)
        assertContentEquals(intArrayOf(92, 88), lambda.lines)

        val empty = SourceInfo.parse("C:ComposeLayoutActivity.kt#p3hoab")
        assertTrue(empty.isCall)
        assertNull(empty.name)
        assertEquals("ComposeLayoutActivity.kt", empty.file)

        val older = SourceInfo.parse("C(Text)P(10,8:c#ui.graphics.Color,0:c#ui.unit.TextUnit)173@6976L9:Text.kt#2vulpb")
        assertEquals("Text", older.name)
        assertContentEquals(intArrayOf(173), older.lines)
        assertEquals("2vulpb", older.packageHash)
    }

    @Test
    fun `FR-LAY-07 a control flow group lists positions only and repeats after the star`() {
        val branch = SourceInfo.parse("122@4720L22,123@4772L66,121@4676L346")
        assertFalse(branch.isCall)
        assertNull(branch.file)
        assertContentEquals(intArrayOf(122, 123, 121), branch.lines)

        val loop = SourceInfo.parse("C10@1L2,*191@7901L20,190@7788L351")
        assertEquals(1, loop.repeatFrom)
        val cursor = Cursor(loop)
        assertEquals(listOf(10, 191, 190, 191, 190), List(5) { cursor.nextLine() })

        val noRepeat = Cursor(SourceInfo.parse("1@0L1"))
        assertEquals(listOf(1, -1), List(2) { noRepeat.nextLine() })
    }

    @Test
    fun `NFR-REL-01 malformed source information never throws`() {
        for (text in listOf("", "C(", "C(Name", "C(Name)@", "12@", "12@3L", "C(A)P(1,2", "garbage", "C(X)1@2L3,,:", "C(X)#")) {
            SourceInfo.parse(text) // must not throw
        }
        assertEquals("Name", SourceInfo.parse("C(Name)").name)
        assertNull(SourceInfo.parse("C(Name)12@").name, "an unreadable position leaves the whole string unread")
        assertNull(SourceInfo.parse("C(X)1@2L3:").file)
    }

    @Test
    fun `FR-LAY-07 Compose library packages are recognized by the hash the compiler writes`() {
        // Hashes seen in real source information: runtime, foundation.layout and ui.layout.
        assertTrue(LibraryPackages.contains("9igjgp"))
        assertTrue(LibraryPackages.contains("2w3rfo"))
        assertTrue(LibraryPackages.contains("80mrfh"))
        // The sample app's own package.
        assertEquals("p3hoab", LibraryPackages.packageHash("hyunh.artemis.layout"))
        assertFalse(LibraryPackages.contains("p3hoab"))
    }
}
