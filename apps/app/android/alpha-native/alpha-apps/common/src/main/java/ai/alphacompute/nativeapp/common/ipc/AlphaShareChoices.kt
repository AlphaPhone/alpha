package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import android.content.Context
import android.os.Bundle
import androidx.core.net.toUri

/** The owner's saved sharing choices, read from AlphaCore's signature-protected preferences provider. */
object AlphaShareChoices {
    private const val KEY_CHOICES = AlphaIpcContract.KEY_PREFERENCES
    private const val KEY_PREVIOUS_CHOICES = AlphaIpcContract.KEY_LEGACY_PREFERENCES

    /** Whether the phone read that the owner turned on Load images in Settings; an unanswered read loads none. */
    fun readImagesAllowed(context: Context): Boolean {
        val snapshot = readSnapshot(context) ?: return false
        return imagesAllowed(snapshot.getString(KEY_CHOICES))
    }

    /** Decodes Load images as Settings does: a new phone loads them, an unreadable document loads none. */
    fun imagesAllowed(choices: String?): Boolean {
        if (choices == null) return true
        return SettingsJson.parseObject(choices)?.bool("images") == true
    }

    /** Whether the phone read that Ask before Alpha acts is enabled; an unanswered or unreadable read asks first. */
    fun readAskBeforeActing(context: Context): Boolean {
        val snapshot = readSnapshot(context) ?: return true
        return askBeforeActing(snapshot.getString(KEY_CHOICES))
    }

    /** Decodes Ask before Alpha acts as Core does: a new phone acts without asking, an unreadable document asks first. */
    fun askBeforeActing(choices: String?): Boolean {
        if (choices == null) return false
        return SettingsJson.parseObject(choices)?.bool("askFirst") != false
    }

    /** Whether the phone read that the owner allows the open Browser page with a chat turn; an unanswered read allows nothing. */
    fun readBrowserPageAllowed(context: Context): Boolean {
        val snapshot = readSnapshot(context) ?: return false
        return browserPageAllowed(snapshot.getString(KEY_CHOICES), snapshot.getString(KEY_PREVIOUS_CHOICES))
    }

    /** Decodes the saved choices as the launcher does: a new phone allows the page, an unreadable document allows nothing. */
    fun browserPageAllowed(choices: String?, previousChoices: String?): Boolean {
        if (choices != null) {
            val shares = SettingsJson.parseObject(choices)?.arr("shares")?.items ?: return false
            return shares.all { it is SettingsJsonValue.Str } && SettingsJsonValue.Str("BrowserPage") in shares
        }
        if (previousChoices == null) return true
        val previous = SettingsJson.parseObject(previousChoices) ?: return false
        return previous.get("agentBrowserPageEnabled") == null || previous.bool("agentBrowserPageEnabled") == true
    }

    private fun readSnapshot(context: Context): Bundle? = runCatching {
        val reply = context.contentResolver.call(
            AlphaIpcContract.PREFERENCES_URI_STRING.toUri(),
            AlphaIpcContract.PREF_METHOD_SNAPSHOT,
            null,
            null,
        ) ?: return null
        val snapshot = reply.getBundle(AlphaIpcContract.PREF_RESULT_SNAPSHOT) ?: return null
        val activeKey = if (snapshot.containsKey(KEY_CHOICES)) KEY_CHOICES else KEY_PREVIOUS_CHOICES
        snapshot.takeUnless { it.containsKey(activeKey) && it.getString(activeKey) == null }
    }.getOrNull()
}
