package ai.alphacompute.nativeapp.common.ipc

import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlphaIntentUriGrantsTest {
    private val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun Intent.grantFlags(): Int = flags and readWrite

    private fun Intent.clipUris(): List<Uri> {
        val clip = clipData ?: return emptyList()
        return (0 until clip.itemCount).map { clip.getItemAt(it).uri }
    }

    @Test
    fun attachReadUrisGrantsReadOnEveryClipItemAndSkipsEmptyLists() {
        val first = Uri.parse("content://media/external/images/media/1")
        val second = Uri.parse("content://media/external/video/media/2")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)

        AlphaIntentUriGrants.attachReadUris(intent, emptyList())
        assertEquals(0, intent.grantFlags())
        assertNull(intent.clipData)

        AlphaIntentUriGrants.attachReadUris(intent, listOf(first, second))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.grantFlags())
        assertEquals(listOf(first, second), intent.clipUris())
    }

    @Test
    fun shareViewAndResultIntentsCarryAReadGrantForTheirUri() {
        val uri = Uri.parse("content://ai.alphacompute.native.files.fileprovider/docs/report.pdf")

        val share = AlphaIntentUriGrants.buildShareSingleIntent(uri, "application/pdf")
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals(uri, IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, share.grantFlags())
        assertEquals(listOf(uri), share.clipUris())

        val view = AlphaIntentUriGrants.buildViewUriIntent(uri, "", targetPackage = "ai.alphacompute.native.files")
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("*/*", view.type)
        assertEquals("ai.alphacompute.native.files", view.`package`)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.grantFlags())
        assertEquals(listOf(uri), view.clipUris())

        val result = AlphaIntentUriGrants.buildResultUriIntent(uri)
        assertEquals(uri, result.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, result.grantFlags())
        assertEquals(listOf(uri), result.clipUris())
    }

    @Test
    fun takePictureGrantsReadWriteOnItsOutputUri() {
        val output = Uri.parse("content://ai.alphacompute.native.assistant.fileprovider/captures/photo.jpg")

        val intent = AlphaIntentUriGrants.ExplicitGrantTakePicture()
            .createIntent(RuntimeEnvironment.getApplication(), output)

        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
        assertEquals(readWrite, intent.grantFlags())
        assertEquals(listOf(output), intent.clipUris())
    }
}
