package ai.alphacompute.nativeapp.files.drive

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private data class Rendered(val bitmap: Bitmap? = null, val pages: Int = 1, val text: List<String>? = null)

@Composable
internal fun DriveViewer(preview: DrivePreview) {
    var page by remember(preview) { mutableIntStateOf(0) }
    val cache = LocalContext.current.cacheDir
    key(preview, page) {
        val rendered by produceState<Rendered?>(initialValue = null) {
            value = withContext(Dispatchers.IO) {
                try {
                    when (preview.kind) {
                        DrivePreviewKind.TEXT, DrivePreviewKind.HTML -> Rendered(text = preview.bytes.decodeToString(
                            throwOnInvalidSequence = true,
                        ).chunked(2048))
                        DrivePreviewKind.IMAGE -> Rendered(bitmap = decodeImage(preview.bytes))
                        DrivePreviewKind.PDF -> renderPage(cache, preview.bytes, page)
                    }
                } catch (_: Exception) {
                    Rendered()
                }
            }
        }
        val frame = rendered
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                frame == null -> CircularProgressIndicator()
                frame.text != null -> {
                    val chunks = frame.text
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (preview.kind == DrivePreviewKind.HTML) item { Text("HTML source · scripts disabled") }
                        if (chunks.isEmpty()) item { Text("Empty file") }
                        items(chunks.size) { index -> Text(chunks[index]) }
                    }
                }
                frame.bitmap != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(frame.bitmap.asImageBitmap(), "Drive preview", Modifier.fillMaxWidth().weight(1f))
                    if (frame.pages > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { page-- }, enabled = page > 0) { Text("Previous") }
                            Text("${page + 1} / ${frame.pages}")
                            TextButton(onClick = { page++ }, enabled = page + 1 < frame.pages) { Text("Next") }
                        }
                    }
                }
                else -> Text("Couldn’t preview this file.")
            }
        }
    }
}

private fun decodeImage(bytes: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    require(options.outWidth in 1..32_768 && options.outHeight in 1..32_768)
    require(options.outWidth.toLong() * options.outHeight <= 64_000_000)
    options.inJustDecodeBounds = false
    while (max(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048) {
        options.inSampleSize = 2 * options.inSampleSize.coerceAtLeast(1)
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

/** PdfRenderer requires a seekable descriptor. Unlink the empty file before writing any private bytes. */
private fun renderPage(cache: File, bytes: ByteArray, page: Int): Rendered {
    val tmp = File.createTempFile("page-", ".tmp", cache)
    try {
        return RandomAccessFile(tmp, "rw").use { file ->
            check(tmp.delete())
            file.write(bytes)
            file.seek(0)
            ParcelFileDescriptor.dup(file.fd).use { descriptor ->
                PdfRenderer(descriptor).use { pdf ->
                    pdf.openPage(page).use { sheet ->
                        require(sheet.width > 0 && sheet.height > 0)
                        val scale = minOf(2.0, 2048.0 / max(sheet.width, sheet.height))
                        val bitmap = Bitmap.createBitmap(
                            (sheet.width * scale).roundToInt().coerceAtLeast(1),
                            (sheet.height * scale).roundToInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        sheet.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        Rendered(bitmap, pdf.pageCount)
                    }
                }
            }
        }
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}
