package ai.alphacompute.nativeapp.common.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ChatAttachmentImages {
    const val MAX_EDGE = 2048
    const val MAX_SOURCE_BYTES = 20L * 1024 * 1024
    const val MAX_BASE64_CHARS = 5 * 1024 * 1024
    internal const val PREVIEW_EDGE = 256

    fun targetDimensions(width: Int, height: Int, edge: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || edge <= 0) return 1 to 1
        val longest = maxOf(width, height)
        if (longest <= edge) return width to height
        fun scale(pixels: Int) = (pixels.toLong() * edge / longest).toInt().coerceAtLeast(1)
        return scale(width) to scale(height)
    }

    fun sampleSize(width: Int, height: Int, edge: Int): Int {
        if (width <= 0 || height <= 0 || edge <= 0) return 1
        return Integer.highestOneBit(maxOf(width, height) / edge).coerceAtLeast(1)
    }

    private class Buffer : ByteArrayOutputStream() {
        fun source(): ImageDecoder.Source = ImageDecoder.createSource(ByteBuffer.wrap(buf, 0, count))
    }

    private fun read(input: InputStream, limit: Int): Buffer? {
        if (limit <= 0) return null
        val out = Buffer()
        val block = ByteArray(16 * 1024)
        while (true) {
            val remaining = limit - out.size()
            val read = input.read(block, 0, minOf(remaining, block.size - 1) + 1)
            if (read < 0) return out.takeIf { it.size() > 0 }
            if (read == 0 || read > remaining) return null
            out.write(block, 0, read)
        }
    }

    fun documentBytes(input: InputStream, limit: Int): ByteArray? = read(input, limit)?.toByteArray()

    /** Decode one immutable provider snapshot. ImageDecoder applies the source EXIF orientation. */
    fun decode(input: InputStream, maxEdge: Int): Bitmap? {
        if (maxEdge <= 0) return null
        val source = read(input, MAX_SOURCE_BYTES.toInt())?.source() ?: return null
        return decode(source, minOf(maxEdge, MAX_EDGE))
    }

    internal fun preview(data: String): Bitmap? {
        if (data.length > MAX_BASE64_CHARS || data.isBlank()) return null
        return runCatching {
            val bytes = Base64.decode(data, Base64.DEFAULT)
            decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), PREVIEW_EDGE)
        }.getOrNull()
    }

    private fun decode(source: ImageDecoder.Source, edge: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val sample = sampleSize(width, height, edge)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (maxOf(width, height) <= edge * sample) {
                decoder.setTargetSampleSize(sample)
            } else {
                val (targetWidth, targetHeight) = targetDimensions(width, height, edge)
                decoder.setTargetSize(targetWidth, targetHeight)
            }
        }
}

private val previewDispatcher = Dispatchers.Default.limitedParallelism(2)

@Composable
fun rememberChatAttachmentPreview(id: String, data: String): ImageBitmap? = key(id, data) {
    produceState<ImageBitmap?>(null) {
        value = withContext(previewDispatcher) { ChatAttachmentImages.preview(data)?.asImageBitmap() }
    }.value
}
