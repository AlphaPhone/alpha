package ai.alphacompute.os.overlay.storage

import ai.alphacompute.nativeapp.common.ipc.CalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.Context
import android.content.SharedPreferences
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.CalendarTurn
import ai.alphacompute.os.overlay.model.ControlLadderTier
import ai.alphacompute.os.overlay.model.withCalendarResult
import androidx.core.content.edit
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Minimal key-value abstraction allowing real SharedPreferences on Android and in-memory JVM tests. */
interface OverlayKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    suspend fun flush(): Boolean
}

/** Real Android `SharedPreferences` backing for durable cross-launch persistence. */
class SharedPreferencesOverlayStore(
    private val preferences: SharedPreferences,
) : OverlayKeyValueStore {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putString(key: String, value: String) {
        preferences.edit { this.putString(key, value) }
    }

    override fun remove(key: String) {
        preferences.edit { this.remove(key) }
    }

    override suspend fun flush(): Boolean = withContext(Dispatchers.IO) {
        preferences.edit().putString("receipt_checkpoint", UUID.randomUUID().toString()).commit()
    }
}

/** In-memory key-value backing for deterministic JVM unit tests. */
class InMemoryOverlayStore : OverlayKeyValueStore {
    private val map = linkedMapOf<String, String>()

    override fun getString(key: String): String? = map[key]

    override fun putString(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }

    override suspend fun flush(): Boolean = true
}

/**
 * Persists recent Ask Alpha conversation turns and structured tool execution receipts
 * cleanly across overlay launches and process restarts while enforcing anti-slop sanitization.
 */
class OverlayReceiptStore(
    private val backing: OverlayKeyValueStore,
    private val maxRetainedTurns: Int = DEFAULT_MAX_TURNS,
    private val session: ResidentSession? = null,
) {
    data class SavedConversation(
        val id: String?,
        val turns: List<AssistTurn>,
        val original: SavedConversation? = null,
    )

    fun loadConversation(): SavedConversation? {
        val raw = backing.getString(KEY_RECENT_TURNS_JSON) ?: return null
        if (raw.trimStart().startsWith("[")) {
            return decodeTurnsJson(raw)?.let { SavedConversation(null, it) }
        }
        val wrapper = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val original = wrapper.optJSONObject("original")?.let { decodeConversation(it) }
        return decodeConversation(wrapper)?.copy(original = original)
    }

    private fun decodeConversation(wrapper: JSONObject): SavedConversation? {
        val id = (wrapper.opt("conversation") as? String)?.takeIf { it.isNotBlank() }
        val turns = decodeTurns(wrapper.optJSONArray("turns") ?: return null, session, id) ?: return null
        return SavedConversation(id, turns)
    }

    fun loadTurns(): List<AssistTurn>? = loadConversation()?.turns

    fun saveTurns(turns: List<AssistTurn>, conversationId: String? = null, original: SavedConversation? = null) {
        save(encodeConversation(turns, conversationId) ?: return, original)
    }

    // spec/app/assistant/chats.md, "The conversation showing, and the one a fork came from, are remembered through a restart and read again"
    internal fun saveFresh(turns: List<AssistTurn>, original: SavedConversation?) {
        save(encodeConversation(turns, null) ?: JSONObject().put("turns", JSONArray()), original)
    }

    private fun save(snapshot: JSONObject, original: SavedConversation?) {
        if (original != null) snapshot.put("original", encodeConversation(original.turns, original.id))
        backing.putString(KEY_RECENT_TURNS_JSON, snapshot.toString())
    }

    private fun encodeConversation(turns: List<AssistTurn>, conversationId: String?): JSONObject? {
        val trimmed = turns.filter { !it.isPending && !it.isError && !it.isLocal }.takeLast(maxRetainedTurns)
        if (trimmed.isEmpty()) return null
        return JSONObject()
            .put("turns", encodeTurns(trimmed, session, conversationId))
            .put("conversation", conversationId)
    }

    internal suspend fun commitCalendar(result: CalendarCompletion, publish: () -> Unit): Boolean {
        val saved = loadConversation() ?: return false
        if (saved.id != result.origin.conversationId) return false
        val merged = saved.turns.withCalendarResult(result) ?: return false
        if (merged !== saved.turns) saveTurns(merged, saved.id, saved.original)
        publish()
        if (!backing.flush()) return false
        val committed = loadConversation() ?: return false
        return committed.id == saved.id && committed.turns.withCalendarResult(result) === committed.turns
    }

    /** Clears persisted turns cleanly. */
    fun clear() {
        backing.remove(KEY_RECENT_TURNS_JSON)
    }

    companion object {
        const val PREFS_NAME: String = "alpha_overlay_receipts"
        const val KEY_RECENT_TURNS_JSON: String = "recent_turns_v1"
        const val DEFAULT_MAX_TURNS: Int = 12

        fun create(context: Context, session: ResidentSession): OverlayReceiptStore {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME + "-" + session.ownerScope, Context.MODE_PRIVATE)
            return OverlayReceiptStore(SharedPreferencesOverlayStore(prefs), session = session)
        }

        /** Encodes [turns] into compact deterministic JSON with canned-ack sanitization. */
        fun encodeTurnsJson(turns: List<AssistTurn>): String = encodeTurns(turns).toString()

        private fun encodeTurns(turns: List<AssistTurn>, session: ResidentSession? = null, id: String? = null): JSONArray {
            val array = JSONArray()
            for (turn in turns) {
                val receiptsArray = JSONArray()
                for (receipt in turn.receipts) {
                    receiptsArray.put(
                        JSONObject()
                            .put("id", receipt.id)
                            .put("tier", receipt.tier.name)
                            .put("toolLabel", receipt.toolLabel)
                            .put("detail", receipt.detail)
                            .put("readbackSnapId", receipt.readbackSnapId)
                            .put("verified", receipt.verified),
                    )
                }
                val cleanAnswer = AntiSlopPolicy.stripCannedAckPrefix(turn.answer)
                val obj = JSONObject()
                    .put("id", turn.id)
                    .put("userPrompt", turn.userPrompt)
                    .put("receipts", receiptsArray)
                    .put("answer", cleanAnswer)
                if (!turn.quotedText.isNullOrBlank()) {
                    obj.put("quotedText", turn.quotedText)
                }
                if (session != null) turn.calendar?.takeIf {
                    it.origin.conversationId == id && it.origin.matches(session)
                }?.let { obj.put("calendar", it.encode()) }
                array.put(obj)
            }
            return array
        }

        /** Decodes persisted JSON back into [AssistTurn]s; returns null on malformed payload. */
        fun decodeTurnsJson(rawJson: String): List<AssistTurn>? =
            runCatching { JSONArray(rawJson) }.getOrNull()?.let { decodeTurns(it, null, null) }

        private fun decodeTurns(array: JSONArray, session: ResidentSession?, id: String?): List<AssistTurn>? = runCatching {
            val result = ArrayList<AssistTurn>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val receiptsJson = obj.optJSONArray("receipts") ?: JSONArray()
                val receipts = ArrayList<AssistToolReceipt>(receiptsJson.length())
                for (j in 0 until receiptsJson.length()) {
                    val r = receiptsJson.getJSONObject(j)
                    val tier = runCatching {
                        ControlLadderTier.valueOf(r.optString("tier", ControlLadderTier.DIRECT_OS.name))
                    }.getOrDefault(ControlLadderTier.DIRECT_OS)
                    receipts.add(
                        AssistToolReceipt(
                            id = r.optString("id", "r-$i-$j"),
                            tier = tier,
                            toolLabel = r.optString("toolLabel", tier.displayName),
                            detail = r.optString("detail", ""),
                            readbackSnapId = r.optInt("readbackSnapId", 1),
                            verified = r.opt("verified") == true && r.optInt("readbackSnapId", 0) > 0,
                        ),
                    )
                }
                val answer = AntiSlopPolicy.stripCannedAckPrefix(obj.optString("answer", ""))
                val prompt = obj.optString("userPrompt", "").trim()
                val quoted = obj.optString("quotedText", "").trim().takeIf { it.isNotEmpty() }
                if (prompt.isNotEmpty()) {
                    result.add(
                        AssistTurn(
                            id = obj.optInt("id", i + 1),
                            userPrompt = prompt,
                            receipts = receipts,
                            answer = answer,
                            quotedText = quoted,
                            calendar = if (session != null && id != null) {
                                obj.optJSONObject("calendar")?.let { CalendarTurn.decode(it, session, id) }
                            } else null,
                        ),
                    )
                }
            }
            result
        }.getOrNull()
    }
}
