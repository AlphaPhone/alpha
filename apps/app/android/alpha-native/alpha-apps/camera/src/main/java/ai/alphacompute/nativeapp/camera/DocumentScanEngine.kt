package ai.alphacompute.nativeapp.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class DocumentFilterMode(val label: String, val wireId: String) {
    ENHANCED("Enhanced", "enhanced"),
    BLACK_AND_WHITE("B&W", "bw"),
    ORIGINAL("Original", "original"),
    ;

    fun next(): DocumentFilterMode = when (this) {
        ENHANCED -> BLACK_AND_WHITE
        BLACK_AND_WHITE -> ORIGINAL
        ORIGINAL -> ENHANCED
    }
}

data class NormalizedCropRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val widthFraction: Float
        get() = (right - left).coerceIn(0f, 1f)

    val heightFraction: Float
        get() = (bottom - top).coerceIn(0f, 1f)
}

object DocumentCropEstimator {
    val DEFAULT_FRAME = NormalizedCropRect(0.05f, 0.06f, 0.95f, 0.94f)
    private const val MIN_SPAN = 0.38f

    fun estimateFromLuma(luma: ByteArray, width: Int, height: Int): NormalizedCropRect {
        if (width < 16 || height < 16 || luma.size < width * height) {
            return DEFAULT_FRAME
        }

        val borderAvg = averageBorderLuma(luma, width, height)
        val centerAvg = averageRegionLuma(
            luma = luma,
            width = width,
            xStart = width / 4,
            xEnd = (width * 3) / 4,
            yStart = height / 4,
            yEnd = (height * 3) / 4,
        )
        val delta = centerAvg - borderAvg
        if (abs(delta) < 18f) {
            return DEFAULT_FRAME
        }

        val brightPaperOnDarkDesk = delta > 0f
        val threshold = borderAvg + delta * 0.42f

        val rowMatches = BooleanArray(height) { y ->
            val avg = averageRowLuma(luma, width, y, width / 8, (width * 7) / 8)
            if (brightPaperOnDarkDesk) avg >= threshold else avg <= threshold
        }
        val colMatches = BooleanArray(width) { x ->
            val avg = averageColLuma(luma, width, height, x, height / 8, (height * 7) / 8)
            if (brightPaperOnDarkDesk) avg >= threshold else avg <= threshold
        }

        val topIdx = rowMatches.indexOfFirst { it }.takeIf { it >= 0 } ?: return DEFAULT_FRAME
        val bottomIdx = rowMatches.indexOfLast { it }.takeIf { it > topIdx } ?: return DEFAULT_FRAME
        val leftIdx = colMatches.indexOfFirst { it }.takeIf { it >= 0 } ?: return DEFAULT_FRAME
        val rightIdx = colMatches.indexOfLast { it }.takeIf { it > leftIdx } ?: return DEFAULT_FRAME

        val padX = 0.015f
        val padY = 0.015f
        val left = (leftIdx.toFloat() / width - padX).coerceIn(0f, 0.4f)
        val top = (topIdx.toFloat() / height - padY).coerceIn(0f, 0.4f)
        val right = ((rightIdx + 1).toFloat() / width + padX).coerceIn(0.6f, 1f)
        val bottom = ((bottomIdx + 1).toFloat() / height + padY).coerceIn(0.6f, 1f)

        if (right - left < MIN_SPAN || bottom - top < MIN_SPAN) {
            return DEFAULT_FRAME
        }
        return NormalizedCropRect(left = left, top = top, right = right, bottom = bottom)
    }

    private fun averageBorderLuma(luma: ByteArray, width: Int, height: Int): Float {
        var sum = 0L
        var count = 0L
        val stepX = (width / 24).coerceAtLeast(1)
        val stepY = (height / 24).coerceAtLeast(1)
        for (x in 0 until width step stepX) {
            sum += (luma[x].toInt() and 0xFF)
            sum += (luma[(height - 1) * width + x].toInt() and 0xFF)
            count += 2
        }
        for (y in 0 until height step stepY) {
            sum += (luma[y * width].toInt() and 0xFF)
            sum += (luma[y * width + (width - 1)].toInt() and 0xFF)
            count += 2
        }
        return if (count == 0L) 0f else sum.toFloat() / count.toFloat()
    }

    private fun averageRegionLuma(
        luma: ByteArray,
        width: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
    ): Float {
        var sum = 0L
        var count = 0L
        for (y in yStart until yEnd step 2) {
            val rowOffset = y * width
            for (x in xStart until xEnd step 2) {
                sum += (luma[rowOffset + x].toInt() and 0xFF)
                count++
            }
        }
        return if (count == 0L) 0f else sum.toFloat() / count.toFloat()
    }

    private fun averageRowLuma(luma: ByteArray, width: Int, y: Int, xStart: Int, xEnd: Int): Float {
        var sum = 0L
        var count = 0L
        val rowOffset = y * width
        for (x in xStart until xEnd step 2) {
            sum += (luma[rowOffset + x].toInt() and 0xFF)
            count++
        }
        return if (count == 0L) 0f else sum.toFloat() / count.toFloat()
    }

    private fun averageColLuma(luma: ByteArray, width: Int, height: Int, x: Int, yStart: Int, yEnd: Int): Float {
        var sum = 0L
        var count = 0L
        for (y in yStart until min(yEnd, height) step 2) {
            sum += (luma[y * width + x].toInt() and 0xFF)
            count++
        }
        return if (count == 0L) 0f else sum.toFloat() / count.toFloat()
    }
}

object DocumentPdfExporter {
    private const val PAGE_WIDTH_PX = 1240
    private const val PAGE_HEIGHT_PX = 1754
    private const val PAGE_MARGIN_PX = 36f
    private const val MAX_DECODE_EDGE_PX = 2048
    private const val ANALYSIS_GRID = 128

    fun createScanPdfDisplayName(nowMs: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "SCAN_${formatter.format(Date(nowMs))}.pdf"
    }

    suspend fun processCapturedPage(
        rawImageFile: File,
        outputDir: File,
        filter: DocumentFilterMode,
        pageId: String,
    ): File? = withContext(Dispatchers.IO) {
        runCatching {
            val source = decodeRotatedBitmap(rawImageFile, MAX_DECODE_EDGE_PX) ?: return@runCatching null
            val cropRect = estimateCropForBitmap(source)
            val x = (cropRect.left * source.width).roundToInt().coerceIn(0, source.width - 1)
            val y = (cropRect.top * source.height).roundToInt().coerceIn(0, source.height - 1)
            val w = (cropRect.widthFraction * source.width).roundToInt().coerceIn(1, source.width - x)
            val h = (cropRect.heightFraction * source.height).roundToInt().coerceIn(1, source.height - y)
            val cropped = Bitmap.createBitmap(source, x, y, w, h)
            val enhanced = applyDocumentFilter(cropped, filter)
            if (cropped !== source && cropped !== enhanced) {
                cropped.recycle()
            }
            if (source !== enhanced) {
                source.recycle()
            }
            if (!outputDir.exists()) outputDir.mkdirs()
            val outFile = File(outputDir, "page_$pageId.jpg")
            try {
                FileOutputStream(outFile).use { stream ->
                    check(enhanced.compress(Bitmap.CompressFormat.JPEG, 92, stream))
                }
                outFile
            } catch (error: Exception) {
                outFile.delete()
                throw error
            } finally {
                enhanced.recycle()
            }
        }.getOrNull()
    }

    suspend fun exportPagesToMediaStorePdf(
        context: Context,
        pageFiles: List<File>,
        displayName: String = createScanPdfDisplayName(),
    ): Uri? = withContext(Dispatchers.IO) {
        if (pageFiles.isEmpty() || pageFiles.any { !it.isFile || it.length() == 0L }) return@withContext null
        val pdfDocument = PdfDocument()
        var pageCount = 0
        try {
            for (file in pageFiles) {
                val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return@withContext null
                try {
                    val isLandscape = bitmap.width > bitmap.height
                    val pageW = if (isLandscape) PAGE_HEIGHT_PX else PAGE_WIDTH_PX
                    val pageH = if (isLandscape) PAGE_WIDTH_PX else PAGE_HEIGHT_PX
                    val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, pageCount + 1).create()
                    val page = pdfDocument.startPage(pageInfo)
                    try {
                        val canvas = page.canvas
                        canvas.drawColor(Color.WHITE)

                        val availW = pageW - PAGE_MARGIN_PX * 2f
                        val availH = pageH - PAGE_MARGIN_PX * 2f
                        val scale = min(availW / bitmap.width.toFloat(), availH / bitmap.height.toFloat())
                        val drawW = bitmap.width * scale
                        val drawH = bitmap.height * scale
                        val left = (pageW - drawW) / 2f
                        val top = (pageH - drawH) / 2f
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawW, top + drawH), paint)
                    } finally {
                        pdfDocument.finishPage(page)
                    }
                    pageCount++
                } finally {
                    bitmap.recycle()
                }
            }
            writePdfToMediaStore(context, pdfDocument, displayName)
        } catch (_: Exception) {
            null
        } finally {
            pdfDocument.close()
        }
    }

    suspend fun loadPageThumbnail(filePath: String, targetPx: Int = 180): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(filePath, bounds)
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (maxDim / (sample * 2) >= targetPx) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(filePath, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }

    private fun writePdfToMediaStore(
        context: Context,
        pdfDocument: PdfDocument,
        displayName: String,
    ): Uri? {
        val resolver = context.contentResolver
        val collections = listOf(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/AlphaScans",
            MediaStore.Files.getContentUri("external") to "Documents/AlphaScans",
        )
        for ((collection, relativePath) in collections) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: continue
            val written = runCatching {
                resolver.openOutputStream(uri)?.use { out ->
                    pdfDocument.writeTo(out)
                    out.flush()
                    true
                } ?: false
            }.getOrDefault(false)
            val published = publishPageSet(
                written = written,
                publish = {
                    val finalize = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    resolver.update(uri, finalize, null, null)
                },
                removePartial = { resolver.delete(uri, null, null) },
            )
            return uri.takeIf { published }
        }
        return null
    }

    internal fun publishPageSet(written: Boolean, publish: () -> Int, removePartial: () -> Unit): Boolean {
        if (written && runCatching(publish).getOrNull() == 1) return true
        runCatching(removePartial)
        return false
    }

    private fun estimateCropForBitmap(bitmap: Bitmap): NormalizedCropRect {
        val scaled = Bitmap.createScaledBitmap(bitmap, ANALYSIS_GRID, ANALYSIS_GRID, true)
        return try {
            val pixels = IntArray(ANALYSIS_GRID * ANALYSIS_GRID)
            scaled.getPixels(pixels, 0, ANALYSIS_GRID, 0, 0, ANALYSIS_GRID, ANALYSIS_GRID)
            val luma = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val y = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
                luma[i] = y.toByte()
            }
            DocumentCropEstimator.estimateFromLuma(luma, ANALYSIS_GRID, ANALYSIS_GRID)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun applyDocumentFilter(source: Bitmap, filter: DocumentFilterMode): Bitmap {
        if (filter == DocumentFilterMode.ORIGINAL) return source
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val matrix = when (filter) {
            DocumentFilterMode.ENHANCED -> ColorMatrix(
                floatArrayOf(
                    1.28f, 0f, 0f, 0f, -18f,
                    0f, 1.28f, 0f, 0f, -18f,
                    0f, 0f, 1.28f, 0f, -18f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            DocumentFilterMode.BLACK_AND_WHITE -> {
                val gray = ColorMatrix().apply { setSaturation(0f) }
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.65f, 0f, 0f, 0f, -68f,
                        0f, 1.65f, 0f, 0f, -68f,
                        0f, 0f, 1.65f, 0f, -68f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                gray.postConcat(contrast)
                gray
            }
            DocumentFilterMode.ORIGINAL -> ColorMatrix()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return out
    }

    private fun decodeRotatedBitmap(file: File, maxEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null
        var sample = 1
        while (rawW / sample > maxEdgePx * 2 || rawH / sample > maxEdgePx * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return decoded
        }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }
}
