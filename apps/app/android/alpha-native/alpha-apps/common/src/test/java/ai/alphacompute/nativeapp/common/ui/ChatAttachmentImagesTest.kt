package ai.alphacompute.nativeapp.common.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatAttachmentImagesTest {
    @Test
    fun readsExactlyTheBudgetAndAtMostOneExtraByteForUnknownProviderLengths() {
        val content = ByteArray(4096) { it.toByte() }
        assertArrayEquals(content, ChatAttachmentImages.documentBytes(content.inputStream(), content.size))
        val oversized = content.inputStream()
        assertNull(ChatAttachmentImages.documentBytes(oversized, 100))
        assertEquals(content.size - 101, oversized.available())
        assertNull(ChatAttachmentImages.documentBytes(ByteArrayInputStream(byteArrayOf()), 4))
        val stalled = object : ByteArrayInputStream(content) {
            override fun read(bytes: ByteArray, off: Int, len: Int) = 0
        }
        assertNull(ChatAttachmentImages.documentBytes(stalled, 10))
    }

    @Test
    fun veryLargeOrNarrowSourcesDoNotOverflowAndSmallImagesAreNeverEnlarged() {
        assertEquals(2048 to 1, ChatAttachmentImages.targetDimensions(Int.MAX_VALUE, 1, 2048))
        assertEquals(1 to 256, ChatAttachmentImages.targetDimensions(1, Int.MAX_VALUE, 256))
        assertEquals(27 to 41, ChatAttachmentImages.targetDimensions(27, 41, 256))
        assertEquals(1 shl 30, ChatAttachmentImages.sampleSize(1, Int.MAX_VALUE, 1))
    }

    @Test
    fun mirroredRotationsKeepTheCorrectEndOfTheImageOnTop() {
        for (orientation in listOf(5, 7)) {
            val image = requireNotNull(ChatAttachmentImages.decode(jpeg(orientation), 200))
            try {
                assertEquals(100, image.width)
                assertEquals(200, image.height)
                val top = image.getPixel(50, 25)
                val bottom = image.getPixel(50, 175)
                assertEquals(orientation == 5, Color.red(top) > Color.blue(top))
                assertEquals(orientation == 7, Color.red(bottom) > Color.blue(bottom))
            } finally {
                image.recycle()
            }
        }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    @Test
    fun darkLinesOnATransparentBackgroundStayVisibleInAJpeg() {
        val drawing = Bitmap.createBitmap(IntArray(64 * 64) { if (it % 64 < 32) Color.BLACK else Color.TRANSPARENT }, 64, 64, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { assertTrue(drawing.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        val decoded = requireNotNull(ChatAttachmentImages.decode(png, 200))
        val sent = ByteArrayOutputStream().also { assertTrue(decoded.compress(Bitmap.CompressFormat.JPEG, 90, it)) }.toByteArray()
        val shown = requireNotNull(ChatAttachmentImages.decode(sent, 200))
        assertTrue(Color.red(shown.getPixel(8, 32)) < 32)
        assertTrue(Color.red(shown.getPixel(56, 32)) > 223)
    }

    @Test
    fun previewsDecodeOnlyToThumbnailDimensionsAndIgnoreMalformedContent() {
        val data = Base64.encodeToString(jpeg(1), Base64.NO_WRAP)
        val preview = requireNotNull(ChatAttachmentImages.preview(data))
        try {
            assertEquals(256, preview.width)
            assertEquals(128, preview.height)
        } finally {
            preview.recycle()
        }
        assertNull(ChatAttachmentImages.preview("QQ=="))
        assertNull(ChatAttachmentImages.preview("A".repeat(ChatAttachmentImages.MAX_BASE64_CHARS + 1)))
    }

    private fun jpeg(orientation: Int): ByteArray {
        val pixels = IntArray(512 * 256) { if (it % 512 < 256) Color.RED else Color.BLUE }
        val bitmap = Bitmap.createBitmap(pixels, 512, 256, Bitmap.Config.ARGB_8888)
        val output = ByteArrayOutputStream()
        try {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output))
        } finally {
            bitmap.recycle()
        }
        val encoded = output.toByteArray()
        val exif = ByteBuffer.allocate(36)
            .putShort(0xffe1.toShort()).putShort(34)
            .put("Exif".toByteArray()).putShort(0)
            .putShort(0x4d4d).putShort(42).putInt(8)
            .putShort(1).putShort(0x0112).putShort(3).putInt(1)
            .putShort(orientation.toShort()).putShort(0).putInt(0)
        return encoded.copyOf(2) + exif.array() + encoded.copyOfRange(2, encoded.size)
    }
}
