package ai.alphacompute.os.overlay.storage

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.Context
import android.content.SharedPreferences
import ai.alphacompute.os.overlay.model.AntiSlopPolicy
import ai.alphacompute.os.overlay.model.AssistToolReceipt
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.ControlLadderTier
import org.json.JSONArray
import org.json.JSONObject

/** Minimal key-value abstraction allowing real SharedPreferences on Android and in-memory JVM tests. */
interface OverlayKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/** Real Android `SharedPreferences` backing for durable cross-launch persistence. */
class SharedPreferencesOverlayStore(
    private val preferences: SharedPreferences,
) : OverlayKeyValueStore {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putString(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        preferences.edit().remove(key).apply()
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
}

/**
 * Persists recent Ask Alpha conversation turns and structured tool execution receipts
 * cleanly across overlay launches and process restarts while enforcing anti-slop sanitization.
 */
class OverlayReceiptStore(
    private val backing: OverlayKeyValueStore,
    private val maxRetainedTurns: Int = DEFAULT_MAX_TURNS,
) {
    /** Loads persisted turns (returns null when no persisted turns exist yet or JSON is corrupt). */
    fun loadTurns(): List<AssistTurn>? {
        val raw = backing.getString(KEY_RECENT_TURNS_JSON) ?: return null
        return decodeTurnsJson(raw)
    }

    /** Persists the latest [turns] (bounded to [maxRetainedTurns]) as clean JSON. */
    fun saveTurns(turns: List<AssistTurn>) {
        val trimmed = turns.filter { !it.isPending && !it.isError && !it.isLocal }.takeLast(maxRetainedTurns)
        if (trimmed.isEmpty()) return
        backing.putString(KEY_RECENT_TURNS_JSON, encodeTurnsJson(trimmed))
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
            return OverlayReceiptStore(SharedPreferencesOverlayStore(prefs))
        }

        /** Encodes [turns] into compact deterministic JSON with canned-ack sanitization. */
        fun encodeTurnsJson(turns: List<AssistTurn>): String {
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
                array.put(obj)
            }
            return array.toString()
        }

        /** Decodes persisted JSON back into [AssistTurn]s; returns null on malformed payload. */
        fun decodeTurnsJson(rawJson: String): List<AssistTurn>? = runCatching {
            val array = JSONArray(rawJson)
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
                            verified = r.optBoolean("verified", false),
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
                        ),
                    )
                }
            }
            result
        }.getOrNull()
    }
}
