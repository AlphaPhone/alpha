package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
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
        val parsed = SettingsJson.parseObject(document) ?: return true
        return parsed.bool("askFirst") != false
    }

    /** The document with only `askFirst` changed, a new phone's choices when none is saved, or null when it cannot be read. */
    fun withAskFirst(document: String?, enabled: Boolean): String? {
        if (document == null) return """{"askFirst":$enabled,$NEW_PHONE_REST}"""
        val parsed = SettingsJson.parseObject(document) ?: return null
        val field = ASK_FIRST.find(document)
        if (field != null) {
            return document.replaceRange(field.range, """"askFirst":$enabled""")
        }
        val updated = LinkedHashMap<String, SettingsJsonValue>(parsed.entries.size + 1)
        updated["askFirst"] = SettingsJsonValue.Bool(enabled)
        for ((key, value) in parsed.entries) {
            if (key != "askFirst") {
                updated[key] = value
            }
        }
        return encodeCompact(SettingsJsonValue.Obj(updated))
    }

    private fun encodeCompact(value: SettingsJsonValue): String = when (value) {
        is SettingsJsonValue.Null -> "null"
        is SettingsJsonValue.Bool -> if (value.value) "true" else "false"
        is SettingsJsonValue.Num -> value.raw
        is SettingsJsonValue.Str -> SettingsJson.quote(value.value)
        is SettingsJsonValue.Arr -> value.items.joinToString(separator = ",", prefix = "[", postfix = "]") {
            encodeCompact(it)
        }
        is SettingsJsonValue.Obj -> value.entries.entries.joinToString(separator = ",", prefix = "{", postfix = "}") { (k, v) ->
            "${SettingsJson.quote(k)}:${encodeCompact(v)}"
        }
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
