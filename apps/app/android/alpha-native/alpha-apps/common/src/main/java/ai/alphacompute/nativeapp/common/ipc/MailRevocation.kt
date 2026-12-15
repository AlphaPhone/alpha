// spec/app/account/google.md, "Story: Disconnect a Google account"
package ai.alphacompute.nativeapp.common.ipc

import java.security.MessageDigest
import java.util.Locale

class MailRevocation private constructor(val owner: String, private val retired: Set<String>) {
    fun matches(grant: String, linkedAt: String?, email: String): Boolean =
        link(owner, grant, linkedAt, email) in retired

    companion object {
        const val SETTINGS = "ai.alphacompute.os.settings"
        const val INBOX = "ai.alphacompute.native.inbox"
        const val AUTHORITY = "$INBOX.grants"
        const val METHOD = "forgetMail"
        const val RECEIPT = "forgotten"
        const val LIMIT = 128
        private val digest = Regex("[0-9a-f]{64}")

        fun link(owner: String, grant: String, linkedAt: String?, email: String): String {
            val time = linkedAt.orEmpty()
            val scope = "$owner:${grant.length}:$grant:${time.length}:$time:${email.trim()}"
            return MessageDigest.getInstance("SHA-256").digest(scope.toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it) }
        }

        fun read(input: String?): MailRevocation? {
            if (input == null || input.length > 64 + LIMIT * 65) return null
            val parts = input.split(':')
            if (parts.size !in 2..(LIMIT + 1) || !parts.all(digest::matches)) return null
            val ids = parts.drop(1).toSet()
            if (ids.size + 1 != parts.size) return null
            return MailRevocation(parts.first(), ids)
        }
    }
}
