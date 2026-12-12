package ai.alphacompute.nativeapp.inbox

import android.graphics.Bitmap
import kotlin.math.abs

internal object InboxBrandLogoValidator {
    internal const val MIN_DIMENSION_PX = 16
    private const val MAX_ASPECT_RATIO = 3
    private const val MAX_SAMPLE_AXIS = 32
    private const val MIN_VISIBLE_DELTA_FROM_WHITE = 32
    private const val MIN_CONTRAST_DELTA_FROM_MEAN = 24
    private const val MIN_ACTIVE_PIXEL_NUMERATOR = 3
    private const val MIN_ACTIVE_PIXEL_DENOMINATOR = 200

    fun hasValidDimensions(width: Int, height: Int): Boolean {
        if (width < MIN_DIMENSION_PX || height < MIN_DIMENSION_PX) return false
        val minDim = minOf(width, height)
        val maxDim = maxOf(width, height)
        return maxDim <= minDim * MAX_ASPECT_RATIO
    }

    fun isUsableBitmap(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled) return false
        val width = bitmap.width
        val height = bitmap.height
        if (!hasValidDimensions(width, height)) return false
        val needsSoftwareCopy = bitmap.config == Bitmap.Config.HARDWARE
        val readable = if (needsSoftwareCopy) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return false
        } else {
            bitmap
        }
        val sampleW = minOf(width, MAX_SAMPLE_AXIS)
        val sampleH = minOf(height, MAX_SAMPLE_AXIS)
        val sampled = IntArray(sampleW * sampleH)
        val rowBuffer = IntArray(width)
        var outIndex = 0
        try {
            for (sy in 0 until sampleH) {
                val srcY = if (sampleH == height) sy else (sy * (height - 1)) / (sampleH - 1)
                readable.getPixels(rowBuffer, 0, width, 0, srcY, width, 1)
                if (sampleW == width) {
                    rowBuffer.copyInto(sampled, destinationOffset = outIndex)
                    outIndex += width
                } else {
                    for (sx in 0 until sampleW) {
                        val srcX = (sx * (width - 1)) / (sampleW - 1)
                        sampled[outIndex++] = rowBuffer[srcX]
                    }
                }
            }
        } catch (_: IllegalStateException) {
            return false
        } catch (_: IllegalArgumentException) {
            return false
        } finally {
            if (needsSoftwareCopy && !readable.isRecycled) {
                readable.recycle()
            }
        }
        return hasVisibleLogoContent(sampled, sampleW, sampleH)
    }

    fun hasVisibleLogoContent(argbPixels: IntArray, width: Int, height: Int): Boolean {
        if (!hasValidDimensions(width, height)) return false
        if (width.toLong() * height.toLong() > argbPixels.size.toLong()) return false
        val sampleW = minOf(width, MAX_SAMPLE_AXIS)
        val sampleH = minOf(height, MAX_SAMPLE_AXIS)
        val total = sampleW * sampleH
        val composited = IntArray(total)
        var visibleFromWhite = 0
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var index = 0
        for (sy in 0 until sampleH) {
            val srcY = if (sampleH == height) sy else (sy * (height - 1)) / (sampleH - 1)
            val rowOffset = srcY * width
            for (sx in 0 until sampleW) {
                val srcX = if (sampleW == width) sx else (sx * (width - 1)) / (sampleW - 1)
                val argb = argbPixels[rowOffset + srcX]
                val a = (argb ushr 24) and 0xFF
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                val invA = 255 - a
                val outR = (r * a + 255 * invA + 127) / 255
                val outG = (g * a + 255 * invA + 127) / 255
                val outB = (b * a + 255 * invA + 127) / 255
                composited[index++] = (outR shl 16) or (outG shl 8) or outB
                sumR += outR
                sumG += outG
                sumB += outB
                val deltaFromWhite = maxOf(255 - outR, maxOf(255 - outG, 255 - outB))
                if (deltaFromWhite >= MIN_VISIBLE_DELTA_FROM_WHITE) {
                    visibleFromWhite++
                }
            }
        }
        if (visibleFromWhite * MIN_ACTIVE_PIXEL_DENOMINATOR < total * MIN_ACTIVE_PIXEL_NUMERATOR) {
            return false
        }
        val meanR = (sumR / total).toInt()
        val meanG = (sumG / total).toInt()
        val meanB = (sumB / total).toInt()
        var contrastingFromMean = 0
        for (rgb in composited) {
            val r = (rgb ushr 16) and 0xFF
            val g = (rgb ushr 8) and 0xFF
            val b = rgb and 0xFF
            val deltaFromMean = maxOf(abs(r - meanR), maxOf(abs(g - meanG), abs(b - meanB)))
            if (deltaFromMean >= MIN_CONTRAST_DELTA_FROM_MEAN) {
                contrastingFromMean++
            }
        }
        return contrastingFromMean * MIN_ACTIVE_PIXEL_DENOMINATOR >= total * MIN_ACTIVE_PIXEL_NUMERATOR
    }
}
