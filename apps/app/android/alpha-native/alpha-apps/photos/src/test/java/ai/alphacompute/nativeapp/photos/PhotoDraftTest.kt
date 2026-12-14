// spec/app/photos/viewer.md, "Story: Share what I am looking at"
package ai.alphacompute.nativeapp.photos

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore.MediaColumns
import androidx.core.content.IntentCompat
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotoDraftTest {
    @Test
    fun theDraftIsOneReadForOneRecipientWithoutTheSourceOrAnInstructionToSend() {
        val draft = PhotoDraft()
        val bytes = byteArrayOf(1, 2, 3)
        val target = "ai.alphacompute.os.overlay"
        val request = draft.offer("photos.photo-draft", target, bytes, 1)
        val uri = requireNotNull(IntentCompat.getParcelableExtra(request, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("photos.photo-draft", uri.authority)
        assertEquals(Intent.ACTION_SEND, request.action)
        assertEquals("image/jpeg", request.type)
        assertEquals(target, request.`package`)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
        assertEquals(1, request.clipData?.itemCount)
        assertEquals(uri, request.clipData?.getItemAt(0)?.uri)
        assertFalse(request.hasExtra("prompt"))
        assertFalse(request.hasExtra(Intent.EXTRA_TEXT))
        assertNull(draft.take(uri, "other", 2))
        assertNull(draft.take(uri.buildUpon().appendPath("other").build(), target, 2))
        assertSame(bytes, draft.take(uri, target, 3))
        assertNull(draft.take(uri, target, 4))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onlyTheDisplayedPixelsAtTheSameReadableMediaRevisionCanBePrepared() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "test.jpg")
        val image = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val item = PhotoItem(
            1L, "content://media/external/images/media/1", "test.jpg", "image/jpeg", MediaKind.IMAGE,
            0L, file.length(), modifiedVersion = 2L,
        )
        val source = object : ContentProvider() {
            var revision = 2L
            var changedDuringRead = false
            var trashed = 0
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/jpeg"
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                if (changedDuringRead) revision++
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            override fun query(
                uri: Uri,
                projection: Array<out String>?,
                selection: String?,
                selectionArgs: Array<out String>?,
                sortOrder: String?,
            ): MatrixCursor {
                check(uri.toString() == item.uriString)
                val columns = requireNotNull(projection)
                return MatrixCursor(columns).apply {
                    addRow(columns.map {
                        when (it) {
                            MediaColumns.GENERATION_MODIFIED -> revision
                            MediaColumns.SIZE -> file.length()
                            MediaColumns.IS_PENDING -> 0
                            MediaColumns.IS_TRASHED -> trashed
                            else -> error(it)
                        }
                    })
                }
            }
            override fun insert(uri: Uri, values: ContentValues?) = error("read only")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        }
        source.attachInfo(context, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", source)
        val images = PhotoThumbnailCache()
        val shown = requireNotNull(images.loadFullImage(context, item))
        assertNotNull(images.readForDraft(context, item, shown))
        image.eraseColor(Color.RED)
        assertNull(images.readForDraft(context, item, image))
        assertNull(images.readForDraft(context, item.copy(modifiedVersion = 1L), shown))
        source.trashed = 1
        assertNull(images.readForDraft(context, item, shown))
        source.trashed = 0
        source.changedDuringRead = true
        assertNull(images.readForDraft(context, item, shown))
    }

    @Test
    fun replacingOrExpiringAReadCannotReleaseAnotherImage() {
        val draft = PhotoDraft()
        fun offer() = requireNotNull(draft.offer("photos.photo-draft", "overlay", byteArrayOf(1), 1)
            .clipData?.getItemAt(0)?.uri)
        val old = offer()
        val fresh = offer()
        draft.discard(old)
        assertNull(draft.take(old, "overlay", 2))
        assertEquals(1, draft.take(fresh, "overlay", 3)?.size)
        val expired = offer()
        assertNull(draft.take(expired, "overlay", 1 + PhotoDraft.TIMEOUT))
        val failed = offer()
        draft.discard(failed)
        assertNull(draft.take(failed, "overlay", 2))
    }
}
