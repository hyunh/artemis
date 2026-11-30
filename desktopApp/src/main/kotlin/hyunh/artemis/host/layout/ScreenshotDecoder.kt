package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data

/** 스크린샷 JPEG을 화면에 그릴 이미지로 바꾼다. */
fun interface ScreenshotDecoder {
    /** 해석하지 못했거나 픽셀 수가 [maxPixels]를 넘으면 `null`. 예외를 던지지 않는다. */
    fun decode(jpeg: ByteArray, maxPixels: Long): ImageBitmap?
}

/**
 * Skia로 해석한다.
 *
 * 머리만 먼저 읽어 크기를 보고, 한도를 넘으면 해석하지 않는다. 손상된 파일이 터무니없는 크기를 적어 Host의
 * 메모리를 다 쓰는 일을 막는다. 뒷부분이 잘린 JPEG은 읽힌 부분까지만 그린다.
 */
object SkiaScreenshotDecoder : ScreenshotDecoder {
    override fun decode(jpeg: ByteArray, maxPixels: Long): ImageBitmap? = try {
        Codec.makeFromData(Data.makeFromBytes(jpeg)).use { codec ->
            val pixels = codec.width.toLong() * codec.height.toLong()
            if (codec.width <= 0 || codec.height <= 0 || pixels > maxPixels) return null
            val bitmap = Bitmap()
            if (!bitmap.allocPixels(codec.imageInfo)) return null
            codec.readPixels(bitmap)
            bitmap.setImmutable()
            bitmap.asComposeImageBitmap()
        }
    } catch (_: Exception) {
        null
    }
}
