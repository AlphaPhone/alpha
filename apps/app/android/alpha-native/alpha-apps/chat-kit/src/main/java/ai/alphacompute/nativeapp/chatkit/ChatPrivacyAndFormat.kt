package ai.alphacompute.nativeapp.chatkit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
    private val otpCodeRegex = Regex("\\b\\d{4,8}\\b")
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

    fun looksLikeVerificationMessage(body: String): Boolean {
        val lower = body.lowercase(Locale.ROOT)
        return otpCodeRegex.containsMatchIn(lower) && otpKeywords.any { lower.contains(it) }
    }

    fun looksLikeSensitiveThread(
        chatId: String,
        recentBodies: List<String>,
    ): Boolean {
        if (chatId == "user:777000") return true
        return recentBodies.takeLast(3).any { looksLikeVerificationMessage(it) }
    }

    fun redactCodes(text: String): String = otpCodeRegex.replace(text, "******")
}

object ChatClipboardHelper {
    fun copyText(context: Context, label: String, text: String): Boolean {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return false
        return runCatching {
            manager.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        }.getOrDefault(false)
    }
}
