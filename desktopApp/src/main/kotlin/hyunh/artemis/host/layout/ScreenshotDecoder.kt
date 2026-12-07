package hyunh.artemis.host.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data

/** Turns a screenshot JPEG into an image to draw on screen. */
fun interface ScreenshotDecoder {
    /** `null` if it cannot be decoded or has more than [maxPixels] pixels. Never throws. */
    fun decode(jpeg: ByteArray, maxPixels: Long): ImageBitmap?
}

/**
 * Decodes with Skia.
 *
 * Reads only the header first to check the size, and does not decode past the limit. This keeps a corrupt file that
 * declares an absurd size from exhausting the Host's memory. A truncated JPEG is drawn up to the part that was read.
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
