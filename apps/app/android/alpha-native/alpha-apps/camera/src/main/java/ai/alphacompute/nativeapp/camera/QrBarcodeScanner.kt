package ai.alphacompute.nativeapp.camera

import android.graphics.ImageFormat
import android.net.Uri
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.core.net.toUri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.net.URI
import java.util.EnumMap
import java.util.Locale

enum class DetectedCodeKind(val wireId: String, val badgeLabel: String) {
    URL("url", "Link"),
    SIGNAL_LINK("signal", "Signal"),
    WIFI("wifi", "Wi-Fi"),
    PHONE("phone", "Phone"),
    EMAIL("email", "Email"),
    SMS("sms", "Message"),
    GEO("geo", "Location"),
    BARCODE("barcode", "Barcode"),
    TEXT("text", "QR Text"),
}

data class WifiQrConfig(
    val ssid: String,
    val password: String,
    val security: String,
    val hidden: Boolean,
)

data class DetectedCode(
    val rawValue: String,
    val format: String,
    val kind: DetectedCodeKind,
    val title: String,
    val subtitle: String,
    val primaryActionLabel: String,
    val wifi: WifiQrConfig? = null,
    val message: String? = null,
    val detectedAtMs: Long = 0L,
) {
    internal val uri: Uri
        get() = if (message == null) rawValue.toUri().normalizeScheme() else "smsto:$title".toUri()

    val isSignalPairing: Boolean
        get() = kind == DetectedCodeKind.SIGNAL_LINK && rawValue == "sgnl://linkdevice"

    val requiresOwner: Boolean
        get() = when (kind) {
            DetectedCodeKind.WIFI, DetectedCodeKind.SIGNAL_LINK, DetectedCodeKind.TEXT, DetectedCodeKind.BARCODE -> true
            else -> false
        }
}

data class RawDecodedCode(
    val text: String,
    val format: String,
)

object QrPayloadParser {
    private val ONE_DIMENSIONAL_FORMATS = setOf(
        "EAN_13",
        "EAN_8",
        "UPC_A",
        "UPC_E",
        "CODE_128",
        "CODE_39",
        "ITF",
        "CODABAR",
    )

    fun parse(
        rawValue: String,
        format: String = "QR_CODE",
        detectedAtMs: Long = System.currentTimeMillis(),
    ): DetectedCode? {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) return null
        val cleanFormat = format.trim().uppercase(Locale.ROOT).ifEmpty { "QR_CODE" }

        if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
            val wifi = parseWifiPayload(trimmed)
            if (wifi != null) {
                val secLabel = wifi.security.ifBlank { "Open" }
                return DetectedCode(
                    rawValue = trimmed,
                    format = cleanFormat,
                    kind = DetectedCodeKind.WIFI,
                    title = wifi.ssid,
                    subtitle = if (wifi.password.isNotEmpty()) "$secLabel network (password ready)" else "$secLabel network",
                    primaryActionLabel = "Wi-Fi Settings",
                    wifi = wifi,
                    detectedAtMs = detectedAtMs,
                )
            }
        }

        if (trimmed.startsWith("sgnl://", ignoreCase = true)) {
            val deviceLink = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
                .equals("sgnl://linkdevice", ignoreCase = true)
            return DetectedCode(
                rawValue = if (deviceLink) "sgnl://linkdevice" else trimmed,
                format = cleanFormat,
                kind = DetectedCodeKind.SIGNAL_LINK,
                title = if (deviceLink) "Link a Signal device" else "Signal link",
                subtitle = if (deviceLink) "Scan in Signal on your primary phone" else "Review in Signal",
                primaryActionLabel = if (deviceLink) "Got it" else "Open in Signal",
                detectedAtMs = detectedAtMs,
            )
        }

        val safeHttp = parseSafeHttpUri(trimmed)
        if (safeHttp != null) {
            val host = safeHttp.host.orEmpty()
            return DetectedCode(
                rawValue = trimmed,
                format = cleanFormat,
                kind = DetectedCodeKind.URL,
                title = host.ifBlank { "Web link" },
                subtitle = summarizeDisplay(trimmed),
                primaryActionLabel = "Open in Browser",
                detectedAtMs = detectedAtMs,
            )
        }

        if (trimmed.startsWith("tel:", ignoreCase = true)) {
            val number = trimmed.substring(4).trim()
            if (number.isNotEmpty()) {
                return DetectedCode(
                    rawValue = trimmed,
                    format = cleanFormat,
                    kind = DetectedCodeKind.PHONE,
                    title = number,
                    subtitle = "Phone number",
                    primaryActionLabel = "Call",
                    detectedAtMs = detectedAtMs,
                )
            }
        }

        if (trimmed.startsWith("mailto:", ignoreCase = true)) {
            val address = trimmed.substring(7).substringBefore('?').trim()
            if (address.isNotEmpty()) {
                return DetectedCode(
                    rawValue = trimmed,
                    format = cleanFormat,
                    kind = DetectedCodeKind.EMAIL,
                    title = address,
                    subtitle = "Email address",
                    primaryActionLabel = "Send Email",
                    detectedAtMs = detectedAtMs,
                )
            }
        }

        if (trimmed.startsWith("smsto:", ignoreCase = true) || trimmed.startsWith("sms:", ignoreCase = true)) {
            val body = trimmed.substringAfter(':').trim()
            val address = body.takeWhile { it != ':' && it != '?' }
            val recipient = address.trim()
            if (recipient.isNotEmpty()) {
                return DetectedCode(
                    rawValue = trimmed,
                    format = cleanFormat,
                    kind = DetectedCodeKind.SMS,
                    title = recipient,
                    subtitle = "Text message",
                    primaryActionLabel = "Message",
                    message = body.drop(address.length).takeIf { it.startsWith(':') }?.drop(1),
                    detectedAtMs = detectedAtMs,
                )
            }
        }

        if (trimmed.startsWith("geo:", ignoreCase = true)) {
            val coords = trimmed.substring(4).substringBefore('?').trim()
            if (coords.isNotEmpty()) {
                return DetectedCode(
                    rawValue = trimmed,
                    format = cleanFormat,
                    kind = DetectedCodeKind.GEO,
                    title = coords,
                    subtitle = "Map coordinates",
                    primaryActionLabel = "Open in Maps",
                    detectedAtMs = detectedAtMs,
                )
            }
        }

        if (cleanFormat in ONE_DIMENSIONAL_FORMATS) {
            return DetectedCode(
                rawValue = trimmed,
                format = cleanFormat,
                kind = DetectedCodeKind.BARCODE,
                title = trimmed,
                subtitle = cleanFormat.replace('_', ' '),
                primaryActionLabel = "Copy code",
                detectedAtMs = detectedAtMs,
            )
        }

        return DetectedCode(
            rawValue = trimmed,
            format = cleanFormat,
            kind = DetectedCodeKind.TEXT,
            title = summarizeDisplay(trimmed, 42),
            subtitle = if (trimmed.length > 42) "${trimmed.length} characters" else "QR code text",
            primaryActionLabel = "Copy text",
            detectedAtMs = detectedAtMs,
        )
    }

    fun parseWifiPayload(raw: String): WifiQrConfig? {
        if (!raw.startsWith("WIFI:", ignoreCase = true)) return null
        val content = raw.substring(5)
        val fields = LinkedHashMap<String, String>()
        var i = 0
        while (i < content.length) {
            if (content[i] == ';') {
                i++
                continue
            }
            val colonIdx = content.indexOf(':', startIndex = i)
            if (colonIdx <= i) break
            val key = content.substring(i, colonIdx).trim().uppercase(Locale.ROOT)
            val valueBuilder = StringBuilder()
            var cursor = colonIdx + 1
            while (cursor < content.length) {
                val ch = content[cursor]
                if (ch == '\\' && cursor + 1 < content.length) {
                    valueBuilder.append(content[cursor + 1])
                    cursor += 2
                } else if (ch == ';') {
                    cursor++
                    break
                } else {
                    valueBuilder.append(ch)
                    cursor++
                }
            }
            fields[key] = valueBuilder.toString()
            i = cursor
        }
        val ssid = fields["S"]?.trim().orEmpty()
        if (ssid.isEmpty()) return null
        val security = fields["T"]?.trim().orEmpty().ifEmpty { "nopass" }
        val password = fields["P"].orEmpty()
        val hidden = fields["H"]?.equals("true", ignoreCase = true) == true
        return WifiQrConfig(
            ssid = ssid,
            password = password,
            security = security,
            hidden = hidden,
        )
    }

    fun parseSafeHttpUri(raw: String): URI? {
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = parsed.host?.trim().orEmpty()
        if (host.isEmpty()) return null
        return parsed
    }

    private fun summarizeDisplay(raw: String, maxChars: Int = 56): String {
        val singleLine = raw.replace('\n', ' ').replace('\r', ' ').trim()
        return if (singleLine.length <= maxChars) singleLine else "${singleLine.take(maxChars - 3)}..."
    }
}

class QrBarcodeDecoder {
    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(
            BarcodeFormat.QR_CODE,
            BarcodeFormat.DATA_MATRIX,
            BarcodeFormat.AZTEC,
            BarcodeFormat.PDF_417,
            BarcodeFormat.EAN_13,
            BarcodeFormat.EAN_8,
            BarcodeFormat.UPC_A,
            BarcodeFormat.UPC_E,
            BarcodeFormat.CODE_128,
            BarcodeFormat.CODE_39,
            BarcodeFormat.ITF,
        )
        setHints(hints)
    }

    fun decodeLumaPlane(
        yBytes: ByteArray,
        width: Int,
        height: Int,
    ): RawDecodedCode? {
        if (width <= 0 || height <= 0 || yBytes.size < width * height) return null
        decodeDirect(yBytes, width, height)?.let { return it }
        val rotated = rotateLuma90(yBytes, width, height)
        return decodeDirect(rotated, height, width)
    }

    private fun decodeDirect(luma: ByteArray, width: Int, height: Int): RawDecodedCode? {
        val source = PlanarYUVLuminanceSource(
            luma,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        return try {
            val result = reader.decodeWithState(bitmap)
            val text = result.text?.trim().orEmpty()
            if (text.isEmpty()) {
                null
            } else {
                RawDecodedCode(text = text, format = result.barcodeFormat.name)
            }
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }

    private fun rotateLuma90(input: ByteArray, width: Int, height: Int): ByteArray {
        val output = ByteArray(width * height)
        var outIndex = 0
        for (x in 0 until width) {
            for (y in height - 1 downTo 0) {
                output[outIndex++] = input[y * width + x]
            }
        }
        return output
    }
}

class CameraQrAnalyzer(
    private val isEnabled: () -> Boolean,
    private val onCodeDetected: (DetectedCode) -> Unit,
    private val minIntervalMs: Long = 280L,
) : ImageAnalysis.Analyzer {
    private val decoder = QrBarcodeDecoder()
    private var lastAnalyzedAtMs = 0L

    override fun analyze(image: ImageProxy) {
        try {
            if (!isEnabled()) return
            val nowElapsed = SystemClock.elapsedRealtime()
            if (nowElapsed - lastAnalyzedAtMs < minIntervalMs) return
            lastAnalyzedAtMs = nowElapsed

            if (image.format != ImageFormat.YUV_420_888) return
            val plane = image.planes.firstOrNull() ?: return
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return

            val yBytes = extractCompactLuma(
                buffer = plane.buffer,
                width = width,
                height = height,
                rowStride = plane.rowStride,
                pixelStride = plane.pixelStride,
            )
            val raw = decoder.decodeLumaPlane(yBytes, width, height) ?: return
            val parsed = QrPayloadParser.parse(raw.text, raw.format) ?: return
            onCodeDetected(parsed)
        } finally {
            image.close()
        }
    }

    private fun extractCompactLuma(
        buffer: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): ByteArray {
        val out = ByteArray(width * height)
        val duplicate = buffer.duplicate()
        duplicate.rewind()
        if (pixelStride == 1 && rowStride == width) {
            duplicate.get(out, 0, out.size)
            return out
        }
        val rowBuffer = ByteArray(rowStride)
        var dstOffset = 0
        for (row in 0 until height) {
            val remaining = duplicate.remaining()
            if (remaining <= 0) break
            val bytesToRead = if (row == height - 1) {
                minOf(remaining, (width - 1) * pixelStride + 1)
            } else {
                minOf(remaining, rowStride)
            }
            duplicate.get(rowBuffer, 0, bytesToRead)
            if (pixelStride == 1) {
                System.arraycopy(rowBuffer, 0, out, dstOffset, minOf(width, bytesToRead))
            } else {
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    out[dstOffset + col] = if (srcIdx < bytesToRead) rowBuffer[srcIdx] else 0
                }
            }
            dstOffset += width
        }
        return out
    }
}
