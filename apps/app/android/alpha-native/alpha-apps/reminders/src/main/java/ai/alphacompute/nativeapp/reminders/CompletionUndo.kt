package ai.alphacompute.nativeapp.reminders

import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

// spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state"
data class CompletionOffer(val visit: String, val startedMs: Long, val elapsedMs: Long) {
    fun live(now: Long, elapsed: Long) = now - startedMs in 0L until 5000L && elapsed - elapsedMs in 0L until 5000L
}

class CompletionUndo private constructor(
    val offer: CompletionOffer,
    val itemId: String,
    private val fingerprint: String,
    val owner: String?,
    val epoch: Long?,
    internal val key: String?,
    private val dueDate: String?,
    private val snooze: Long?,
    private val notified: Long?,
    private val checks: String,
    private val history: List<ReminderCompletion>,
) {
    fun matches(item: ReminderItem) = item.id == itemId && checks.length == item.subtasks.size && digest(item) == fingerprint

    fun prior(item: ReminderItem, now: Long) = item.copy(
        dueDate = dueDate, snoozedUntilMs = snooze, notifiedAtMs = notified, history = history,
        subtasks = item.subtasks.mapIndexed { index, subtask -> subtask.copy(done = checks[index] == '1') },
        completed = false, completedAtMs = null, updatedAtMs = now, revision = item.revision + 1,
    )

    internal fun encode(): String = JSONObject()
        .put("visit", offer.visit).put("start", offer.startedMs).put("elapsed", offer.elapsedMs)
        .put("item", itemId).put("hash", fingerprint).put("owner", owner)
        .put("local", key == null).put("epoch", epoch).put("key", key)
        .put("due", dueDate).put("snooze", snooze).put("notified", notified)
        .put("checks", checks).put("history", RemindersJsonCodec.encodeHistory(history)).toString()

    companion object {
        private fun digest(item: ReminderItem): String = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(RemindersJsonCodec.encodeRestoreBody(item).toByteArray()),
        )

        internal fun create(
            offer: CompletionOffer, before: ReminderItem, after: ReminderItem,
            owner: String?, epoch: Long? = null, key: String? = null,
        ) = CompletionUndo(
            offer, before.id, digest(after), owner, epoch, key, before.dueDate, before.snoozedUntilMs,
            before.notifiedAtMs, before.subtasks.joinToString("") { if (it.done) "1" else "0" }, before.history,
        )

        internal fun decode(raw: String): CompletionUndo? = runCatching {
            val row = JSONObject(raw)
            val local = row.getBoolean("local")
            require(!local || (!row.has("key") && !row.has("epoch")))
            val key = if (local) null else row.getString("key").also { require(UUID.fromString(it).toString() == it) }
            val epoch = if (local) null else row.getLong("epoch")
            CompletionUndo(
                CompletionOffer(row.getString("visit"), row.getLong("start"), row.getLong("elapsed")),
                row.getString("item"), row.getString("hash"), row.opt("owner") as? String, epoch, key,
                row.opt("due") as? String, if (row.has("snooze")) row.getLong("snooze") else null,
                if (row.has("notified")) row.getLong("notified") else null,
                row.getString("checks").also { require(it.all { c -> c == '1' || c == '0' }) },
                requireNotNull(RemindersJsonCodec.decodeHistory(row.getString("history"))),
            )
        }.getOrNull()
    }
}
