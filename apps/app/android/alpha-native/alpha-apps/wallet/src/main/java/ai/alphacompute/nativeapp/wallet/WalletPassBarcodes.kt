package ai.alphacompute.nativeapp.wallet

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix
import java.util.EnumMap

data class BarcodeRect(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
)

data class BarcodeVector(
    val width: Float,
    val height: Float,
    val rects: List<BarcodeRect>,
    val isSquare: Boolean,
)

object WalletPassBarcodes {
    private const val LINEAR_BAR_HEIGHT = 60f
    private const val LINEAR_TOP_PAD = 4f
    private const val LINEAR_TOTAL_HEIGHT = 68f
    private const val LINEAR_QUIET_MODULES = 10f
    private const val PDF417_ROW_SCALE = 3f
    private const val MAX_BARCODE_INPUT_LENGTH = 2048

    fun encode(format: PassBarcodeFormat, value: String): BarcodeVector? {
        if (value.isEmpty() || value.length > MAX_BARCODE_INPUT_LENGTH || format == PassBarcodeFormat.NONE) {
            return null
        }
        return when (format) {
            PassBarcodeFormat.NONE -> null
            PassBarcodeFormat.QR -> encode2d(value, BarcodeFormat.QR_CODE, margin = 4, isSquare = true, rowScale = 1f)
            PassBarcodeFormat.AZTEC -> encode2d(value, BarcodeFormat.AZTEC, margin = 4, isSquare = true, rowScale = 1f)
            PassBarcodeFormat.PDF417 -> encode2d(
                value,
                BarcodeFormat.PDF_417,
                margin = 4,
                isSquare = false,
                rowScale = PDF417_ROW_SCALE,
            )
            PassBarcodeFormat.CODE128 -> encodeCode128(value)
            PassBarcodeFormat.EAN13 -> encodeEan13(value)
        }
    }

    fun encodeCode128(value: String): BarcodeVector? {
        if (value.isEmpty() || value.length > 128) return null
        if (value.any { it.code < 32 || it.code > 126 }) return null
        return encodeLinear(value, BarcodeFormat.CODE_128)
    }

    fun encodeEan13(value: String): BarcodeVector? {
        if (value.length != 12 && value.length != 13) return null
        if (!value.all { it in '0'..'9' }) return null
        val expectedCheck = computeEan13CheckDigit(value.substring(0, 12))
        val full = if (value.length == 12) {
            "$value$expectedCheck"
        } else {
            if ((value[12] - '0') != expectedCheck) return null
            value
        }
        return encodeLinear(full, BarcodeFormat.EAN_13)
    }

    fun computeEan13CheckDigit(first12Digits: String): Int {
        var sum = 0
        for (i in 0 until 12) {
            val d = first12Digits[i] - '0'
            sum += if (i % 2 == 0) d else d * 3
        }
        return (10 - (sum % 10)) % 10
    }

    private fun encode2d(
        value: String,
        format: BarcodeFormat,
        margin: Int,
        isSquare: Boolean,
        rowScale: Float,
    ): BarcodeVector? {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
            put(EncodeHintType.MARGIN, margin)
        }
        val matrix = try {
            MultiFormatWriter().encode(value, format, 0, 0, hints)
        } catch (_: Exception) {
            return null
        }
        return bitMatrixToVector(matrix, isSquare = isSquare, rowScale = rowScale)
    }

    private fun encodeLinear(value: String, format: BarcodeFormat): BarcodeVector? {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.MARGIN, 0)
        }
        val matrix = try {
            MultiFormatWriter().encode(value, format, 0, 1, hints)
        } catch (_: Exception) {
            return null
        }
        if (matrix.width <= 0 || matrix.height <= 0) return null
        val rects = ArrayList<BarcodeRect>(matrix.width / 2)
        var col = 0
        while (col < matrix.width) {
            if (!matrix.get(col, 0)) {
                col += 1
                continue
            }
            val start = col
            while (col < matrix.width && matrix.get(col, 0)) {
                col += 1
            }
            rects.add(
                BarcodeRect(
                    x = LINEAR_QUIET_MODULES + start.toFloat(),
                    y = LINEAR_TOP_PAD,
                    w = (col - start).toFloat(),
                    h = LINEAR_BAR_HEIGHT,
                ),
            )
        }
        if (rects.isEmpty()) return null
        return BarcodeVector(
            width = matrix.width.toFloat() + LINEAR_QUIET_MODULES * 2f,
            height = LINEAR_TOTAL_HEIGHT,
            rects = rects,
            isSquare = false,
        )
    }

    private fun bitMatrixToVector(
        matrix: BitMatrix,
        isSquare: Boolean,
        rowScale: Float,
    ): BarcodeVector? {
        if (matrix.width <= 0 || matrix.height <= 0) return null
        val rects = ArrayList<BarcodeRect>((matrix.width * matrix.height) / 4)
        for (row in 0 until matrix.height) {
            var col = 0
            while (col < matrix.width) {
                if (!matrix.get(col, row)) {
                    col += 1
                    continue
                }
                val start = col
                while (col < matrix.width && matrix.get(col, row)) {
                    col += 1
                }
                rects.add(
                    BarcodeRect(
                        x = start.toFloat(),
                        y = row.toFloat() * rowScale,
                        w = (col - start).toFloat(),
                        h = rowScale,
                    ),
                )
            }
        }
        if (rects.isEmpty()) return null
        return BarcodeVector(
            width = matrix.width.toFloat(),
            height = matrix.height.toFloat() * rowScale,
            rects = rects,
            isSquare = isSquare,
        )
    }
}
