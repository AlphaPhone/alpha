package ai.alphacompute.nativeapp.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

object FilesThumbnailPolicy {
    const val LIST_THUMBNAIL_PX = 128
    const val GRID_THUMBNAIL_PX = 320
    const val DEFAULT_MAX_CACHE_ENTRIES = 96
    private const val MAX_PDF_THUMBNAIL_PX = 384

    fun supportsThumbnail(entry: FileEntry): Boolean =
        !entry.isDirectory &&
            (entry.kind == FileKind.IMAGE || entry.kind == FileKind.VIDEO || entry.kind == FileKind.PDF)

    fun cacheKey(entry: FileEntry, targetPx: Int): String {
        val bucket = targetPx.coerceIn(64, MAX_PDF_THUMBNAIL_PX)
        return "${entry.id}|${entry.lastModifiedMs}|${entry.sizeBytes}|$bucket"
    }

    fun computeSampleSize(width: Int, height: Int, targetPx: Int): Int {
        if (width <= 0 || height <= 0 || targetPx <= 0) return 1
        var sample = 1
        val safeTarget = targetPx.coerceAtLeast(32)
        while ((width / (sample * 2)) >= safeTarget && (height / (sample * 2)) >= safeTarget) {
            sample *= 2
        }
        return sample
    }

    fun computePdfRenderSize(pageWidth: Int, pageHeight: Int, targetPx: Int): Pair<Int, Int> {
        val safeW = pageWidth.coerceAtLeast(1)
        val safeH = pageHeight.coerceAtLeast(1)
        val maxEdge = targetPx.coerceIn(64, MAX_PDF_THUMBNAIL_PX).toFloat()
        val scale = (maxEdge / maxOf(safeW, safeH).toFloat()).coerceAtMost(2f)
        val outW = (safeW * scale).toInt().coerceIn(1, MAX_PDF_THUMBNAIL_PX)
        val outH = (safeH * scale).toInt().coerceIn(1, MAX_PDF_THUMBNAIL_PX)
        return outW to outH
    }
}

class FilesThumbnailLoader internal constructor(
    private val maxEntries: Int = FilesThumbnailPolicy.DEFAULT_MAX_CACHE_ENTRIES,
    private val decoder: suspend (FileEntry, Int) -> ImageBitmap?,
) {
    constructor(context: Context) : this(
        maxEntries = FilesThumbnailPolicy.DEFAULT_MAX_CACHE_ENTRIES,
        decoder = AndroidFilesThumbnailDecoder(context.applicationContext)::decode,
    )

    private sealed interface CacheEntry {
        data class Hit(val bitmap: ImageBitmap) : CacheEntry
        data object Miss : CacheEntry
    }

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > maxEntries
    }
    private val inFlight = LinkedHashMap<String, CompletableDeferred<ImageBitmap?>>()

    fun peek(entry: FileEntry, targetPx: Int): ImageBitmap? {
        if (!FilesThumbnailPolicy.supportsThumbnail(entry)) return null
        val key = FilesThumbnailPolicy.cacheKey(entry, targetPx)
        synchronized(lock) {
            return (cache[key] as? CacheEntry.Hit)?.bitmap
        }
    }

    suspend fun load(entry: FileEntry, targetPx: Int): ImageBitmap? {
        if (!FilesThumbnailPolicy.supportsThumbnail(entry)) return null
        val key = FilesThumbnailPolicy.cacheKey(entry, targetPx)
        val existing: CompletableDeferred<ImageBitmap?>?
        val created: CompletableDeferred<ImageBitmap?>?
        synchronized(lock) {
            when (val cached = cache[key]) {
                is CacheEntry.Hit -> return cached.bitmap
                CacheEntry.Miss -> return null
                null -> Unit
            }
            val pending = inFlight[key]
            if (pending != null) {
                existing = pending
                created = null
            } else {
                val fresh = CompletableDeferred<ImageBitmap?>()
                inFlight[key] = fresh
                existing = null
                created = fresh
            }
        }
        if (existing != null) {
            return try {
                existing.await()
            } catch (ce: CancellationException) {
                currentCoroutineContext().ensureActive()
                load(entry, targetPx)
            }
        }
        val deferred = created!!
        return try {
            val loaded = decoder(entry, targetPx)
            synchronized(lock) {
                inFlight.remove(key)
                cache[key] = if (loaded != null) CacheEntry.Hit(loaded) else CacheEntry.Miss
            }
            deferred.complete(loaded)
            loaded
        } catch (ce: CancellationException) {
            synchronized(lock) {
                inFlight.remove(key)
            }
            deferred.cancel(ce)
            throw ce
        } catch (_: Throwable) {
            synchronized(lock) {
                inFlight.remove(key)
                cache[key] = CacheEntry.Miss
            }
            deferred.complete(null)
            null
        }
    }

    fun clear() {
        synchronized(lock) {
            cache.clear()
            inFlight.values.forEach { it.cancel() }
            inFlight.clear()
        }
    }
}

private class AndroidFilesThumbnailDecoder(
    private val appContext: Context,
) {
    suspend fun decode(entry: FileEntry, targetPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val clampedPx = targetPx.coerceIn(64, 384)
        val bitmap = when (entry.kind) {
            FileKind.IMAGE -> decodeImageThumbnail(entry, clampedPx)
            FileKind.VIDEO -> decodeVideoThumbnail(entry, clampedPx)
            FileKind.PDF -> decodePdfThumbnail(entry, clampedPx)
            else -> null
        }
        bitmap?.asImageBitmap()
    }

    private fun decodeImageThumbnail(entry: FileEntry, targetPx: Int): Bitmap? {
        loadContentResolverThumbnail(entry, targetPx)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            openStream(entry)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            } ?: return null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return null
        }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val sample = FilesThumbnailPolicy.computeSampleSize(w, h, targetPx)
        return try {
            openStream(entry)?.use { input ->
                BitmapFactory.decodeStream(
                    input,
                    null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    },
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeVideoThumbnail(entry: FileEntry, targetPx: Int): Bitmap? {
        loadContentResolverThumbnail(entry, targetPx)?.let { return it }
        val retriever = MediaMetadataRetriever()
        return try {
            val uri = contentUriOf(entry)
            if (uri != null) {
                retriever.setDataSource(appContext, uri)
            } else {
                val path = entry.path?.takeIf { it.isNotBlank() } ?: return null
                val file = File(path)
                if (!file.isFile || !file.canRead()) return null
                retriever.setDataSource(file.absolutePath)
            }
            retriever.getScaledFrameAtTime(
                -1L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                targetPx,
                targetPx,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun decodePdfThumbnail(entry: FileEntry, targetPx: Int): Bitmap? {
        val pfd = openReadOnlyPfd(entry) ?: return null
        return try {
            pfd.use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    renderer.openPage(0).use { page ->
                        val (renderW, renderH) = FilesThumbnailPolicy.computePdfRenderSize(
                            pageWidth = page.width,
                            pageHeight = page.height,
                            targetPx = targetPx,
                        )
                        val bitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadContentResolverThumbnail(entry: FileEntry, targetPx: Int): Bitmap? {
        val uri = contentUriOf(entry) ?: return null
        return try {
            appContext.contentResolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun contentUriOf(entry: FileEntry): Uri? =
        entry.uriString?.takeIf { it.startsWith("content://", ignoreCase = true) }?.let { raw ->
            try {
                Uri.parse(raw)
            } catch (_: Throwable) {
                null
            }
        }

    private fun openStream(entry: FileEntry): InputStream? {
        contentUriOf(entry)?.let { uri ->
            try {
                return appContext.contentResolver.openInputStream(uri)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return null
            }
        }
        val path = entry.path?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        if (!file.isFile || !file.canRead()) return null
        return try {
            file.inputStream()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun openReadOnlyPfd(entry: FileEntry): ParcelFileDescriptor? {
        contentUriOf(entry)?.let { uri ->
            try {
                return appContext.contentResolver.openFileDescriptor(uri, "r")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return null
            }
        }
        val path = entry.path?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        if (!file.isFile || !file.canRead()) return null
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }
}
