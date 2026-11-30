package hyunh.artemis.host.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ScreenshotDecoderTest {
    private val decoder = SkiaScreenshotDecoder()

    @Test
    fun `FR-LAY-02 JPEG 스크린샷을 이미지로 해석한다`() {
        val image = assertNotNull(decoder.decode(jpeg(64, 128)))
        assertEquals(64, image.width)
        assertEquals(128, image.height)
    }

    @Test
    fun `NFR-REL-05 깨진 JPEG은 예외 없이 해석하지 못한 것으로 끝난다`() {
        assertNull(decoder.decode(ByteArray(0)))
        assertNull(decoder.decode(ByteArray(1024) { it.toByte() }))
        // 머리는 맞지만 그 뒤가 쓰레기인 것.
        assertNull(decoder.decode(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)))
        // 뒷부분이 잘린 것은 읽힌 데까지 그리거나 해석하지 못한다. 어느 쪽이든 죽지 않는다.
        val full = jpeg(256, 256)
        decoder.decode(full.copyOf(full.size / 2))
    }

    @Test
    fun `NFR-REL-05 터무니없이 큰 크기를 적은 이미지는 메모리를 잡기 전에 거절한다`() {
        assertNull(SkiaScreenshotDecoder(maxPixels = 100).decode(jpeg(64, 128)))
    }
}
