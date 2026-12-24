package ai.alphacompute.nativeapp.wallet

import java.nio.charset.StandardCharsets

data class QrMatrix(
    val version: Int,
    val size: Int,
    val modules: BooleanArray,
) {
    fun isDark(row: Int, col: Int): Boolean {
        if (row !in 0 until size || col !in 0 until size) return false
        return modules[row * size + col]
    }
}

object WalletQrGenerator {
    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val dataCodewords: Int,
        val ecPerBlock: Int,
        val numBlocks: Int,
        val alignmentCenters: IntArray,
    )

    private val VERSION_SPECS_M = listOf(
        VersionSpec(1, 26, 16, 10, 1, intArrayOf()),
        VersionSpec(2, 44, 28, 16, 1, intArrayOf(6, 18)),
        VersionSpec(3, 70, 44, 26, 1, intArrayOf(6, 22)),
        VersionSpec(4, 100, 64, 18, 2, intArrayOf(6, 26)),
        VersionSpec(5, 134, 86, 24, 2, intArrayOf(6, 30)),
        VersionSpec(6, 172, 108, 16, 4, intArrayOf(6, 34)),
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) {
                x = x xor 0x11D
            }
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encode(text: String): QrMatrix {
        val payload = text.toByteArray(StandardCharsets.UTF_8)
        require(payload.isNotEmpty()) { "QR payload cannot be empty" }
        val spec = VERSION_SPECS_M.firstOrNull { candidate ->
            val maxBytes = candidate.dataCodewords - 2
            payload.size <= maxBytes
        } ?: throw IllegalArgumentException("Payload length ${payload.size} exceeds supported QR versions 1..6")

        val dataCodewords = buildDataCodewords(payload, spec)
        val finalCodewords = interleaveWithReedSolomon(dataCodewords, spec)

        val size = 17 + 4 * spec.version
        val isFunction = BooleanArray(size * size)
        val baseModules = BooleanArray(size * size)

        drawFunctionPatterns(size, spec, baseModules, isFunction)
        placeDataBits(size, finalCodewords, baseModules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = baseModules
        for (mask in 0..7) {
            val candidate = baseModules.copyOf()
            applyMask(size, candidate, isFunction, mask)
            drawFormatInfo(size, candidate, mask)
            val penalty = computePenaltyScore(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        drawFormatInfo(size, bestModules, bestMask)
        return QrMatrix(version = spec.version, size = size, modules = bestModules)
    }

    private fun buildDataCodewords(payload: ByteArray, spec: VersionSpec): IntArray {
        val bits = ArrayList<Int>(spec.dataCodewords * 8)
        appendBits(bits, 0b0100, 4)
        appendBits(bits, payload.size, 8)
        for (byte in payload) {
            appendBits(bits, byte.toInt() and 0xFF, 8)
        }
        val capacityBits = spec.dataCodewords * 8
        val terminator = (capacityBits - bits.size).coerceAtMost(4)
        appendBits(bits, 0, terminator)
        while (bits.size % 8 != 0) {
            bits.add(0)
        }
        val padBytes = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (bits.size < capacityBits) {
            appendBits(bits, padBytes[padIdx % 2], 8)
            padIdx += 1
        }
        val out = IntArray(spec.dataCodewords)
        for (i in out.indices) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or bits[i * 8 + b]
            }
            out[i] = v
        }
        return out
    }

    private fun appendBits(target: MutableList<Int>, value: Int, bitCount: Int) {
        for (i in bitCount - 1 downTo 0) {
            target.add((value ushr i) and 1)
        }
    }

    private fun interleaveWithReedSolomon(data: IntArray, spec: VersionSpec): IntArray {
        val blockDataLen = spec.dataCodewords / spec.numBlocks
        val dataBlocks = Array(spec.numBlocks) { b ->
            IntArray(blockDataLen) { i -> data[b * blockDataLen + i] }
        }
        val genPoly = reedSolomonGenerator(spec.ecPerBlock)
        val ecBlocks = Array(spec.numBlocks) { b ->
            reedSolomonRemainder(dataBlocks[b], genPoly, spec.ecPerBlock)
        }

        val out = IntArray(spec.totalCodewords)
        var pos = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.numBlocks) {
                out[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.numBlocks) {
                out[pos++] = ecBlocks[b][i]
            }
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun reedSolomonGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun reedSolomonRemainder(data: IntArray, generator: IntArray, ecCount: Int): IntArray {
        val remainder = IntArray(ecCount)
        for (byte in data) {
            val factor = byte xor remainder[0]
            for (i in 0 until ecCount - 1) {
                remainder[i] = remainder[i + 1] xor gfMul(generator[i + 1], factor)
            }
            remainder[ecCount - 1] = gfMul(generator[ecCount], factor)
        }
        return remainder
    }

    private fun drawFunctionPatterns(
        size: Int,
        spec: VersionSpec,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        drawFinderPattern(size, 0, 0, modules, isFunction)
        drawFinderPattern(size, 0, size - 7, modules, isFunction)
        drawFinderPattern(size, size - 7, 0, modules, isFunction)

        for (i in 8 until size - 8) {
            setFunctionModule(size, 6, i, i % 2 == 0, modules, isFunction)
            setFunctionModule(size, i, 6, i % 2 == 0, modules, isFunction)
        }

        val centers = spec.alignmentCenters
        for (r in centers) {
            for (c in centers) {
                val overlapsFinder =
                    (r == 6 && c == 6) ||
                        (r == 6 && c == centers.last()) ||
                        (r == centers.last() && c == 6)
                if (!overlapsFinder) {
                    drawAlignmentPattern(size, r, c, modules, isFunction)
                }
            }
        }

        for (i in 0..8) {
            if (i != 6) {
                reserveFunction(size, 8, i, isFunction)
                reserveFunction(size, i, 8, isFunction)
            }
        }
        for (i in 0 until 8) {
            reserveFunction(size, 8, size - 1 - i, isFunction)
            reserveFunction(size, size - 1 - i, 8, isFunction)
        }
        setFunctionModule(size, size - 8, 8, true, modules, isFunction)
    }

    private fun drawFinderPattern(
        size: Int,
        top: Int,
        left: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val r = top + dy
                val c = left + dx
                if (r !in 0 until size || c !in 0 until size) continue
                val dark = dy in 0..6 && dx in 0..6 && (
                    dy == 0 || dy == 6 || dx == 0 || dx == 6 || (dy in 2..4 && dx in 2..4)
                    )
                setFunctionModule(size, r, c, dark, modules, isFunction)
            }
        }
    }

    private fun drawAlignmentPattern(
        size: Int,
        centerRow: Int,
        centerCol: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val dist = maxOf(kotlin.math.abs(dy), kotlin.math.abs(dx))
                setFunctionModule(size, centerRow + dy, centerCol + dx, dist != 1, modules, isFunction)
            }
        }
    }

    private fun setFunctionModule(
        size: Int,
        row: Int,
        col: Int,
        dark: Boolean,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        val idx = row * size + col
        modules[idx] = dark
        isFunction[idx] = true
    }

    private fun reserveFunction(size: Int, row: Int, col: Int, isFunction: BooleanArray) {
        isFunction[row * size + col] = true
    }

    private fun placeDataBits(
        size: Int,
        codewords: IntArray,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        val totalBits = codewords.size * 8
        var bitIdx = 0
        var upward = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col -= 1
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    val idx = row * size + c
                    if (!isFunction[idx]) {
                        val dark = if (bitIdx < totalBits) {
                            ((codewords[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = dark
                        bitIdx += 1
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMask(
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
        mask: Int,
    ) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val idx = r * size + c
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> (r / 2 + c / 3) % 2 == 0
                    5 -> (r * c) % 2 + (r * c) % 3 == 0
                    6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
                    else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
                }
                if (invert) {
                    modules[idx] = !modules[idx]
                }
            }
        }
    }

    private fun drawFormatInfo(size: Int, modules: BooleanArray, mask: Int) {
        val data = mask and 0x07
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) {
            modules[i * size + 8] = ((bits ushr i) and 1) != 0
        }
        modules[7 * size + 8] = ((bits ushr 6) and 1) != 0
        modules[8 * size + 8] = ((bits ushr 7) and 1) != 0
        modules[8 * size + 7] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) {
            modules[8 * size + (14 - i)] = ((bits ushr i) and 1) != 0
        }

        for (i in 0..7) {
            modules[8 * size + (size - 1 - i)] = ((bits ushr i) and 1) != 0
        }
        for (i in 8..14) {
            modules[(size - 15 + i) * size + 8] = ((bits ushr i) and 1) != 0
        }
        modules[(size - 8) * size + 8] = true
    }

    private fun computePenaltyScore(size: Int, modules: BooleanArray): Int {
        var score = 0
        for (r in 0 until size) {
            var runColor = modules[r * size]
            var runLen = 1
            for (c in 1 until size) {
                val cur = modules[r * size + c]
                if (cur == runColor) {
                    runLen += 1
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else {
                    runColor = cur
                    runLen = 1
                }
            }
        }
        for (c in 0 until size) {
            var runColor = modules[c]
            var runLen = 1
            for (r in 1 until size) {
                val cur = modules[r * size + c]
                if (cur == runColor) {
                    runLen += 1
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else {
                    runColor = cur
                    runLen = 1
                }
            }
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val color = modules[r * size + c]
                if (color == modules[r * size + c + 1] &&
                    color == modules[(r + 1) * size + c] &&
                    color == modules[(r + 1) * size + c + 1]
                ) {
                    score += 3
                }
            }
        }
        return score
    }
}
