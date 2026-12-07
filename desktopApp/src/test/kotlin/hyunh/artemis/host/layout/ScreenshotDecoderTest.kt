package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import hyunh.artemis.core.Screenshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ScreenshotDecoderTest {
    private val decoder = SkiaScreenshotDecoder
    private val limit = LayoutSnapshot.MAX_TOTAL_PIXELS

    @Test
    fun `FR-LAY-02 decodes a JPEG screenshot into an image`() {
        val image = assertNotNull(decoder.decode(jpeg(64, 128), limit))
        assertEquals(64, image.width)
        assertEquals(128, image.height)
    }

    @Test
    fun `NFR-REL-05 a broken JPEG ends as undecodable without throwing`() {
        assertNull(decoder.decode(ByteArray(0), limit))
        assertNull(decoder.decode(ByteArray(1024) { it.toByte() }, limit))
        // A valid header followed by garbage.
        assertNull(decoder.decode(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3), limit))
        // A truncated one is either drawn up to what was read or not decoded. Either way nothing crashes.
        val full = jpeg(256, 256)
        decoder.decode(full.copyOf(full.size / 2), limit)
    }

    @Test
    fun `NFR-REL-05 an image declaring an absurd size is rejected before allocating memory`() {
        assertNull(decoder.decode(jpeg(64, 128), maxPixels = 100))
    }

    @Test
    fun `NFR-REL-05 once all windows of a capture exceed the pixel budget the remaining windows are not decoded`() {
        val limits = mutableListOf<Long>()
        val decoder = ScreenshotDecoder { _, maxPixels ->
            limits += maxPixels
            if (maxPixels >= 60) ImageBitmap(10, 6) else null
        }
        val shot = Screenshot(byteArrayOf(1), 10, 6, 1f)
        val capture = capture(1, window("A", SCREEN, screenshot = shot), window("B", SCREEN, screenshot = shot), window("C", SCREEN, screenshot = shot))
        val snapshot = LayoutSnapshot.of(capture, decoder, maxTotalPixels = 150)
        assertEquals(listOf(150L, 90L, 30L), limits)
        assertEquals(listOf(true, true, false), snapshot.images.map { it != null })
    }
}
