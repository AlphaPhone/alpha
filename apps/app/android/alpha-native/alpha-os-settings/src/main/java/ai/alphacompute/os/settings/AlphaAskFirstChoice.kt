package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import android.content.Context
import android.net.Uri
import android.os.Bundle

/** The owner's saved sharing choices document; [read] gives null when none is saved and throws when unanswered. */
interface ChoicesDocumentStore {
    fun read(): String?
    fun write(document: String): Boolean
}

/** The `alpha.preferences` document kept by AlphaCore's `AlphaPreferencesProvider`, the one Core and the launcher read. */
class ProviderChoicesDocumentStore(private val context: Context) : ChoicesDocumentStore {
    private val uri: Uri = Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING)

    override fun read(): String? {
        val reply = checkNotNull(
            context.contentResolver.call(uri, AlphaIpcContract.PREF_METHOD_GET, AlphaIpcContract.KEY_PREFERENCES, null),
        )
        if (!reply.getBoolean(AlphaIpcContract.PREF_RESULT_FOUND)) return null
        return checkNotNull(reply.getString(AlphaIpcContract.PREF_ARG_VALUE))
    }

    override fun write(document: String): Boolean =
        context.contentResolver.call(
            uri,
            AlphaIpcContract.PREF_METHOD_SET,
            AlphaIpcContract.KEY_PREFERENCES,
            Bundle().apply { putString(AlphaIpcContract.PREF_ARG_VALUE, document) },
        )?.getBoolean(AlphaIpcContract.PREF_RESULT_OK) == true
}

/** "Ask before Alpha acts": the `askFirst` field of the saved choices, decoded as Core's screen turns decode it. */
object AlphaAskFirstChoice {
    private val ASK_FIRST = Regex(""""askFirst"\s*:\s*(true|false)""")
    private const val NEW_PHONE_REST =
        """"images":true,"shares":["AgentLocation","BrowserPage","GmailChanges","CalendarEdits","TelegramContext","SlackContext","SignalContext"]"""

    /** A new phone acts without asking; a document that cannot be read asks first. */
    fun askFirst(document: String?): Boolean {
        if (document == null) return false
        if (!document.trimStart().startsWith("{")) return true
        return ASK_FIRST.find(document)?.groupValues?.get(1) != "false"
    }

    /** The document with only `askFirst` changed, a new phone's choices when none is saved, or null when it cannot be read. */
    fun withAskFirst(document: String?, enabled: Boolean): String? {
        if (document == null) return """{"askFirst":$enabled,$NEW_PHONE_REST}"""
        if (!document.trimStart().startsWith("{")) return null
        val field = ASK_FIRST.find(document) ?: return null
        return document.replaceRange(field.range, """"askFirst":$enabled""")
    }

    /** What Core reads now; an unanswered read asks first. */
    fun resolve(store: ChoicesDocumentStore): Boolean =
        runCatching { askFirst(store.read()) }.getOrDefault(true)

    /** Saves [enabled] into the shared document and returns what Core reads afterwards. */
    fun persist(store: ChoicesDocumentStore, enabled: Boolean): Boolean {
        runCatching { withAskFirst(store.read(), enabled)?.let(store::write) }
        return resolve(store)
    }
}
