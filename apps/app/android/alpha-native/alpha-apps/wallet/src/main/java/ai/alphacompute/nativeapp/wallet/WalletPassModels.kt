package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.PublicWebLink
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class PassKind(
    val wireName: String,
    val label: String,
    val filterLabel: String,
) {
    BOARDING_PASS("BoardingPass", "Boarding pass", "Boarding"),
    EVENT_TICKET("EventTicket", "Event ticket", "Tickets"),
    LOYALTY_CARD("LoyaltyCard", "Loyalty card", "Loyalty"),
    MEMBERSHIP_CARD("MembershipCard", "Membership card", "Memberships"),
    TRANSIT_PASS("TransitPass", "Transit pass", "Transit"),
    BANK_LINK("BankLink", "Bank quick-link", "Banks"),
    ;

    companion object {
        val manualKinds: List<PassKind> = listOf(
            LOYALTY_CARD,
            BOARDING_PASS,
            EVENT_TICKET,
            MEMBERSHIP_CARD,
            TRANSIT_PASS,
        )

        fun fromWire(raw: String?): PassKind? {
            val clean = raw?.trim() ?: return null
            return entries.firstOrNull { it.wireName.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

enum class PassBarcodeFormat(
    val wireName: String,
    val label: String,
) {
    NONE("NoBarcode", "None"),
    QR("Qr", "QR"),
    CODE128("Code128", "Code 128"),
    PDF417("Pdf417", "PDF417"),
    AZTEC("Aztec", "Aztec"),
    ;

    companion object {
        val selectableFormats: List<PassBarcodeFormat> = listOf(
            QR,
            CODE128,
            PDF417,
            AZTEC,
            NONE,
        )

        fun fromWire(raw: String?): PassBarcodeFormat? {
            val clean = raw?.trim() ?: return null
            return entries.firstOrNull { it.wireName.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true) }
        }

        fun fromPkpassFormat(raw: String?): PassBarcodeFormat = when (raw?.trim()) {
            "PKBarcodeFormatQR" -> QR
            "PKBarcodeFormatPDF417" -> PDF417
            "PKBarcodeFormatAztec" -> AZTEC
            "PKBarcodeFormatCode128" -> CODE128
            else -> NONE
        }
    }
}

enum class AddPassMode(val label: String) {
    IMPORT("Import .pkpass"),
    MANUAL("Add card"),
    BANK("Bank link"),
}

data class PassField(
    val key: String,
    val label: String,
    val value: String,
)

data class WalletPassRecord(
    val id: String,
    val kind: PassKind,
    val title: String,
    val organization: String = "",
    val subtitle: String = "",
    val serialNumber: String = "",
    val barcodeFormat: PassBarcodeFormat = PassBarcodeFormat.NONE,
    val barcodeValue: String = "",
    val altText: String = "",
    val bankUrl: String = "",
    val backgroundColor: String = "",
    val foregroundColor: String = "",
    val labelColor: String = "",
    val headerFields: List<PassField> = emptyList(),
    val primaryFields: List<PassField> = emptyList(),
    val secondaryFields: List<PassField> = emptyList(),
    val auxiliaryFields: List<PassField> = emptyList(),
    val backFields: List<PassField> = emptyList(),
    val notes: String = "",
    val relevantDate: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val addedAtMs: Long = 0L,
) {
    val hasBarcode: Boolean
        get() = kind != PassKind.BANK_LINK && barcodeFormat != PassBarcodeFormat.NONE && barcodeValue.isNotBlank()

    val faceFields: List<PassField>
        get() = headerFields + primaryFields + secondaryFields + auxiliaryFields

    val quickFields: List<PassField>
        get() = (primaryFields + secondaryFields + headerFields + auxiliaryFields).take(3)

    val allFields: List<PassField>
        get() = faceFields + backFields
}

data class ManualPassDraft(
    val kind: PassKind = PassKind.LOYALTY_CARD,
    val title: String = "",
    val organization: String = "",
    val subtitle: String = "",
    val barcodeFormat: PassBarcodeFormat = PassBarcodeFormat.QR,
    val barcodeValue: String = "",
    val detailLabel: String = "",
    val detailValue: String = "",
    val notes: String = "",
)

internal class PassPicker {
    private var owner: ResidentSession? = null
    private var visit = 0L

    fun begin(owner: ResidentSession, visit: Long): Boolean {
        if (this.owner != null) return false
        this.owner = owner
        this.visit = visit
        return true
    }

    fun take(current: ResidentSession?, visit: Long?): Long? {
        val allowed = owner != null && owner === current && this.visit == visit
        cancel()
        return visit.takeIf { allowed }
    }

    fun cancel() {
        owner = null
    }
}

data class PassEditor(
    val manual: ManualPassDraft = ManualPassDraft(),
    val bankName: String = "",
    val bankUrl: String = "",
)

data class BankLinkPreset(
    val name: String,
    val host: String,
    val url: String,
    val accent: String,
)

val WALLET_BANK_PRESETS: List<BankLinkPreset> = listOf(
    BankLinkPreset("Chase", "secure.chase.com", "https://secure.chase.com", "#117aca"),
    BankLinkPreset("Bank of America", "secure.bankofamerica.com", "https://secure.bankofamerica.com", "#c41230"),
    BankLinkPreset("Citi", "online.citi.com", "https://online.citi.com", "#003b70"),
    BankLinkPreset("Capital One", "myaccounts.capitalone.com", "https://myaccounts.capitalone.com", "#004977"),
    BankLinkPreset("Wells Fargo", "connect.secure.wellsfargo.com", "https://connect.secure.wellsfargo.com", "#b31b1b"),
    BankLinkPreset("American Express", "global.americanexpress.com", "https://global.americanexpress.com", "#006fcf"),
    BankLinkPreset("Mercury", "app.mercury.com", "https://app.mercury.com", "#3b4252"),
    BankLinkPreset("Charles Schwab", "client.schwab.com", "https://client.schwab.com", "#0073b1"),
)

sealed interface BankUrlValidation {
    data class Valid(val url: String, val host: String) : BankUrlValidation
    data class Invalid(val reason: String) : BankUrlValidation
}

data class ResolvedBankPortalTarget(
    val url: String,
    val host: String,
    val preferredBrowserPackage: String,
)

object WalletBankLinkRouting {
    const val ALPHA_BROWSER_PACKAGE = "ai.alphacompute.native.browser"

    fun resolve(rawUrl: String): ResolvedBankPortalTarget? {
        val validated = WalletPassSecurity.validateBankLinkUrl(rawUrl) as? BankUrlValidation.Valid ?: return null
        return ResolvedBankPortalTarget(
            url = validated.url,
            host = validated.host,
            preferredBrowserPackage = ALPHA_BROWSER_PACKAGE,
        )
    }
}

sealed interface PassSaveResult {
    data class Saved(val pass: WalletPassRecord) : PassSaveResult
    data class Rejected(val message: String, val isPanRejection: Boolean = false) : PassSaveResult
}

/** At most [max] characters, ending in neither a space nor half an emoji: the form a saved pass reads back in. */
internal fun String.shortened(max: Int): String = take(max).dropLastWhile { it.isHighSurrogate() }.trimEnd()

object WalletPassSecurity {
    const val MAX_TITLE_LENGTH = 120
    const val MAX_ORG_LENGTH = 100
    const val MAX_SUBTITLE_LENGTH = 140
    const val MAX_BARCODE_LENGTH = 2048
    const val MAX_NOTES_LENGTH = 512
    const val MAX_PASSES = 128
    const val PAN_REJECTED_MESSAGE =
        "Payment card numbers cannot be stored in Alpha Wallet. Use a bank quick-link or your banking app instead."

    private val GENERATED_ID = Regex("""(?:pass|pkpass|bank)-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""")
    private val IIN_REGEX = Regex(
        "^(?:4\\d{12}(?:\\d{3})?(?:\\d{3})?|5[1-5]\\d{14}|2(?:22[1-9]|2[3-9]\\d|[3-6]\\d\\d|7[01]\\d|720)\\d{12}|3[47]\\d{13}|6(?:011|5\\d\\d|4[4-9]\\d)\\d{12}|35(?:2[89]|[3-8]\\d)\\d{12}|3(?:0[0-5]|[68]\\d)\\d{11}|62\\d{14,17})$",
    )
    private val CARD_SECRET_LABEL_REGEX = Regex(
        "\\b(?:cvv2?|cvc2?|cid|security\\s*code|card\\s*number|pan)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val INLINE_SECRET = Regex(
        """\b(?:cvv2?|cvc2?|cid|security\s*code)\b[\s:=.#\-]*\d{3,4}\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DIGITS_ONLY_3_4 = Regex("""^\d{3,4}$""")
    private val HEX_COLOR_REGEX = Regex("^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
    private val RGB_COLOR_REGEX = Regex(
        "^rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})(?:\\s*,\\s*(?:0|1|0?\\.\\d+))?\\s*\\)$",
        RegexOption.IGNORE_CASE,
    )

    fun luhnValid(digits: String): Boolean {
        if (digits.length !in 13..19 || !digits.all { it in '0'..'9' }) return false
        var sum = 0
        var doubleNext = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (doubleNext) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }

    private fun normalizeDigits(text: String): String = buildString(text.length) {
        for (ch in text) {
            when {
                ch.isDigit() -> append(ch.digitToInt())
                ch.isWhitespace() -> append(' ')
                ch.category == CharCategory.DASH_PUNCTUATION -> append('-')
                ch.category != CharCategory.FORMAT -> append(ch)
            }
        }
    }

    fun looksLikePaymentCardPan(text: String): Boolean {
        if (text.length < 13) return false
        val clean = normalizeDigits(text)
        val digits = StringBuilder(19)
        for (start in clean.indices) {
            if (clean[start] !in '2'..'6' || (start > 0 && clean[start - 1].isDigit())) continue
            digits.clear()
            for (cursor in start until clean.length) {
                val ch = clean[cursor]
                if (ch == ' ' || ch == '-' || ch == '.') continue
                if (!ch.isDigit()) break
                digits.append(ch)
                if (digits.length >= 13 && clean.getOrNull(cursor + 1)?.isDigit() != true &&
                    IIN_REGEX.matches(digits) && luhnValid(digits.toString())
                ) return true
                if (digits.length == 19) break
            }
        }
        return false
    }

    private fun containsSecret(value: String): Boolean =
        looksLikePaymentCardPan(value) || INLINE_SECRET.containsMatchIn(normalizeDigits(value))

    fun containsPaymentCardData(texts: List<String>, fields: List<PassField> = emptyList()): Boolean {
        if (texts.any(::containsSecret)) return true
        for (field in fields) {
            if (containsSecret(field.key) || containsSecret(field.value) || containsSecret(field.label)) return true
            val labelText = "${field.key} ${field.label}"
            if (CARD_SECRET_LABEL_REGEX.containsMatchIn(labelText) &&
                DIGITS_ONLY_3_4.matches(normalizeDigits(field.value.trim()))
            ) return true
        }
        return false
    }

    fun containsPaymentCardData(record: WalletPassRecord): Boolean = containsPaymentCardData(
        texts = listOf(
            record.id.takeUnless { GENERATED_ID.matches(it) }.orEmpty(),
            record.relevantDate,
            record.title,
            record.organization,
            record.subtitle,
            record.serialNumber,
            record.barcodeValue,
            record.altText,
            record.bankUrl,
            record.notes,
        ),
        fields = record.allFields,
    )

    fun validateBankLinkUrl(raw: String): BankUrlValidation {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 512) {
            return BankUrlValidation.Invalid("Enter an HTTPS bank URL.")
        }
        val candidate = if ("://" in trimmed) trimmed else "https://$trimmed"
        val link = PublicWebLink.parse(candidate)
            ?: return BankUrlValidation.Invalid("Enter a public HTTPS bank URL without credentials.")
        val uri = URI(link.url)
        if (link.url.length > 512 || uri.host.endsWith(".") || uri.rawAuthority.contains('%') ||
            listOfNotNull(uri.path, uri.query, uri.fragment).any { value ->
                value.any { it.isISOControl() || it.category == CharCategory.FORMAT } || containsSecret(value)
            }
        ) {
            return BankUrlValidation.Invalid("Use the bank’s HTTPS portal address without private details.")
        }
        return BankUrlValidation.Valid(url = link.url, host = link.host)
    }

    fun sanitizeColor(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (HEX_COLOR_REGEX.matches(trimmed)) return trimmed
        val rgb = RGB_COLOR_REGEX.matchEntire(trimmed) ?: return ""
        val r = rgb.groupValues[1].toIntOrNull() ?: return ""
        val g = rgb.groupValues[2].toIntOrNull() ?: return ""
        val b = rgb.groupValues[3].toIntOrNull() ?: return ""
        if (r !in 0..255 || g !in 0..255 || b !in 0..255) return ""
        return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
    }

    fun parseColorArgb(colorSpec: String): Int? {
        val sanitized = sanitizeColor(colorSpec)
        if (sanitized.isEmpty() || !sanitized.startsWith("#")) return null
        val hex = sanitized.substring(1)
        return when (hex.length) {
            3 -> {
                val r = hex.substring(0, 1).repeat(2).toIntOrNull(16) ?: return null
                val g = hex.substring(1, 2).repeat(2).toIntOrNull(16) ?: return null
                val b = hex.substring(2, 3).repeat(2).toIntOrNull(16) ?: return null
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            6 -> {
                val rgb = hex.toIntOrNull(16) ?: return null
                (0xFF shl 24) or rgb
            }
            8 -> hex.toLongOrNull(16)?.toInt()
            else -> null
        }
    }
}

internal sealed interface SimpleJsonValue {
    data class Obj(val map: Map<String, SimpleJsonValue>) : SimpleJsonValue
    data class Arr(val list: List<SimpleJsonValue>) : SimpleJsonValue
    data class Str(val value: String) : SimpleJsonValue
    data class Num(val raw: String) : SimpleJsonValue
    data class Bool(val value: Boolean) : SimpleJsonValue
    data object Null : SimpleJsonValue
}

internal object SimpleJsonParser {
    private const val MAX_JSON_CHARS = 2 * 1024 * 1024
    private const val MAX_DEPTH = 24

    fun parse(raw: String): SimpleJsonValue? {
        if (raw.length > MAX_JSON_CHARS) return null
        val reader = Cursor(raw)
        val value = reader.readValue(0) ?: return null
        reader.skipWhitespace()
        return if (reader.pos == raw.length) value else null
    }

    fun asString(value: SimpleJsonValue?): String = when (value) {
        is SimpleJsonValue.Str -> value.value.trim()
        is SimpleJsonValue.Num -> value.raw.trim()
        else -> ""
    }

    fun exactString(value: SimpleJsonValue?): String = (value as? SimpleJsonValue.Str)?.value ?: asString(value)

    fun asLong(value: SimpleJsonValue?): Long? = when (value) {
        is SimpleJsonValue.Num -> value.raw.toLongOrNull() ?: value.raw.toDoubleOrNull()?.toLong()
        is SimpleJsonValue.Str -> value.value.trim().toLongOrNull()
        else -> null
    }

    fun asBoolean(value: SimpleJsonValue?): Boolean = (value as? SimpleJsonValue.Bool)?.value == true

    fun asObject(value: SimpleJsonValue?): Map<String, SimpleJsonValue>? = (value as? SimpleJsonValue.Obj)?.map

    fun asArray(value: SimpleJsonValue?): List<SimpleJsonValue>? = (value as? SimpleJsonValue.Arr)?.list

    fun escape(raw: String): String {
        val sb = StringBuilder(raw.length + 8)
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    private class Cursor(private val text: String) {
        var pos: Int = 0

        fun skipWhitespace() {
            while (pos < text.length) {
                when (text[pos]) {
                    ' ', '\t', '\r', '\n' -> pos += 1
                    else -> return
                }
            }
        }

        fun readValue(depth: Int): SimpleJsonValue? {
            if (depth > MAX_DEPTH) return null
            skipWhitespace()
            if (pos >= text.length) return null
            return when (text[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()?.let(SimpleJsonValue::Str)
                't' -> readLiteral("true", SimpleJsonValue.Bool(true))
                'f' -> readLiteral("false", SimpleJsonValue.Bool(false))
                'n' -> readLiteral("null", SimpleJsonValue.Null)
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(depth: Int): SimpleJsonValue.Obj? {
            pos += 1
            skipWhitespace()
            val map = LinkedHashMap<String, SimpleJsonValue>()
            if (pos < text.length && text[pos] == '}') {
                pos += 1
                return SimpleJsonValue.Obj(map)
            }
            while (pos < text.length) {
                skipWhitespace()
                if (pos >= text.length || text[pos] != '"') return null
                val key = readString() ?: return null
                skipWhitespace()
                if (pos >= text.length || text[pos] != ':') return null
                pos += 1
                val value = readValue(depth) ?: return null
                if (map.put(key, value) != null) return null
                skipWhitespace()
                if (pos >= text.length) return null
                when (text[pos]) {
                    ',' -> pos += 1
                    '}' -> {
                        pos += 1
                        return SimpleJsonValue.Obj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readArray(depth: Int): SimpleJsonValue.Arr? {
            pos += 1
            skipWhitespace()
            val list = ArrayList<SimpleJsonValue>()
            if (pos < text.length && text[pos] == ']') {
                pos += 1
                return SimpleJsonValue.Arr(list)
            }
            while (pos < text.length) {
                val value = readValue(depth) ?: return null
                list.add(value)
                skipWhitespace()
                if (pos >= text.length) return null
                when (text[pos]) {
                    ',' -> pos += 1
                    ']' -> {
                        pos += 1
                        return SimpleJsonValue.Arr(list)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readString(): String? {
            if (pos >= text.length || text[pos] != '"') return null
            pos += 1
            val sb = StringBuilder()
            while (pos < text.length) {
                val ch = text[pos++]
                when (ch) {
                    '"' -> return sb.toString().takeIf { value ->
                        value.indices.all { i ->
                            when {
                                value[i].isHighSurrogate() -> value.getOrNull(i + 1)?.isLowSurrogate() == true
                                value[i].isLowSurrogate() -> value.getOrNull(i - 1)?.isHighSurrogate() == true
                                else -> true
                            }
                        }
                    }
                    '\\' -> {
                        if (pos >= text.length) return null
                        when (val esc = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) return null
                                val code = text.substring(pos, pos + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) return null
                        sb.append(ch)
                    }
                }
            }
            return null
        }

        private fun readLiteral(expected: String, result: SimpleJsonValue): SimpleJsonValue? {
            if (!text.startsWith(expected, pos)) return null
            pos += expected.length
            return result
        }

        private fun readNumber(): SimpleJsonValue.Num? {
            val start = pos
            if (text[pos] == '-') pos += 1
            if (pos >= text.length || text[pos] !in '0'..'9') return null
            if (text[pos] == '0') {
                pos += 1
            } else {
                while (pos < text.length && text[pos] in '0'..'9') pos += 1
            }
            if (pos < text.length && text[pos] == '.') {
                pos += 1
                if (pos >= text.length || text[pos] !in '0'..'9') return null
                while (pos < text.length && text[pos] in '0'..'9') pos += 1
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                pos += 1
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos += 1
                if (pos >= text.length || text[pos] !in '0'..'9') return null
                while (pos < text.length && text[pos] in '0'..'9') pos += 1
            }
            return SimpleJsonValue.Num(text.substring(start, pos))
        }
    }
}

object WalletPassJsonCodec {
    fun encodePasses(passes: List<WalletPassRecord>): String {
        val sb = StringBuilder(256 + passes.size * 256)
        sb.append('[')
        require(passes.size <= WalletPassSecurity.MAX_PASSES)
        passes.forEachIndexed { idx, pass ->
            if (idx > 0) sb.append(',')
            appendPass(sb, pass)
        }
        sb.append(']')
        return sb.toString()
    }

    fun decodePasses(raw: String): List<WalletPassRecord>? {
        val parsed = SimpleJsonParser.parse(raw) ?: return null
        val array = SimpleJsonParser.asArray(parsed) ?: return null
        if (array.size > WalletPassSecurity.MAX_PASSES) return null
        val seen = HashSet<String>()
        val out = ArrayList<WalletPassRecord>()
        for (item in array) {
            val record = decodePass(item) ?: return null
            if (!seen.add(record.id)) return null
            out.add(record)
        }
        return out
    }

    private fun appendPass(sb: StringBuilder, pass: WalletPassRecord) {
        sb.append('{')
        appendStringField(sb, "id", pass.id, first = true)
        appendStringField(sb, "kind", pass.kind.wireName)
        appendStringField(sb, "title", pass.title)
        appendStringField(sb, "organization", pass.organization)
        appendStringField(sb, "subtitle", pass.subtitle)
        appendStringField(sb, "serialNumber", pass.serialNumber)
        appendStringField(sb, "barcodeFormat", pass.barcodeFormat.wireName)
        appendStringField(sb, "barcodeValue", pass.barcodeValue)
        appendStringField(sb, "altText", pass.altText)
        appendStringField(sb, "bankUrl", pass.bankUrl)
        appendStringField(sb, "backgroundColor", pass.backgroundColor)
        appendStringField(sb, "foregroundColor", pass.foregroundColor)
        appendStringField(sb, "labelColor", pass.labelColor)
        appendFieldsArray(sb, "headerFields", pass.headerFields)
        appendFieldsArray(sb, "primaryFields", pass.primaryFields)
        appendFieldsArray(sb, "secondaryFields", pass.secondaryFields)
        appendFieldsArray(sb, "auxiliaryFields", pass.auxiliaryFields)
        appendFieldsArray(sb, "backFields", pass.backFields)
        appendStringField(sb, "notes", pass.notes)
        appendStringField(sb, "relevantDate", pass.relevantDate)
        sb.append(",\"pinned\":").append(pass.pinned)
        sb.append(",\"archived\":").append(pass.archived)
        sb.append(",\"addedAt\":").append(pass.addedAtMs)
        sb.append('}')
    }

    private fun appendStringField(sb: StringBuilder, key: String, value: String, first: Boolean = false) {
        if (!first) sb.append(',')
        sb.append('"').append(key).append("\":\"").append(SimpleJsonParser.escape(value)).append('"')
    }

    private fun appendFieldsArray(sb: StringBuilder, key: String, fields: List<PassField>) {
        sb.append(",\"").append(key).append("\":[")
        fields.take(16).forEachIndexed { idx, field ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            appendStringField(sb, "key", field.key, first = true)
            appendStringField(sb, "label", field.label)
            appendStringField(sb, "value", field.value)
            sb.append('}')
        }
        sb.append(']')
    }

    private fun decodePass(raw: SimpleJsonValue): WalletPassRecord? {
        val obj = SimpleJsonParser.asObject(raw) ?: return null
        val id = SimpleJsonParser.asString(obj["id"])
        val kind = PassKind.fromWire(SimpleJsonParser.asString(obj["kind"])) ?: return null
        val title = SimpleJsonParser.asString(obj["title"]).take(WalletPassSecurity.MAX_TITLE_LENGTH)
        if (id.isEmpty() || title.isEmpty()) return null

        if (kind == PassKind.BANK_LINK && (SimpleJsonParser.exactString(obj["barcodeValue"]).isNotEmpty() ||
                PassBarcodeFormat.fromWire(SimpleJsonParser.asString(obj["barcodeFormat"]))?.let {
                    it != PassBarcodeFormat.NONE
                } == true)
        ) return null
        val archived = SimpleJsonParser.asBoolean(obj["archived"])
        val pinned = if (archived) false else SimpleJsonParser.asBoolean(obj["pinned"])
        val rawBankUrl = if (kind == PassKind.BANK_LINK) SimpleJsonParser.asString(obj["bankUrl"]) else ""
        val validBankUrl = if (kind == PassKind.BANK_LINK) {
            when (val check = WalletPassSecurity.validateBankLinkUrl(rawBankUrl)) {
                is BankUrlValidation.Valid -> check.url
                is BankUrlValidation.Invalid -> return null
            }
        } else {
            ""
        }

        val rawFormat = PassBarcodeFormat.fromWire(SimpleJsonParser.asString(obj["barcodeFormat"])) ?: PassBarcodeFormat.NONE
        val barcodeValue = if (kind == PassKind.BANK_LINK) {
            ""
        } else {
            SimpleJsonParser.exactString(obj["barcodeValue"]).takeIf {
                it.length <= WalletPassSecurity.MAX_BARCODE_LENGTH
            } ?: return null
        }
        val barcodeFormat = if (kind == PassKind.BANK_LINK || barcodeValue.isEmpty()) {
            PassBarcodeFormat.NONE
        } else {
            rawFormat
        }

        val record = WalletPassRecord(
            id = id,
            kind = kind,
            title = title,
            organization = SimpleJsonParser.asString(obj["organization"]).take(WalletPassSecurity.MAX_ORG_LENGTH),
            subtitle = SimpleJsonParser.asString(obj["subtitle"]).take(WalletPassSecurity.MAX_SUBTITLE_LENGTH),
            serialNumber = SimpleJsonParser.asString(obj["serialNumber"]).take(80),
            barcodeFormat = barcodeFormat,
            barcodeValue = barcodeValue,
            altText = SimpleJsonParser.asString(obj["altText"]).take(120),
            bankUrl = validBankUrl,
            backgroundColor = WalletPassSecurity.sanitizeColor(SimpleJsonParser.asString(obj["backgroundColor"])),
            foregroundColor = WalletPassSecurity.sanitizeColor(SimpleJsonParser.asString(obj["foregroundColor"])),
            labelColor = WalletPassSecurity.sanitizeColor(SimpleJsonParser.asString(obj["labelColor"])),
            headerFields = decodeFields(obj["headerFields"]),
            primaryFields = decodeFields(obj["primaryFields"]),
            secondaryFields = decodeFields(obj["secondaryFields"]),
            auxiliaryFields = decodeFields(obj["auxiliaryFields"]),
            backFields = decodeFields(obj["backFields"]),
            notes = SimpleJsonParser.asString(obj["notes"]).take(WalletPassSecurity.MAX_NOTES_LENGTH),
            relevantDate = SimpleJsonParser.asString(obj["relevantDate"]).take(64),
            pinned = pinned,
            archived = archived,
            addedAtMs = SimpleJsonParser.asLong(obj["addedAt"]) ?: 0L,
        )
        return if (WalletPassSecurity.containsPaymentCardData(record)) null else record
    }

    internal fun decodeFields(raw: SimpleJsonValue?): List<PassField> {
        val arr = SimpleJsonParser.asArray(raw) ?: return emptyList()
        val out = ArrayList<PassField>()
        for (item in arr.take(16)) {
            val obj = SimpleJsonParser.asObject(item) ?: continue
            val value = SimpleJsonParser.asString(obj["value"])
            if (value.isEmpty()) continue
            val key = SimpleJsonParser.asString(obj["key"]).ifEmpty { "f${out.size}" }
            val label = SimpleJsonParser.asString(obj["label"])
            out.add(PassField(key = key, label = label, value = value))
        }
        return out
    }
}

interface WalletPassRepository {
    suspend fun load(): List<WalletPassRecord>
    suspend fun save(passes: List<WalletPassRecord>)
}

class InMemoryWalletPassRepository(
    initial: List<WalletPassRecord> = emptyList(),
) : WalletPassRepository {
    private var stored: List<WalletPassRecord> = initial

    override suspend fun load(): List<WalletPassRecord> = stored

    override suspend fun save(passes: List<WalletPassRecord>) {
        stored = passes
    }
}

class PassStoreLimitException(message: String) : IOException(message)

class PassStoreUnreadableException(message: String, cause: Throwable? = null) : IOException(message, cause)

class PassStoreChangedException : IOException("Saved passes changed elsewhere.")

class FileWalletPassRepository(
    private val file: File,
    private val maxStoreFileBytes: Int = MAX_STORE_FILE_BYTES,
    private val ownerCurrent: () -> Boolean = { true },
) : WalletPassRepository {
    private var observed: List<WalletPassRecord> = emptyList()

    private fun readPasses(): List<WalletPassRecord> {
        if (!file.exists()) return emptyList()
        if (!file.isFile || file.length() > maxStoreFileBytes) {
            throw PassStoreUnreadableException("Saved passes file is not readable.")
        }
        val raw = try {
            file.readBytes().decodeToString(throwOnInvalidSequence = true)
        } catch (e: IOException) {
            throw PassStoreUnreadableException("Saved passes file could not be read.", e)
        }
        return WalletPassJsonCodec.decodePasses(raw)
            ?: throw PassStoreUnreadableException("Saved passes file is corrupt.")
    }

    override suspend fun load(): List<WalletPassRecord> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            check(ownerCurrent())
            readPasses().also { observed = it }
        }
    }

    override suspend fun save(passes: List<WalletPassRecord>) = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            check(ownerCurrent())
            if (readPasses() != observed) throw PassStoreChangedException()
            val encoded = WalletPassJsonCodec.encodePasses(passes)
            val bytes = encoded.encodeToByteArray(throwOnInvalidSequence = true)
            if (bytes.size > maxStoreFileBytes) {
                throw PassStoreLimitException(
                    "Saved passes exceed the 2 MB device storage limit. Remove an old pass and try again.",
                )
            }
            if (WalletPassJsonCodec.decodePasses(encoded) != passes) {
                throw PassStoreUnreadableException("Invalid or incomplete pass data.")
            }
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            var moved = false
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(bytes)
                    out.flush()
                    out.fd.sync()
                }
                currentCoroutineContext().ensureActive()
                check(ownerCurrent())
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                observed = passes
                moved = true
            } finally {
                if (!moved && tmp.exists()) {
                    tmp.delete()
                }
            }
        }
    }

    companion object {
        private val ioMutex = Mutex()
        const val MAX_STORE_FILE_BYTES = 2 * 1024 * 1024

        internal fun forOwner(
            directory: File,
            owner: ResidentSession,
            session: StateFlow<ResidentSession?>,
        ) = FileWalletPassRepository(
            File(directory, "wallet_passes_v1_${owner.ownerScope}.json"),
            ownerCurrent = { session.value === owner },
        )
    }
}
