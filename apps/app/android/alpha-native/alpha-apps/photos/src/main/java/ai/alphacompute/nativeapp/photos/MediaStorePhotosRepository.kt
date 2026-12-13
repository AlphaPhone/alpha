package ai.alphacompute.nativeapp.photos

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PhotoThumbnailCache(
    maxBytes: Int = defaultCacheBytes(),
) {
    private var generation = 0L
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(3)
    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    fun getCached(item: PhotoItem, targetPx: Int): Bitmap? = cache.get(item.bitmapKey(targetPx))

    suspend fun loadThumbnail(context: Context, item: PhotoItem, targetPx: Int = 360): Bitmap? {
        val key = item.bitmapKey(targetPx)
        cache.get(key)?.let { return it }
        val read = generation
        val decoded = withContext(decodeDispatcher) {
            decodeThumbnail(context, item.uriString.toUri(), targetPx)
        }
        if (read != generation) return null
        if (decoded != null) {
            cache.put(key, decoded)
        }
        return decoded
    }

    suspend fun loadFullImage(context: Context, item: PhotoItem, maxEdgePx: Int = 2048): Bitmap? {
        val key = item.bitmapKey(maxEdgePx)
        cache.get(key)?.let { return it }
        val read = generation
        val decoded = withContext(decodeDispatcher) {
            decodeBoundedBitmap(context, item.uriString.toUri(), maxEdgePx)
        }
        if (read != generation) return null
        if (decoded != null) {
            cache.put(key, decoded)
        }
        return decoded
    }

    // spec/app/photos/viewer.md, "Story: Share what I am looking at"
    internal suspend fun readForDraft(context: Context, item: PhotoItem, shown: Bitmap): ByteArray? =
        withContext(decodeDispatcher) {
            runCatching {
                if (!MediaStorePhotosRepository.stillCurrent(context, item)) return@runCatching null
                val fresh = decodeBoundedBitmap(context, item.uriString.toUri(), 2048) ?: return@runCatching null
                try {
                    if (fresh.width > 2048 || fresh.height > 2048 || !fresh.sameAs(shown)) return@runCatching null
                    val bytes = ByteArrayOutputStream()
                    if (!fresh.compress(Bitmap.CompressFormat.JPEG, 95, bytes) ||
                        !MediaStorePhotosRepository.stillCurrent(context, item)
                    ) return@runCatching null
                    bytes.toByteArray()
                } finally {
                    fresh.recycle()
                }
            }.getOrNull()
        }

    fun evictAll() {
        generation++
        cache.evictAll()
    }

    private fun decodeThumbnail(context: Context, uri: Uri, targetPx: Int): Bitmap? {
        val nativeThumb = runCatching {
            context.contentResolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
        }.getOrNull()
        if (nativeThumb != null) return nativeThumb
        return decodeBoundedBitmap(context, uri, targetPx)
    }

    private fun decodeBoundedBitmap(context: Context, uri: Uri, maxEdgePx: Int): Bitmap? = runCatching {
        require(maxEdgePx > 0)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        if (edge <= 0) return@runCatching null
        var sampleSize = 1
        while (edge / sampleSize > maxEdgePx && sampleSize <= Int.MAX_VALUE / 2) sampleSize *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        } ?: return@runCatching null
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        applyExifOrientation(decoded, orientation)
    }.getOrNull()

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    companion object {
        private fun defaultCacheBytes(): Int {
            val maxHeap = Runtime.getRuntime().maxMemory().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            return (maxHeap / 8).coerceIn(8 * 1024 * 1024, 32 * 1024 * 1024)
        }
    }
}

object MediaStorePhotosRepository {
    internal suspend fun loadLibrary(context: Context, scope: PhotosScope): List<PhotoItem> = withContext(Dispatchers.IO) {
        val images = if (scope.images || scope.selected) queryCollection(
            context = context,
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            kind = MediaKind.IMAGE,
        ) else emptyList()
        val videos = if (scope.videos || scope.selected) queryCollection(
            context = context,
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            kind = MediaKind.VIDEO,
        ) else emptyList()
        (images + videos).sortedByDescending { it.dateTakenMs }
    }

    private fun Cursor.mediaDateMs(taken: Int, added: Int): Long {
        if (taken >= 0 && !isNull(taken)) getLong(taken).takeIf { it > 0L }?.let { return it }
        val seconds = if (added >= 0 && !isNull(added)) getLong(added) else 0L
        return if (seconds in 1..Long.MAX_VALUE / 1_000L) seconds * 1_000L else 0L
    }

    suspend fun resolveExternalUri(
        context: Context,
        uri: Uri,
        fallbackMimeType: String?,
    ): PhotoItem? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val readable = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { true } }.getOrNull()
        if (readable != true) return@withContext null
        val resolvedMime = runCatching { resolver.getType(uri) }.getOrNull()
            ?: fallbackMimeType ?: return@withContext null
        if (!resolvedMime.startsWith("video/", ignoreCase = true) &&
            !resolvedMime.startsWith("image/", ignoreCase = true)
        ) return@withContext null
        val kind = if (resolvedMime.startsWith("video/", ignoreCase = true)) {
            MediaKind.VIDEO
        } else {
            MediaKind.IMAGE
        }
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "Media item"
        var size = 0L
        var date = 0L
        val mediaItem = uri.authority == MediaStore.AUTHORITY && uri.pathSegments.let {
            it.size == 4 && (it[1] == "video" || it[1] == "images") && it[2] == "media" && it[3].toLongOrNull() != null
        }
        val common = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val projection = if (mediaItem) {
            common + arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED)
        } else common
        runCatching {
            resolver.query(
                uri,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                    if (mediaItem) {
                        date = cursor.mediaDateMs(
                            cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN),
                            cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED),
                        )
                    }
                }
            }
        }
        PhotoItem(
            id = uri.toString().hashCode().toLong(),
            uriString = uri.toString(),
            displayName = name,
            mimeType = resolvedMime,
            kind = kind,
            dateTakenMs = date,
            sizeBytes = size,
            bucketId = "external",
            bucketName = "Opened externally",
        )
    }

    suspend fun readExifMetadata(context: Context, item: PhotoItem): PhotoExifMetadata =
        withContext(Dispatchers.IO) {
            val baseDimensions = if (item.width > 0 && item.height > 0) {
                "${item.width} x ${item.height}"
            } else {
                null
            }
            val baseMp = PhotosOrganizer.formatMegapixels(item.width, item.height)
            if (item.kind == MediaKind.VIDEO) {
                return@withContext PhotoExifMetadata(
                    dimensionsLabel = baseDimensions,
                    megapixelsLabel = baseMp,
                )
            }
            runCatching {
                context.contentResolver.openInputStream(item.uriString.toUri())?.use { stream ->
                    val exif = ExifInterface(stream)
                    val width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, item.width)
                        .takeIf { it > 0 } ?: item.width
                    val height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, item.height)
                        .takeIf { it > 0 } ?: item.height
                    val aperture = exif.getAttribute(ExifInterface.TAG_F_NUMBER)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { "f/$it" }
                    val shutter = PhotosOrganizer.formatShutterSpeed(
                        exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME),
                    )
                    val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { "ISO $it" }
                    val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0)
                        .takeIf { it > 0.0 }
                        ?.let { String.format(Locale.US, "%.1f mm", it) }
                    val latLong = exif.latLong
                    val gps = if (latLong != null && latLong.size == 2) {
                        String.format(Locale.US, "%.5f, %.5f", latLong[0], latLong[1])
                    } else {
                        null
                    }
                    PhotoExifMetadata(
                        cameraMake = exif.getAttribute(ExifInterface.TAG_MAKE),
                        cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL),
                        aperture = aperture,
                        shutterSpeed = shutter,
                        iso = iso,
                        focalLength = focal,
                        dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                        gpsSummary = gps,
                        dimensionsLabel = if (width > 0 && height > 0) "$width x $height" else baseDimensions,
                        megapixelsLabel = PhotosOrganizer.formatMegapixels(width, height) ?: baseMp,
                    )
                }
            }.getOrNull() ?: PhotoExifMetadata(
                dimensionsLabel = baseDimensions,
                megapixelsLabel = baseMp,
            )
        }

    internal fun stillCurrent(context: Context, item: PhotoItem): Boolean {
        if (item.kind != MediaKind.IMAGE || item.modifiedVersion <= 0 || item.sizeBytes <= 0) return false
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, item.id)
        if (uri.toString() != item.uriString) return false
        val version = if (Build.VERSION.SDK_INT >= 30) MediaStore.MediaColumns.GENERATION_MODIFIED
            else MediaStore.MediaColumns.DATE_MODIFIED
        val fields = arrayOf(version, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.IS_PENDING)
        val projection = if (Build.VERSION.SDK_INT >= 30) fields + MediaStore.MediaColumns.IS_TRASHED else fields
        return context.contentResolver.query(uri, projection, null, null, null)?.use {
            it.count == 1 && it.moveToFirst() && projection.indices.none(it::isNull) &&
                it.getLong(0) == item.modifiedVersion && it.getLong(1) == item.sizeBytes &&
                it.getInt(2) == 0 && (projection.size == 3 || it.getInt(3) == 0)
        } == true
    }

    private fun queryCollection(
        context: Context,
        collection: Uri,
        kind: MediaKind,
    ): List<PhotoItem> {
        val modifiedColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            MediaStore.MediaColumns.GENERATION_MODIFIED
        } else MediaStore.MediaColumns.DATE_MODIFIED
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(modifiedColumn)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            add(MediaStore.MediaColumns.BUCKET_ID)
            add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.RELATIVE_PATH)
            if (kind == MediaKind.VIDEO) {
                add(MediaStore.Video.VideoColumns.DURATION)
            }
        }.toTypedArray()

        val sortOrder = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        return buildList {
            checkNotNull(context.contentResolver.query(collection, projection, null, null, sortOrder)).use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val modifiedIdx = cursor.getColumnIndex(modifiedColumn)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val dateTakenIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
                val dateAddedIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val widthIdx = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                val heightIdx = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                val bucketIdIdx = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
                val bucketNameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val relPathIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val durationIdx = if (kind == MediaKind.VIDEO) {
                    cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
                } else {
                    -1
                }

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val uri = ContentUris.withAppendedId(collection, id)
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val mimeType = if (mimeIdx >= 0) {
                        cursor.getString(mimeIdx).orEmpty()
                    } else {
                        if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg"
                    }
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val width = if (widthIdx >= 0 && !cursor.isNull(widthIdx)) cursor.getInt(widthIdx) else 0
                    val height = if (heightIdx >= 0 && !cursor.isNull(heightIdx)) cursor.getInt(heightIdx) else 0
                    val duration = if (durationIdx >= 0 && !cursor.isNull(durationIdx)) cursor.getLong(durationIdx) else 0L
                    val bucketId = if (bucketIdIdx >= 0) cursor.getString(bucketIdIdx).orEmpty().ifBlank { "default" } else "default"
                    val bucketName = if (bucketNameIdx >= 0) cursor.getString(bucketNameIdx).orEmpty().ifBlank { "Library" } else "Library"
                    val relPath = if (relPathIdx >= 0) cursor.getString(relPathIdx).orEmpty() else ""

                    add(PhotoItem(
                        id = id,
                        uriString = uri.toString(),
                        displayName = displayName.ifBlank { if (kind == MediaKind.VIDEO) "Video_$id" else "Photo_$id" },
                        mimeType = mimeType,
                        kind = kind,
                        dateTakenMs = cursor.mediaDateMs(dateTakenIdx, dateAddedIdx),
                        sizeBytes = size,
                        width = width,
                        height = height,
                        durationMs = duration,
                        bucketId = bucketId,
                        bucketName = bucketName,
                        relativePath = relPath,
                        modifiedVersion = if (modifiedIdx >= 0) cursor.getLong(modifiedIdx) else 0L,
                    ))
                }
            }
        }
    }
}
