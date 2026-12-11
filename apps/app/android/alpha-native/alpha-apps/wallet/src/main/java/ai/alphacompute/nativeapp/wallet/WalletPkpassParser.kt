package ai.alphacompute.nativeapp.wallet

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

sealed interface PkpassParseResult {
    data class Ok(val record: WalletPassRecord) : PkpassParseResult
    data class PanRejected(val message: String) : PkpassParseResult
    data class Invalid(val message: String) : PkpassParseResult
}

object WalletPkpassParser {
    const val MAX_ARCHIVE_BYTES = 2 * 1024 * 1024
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 2 * 1024 * 1024
    const val MAX_PASS_JSON_BYTES = 512 * 1024
    const val MAX_ENTRIES = 64

    fun readBoundedBytes(input: InputStream, maxBytes: Int = MAX_ARCHIVE_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun isSafeEntryPath(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("/") || name.contains("\\") || name.contains('\u0000')) {
            return false
        }
        val parts = name.split("/")
        return parts.none { it == ".." }
    }

    fun parse(bytes: ByteArray, id: String, addedAtMs: Long): PkpassParseResult {
        if (bytes.size < 22 || bytes.size > MAX_ARCHIVE_BYTES) {
            return PkpassParseResult.Invalid("Pass file must be a valid .pkpass archive under 2 MB.")
        }
        val passJsonBytes = when (val extracted = extractPassJson(bytes)) {
            is ExtractResult.Found -> extracted.bytes
            is ExtractResult.Failed -> return PkpassParseResult.Invalid(extracted.message)
        }

        val jsonText = passJsonBytes.toString(StandardCharsets.UTF_8)
        val parsed = SimpleJsonParser.parse(jsonText)
            ?: return PkpassParseResult.Invalid("pass.json is not valid JSON.")
        val root = SimpleJsonParser.asObject(parsed)
            ?: return PkpassParseResult.Invalid("pass.json must be a JSON object.")

        val (kind, section) = detectStyle(root)
        val headerFields = WalletPassJsonCodec.decodeFields(section?.get("headerFields"))
        val primaryFields = WalletPassJsonCodec.decodeFields(section?.get("primaryFields"))
        val secondaryFields = WalletPassJsonCodec.decodeFields(section?.get("secondaryFields"))
        val auxiliaryFields = WalletPassJsonCodec.decodeFields(section?.get("auxiliaryFields"))
        val backFields = WalletPassJsonCodec.decodeFields(section?.get("backFields"))

        val organization = SimpleJsonParser.asString(root["organizationName"])
        val description = SimpleJsonParser.asString(root["description"])
        val logoText = SimpleJsonParser.asString(root["logoText"])
        val serialNumber = SimpleJsonParser.asString(root["serialNumber"])
        val routeTitle = if (kind == PassKind.BOARDING_PASS && primaryFields.size >= 2) {
            "${primaryFields[0].value} to ${primaryFields[1].value}"
        } else {
            ""
        }
        val title = listOf(
            routeTitle,
            logoText,
            description,
            organization,
            primaryFields.firstOrNull()?.value.orEmpty(),
        ).firstOrNull { it.isNotBlank() } ?: "Imported pass"

        val subtitleParts = buildList {
            if (organization.isNotBlank() && organization != title) {
                add(organization)
            }
            val firstSecondary = secondaryFields.firstOrNull()
            if (firstSecondary != null) {
                val labelPrefix = if (firstSecondary.label.isNotBlank()) "${firstSecondary.label} " else ""
                add("$labelPrefix${firstSecondary.value}")
            }
        }
        val subtitle = subtitleParts.joinToString(" / ")
            .ifBlank { description.takeIf { it != title }.orEmpty() }
            .ifBlank { serialNumber }

        val firstBarcode = extractFirstBarcodeObject(root)
        val barcodeMessage = SimpleJsonParser.asString(firstBarcode?.get("message"))
        val barcodeFormat = if (barcodeMessage.isNotBlank()) {
            PassBarcodeFormat.fromPkpassFormat(SimpleJsonParser.asString(firstBarcode?.get("format")))
        } else {
            PassBarcodeFormat.NONE
        }
        val altText = SimpleJsonParser.asString(firstBarcode?.get("altText"))

        val record = WalletPassRecord(
            id = id,
            kind = kind,
            title = title.take(WalletPassSecurity.MAX_TITLE_LENGTH),
            organization = organization.take(WalletPassSecurity.MAX_ORG_LENGTH),
            subtitle = subtitle.take(WalletPassSecurity.MAX_SUBTITLE_LENGTH),
            serialNumber = serialNumber.take(80),
            barcodeFormat = barcodeFormat,
            barcodeValue = barcodeMessage.take(WalletPassSecurity.MAX_BARCODE_LENGTH),
            altText = altText.take(120),
            bankUrl = "",
            backgroundColor = WalletPassSecurity.sanitizeColor(SimpleJsonParser.asString(root["backgroundColor"])),
            foregroundColor = WalletPassSecurity.sanitizeColor(SimpleJsonParser.asString(root["foregroundColor"])),
            labelColor = WalletPassSecurity.sanitizeColor(SimpleJsonParser.asString(root["labelColor"])),
            headerFields = headerFields,
            primaryFields = primaryFields,
            secondaryFields = secondaryFields,
            auxiliaryFields = auxiliaryFields,
            backFields = backFields,
            notes = "",
            relevantDate = SimpleJsonParser.asString(root["relevantDate"]).take(64),
            pinned = false,
            archived = false,
            addedAtMs = addedAtMs,
        )

        if (WalletPassSecurity.containsPaymentCardData(record)) {
            return PkpassParseResult.PanRejected(WalletPassSecurity.PAN_REJECTED_MESSAGE)
        }
        return PkpassParseResult.Ok(record)
    }

    private sealed interface ExtractResult {
        data class Found(val bytes: ByteArray) : ExtractResult
        data class Failed(val message: String) : ExtractResult
    }

    private fun extractPassJson(bytes: ByteArray): ExtractResult {
        var passJson: ByteArray? = null
        var entryCount = 0
        var totalUncompressed = 0L
        val buffer = ByteArray(8192)
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entryCount += 1
                    if (entryCount > MAX_ENTRIES) {
                        return ExtractResult.Failed("Pass archive entry count exceeds the limit.")
                    }
                    val rawName = entry.name.orEmpty()
                    if (!isSafeEntryPath(rawName)) {
                        return ExtractResult.Failed("Pass archive contains an unsafe entry path.")
                    }
                    if (entry.isDirectory || rawName.endsWith("/")) {
                        zis.closeEntry()
                        continue
                    }
                    val isPassJson = rawName == "pass.json"
                    val capture = if (isPassJson) ByteArrayOutputStream() else null
                    var entryBytes = 0
                    while (true) {
                        val read = zis.read(buffer)
                        if (read < 0) break
                        entryBytes += read
                        totalUncompressed += read
                        if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            return ExtractResult.Failed("Pass archive exceeds the 2 MB uncompressed limit.")
                        }
                        if (isPassJson) {
                            if (entryBytes > MAX_PASS_JSON_BYTES) {
                                return ExtractResult.Failed("pass.json exceeds the size limit.")
                            }
                            capture?.write(buffer, 0, read)
                        }
                    }
                    if (isPassJson && capture != null) {
                        passJson = capture.toByteArray()
                    }
                    zis.closeEntry()
                }
            }
        } catch (_: Exception) {
            return ExtractResult.Failed("Not a valid .pkpass ZIP archive.")
        }
        if (entryCount == 0) {
            return ExtractResult.Failed("Not a valid .pkpass ZIP archive.")
        }
        val found = passJson ?: return ExtractResult.Failed("Archive is missing pass.json.")
        return ExtractResult.Found(found)
    }

    private fun detectStyle(root: Map<String, SimpleJsonValue>): Pair<PassKind, Map<String, SimpleJsonValue>?> {
        val boarding = SimpleJsonParser.asObject(root["boardingPass"])
        if (boarding != null) {
            val transitType = SimpleJsonParser.asString(boarding["transitType"])
            val isTransit = transitType == "PKTransitTypeTrain" ||
                transitType == "PKTransitTypeBus" ||
                transitType == "PKTransitTypeBoat"
            return (if (isTransit) PassKind.TRANSIT_PASS else PassKind.BOARDING_PASS) to boarding
        }
        val ticket = SimpleJsonParser.asObject(root["eventTicket"])
        if (ticket != null) return PassKind.EVENT_TICKET to ticket
        val storeCard = SimpleJsonParser.asObject(root["storeCard"])
        if (storeCard != null) return PassKind.LOYALTY_CARD to storeCard
        val coupon = SimpleJsonParser.asObject(root["coupon"])
        if (coupon != null) return PassKind.COUPON to coupon
        val generic = SimpleJsonParser.asObject(root["generic"])
        return PassKind.MEMBERSHIP_CARD to generic
    }

    private fun extractFirstBarcodeObject(root: Map<String, SimpleJsonValue>): Map<String, SimpleJsonValue>? {
        val barcodes = SimpleJsonParser.asArray(root["barcodes"])
        if (!barcodes.isNullOrEmpty()) {
            for (item in barcodes) {
                val obj = SimpleJsonParser.asObject(item) ?: continue
                if (SimpleJsonParser.asString(obj["message"]).isNotBlank()) return obj
            }
        }
        return SimpleJsonParser.asObject(root["barcode"])
    }
}
