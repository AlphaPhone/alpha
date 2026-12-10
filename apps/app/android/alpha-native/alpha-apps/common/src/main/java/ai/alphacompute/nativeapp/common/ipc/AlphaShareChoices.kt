package ai.alphacompute.nativeapp.common.ipc

import android.content.Context
import android.net.Uri
import android.os.Bundle

/** The owner's saved sharing choices, read from AlphaCore's signature-protected preferences provider. */
object AlphaShareChoices {
    private const val PREFERENCES_URI = "content://ai.alphacompute.alphaphone.preferences"
    private const val METHOD_SNAPSHOT = "snapshot"
    private const val RESULT_SNAPSHOT = "snapshot"
    private const val KEY_CHOICES = "alpha.preferences"
    private const val KEY_PREVIOUS_CHOICES = "alpha.browser.device.v1"
    private val SHARES = Regex(""""shares"\s*:\s*\[([^\]]*)]""")
    private val IMAGES = Regex(""""images"\s*:\s*(true|false)""")
    private val ASK_FIRST = Regex(""""askFirst"\s*:\s*(true|false)""")
    private val PREVIOUS_BROWSER_PAGE = Regex(""""agentBrowserPageEnabled"\s*:\s*(true|false)""")

    /** Whether the phone read that the owner turned on Load images in Settings; an unanswered read loads none. */
    fun readImagesAllowed(context: Context): Boolean {
        val snapshot = readSnapshot(context) ?: return false
        return imagesAllowed(snapshot.getString(KEY_CHOICES))
    }

    /** Decodes Load images as Settings does: a new phone loads them, an unreadable document loads none. */
    fun imagesAllowed(choices: String?): Boolean {
        if (choices == null) return true
        if (!choices.trimStart().startsWith("{")) return false
        return IMAGES.find(choices)?.groupValues?.get(1) == "true"
    }

    /** Whether the phone read that Ask before Alpha acts is enabled; an unanswered or unreadable read asks first. */
    fun readAskBeforeActing(context: Context): Boolean {
        val snapshot = readSnapshot(context) ?: return true
        return askBeforeActing(snapshot.getString(KEY_CHOICES))
    }

    /** Decodes Ask before Alpha acts as Core does: a new phone acts without asking, an unreadable document asks first. */
    fun askBeforeActing(choices: String?): Boolean {
        if (choices == null) return false
        val trimmed = choices.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return true
        return ASK_FIRST.find(trimmed)?.groupValues?.get(1) != "false"
    }

    /** Whether the phone read that the owner allows the open Browser page with a chat turn; an unanswered read allows nothing. */
    fun readBrowserPageAllowed(context: Context): Boolean {
        val snapshot = readSnapshot(context) ?: return false
        return browserPageAllowed(snapshot.getString(KEY_CHOICES), snapshot.getString(KEY_PREVIOUS_CHOICES))
    }

    /** Decodes the saved choices as the launcher does: a new phone allows the page, an unreadable document allows nothing. */
    fun browserPageAllowed(choices: String?, previousChoices: String?): Boolean {
        if (choices != null) {
            val shares = SHARES.find(choices)?.groupValues?.get(1) ?: return false
            return shares.contains("\"BrowserPage\"")
        }
        if (previousChoices == null) return true
        if (!previousChoices.trimStart().startsWith("{")) return false
        return PREVIOUS_BROWSER_PAGE.find(previousChoices)?.groupValues?.get(1) != "false"
    }

    private fun readSnapshot(context: Context): Bundle? = runCatching {
        context.contentResolver.call(Uri.parse(PREFERENCES_URI), METHOD_SNAPSHOT, null, null)
            ?.getBundle(RESULT_SNAPSHOT)
    }.getOrNull()
}
