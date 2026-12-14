package ai.alphacompute.nativeapp.common.ipc

import java.security.SecureRandom
import java.util.Base64

/** Where Alpha Cloud returns the owner after Google connect, shared by Settings and Inbox. */
object AlphaGoogleConnect {
    private const val RETURN_BASE = "https://cloud.alphaphone.dev/alphaphone/connect/return"
    private val random = SecureRandom()

    // spec/cloud/index.md, "Each return is on the environment's web origin, at the paths Alpha's App Links open, and a Google connection returns to Alpha's own connect return"
    fun newReturnUrl(): String {
        val nonce = ByteArray(32).also(random::nextBytes)
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(nonce)
        return "$RETURN_BASE?state=$state"
    }
}
