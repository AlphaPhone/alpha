package ai.alphacompute.nativeapp.inbox

import androidx.compose.ui.graphics.Color
import java.util.Locale

data class SenderAvatarTone(
    val id: String,
    val darkContainer: Color,
    val darkForeground: Color,
    val lightContainer: Color,
    val lightForeground: Color,
)

data class ResolvedSenderAvatar(
    val initials: String,
    val seedKey: String,
    val tone: SenderAvatarTone,
)

object InboxSenderAvatarPalette {
    val tones: List<SenderAvatarTone> = listOf(
        SenderAvatarTone(
            id = "slate-blue",
            darkContainer = Color(0xFF1A2538),
            darkForeground = Color(0xFF9AC0FF),
            lightContainer = Color(0xFFE6EEFA),
            lightForeground = Color(0xFF1E478A),
        ),
        SenderAvatarTone(
            id = "indigo",
            darkContainer = Color(0xFF211F3B),
            darkForeground = Color(0xFFB3B8FF),
            lightContainer = Color(0xFFECEBFF),
            lightForeground = Color(0xFF373493),
        ),
        SenderAvatarTone(
            id = "teal",
            darkContainer = Color(0xFF132A2E),
            darkForeground = Color(0xFF7FD5DF),
            lightContainer = Color(0xFFE2F3F5),
            lightForeground = Color(0xFF115E67),
        ),
        SenderAvatarTone(
            id = "sage",
            darkContainer = Color(0xFF172B21),
            darkForeground = Color(0xFF8CD7AE),
            lightContainer = Color(0xFFE5F4EC),
            lightForeground = Color(0xFF1A603B),
        ),
        SenderAvatarTone(
            id = "amber",
            darkContainer = Color(0xFF2F2516),
            darkForeground = Color(0xFFF2C47A),
            lightContainer = Color(0xFFFAF0DF),
            lightForeground = Color(0xFF835512),
        ),
        SenderAvatarTone(
            id = "terracotta",
            darkContainer = Color(0xFF321E1D),
            darkForeground = Color(0xFFF3A79C),
            lightContainer = Color(0xFFFAE8E6),
            lightForeground = Color(0xFF8D3228),
        ),
        SenderAvatarTone(
            id = "plum",
            darkContainer = Color(0xFF2B1D31),
            darkForeground = Color(0xFFDEA9F0),
            lightContainer = Color(0xFFF4E8F8),
            lightForeground = Color(0xFF6B2A82),
        ),
        SenderAvatarTone(
            id = "graphite",
            darkContainer = Color(0xFF22252C),
            darkForeground = Color(0xFFD5D9E2),
            lightContainer = Color(0xFFECEEF2),
            lightForeground = Color(0xFF3B4252),
        ),
    )

    private val personalDomains = setOf(
        "gmail.com",
        "googlemail.com",
        "icloud.com",
        "me.com",
        "mac.com",
        "outlook.com",
        "hotmail.com",
        "live.com",
        "msn.com",
        "yahoo.com",
        "ymail.com",
        "aol.com",
        "proton.me",
        "protonmail.com",
        "pm.me",
        "fastmail.com",
        "hey.com",
        "zoho.com",
        "gmx.com",
        "mail.com",
    )

    private val multiPartPublicSuffixes = setOf(
        "co.uk",
        "org.uk",
        "ac.uk",
        "gov.uk",
        "com.au",
        "net.au",
        "org.au",
        "co.jp",
        "ne.jp",
        "or.jp",
        "co.nz",
        "com.br",
        "co.in",
        "co.kr",
        "com.sg",
        "com.mx",
        "co.za",
    )

    private val canonicalBrandDomainAliases = mapOf(
        "slackhq.com" to "slack.com",
        "slack-mail.com" to "slack.com",
        "dropboxmail.com" to "dropbox.com",
        "facebookmail.com" to "facebook.com",
        "makenotion.com" to "notion.so",
        "discordapp.com" to "discord.com",
    )

    private val brandToneByDomain = mapOf(
        "github.com" to "graphite",
        "google.com" to "slate-blue",
        "stripe.com" to "indigo",
        "linear.app" to "indigo",
        "figma.com" to "plum",
        "substack.com" to "amber",
        "amazon.com" to "amber",
        "slack.com" to "plum",
        "apple.com" to "graphite",
        "vercel.com" to "graphite",
        "shopify.com" to "sage",
        "airbnb.com" to "terracotta",
        "notion.so" to "graphite",
    )

    fun resolve(rawFrom: String, displayName: String): ResolvedSenderAvatar {
        val email = MailTextUtils.extractEmailAddress(rawFrom)?.lowercase(Locale.ROOT)
        val domain = email?.substringAfter('@')?.takeIf { it.isNotBlank() }
        val extractedRoot = domain?.let(::extractRootDomain)
        val rootDomain = extractedRoot?.let { root ->
            if (isPersonalDomain(root)) root else canonicalizeCorporateDomain(root)
        }
        val seedKey = when {
            rootDomain != null && !isPersonalDomain(rootDomain) -> rootDomain
            email != null -> email
            else -> displayName.trim().lowercase(Locale.ROOT).ifEmpty { "unknown" }
        }
        val brandToneId = rootDomain?.let { brandToneByDomain[it] }
        val tone = if (brandToneId != null) {
            tones.firstOrNull { it.id == brandToneId } ?: tones.first()
        } else {
            val hash = stableHash(seedKey)
            tones[Math.floorMod(hash, tones.size)]
        }
        return ResolvedSenderAvatar(
            initials = computeInitials(displayName),
            seedKey = seedKey,
            tone = tone,
        )
    }

    fun isPersonalDomain(rootDomain: String?): Boolean {
        val cleaned = rootDomain?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return cleaned.isNotEmpty() && cleaned in personalDomains
    }

    fun corporateBrandDomain(rawFrom: String): String? {
        val email = MailTextUtils.extractEmailAddress(rawFrom)?.lowercase(Locale.ROOT) ?: return null
        val domain = email.substringAfter('@', missingDelimiterValue = "").trim().trimEnd('.')
        if (domain.isEmpty() || !domain.contains('.') || domain.startsWith('.') || domain.contains("..")) return null
        val tld = domain.substringAfterLast('.')
        if (tld.isEmpty() || tld.all { it.isDigit() }) return null
        if (MailRemoteImageParser.isBlockedHost(domain)) return null
        val root = extractRootDomain(domain)
        if (root.isEmpty() || root in multiPartPublicSuffixes || isPersonalDomain(root)) return null
        if (MailRemoteImageParser.isBlockedHost(root)) return null
        val canonical = canonicalizeCorporateDomain(root)
        if (isPersonalDomain(canonical) || MailRemoteImageParser.isBlockedHost(canonical)) return null
        return canonical
    }

    fun brandIconCandidateUrls(rawFrom: String): List<String> {
        val rootDomain = corporateBrandDomain(rawFrom) ?: return emptyList()
        return listOf(
            "https://$rootDomain/apple-touch-icon.png",
            "https://$rootDomain/favicon.png",
            "https://$rootDomain/favicon.ico",
        ).filter { MailRemoteImageParser.isSafeHttpsImageUrl(it) }
    }

    fun computeInitials(displayName: String): String {
        val cleaned = displayName.trim().trim('"', '\'')
        if (cleaned.isEmpty()) return "?"
        val primary = if (cleaned.contains('@')) cleaned.substringBefore('@') else cleaned
        val words = primary.split(Regex("""[\s._-]+"""))
            .map { token -> token.filter { it.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
        if (words.isEmpty()) return cleaned.take(1).uppercase(Locale.ROOT)
        if (words.size == 1) {
            return words.first().take(1).uppercase(Locale.ROOT)
        }
        return (words.first().take(1) + words.last().take(1)).uppercase(Locale.ROOT)
    }

    internal fun extractRootDomain(domain: String): String {
        val parts = domain.trim('.').lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        if (lastTwo in multiPartPublicSuffixes && parts.size >= 3) {
            return "${parts[parts.size - 3]}.$lastTwo"
        }
        return lastTwo
    }

    private fun canonicalizeCorporateDomain(rootDomain: String): String =
        canonicalBrandDomainAliases[rootDomain] ?: rootDomain

    private fun stableHash(input: String): Int {
        var h = 0x811C9DC5.toInt()
        for (ch in input) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return h
    }
}
