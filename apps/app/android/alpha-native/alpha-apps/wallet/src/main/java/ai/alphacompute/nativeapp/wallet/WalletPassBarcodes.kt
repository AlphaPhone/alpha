package ai.alphacompute.nativeapp.wallet

import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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
    private val CODE128_PATTERNS = arrayOf(
        "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
        "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
        "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
        "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
        "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
        "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
        "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
        "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
        "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
        "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
        "114131", "311141", "411131", "211412", "211214", "211232", "2331112",
    )

    private val PDF417_START = intArrayOf(8, 1, 1, 1, 1, 1, 1, 3)
    private val PDF417_STOP = intArrayOf(7, 1, 1, 3, 1, 1, 1, 2, 1)

    private val EAN13_L = arrayOf(
        "0001101", "0011001", "0010011", "0111101", "0100011",
        "0110001", "0101111", "0111011", "0110111", "0001011",
    )
    private val EAN13_G = arrayOf(
        "0100111", "0110011", "0011011", "0100001", "0011101",
        "0111001", "0000101", "0010001", "0001001", "0010111",
    )
    private val EAN13_R = arrayOf(
        "1110010", "1100110", "1101100", "1000010", "1011100",
        "1001110", "1010000", "1000100", "1001000", "1110100",
    )
    private val EAN13_PARITY = arrayOf(
        "LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG",
        "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL",
    )

    fun encode(format: PassBarcodeFormat, value: String): BarcodeVector? {
        if (value.isEmpty() || format == PassBarcodeFormat.NONE) return null
        return when (format) {
            PassBarcodeFormat.NONE -> null
            PassBarcodeFormat.QR -> encodeQr(value)
            PassBarcodeFormat.CODE128 -> encodeCode128(value)
            PassBarcodeFormat.PDF417 -> encodePdf417(value)
            PassBarcodeFormat.AZTEC -> encodeAztec(value)
            PassBarcodeFormat.EAN13 -> encodeEan13(value)
        }
    }

    fun encodeQr(value: String): BarcodeVector? {
        val matrix = try {
            WalletQrGenerator.encode(value)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val quiet = 2
        val total = (matrix.size + quiet * 2).toFloat()
        val rects = ArrayList<BarcodeRect>(matrix.size * matrix.size / 2)
        for (row in 0 until matrix.size) {
            var col = 0
            while (col < matrix.size) {
                if (!matrix.isDark(row, col)) {
                    col += 1
                    continue
                }
                val start = col
                while (col < matrix.size && matrix.isDark(row, col)) {
                    col += 1
                }
                rects.add(
                    BarcodeRect(
                        x = (start + quiet).toFloat(),
                        y = (row + quiet).toFloat(),
                        w = (col - start).toFloat(),
                        h = 1f,
                    ),
                )
            }
        }
        return BarcodeVector(width = total, height = total, rects = rects, isSquare = true)
    }

    fun encodeCode128(value: String): BarcodeVector? {
        if (value.isEmpty() || value.length > 128) return null
        val codes = ArrayList<Int>(value.length + 3)
        codes.add(104)
        var checksum = 104
        for (i in value.indices) {
            val ascii = value[i].code
            if (ascii < 32 || ascii > 126) return null
            val code = ascii - 32
            codes.add(code)
            checksum += code * (i + 1)
        }
        codes.add(checksum % 103)
        codes.add(106)

        val quiet = 10f
        val height = 64f
        var x = quiet
        val rects = ArrayList<BarcodeRect>(codes.size * 3)
        for (code in codes) {
            val pattern = CODE128_PATTERNS.getOrNull(code) ?: return null
            for (j in pattern.indices) {
                val width = (pattern[j] - '0').toFloat()
                if (j % 2 == 0) {
                    rects.add(BarcodeRect(x = x, y = 4f, w = width, h = height - 8f))
                }
                x += width
            }
        }
        return BarcodeVector(width = x + quiet, height = height, rects = rects, isSquare = false)
    }

    fun encodePdf417(value: String): BarcodeVector? {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > 1024) return null
        val cols = min(6, max(3, ceil(sqrt(bytes.size / 2.0)).toInt()))
        val codewords = ArrayList<Int>()
        codewords.add(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val hi = bytes[i].toInt() and 0xFF
            val lo = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 29
            codewords.add((hi * 30 + lo) % 929)
            i += 2
        }
        var check = 17
        for (cw in codewords) {
            check = (check * 37 + cw + 1) % 929
        }
        for (k in 0 until 4) {
            codewords.add((check + k * 131) % 929)
        }
        while (codewords.size % cols != 0) {
            codewords.add(900)
        }

        val rows = max(4, min(20, ceil(codewords.size.toDouble() / cols).toInt()))
        val rowHeight = 3f
        val quiet = 6f
        val rects = ArrayList<BarcodeRect>(rows * (cols + 4) * 4)
        var maxWidth = 0f

        for (r in 0 until rows) {
            val y = quiet + r * rowHeight
            var x = appendRunPattern(rects, PDF417_START, quiet, y, rowHeight)
            x = appendRunPattern(rects, codewordModules((r * 31 + cols) % 929), x, y, rowHeight)
            for (c in 0 until cols) {
                val cw = codewords[(r * cols + c) % codewords.size]
                x = appendRunPattern(rects, codewordModules(cw), x, y, rowHeight)
            }
            x = appendRunPattern(rects, codewordModules((r * 17 + rows) % 929), x, y, rowHeight)
            x = appendRunPattern(rects, PDF417_STOP, x, y, rowHeight)
            if (x > maxWidth) maxWidth = x
        }
        return BarcodeVector(
            width = maxWidth + quiet,
            height = rows * rowHeight + quiet * 2f,
            rects = rects,
            isSquare = false,
        )
    }

    fun encodeAztec(value: String): BarcodeVector? {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > 1024) return null
        val size = if (bytes.size > 80) 27 else 23
        val center = size / 2
        val quiet = 2
        val grid = Array(size) { BooleanArray(size) }

        for (y in (center - 4)..(center + 4)) {
            for (x in (center - 4)..(center + 4)) {
                val ring = max(abs(x - center), abs(y - center))
                grid[y][x] = ring % 2 == 0
            }
        }
        val o = 5
        grid[center - o][center - o] = true
        grid[center - o][center - o + 1] = true
        grid[center - o + 1][center - o] = true
        grid[center - o][center + o] = true
        grid[center - o + 1][center + o] = true
        grid[center + o][center + o] = true

        val bits = BooleanArray(bytes.size * 8)
        var bi = 0
        for (byte in bytes) {
            val v = byte.toInt() and 0xFF
            for (b in 7 downTo 0) {
                bits[bi++] = ((v ushr b) and 1) == 1
            }
        }
        var hash = 2166136261u
        for (byte in bytes) {
            hash = (hash xor (byte.toInt() and 0xFF).toUInt()) * 16777619u
        }
        var bitIndex = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                val ring = max(abs(x - center), abs(y - center))
                if (ring <= 5) continue
                val payloadBit = bits[bitIndex % bits.size]
                val maskBit = (((hash.toInt() ushr (bitIndex % 24)) xor (x * 7 + y * 13)) and 1) == 1
                grid[y][x] = payloadBit != maskBit
                bitIndex += 1
            }
        }

        val rects = ArrayList<BarcodeRect>(size * size / 2)
        for (y in 0 until size) {
            var x = 0
            while (x < size) {
                if (!grid[y][x]) {
                    x += 1
                    continue
                }
                val start = x
                while (x < size && grid[y][x]) x += 1
                rects.add(
                    BarcodeRect(
                        x = (start + quiet).toFloat(),
                        y = (y + quiet).toFloat(),
                        w = (x - start).toFloat(),
                        h = 1f,
                    ),
                )
            }
        }
        val total = (size + quiet * 2).toFloat()
        return BarcodeVector(width = total, height = total, rects = rects, isSquare = true)
    }

    fun encodeEan13(value: String): BarcodeVector? {
        val digits = value.filter { it in '0'..'9' }
        if (digits.length != value.length || (digits.length != 12 && digits.length != 13)) {
            return null
        }
        val expectedCheck = computeEan13CheckDigit(digits.substring(0, 12))
        val full = if (digits.length == 12) {
            "$digits$expectedCheck"
        } else {
            if ((digits[12] - '0') != expectedCheck) return null
            digits
        }

        val bits = StringBuilder(95)
        bits.append("101")
        val parity = EAN13_PARITY[full[0] - '0']
        for (i in 1..6) {
            val d = full[i] - '0'
            bits.append(if (parity[i - 1] == 'L') EAN13_L[d] else EAN13_G[d])
        }
        bits.append("01010")
        for (i in 7..12) {
            bits.append(EAN13_R[full[i] - '0'])
        }
        bits.append("101")

        val quiet = 9f
        val height = 64f
        val rects = ArrayList<BarcodeRect>(60)
        var col = 0
        while (col < bits.length) {
            if (bits[col] != '1') {
                col += 1
                continue
            }
            val start = col
            while (col < bits.length && bits[col] == '1') col += 1
            val isGuard = start < 3 || (start in 45..49) || start >= 92
            val barHeight = if (isGuard) height - 4f else height - 10f
            rects.add(BarcodeRect(x = quiet + start.toFloat(), y = 4f, w = (col - start).toFloat(), h = barHeight))
        }
        return BarcodeVector(width = bits.length + quiet * 2f, height = height, rects = rects, isSquare = false)
    }

    fun computeEan13CheckDigit(first12Digits: String): Int {
        var sum = 0
        for (i in 0 until 12) {
            val d = first12Digits[i] - '0'
            sum += if (i % 2 == 0) d else d * 3
        }
        return (10 - (sum % 10)) % 10
    }

    private fun appendRunPattern(
        rects: MutableList<BarcodeRect>,
        pattern: IntArray,
        startX: Float,
        y: Float,
        rowHeight: Float,
    ): Float {
        var x = startX
        for (i in pattern.indices) {
            val w = pattern[i].toFloat()
            if (i % 2 == 0) {
                rects.add(BarcodeRect(x = x, y = y, w = w, h = rowHeight))
            }
            x += w
        }
        return x
    }

    private fun codewordModules(codeword: Int): IntArray {
        val out = IntArray(8)
        var remaining = 17
        var acc = (codeword.toUInt() * 2654435761u)
        for (i in 0 until 7) {
            val slotsLeft = 7 - i
            val maxW = min(4, remaining - slotsLeft)
            val minW = max(1, remaining - slotsLeft * 4)
            val span = (maxW - minW + 1).toUInt()
            val w = minW + (acc % span).toInt()
            out[i] = w
            remaining -= w
            acc = (acc shr 5) xor (acc * 31u + (i + 7).toUInt())
        }
        out[7] = remaining
        return out
    }
}
