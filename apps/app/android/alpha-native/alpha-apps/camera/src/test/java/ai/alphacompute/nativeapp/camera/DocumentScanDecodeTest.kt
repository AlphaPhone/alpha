// spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"
package ai.alphacompute.nativeapp.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocumentScanDecodeTest {
    @get:Rule val folder = TemporaryFolder()

    private fun rotatedJpeg(): File {
        val file = folder.newFile("landscape.jpg")
        val image = Bitmap.createBitmap(3072, 1536, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.BLUE)
            Canvas(image).drawRect(0f, 0f, 1536f, 1536f, Paint().apply { color = Color.RED })
            file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally {
            image.recycle()
        }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return file
    }

    @Test
    fun rotatedScanAndThumbnailKeepTopAndBottomAndRespectPixelBounds() = runBlocking {
        val raw = rotatedJpeg()
        val thumbnail = requireNotNull(DocumentPdfExporter.loadPageThumbnail(raw.absolutePath, 180))
        try {
            assertEquals(90, thumbnail.width)
            assertEquals(180, thumbnail.height)
            assertTrue(Color.red(thumbnail.getPixel(45, 30)) > 200)
            assertTrue(Color.blue(thumbnail.getPixel(45, 150)) > 200)
        } finally {
            thumbnail.recycle()
        }
        val page = requireNotNull(
            DocumentPdfExporter.processCapturedPage(raw, folder.root, DocumentFilterMode.ORIGINAL, "sample"),
        )
        val decoded = requireNotNull(DocumentPdfExporter.loadPageThumbnail(page.absolutePath, 2048))
        try {
            assertTrue(decoded.height > decoded.width)
            assertTrue(decoded.height in 1025..2048)
            assertTrue(Color.red(decoded.getPixel(decoded.width / 2, decoded.height / 4)) > 200)
            assertTrue(Color.blue(decoded.getPixel(decoded.width / 2, decoded.height * 3 / 4)) > 200)
        } finally {
            decoded.recycle()
        }
    }

    @Test
    fun brokenInputLeavesNoPartialPage() = runBlocking {
        val broken = folder.newFile("broken.jpg").apply { writeText("not a photo") }
        assertNull(DocumentPdfExporter.loadPageThumbnail(broken.absolutePath))
        assertNull(DocumentPdfExporter.processCapturedPage(broken, folder.root, DocumentFilterMode.ENHANCED, "broken"))
        assertEquals(listOf(broken), folder.root.listFiles()?.toList())
    }
}
