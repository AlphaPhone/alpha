package ai.alphacompute.nativeapp.files

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesThumbnailLoaderTest {

    private class FakeImageBitmap(
        override val width: Int = 64,
        override val height: Int = 64,
    ) : ImageBitmap {
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    private fun entry(
        id: String,
        name: String,
        mimeType: String,
        isDirectory: Boolean = false,
        sizeBytes: Long = 1024L,
        lastModifiedMs: Long = 1_700_000_000_000L,
    ) = FileEntry(
        id = id,
        name = name,
        path = "/storage/emulated/0/Download/$name",
        uriString = null,
        isDirectory = isDirectory,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
        mimeType = mimeType,
    )

    @Test
    fun policySupportsOnlyImageVideoAndPdfAndInvalidatesCacheKeys() {
        val img = entry("1", "photo.jpg", "image/jpeg")
        val vid = entry("2", "clip.mp4", "video/mp4")
        val pdf = entry("3", "report.pdf", "application/pdf")
        val txt = entry("4", "notes.txt", "text/plain")
        val dir = entry("5", "Docs", "inode/directory", isDirectory = true)

        assertTrue(FilesThumbnailPolicy.supportsThumbnail(img))
        assertTrue(FilesThumbnailPolicy.supportsThumbnail(vid))
        assertTrue(FilesThumbnailPolicy.supportsThumbnail(pdf))
        assertFalse(FilesThumbnailPolicy.supportsThumbnail(txt))
        assertFalse(FilesThumbnailPolicy.supportsThumbnail(dir))

        val k1 = FilesThumbnailPolicy.cacheKey(img, FilesThumbnailPolicy.LIST_THUMBNAIL_PX)
        val k2 = FilesThumbnailPolicy.cacheKey(img.copy(lastModifiedMs = img.lastModifiedMs + 1000L), FilesThumbnailPolicy.LIST_THUMBNAIL_PX)
        val k3 = FilesThumbnailPolicy.cacheKey(img, FilesThumbnailPolicy.GRID_THUMBNAIL_PX)
        assertNotEquals(k1, k2)
        assertNotEquals(k1, k3)

        assertEquals(4, FilesThumbnailPolicy.computeSampleSize(1200, 900, 128))
        assertEquals(1, FilesThumbnailPolicy.computeSampleSize(100, 100, 128))

        val (pdfW, pdfH) = FilesThumbnailPolicy.computePdfRenderSize(612, 792, 320)
        assertTrue(pdfW in 1..320)
        assertEquals(320, pdfH)
    }

    @Test
    fun loaderCachesHitsEvictsLruDeduplicatesInFlightAndRethrowsCancellationWithoutPoisoning() = runTest {
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val bitmapA = FakeImageBitmap()
        val bitmapB = FakeImageBitmap()
        val bitmapC = FakeImageBitmap()
        var cancelNext = false

        val loader = FilesThumbnailLoader(maxEntries = 2) { item, _ ->
            calls.incrementAndGet()
            if (cancelNext) {
                cancelNext = false
                throw CancellationException("scroll cancelled")
            }
            if (item.id == "dedup") {
                gate.await()
            }
            when (item.id) {
                "a", "dedup" -> bitmapA
                "b" -> bitmapB
                "c" -> bitmapC
                else -> null
            }
        }

        val entryA = entry("a", "a.jpg", "image/jpeg")
        val entryB = entry("b", "b.mp4", "video/mp4")
        val entryC = entry("c", "c.pdf", "application/pdf")
        val entryMiss = entry("miss", "broken.pdf", "application/pdf")
        val entryDedup = entry("dedup", "shared.png", "image/png")

        val first = async { loader.load(entryDedup, 128) }
        val second = async { loader.load(entryDedup, 128) }
        gate.complete(Unit)
        assertSame(bitmapA, first.await())
        assertSame(bitmapA, second.await())
        assertEquals(1, calls.get())

        assertNull(loader.load(entryMiss, 128))
        assertNull(loader.load(entryMiss, 128))
        assertEquals(2, calls.get())

        loader.clear()
        calls.set(0)

        cancelNext = true
        var cancelled = false
        try {
            loader.load(entryA, 128)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertNull(loader.peek(entryA, 128))

        assertSame(bitmapA, loader.load(entryA, 128))
        assertSame(bitmapA, loader.peek(entryA, 128))
        assertSame(bitmapB, loader.load(entryB, 128))
        assertSame(bitmapA, loader.load(entryA, 128))
        assertSame(bitmapC, loader.load(entryC, 128))
        assertSame(bitmapA, loader.peek(entryA, 128))
        assertNull(loader.peek(entryB, 128))
    }
}
