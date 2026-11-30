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
    fun `FR-LAY-02 JPEG 스크린샷을 이미지로 해석한다`() {
        val image = assertNotNull(decoder.decode(jpeg(64, 128), limit))
        assertEquals(64, image.width)
        assertEquals(128, image.height)
    }

    @Test
    fun `NFR-REL-05 깨진 JPEG은 예외 없이 해석하지 못한 것으로 끝난다`() {
        assertNull(decoder.decode(ByteArray(0), limit))
        assertNull(decoder.decode(ByteArray(1024) { it.toByte() }, limit))
        // 머리는 맞지만 그 뒤가 쓰레기인 것.
        assertNull(decoder.decode(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3), limit))
        // 뒷부분이 잘린 것은 읽힌 데까지 그리거나 해석하지 못한다. 어느 쪽이든 죽지 않는다.
        val full = jpeg(256, 256)
        decoder.decode(full.copyOf(full.size / 2), limit)
    }

    @Test
    fun `NFR-REL-05 터무니없이 큰 크기를 적은 이미지는 메모리를 잡기 전에 거절한다`() {
        assertNull(decoder.decode(jpeg(64, 128), maxPixels = 100))
    }

    @Test
    fun `NFR-REL-05 캡처 하나의 모든 창을 합쳐 픽셀 한도를 넘으면 나머지 창은 해석하지 않는다`() {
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
