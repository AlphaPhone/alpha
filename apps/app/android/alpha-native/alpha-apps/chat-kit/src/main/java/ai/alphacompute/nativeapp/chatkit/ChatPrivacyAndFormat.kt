package ai.alphacompute.nativeapp.chatkit

import ai.alphacompute.notifications.NotificationPrivacyFilter
import ai.alphacompute.notifications.NotificationPrivacyFilter.Sensitivity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object ChatTimeFormatter {
    private val clockFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dayFormatter = DateTimeFormatter.ofPattern("EEE", Locale.US)
    private val dateFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

    fun formatListTimestamp(
        epochMs: Long?,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (epochMs == null || epochMs <= 0L) return ""
        val deltaMs = nowEpochMs - epochMs
        if (deltaMs in 0L..59_999L) return "Now"
        val thenZoned = Instant.ofEpochMilli(epochMs).atZone(zoneId)
        val nowZoned = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
        return when {
            thenZoned.toLocalDate() == nowZoned.toLocalDate() -> clockFormatter.format(thenZoned)
            thenZoned.toLocalDate().plusDays(1) == nowZoned.toLocalDate() -> "Yesterday"
            deltaMs in 0L..(6L * 86_400_000L) -> dayFormatter.format(thenZoned)
            else -> dateFormatter.format(thenZoned)
        }
    }

    fun formatBubbleTime(
        epochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (epochMs <= 0L) return ""
        return clockFormatter.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))
    }

    fun formatDateGroup(
        epochMs: Long,
        nowEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (epochMs <= 0L) return "Today"
        val thenDate = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()
        val nowDate = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
        return when {
            thenDate == nowDate -> "Today"
            thenDate.plusDays(1) == nowDate -> "Yesterday"
            else -> dateFormatter.format(thenDate)
        }
    }
}

object OtpRedactionGuard {
    private val otpCodeRegex = Regex("""(?<!\p{Nd})(?:\p{Nd}{3}[-\p{Zs}]\p{Nd}{3}|\p{Nd}{4,8})(?!\p{Nd})""")
    private val ordinaryCode = Regex(
        """\b(?:promo|coupon|discount|tracking)\s+code\b(?:\s+is\b)?[\s:=#-]+${otpCodeRegex.pattern}\b""",
        RegexOption.IGNORE_CASE,
    )
    private val otpKeywords = listOf(
        "code",
        "verification",
        "verify",
        "otp",
        "passcode",
        "2fa",
        "one-time",
        "one time",
        "login code",
        "sign-in",
        "auth",
    )

    private fun protectedContent(text: String): Boolean = when (NotificationPrivacyFilter.classifyText(text)) {
        Sensitivity.OTP_CODE, Sensitivity.CREDENTIAL -> true
        else -> false
    }

    private fun hasNumericCodeHint(body: String): Boolean {
        val remaining = ordinaryCode.replace(body, " ")
        if (!otpCodeRegex.containsMatchIn(remaining)) return false
        val lower = remaining.lowercase(Locale.ROOT)
        return otpKeywords.any { lower.contains(it) }
    }

    fun containsCredential(text: String?): Boolean =
        !text.isNullOrBlank() && (protectedContent(text) || hasNumericCodeHint(text))

    fun looksLikeSensitiveThread(
        chatId: String,
        recentBodies: List<String>,
    ): Boolean {
        if (chatId == "user:777000") return true
        return recentBodies.any(::containsCredential)
    }

    fun redactCodes(text: String): String =
        if (protectedContent(text)) "******" else otpCodeRegex.replace(text, "******")
}

object ChatClipboardHelper {
    fun copyText(context: Context, label: String, text: String): Boolean {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return false
        return runCatching {
            val clip = ClipData.newPlainText(label, text)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            manager.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
    }
}
