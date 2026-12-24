package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.files.drive.decodeImage
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
        assertEquals(4, FilesThumbnailPolicy.computeSampleSize(1024, 64, 128))
        assertEquals(1 shl 22, FilesThumbnailPolicy.computeSampleSize(1, Int.MAX_VALUE, 320))

        val (pdfW, pdfH) = FilesThumbnailPolicy.computePdfRenderSize(612, 792, 320)
        assertTrue(pdfW in 1..320)
        assertEquals(320, pdfH)
    }

    // spec/app/files/index.md, "Without access Files reads nothing, and shows no volumes, no counts, no items, no selection, no results, no confirmation and no Move to sheet"
    @Test
    fun clearedLoadCannotRestoreOldPixelsOrRemoveItsReplacement() = runTest {
        val before = CompletableDeferred<ImageBitmap?>()
        val after = CompletableDeferred<ImageBitmap?>()
        var calls = 0
        val loader = FilesThumbnailLoader { _, _ -> if (++calls == 1) before.await() else after.await() }
        val item = entry("same", "same.png", "image/png")
        fun load() = async(start = CoroutineStart.UNDISPATCHED) { loader.load(item, 128) }
        val first = load()
        val waiting = load()
        loader.clear()
        val replacement = load()
        before.complete(FakeImageBitmap())
        assertNull(first.await())
        assertNull(waiting.await())
        assertNull(loader.peek(item, 128))
        val current = FakeImageBitmap()
        after.complete(current)
        assertSame(current, replacement.await())
        assertSame(current, loader.peek(item, 128))
        assertEquals(2, calls)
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FilesThumbnailDecoderTest {
    @Test
    fun decodesARealPanoramaWithoutSubstitutingItsPathForAnUnavailableUri() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("panorama", ".png", context.cacheDir)
        try {
            val image = Bitmap.createBitmap(1024, 64, Bitmap.Config.ARGB_8888)
            try {
                file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                image.recycle()
            }
            val item = FileEntry("local", file.name, file.absolutePath, null, false, file.length(), file.lastModified(), "image/png")
            val loader = FilesThumbnailLoader(context)
            val thumbnail = requireNotNull(loader.load(item, FilesThumbnailPolicy.LIST_THUMBNAIL_PX))
            assertEquals(256, thumbnail.width)
            assertEquals(16, thumbnail.height)
            val uri = Uri.parse("content://unavailable.alpha/path")
            shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
                throw SecurityException("Read access was revoked")
            }
            val unavailable = item.copy(id = "remote", uriString = uri.toString())
            assertNull(loader.load(unavailable, FilesThumbnailPolicy.LIST_THUMBNAIL_PX))
        } finally {
            file.delete()
        }
    }

    // spec/app/files/preview.md, "Story: Look at a file"; spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely"
    @Test
    fun aPhotoStoredSidewaysIsPreviewedUpright() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val stored = ByteArrayOutputStream().also {
            Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 100, it)
        }.toByteArray()
        val orientation = "ffe1002245786966" + "00004d4d002a00000008" + "0001011200030000000100060000" + "00000000"
        val photo = stored.take(2).toByteArray() + orientation.chunked(2).map { it.toInt(16).toByte() } + stored.drop(2)
        val file = File.createTempFile("photo", ".jpg", context.cacheDir).apply { writeBytes(photo) }
        try {
            val item = FileEntry("local", file.name, file.absolutePath, null, false, file.length(), file.lastModified(), "image/jpeg")
            val shown = requireNotNull(AndroidFilesRepository.loadImagePreview(context, item))
            assertEquals(listOf(32, 64, 32, 64), listOf(shown.width, shown.height, shown.bitmap.width, shown.bitmap.height))
            val drive = decodeImage(photo)
            assertEquals(32 to 64, drive.width to drive.height)
        } finally {
            file.delete()
        }
    }
}
