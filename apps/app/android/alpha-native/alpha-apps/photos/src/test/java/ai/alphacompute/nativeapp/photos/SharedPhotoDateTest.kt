package ai.alphacompute.nativeapp.photos

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore.MediaColumns
import android.provider.OpenableColumns
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedPhotoDateTest {
    private val context = RuntimeEnvironment.getApplication()
    private val file = File(context.cacheDir, "shared-test.mp4").apply { writeBytes(byteArrayOf(1)) }

    private class Source(val file: File, val taken: Long?, val added: Long?) : ContentProvider() {
        val queries = mutableListOf<Pair<Uri, List<String>>>()
        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/mp4"
        override fun openFile(uri: Uri, mode: String) =
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): MatrixCursor {
            val fields = requireNotNull(projection)
            queries.add(uri to fields.toList())
            return MatrixCursor(fields).apply {
                addRow(fields.map {
                    when (it) {
                        OpenableColumns.DISPLAY_NAME -> file.name
                        OpenableColumns.SIZE -> file.length()
                        MediaColumns.DATE_TAKEN -> taken
                        MediaColumns.DATE_ADDED -> added
                        else -> error(it)
                    }
                })
            }
        }

        override fun insert(uri: Uri, values: ContentValues?) = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    }

    private fun checkDate(path: String, taken: Long?, added: Long?, expected: Long) = runBlocking {
        val uri = Uri.parse("content://$path")
        val source = Source(file, taken, added)
        source.attachInfo(context, ProviderInfo().apply { authority = uri.authority })
        ShadowContentResolver.registerProviderInternal(requireNotNull(uri.authority), source)
        repeat(2) {
            val item = requireNotNull(MediaStorePhotosRepository.resolveExternalUri(context, uri, null))
            assertEquals(file.name, item.displayName)
            assertEquals(file.length(), item.sizeBytes)
            assertEquals(expected, item.dateTakenMs)
            if (expected == 0L) assertEquals("Unknown date", PhotosOrganizer.formatDateTime(item.dateTakenMs))
        }
        assertEquals(listOf(uri, uri), source.queries.map { it.first })
        if (uri.authority != "media") {
            val common = listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            assertEquals(listOf(common, common), source.queries.map { it.second })
        }
    }

    @Test
    fun reopenedVideoUsesCaptureMillisecondsBeforeAddedSeconds() {
        checkDate("media/external/video/media/28", 1_700_000_000_123L, 1_701_000_000L, 1_700_000_000_123L)
        checkDate("media/external/video/media/28", 0L, 1_701_000_000L, 1_701_000_000_000L)
    }

    @Test
    fun missingDatesAndOtherProvidersNeverUseTheTimeOfOpening() {
        checkDate("media/external/video/media/29", null, null, 0L)
        checkDate("media/external/video/media/29", -1L, Long.MAX_VALUE, 0L)
        checkDate("other/external/video/media/29", 123L, 456L, 0L)
    }
}
