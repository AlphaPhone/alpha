package ai.alphacompute.nativeapp.chatkit

import java.nio.charset.StandardCharsets
import kotlin.math.abs

enum class QrEcLevel(val formatBits: Int) {
    L(1),
    M(0),
}

data class QrMatrix(
    val version: Int,
    val ecLevel: QrEcLevel,
    val size: Int,
    val maskPattern: Int,
    private val modules: BooleanArray,
) {
    operator fun get(x: Int, y: Int): Boolean {
        if (x !in 0 until size || y !in 0 until size) return false
        return modules[y * size + x]
    }

    fun darkModuleCount(): Int = modules.count { it }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrMatrix) return false
        return version == other.version &&
            ecLevel == other.ecLevel &&
            size == other.size &&
            maskPattern == other.maskPattern &&
            modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int {
        var result = version
        result = 31 * result + ecLevel.hashCode()
        result = 31 * result + size
        result = 31 * result + maskPattern
        result = 31 * result + modules.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, Versions 1..15, EC Level M/L).
 * Generates scannable QR matrices for Signal `sgnl://linkdevice?...` and Telegram `tg://login?...` URIs.
 */
object QrCodeEncoder {
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlockM: Int,
        val blocksM: Int,
        val ecPerBlockL: Int,
        val blocksL: Int,
        val alignmentCenters: IntArray,
    ) {
        fun ecPerBlock(level: QrEcLevel): Int = if (level == QrEcLevel.M) ecPerBlockM else ecPerBlockL
        fun numBlocks(level: QrEcLevel): Int = if (level == QrEcLevel.M) blocksM else blocksL
        fun dataCodewords(level: QrEcLevel): Int = totalCodewords - ecPerBlock(level) * numBlocks(level)
        fun byteCapacity(level: QrEcLevel): Int {
            val headerBits = 4 + if (version <= 9) 8 else 16
            return (dataCodewords(level) * 8 - headerBits) / 8
        }
    }

    private val VERSION_SPECS = arrayOf(
        VersionSpec(1, 26, 10, 1, 7, 1, intArrayOf()),
        VersionSpec(2, 44, 16, 1, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 26, 1, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 18, 2, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 134, 24, 2, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 172, 16, 4, 18, 2, intArrayOf(6, 34)),
        VersionSpec(7, 196, 18, 4, 20, 2, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 22, 4, 24, 2, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 22, 5, 30, 2, intArrayOf(6, 26, 46)),
        VersionSpec(10, 346, 26, 5, 18, 4, intArrayOf(6, 28, 50)),
        VersionSpec(11, 404, 30, 5, 20, 4, intArrayOf(6, 30, 54)),
        VersionSpec(12, 466, 22, 8, 24, 4, intArrayOf(6, 32, 58)),
        VersionSpec(13, 532, 22, 9, 26, 4, intArrayOf(6, 34, 62)),
        VersionSpec(14, 581, 24, 9, 30, 4, intArrayOf(6, 26, 46, 66)),
        VersionSpec(15, 655, 24, 10, 22, 6, intArrayOf(6, 26, 48, 70)),
    )

    fun encode(text: String, preferredLevel: QrEcLevel = QrEcLevel.M): QrMatrix {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        require(bytes.isNotEmpty()) { "QR payload must not be empty" }
        val (spec, ecLevel) = selectVersion(bytes.size, preferredLevel)
        val dataCodewords = encodeByteModeData(bytes, spec, ecLevel)
        val allCodewords = addEccAndInterleave(dataCodewords, spec, ecLevel)
        val size = spec.version * 4 + 17
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        drawFunctionPatterns(spec, size, baseModules, isFunction)
        drawCodewords(allCodewords, size, baseModules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = BooleanArray(0)
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(mask, size, candidate, isFunction)
            drawFormatBits(ecLevel, mask, size, candidate)
            val penalty = computePenaltyScore(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        return QrMatrix(
            version = spec.version,
            ecLevel = ecLevel,
            size = size,
            maskPattern = bestMask,
            modules = bestModules,
        )
    }

    private fun selectVersion(byteCount: Int, preferred: QrEcLevel): Pair<VersionSpec, QrEcLevel> {
        VERSION_SPECS.firstOrNull { byteCount <= it.byteCapacity(preferred) }?.let { return it to preferred }
        if (preferred != QrEcLevel.L) {
            VERSION_SPECS.firstOrNull { byteCount <= it.byteCapacity(QrEcLevel.L) }?.let { return it to QrEcLevel.L }
        }
        throw IllegalArgumentException("Payload too large for QR versions 1..15 ($byteCount bytes)")
    }

    private fun encodeByteModeData(bytes: ByteArray, spec: VersionSpec, level: QrEcLevel): ByteArray {
        val capacityBytes = spec.dataCodewords(level)
        val capacityBits = capacityBytes * 8
        val bits = BitBuffer()
        bits.append(0b0100, 4)
        val countBits = if (spec.version <= 9) 8 else 16
        bits.append(bytes.size, countBits)
        for (b in bytes) {
            bits.append(b.toInt() and 0xFF, 8)
        }
        val terminatorLen = minOf(4, capacityBits - bits.length)
        bits.append(0, terminatorLen)
        val padToByte = (8 - (bits.length % 8)) % 8
        bits.append(0, padToByte)
        var padByte = 0xEC
        while (bits.length < capacityBits) {
            bits.append(padByte, 8)
            padByte = if (padByte == 0xEC) 0x11 else 0xEC
        }
        return bits.toByteArray()
    }

    private fun addEccAndInterleave(data: ByteArray, spec: VersionSpec, level: QrEcLevel): ByteArray {
        val numBlocks = spec.numBlocks(level)
        val ecLen = spec.ecPerBlock(level)
        val shortDataLen = data.size / numBlocks
        val numLongBlocks = data.size % numBlocks
        val numShortBlocks = numBlocks - numLongBlocks
        val generator = reedSolomonComputeDivisor(ecLen)

        val dataBlocks = ArrayList<ByteArray>(numBlocks)
        val ecBlocks = ArrayList<ByteArray>(numBlocks)
        var offset = 0
        for (i in 0 until numBlocks) {
            val blockLen = shortDataLen + if (i >= numShortBlocks) 1 else 0
            val block = data.copyOfRange(offset, offset + blockLen)
            offset += blockLen
            dataBlocks.add(block)
            ecBlocks.add(reedSolomonComputeRemainder(block, generator))
        }

        val out = ByteArray(spec.totalCodewords)
        var idx = 0
        val maxDataLen = shortDataLen + if (numLongBlocks > 0) 1 else 0
        for (i in 0 until maxDataLen) {
            for (b in 0 until numBlocks) {
                if (i < dataBlocks[b].size) {
                    out[idx++] = dataBlocks[b][i]
                }
            }
        }
        for (i in 0 until ecLen) {
            for (b in 0 until numBlocks) {
                out[idx++] = ecBlocks[b][i]
            }
        }
        return out
    }

    internal fun reedSolomonComputeDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = gfMultiply(result[j].toInt() and 0xFF, root).toByte()
                if (j + 1 < degree) {
                    result[j] = ((result[j].toInt() and 0xFF) xor (result[j + 1].toInt() and 0xFF)).toByte()
                }
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    internal fun reedSolomonComputeRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val result = ByteArray(divisor.size)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor (result[0].toInt() and 0xFF)
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.size - 1] = 0
            for (i in divisor.indices) {
                result[i] = ((result[i].toInt() and 0xFF) xor gfMultiply(divisor[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return result
    }

    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun drawFunctionPatterns(
        spec: VersionSpec,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        fun setFn(x: Int, y: Int, dark: Boolean) {
            modules[y * size + x] = dark
            isFunction[y * size + x] = true
        }

        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }

        drawFinderPattern(3, 3, size, ::setFn)
        drawFinderPattern(size - 4, 3, size, ::setFn)
        drawFinderPattern(3, size - 4, size, ::setFn)

        val align = spec.alignmentCenters
        for (i in align.indices) {
            for (j in align.indices) {
                val isCorner = (i == 0 && j == 0) ||
                    (i == 0 && j == align.lastIndex) ||
                    (i == align.lastIndex && j == 0)
                if (!isCorner) {
                    drawAlignmentPattern(align[i], align[j], ::setFn)
                }
            }
        }

        // Reserve format info modules and place dark module.
        for (i in 0..8) {
            if (i != 6) {
                setFn(8, i, false)
                setFn(i, 8, false)
            }
        }
        for (i in 0..7) {
            setFn(size - 1 - i, 8, false)
            setFn(8, size - 1 - i, false)
        }
        setFn(8, size - 8, true)

        if (spec.version >= 7) {
            drawVersionBits(spec.version, size, ::setFn)
        }
    }

    private fun drawFinderPattern(cx: Int, cy: Int, size: Int, setFn: (Int, Int, Boolean) -> Unit) {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val dist = maxOf(abs(dx), abs(dy))
                    setFn(x, y, dist != 2 && dist != 4)
                }
            }
        }
    }

    private fun drawAlignmentPattern(cx: Int, cy: Int, setFn: (Int, Int, Boolean) -> Unit) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val dist = maxOf(abs(dx), abs(dy))
                setFn(cx + dx, cy + dy, dist != 1)
            }
        }
    }

    internal fun computeFormatBits(ecLevel: QrEcLevel, mask: Int): Int {
        val data = (ecLevel.formatBits shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        return ((data shl 10) or rem) xor 0x5412
    }

    internal fun computeVersionBits(version: Int): Int {
        var rem = version
        repeat(12) {
            rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
        }
        return (version shl 12) or rem
    }

    private fun drawFormatBits(ecLevel: QrEcLevel, mask: Int, size: Int, modules: BooleanArray) {
        val bits = computeFormatBits(ecLevel, mask)
        fun set(x: Int, y: Int, dark: Boolean) {
            modules[y * size + x] = dark
        }
        for (i in 0..5) set(8, i, ((bits ushr i) and 1) != 0)
        set(8, 7, ((bits ushr 6) and 1) != 0)
        set(8, 8, ((bits ushr 7) and 1) != 0)
        set(7, 8, ((bits ushr 8) and 1) != 0)
        for (i in 9..14) set(14 - i, 8, ((bits ushr i) and 1) != 0)

        for (i in 0..7) set(size - 1 - i, 8, ((bits ushr i) and 1) != 0)
        for (i in 8..14) set(8, size - 15 + i, ((bits ushr i) and 1) != 0)
        set(8, size - 8, true)
    }

    private fun drawVersionBits(version: Int, size: Int, setFn: (Int, Int, Boolean) -> Unit) {
        val bits = computeVersionBits(version)
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) != 0
            val a = size - 11 + (i % 3)
            val b = i / 3
            setFn(a, b, dark)
            setFn(b, a, dark)
        }
    }

    private fun drawCodewords(
        codewords: ByteArray,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        var bitIndex = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                val upward = ((right + 1) and 2) == 0
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    val idx = y * size + x
                    if (!isFunction[idx]) {
                        val dark = if (bitIndex < totalBits) {
                            ((codewords[bitIndex ushr 3].toInt() ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = dark
                        bitIndex += 1
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(mask: Int, size: Int, modules: BooleanArray, isFunction: BooleanArray) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> ((y / 2) + (x / 3)) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    else -> false
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    private fun computePenaltyScore(size: Int, modules: BooleanArray): Int {
        var score = 0
        for (y in 0 until size) {
            var runColor = false
            var runLen = 0
            for (x in 0 until size) {
                val dark = modules[y * size + x]
                if (dark == runColor) {
                    runLen += 1
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else {
                    runColor = dark
                    runLen = 1
                }
            }
        }
        for (x in 0 until size) {
            var runColor = false
            var runLen = 0
            for (y in 0 until size) {
                val dark = modules[y * size + x]
                if (dark == runColor) {
                    runLen += 1
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else {
                    runColor = dark
                    runLen = 1
                }
            }
        }
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    score += 3
                }
            }
        }
        for (y in 0 until size) {
            for (x in 0..size - 11) {
                if (matchesFinderLikeHorizontal(modules, size, x, y)) score += 40
            }
        }
        for (x in 0 until size) {
            for (y in 0..size - 11) {
                if (matchesFinderLikeVertical(modules, size, x, y)) score += 40
            }
        }
        val dark = modules.count { it }
        val total = size * size
        val k = (abs(dark * 20 - total * 10) + total - 1) / total - 1
        score += maxOf(0, k) * 10
        return score
    }

    private fun matchesFinderLikeHorizontal(m: BooleanArray, size: Int, x: Int, y: Int): Boolean {
        val row = y * size + x
        val p1 = m[row] && !m[row + 1] && m[row + 2] && m[row + 3] && m[row + 4] && !m[row + 5] && m[row + 6] &&
            !m[row + 7] && !m[row + 8] && !m[row + 9] && !m[row + 10]
        val p2 = !m[row] && !m[row + 1] && !m[row + 2] && !m[row + 3] && m[row + 4] && !m[row + 5] && m[row + 6] &&
            m[row + 7] && m[row + 8] && !m[row + 9] && m[row + 10]
        return p1 || p2
    }

    private fun matchesFinderLikeVertical(m: BooleanArray, size: Int, x: Int, y: Int): Boolean {
        fun at(dy: Int): Boolean = m[(y + dy) * size + x]
        val p1 = at(0) && !at(1) && at(2) && at(3) && at(4) && !at(5) && at(6) &&
            !at(7) && !at(8) && !at(9) && !at(10)
        val p2 = !at(0) && !at(1) && !at(2) && !at(3) && at(4) && !at(5) && at(6) &&
            at(7) && at(8) && !at(9) && at(10)
        return p1 || p2
    }

    private class BitBuffer {
        private val bytes = ArrayList<Byte>(64)
        var length: Int = 0
            private set

        fun append(value: Int, bitCount: Int) {
            for (i in bitCount - 1 downTo 0) {
                val bit = (value ushr i) and 1
                val byteIdx = length ushr 3
                if (byteIdx >= bytes.size) bytes.add(0)
                if (bit == 1) {
                    val shift = 7 - (length and 7)
                    bytes[byteIdx] = ((bytes[byteIdx].toInt() and 0xFF) or (1 shl shift)).toByte()
                }
                length += 1
            }
        }

        fun toByteArray(): ByteArray = ByteArray(bytes.size) { bytes[it] }
    }
}
