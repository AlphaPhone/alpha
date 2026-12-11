package ai.alphacompute.nativeapp.signal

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalContactPhotoLoaderTest {

    private class FakeImageBitmap(
        override val width: Int = 96,
        override val height: Int = 96,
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

    @Test
    fun policyNormalizesPhoneNumbersAndComputesSampleSize() {
        assertEquals("+14155550199", SignalContactPhotoPolicy.normalizeLookupPhone(" +1 (415) 555-0199 "))
        assertEquals("4155550100", SignalContactPhotoPolicy.normalizeLookupPhone("415.555.0100"))
        assertNull(SignalContactPhotoPolicy.normalizeLookupPhone("12"))
        assertNull(SignalContactPhotoPolicy.normalizeLookupPhone("group-abc"))
        assertNull(SignalContactPhotoPolicy.normalizeLookupPhone(""))

        assertEquals(4, SignalContactPhotoPolicy.computeSampleSize(1024, 1024, 192))
        assertEquals(1, SignalContactPhotoPolicy.computeSampleSize(128, 128, 192))
    }

    @Test
    fun loaderDeduplicatesCachesHitsAndMissesSkipsCachingUnavailableAndRethrowsCancellation() = runTest {
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val photoAlice = FakeImageBitmap()
        val photoBob = FakeImageBitmap()
        val photoCarol = FakeImageBitmap()
        var mode = "dedup"

        val loader = SignalContactPhotoLoader(maxEntries = 2) { phone ->
            calls.incrementAndGet()
            when (mode) {
                "dedup" -> {
                    gate.await()
                    ContactPhotoLookupResult.Found(photoAlice)
                }
                "unavailable" -> ContactPhotoLookupResult.Unavailable
                "cancel" -> throw CancellationException("cancelled")
                "not-found" -> ContactPhotoLookupResult.NotFound
                else -> when (phone) {
                    "+14155550001" -> ContactPhotoLookupResult.Found(photoAlice)
                    "+14155550002" -> ContactPhotoLookupResult.Found(photoBob)
                    "+14155550003" -> ContactPhotoLookupResult.Found(photoCarol)
                    else -> ContactPhotoLookupResult.NotFound
                }
            }
        }

        val r1 = async { loader.load("+1 (415) 555-0001") }
        val r2 = async { loader.load("+14155550001") }
        gate.complete(Unit)
        assertSame(photoAlice, r1.await())
        assertSame(photoAlice, r2.await())
        assertEquals(1, calls.get())

        loader.clear()
        calls.set(0)

        mode = "unavailable"
        assertNull(loader.load("+14155550001"))
        mode = "normal"
        assertSame(photoAlice, loader.load("+14155550001"))
        assertEquals(2, calls.get())

        loader.clear()
        calls.set(0)

        mode = "cancel"
        var caughtCancel = false
        try {
            loader.load("+14155550001")
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertNull(loader.peek("+14155550001"))

        mode = "normal"
        assertSame(photoAlice, loader.load("+14155550001"))
        assertSame(photoBob, loader.load("+14155550002"))
        assertSame(photoAlice, loader.load("+14155550001"))
        assertSame(photoCarol, loader.load("+14155550003"))
        assertSame(photoAlice, loader.peek("+14155550001"))
        assertNull(loader.peek("+14155550002"))

        loader.clear()
        calls.set(0)
        mode = "not-found"
        assertNull(loader.load("+14155550099"))
        assertNull(loader.load("+14155550099"))
        assertEquals(1, calls.get())
    }
}
