package ai.alphacompute.os.overlay.model

import java.util.Locale

/**
 * Enforces Alpha OS anti-slop UX and notification privacy invariants across native overlays:
 * - Zero suggestion chips anywhere in the Ask Alpha composer.
 * - Zero canned filler acknowledgements ("On it.", "One sec.", etc.).
 * - Zero raw 2FA/OTP codes exposed in redacted notification digest summaries.
 */
object AntiSlopPolicy {
    /** Architectural invariant: Ask Alpha renders zero suggestion chips. */
    const val SUGGESTION_CHIPS_ALLOWED: Boolean = false

    /** Architectural invariant: no error/status clutter rendered beside or below the composer. */
    const val COMPOSER_STATUS_CLUTTER_ALLOWED: Boolean = false

    /** Canonical privacy badge text shown for fail-closed redacted 2FA/OTP notifications. */
    const val REDACTED_OTP_BADGE: String = "Redacted · Local only"

    /** Explicit notice confirming redacted 2FA codes never leave the device. */
    const val REDACTED_OTP_SUMMARY: String =
        "2FA verification code hidden - never sent to cloud or summarized."

    /** Canned assistant filler prefixes prohibited by Alpha OS UX rules. */
    val BANNED_CANNED_ACKS: Set<String> = setOf(
        "on it",
        "one sec",
        "just a sec",
        "one moment",
        "sure thing",
        "working on it",
        "let me check",
        "got it",
        "hang tight",
        "hold on",
        "certainly",
        "of course",
    )

    private val OTP_DIGIT_PATTERN = Regex("""(?<!\d)\d{4,8}(?!\d)|\b\d{3}[-\s]\d{3}\b""")

    /** Returns true when [text] is (or opens with) a prohibited canned acknowledgement. */
    fun containsCannedAck(text: String): Boolean {
        val normalized = normalizeLeadingPhrase(text)
        if (normalized.isEmpty()) return false
        return BANNED_CANNED_ACKS.any { banned ->
            normalized == banned ||
                normalized.startsWith("$banned.") ||
                normalized.startsWith("$banned!") ||
                normalized.startsWith("$banned,") ||
                normalized.startsWith("$banned ")
        }
    }

    /**
     * Strips any leading canned acknowledgement phrase so upstream agent replies remain
     * crisp, direct, and free of boilerplate filler. A text that is nothing else is kept.
     */
    fun stripCannedAckPrefix(text: String): String {
        var remaining = text.trim()
        var stripped = true
        while (stripped && remaining.isNotEmpty()) {
            stripped = false
            val lower = remaining.lowercase(Locale.ROOT)
            for (banned in BANNED_CANNED_ACKS) {
                if (lower == banned) {
                    return text.trim()
                }
                if (lower.startsWith(banned)) {
                    val boundary = lower[banned.length]
                    if (boundary in charArrayOf('.', '!', ',', ':', ';', '-', '\u2014', '\u2013', ' ', '\t', '\n')) {
                        val after = remaining.drop(banned.length)
                        val trimmed = after.trimStart('.', '!', ',', ':', ';', ' ', '\n', '\t', '\u2014', '\u2013', '-')
                        if (boundary != ' ' || after.trimStart().startsWith("\u2014") || after.trimStart().startsWith("\u2013") || after.trimStart().startsWith("-")) {
                            remaining = trimmed
                            stripped = true
                            break
                        }
                    }
                }
            }
        }
        return remaining.ifEmpty { text.trim() }
    }

    /** Returns true if [text] contains an unredacted 4-8 digit OTP-like code sequence. */
    fun containsPotentialOtpCode(text: String): Boolean = OTP_DIGIT_PATTERN.containsMatchIn(text)

    private fun normalizeLeadingPhrase(text: String): String =
        text.trim()
            .replace(Regex("""\s+"""), " ")
            .lowercase(Locale.ROOT)
}
