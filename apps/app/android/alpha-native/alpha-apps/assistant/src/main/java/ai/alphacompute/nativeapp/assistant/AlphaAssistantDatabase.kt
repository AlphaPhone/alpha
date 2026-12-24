package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.CalendarOrigin
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import org.json.JSONArray
import org.json.JSONObject

object AssistantDbSchema {
    const val DB_NAME = "alpha_assistant.db"
    const val DB_VERSION = 4

    const val TABLE_THREADS = "threads"
    const val TABLE_TURNS = "turns"
    const val TABLE_META = "meta"

    const val CREATE_THREADS_SQL = """
        CREATE TABLE IF NOT EXISTS threads (
            id TEXT PRIMARY KEY NOT NULL,
            title TEXT NOT NULL,
            updated_label TEXT NOT NULL,
            updated_epoch_sec INTEGER NOT NULL,
            resident_conversation_id TEXT,
            original_thread_id TEXT
        )
    """

    const val CREATE_TURNS_SQL = """
        CREATE TABLE IF NOT EXISTS turns (
            id TEXT PRIMARY KEY NOT NULL,
            thread_id TEXT NOT NULL,
            author TEXT NOT NULL,
            body_text TEXT NOT NULL,
            timestamp_label TEXT NOT NULL,
            receipts_json TEXT NOT NULL,
            seq INTEGER NOT NULL,
            quoted_text TEXT,
            client_message_id TEXT,
            calendar_origin TEXT,
            server_message_id TEXT
        )
    """

    const val CREATE_META_SQL = """
        CREATE TABLE IF NOT EXISTS meta (
            meta_key TEXT PRIMARY KEY NOT NULL,
            meta_val TEXT NOT NULL
        )
    """

    fun serializeReceipts(receipts: List<ToolCallReceipt>): String {
        val encoded = JSONArray()
        for (item in receipts) {
            encoded.put(
                JSONObject()
                    .put("id", item.id)
                    .put("category", item.category.name)
                    .put("title", item.title)
                    .put("summary", item.summary)
                    .put("tier", item.executionTier)
                    .put("verified", item.verified),
            )
        }
        return encoded.toString()
    }

    fun deserializeReceipts(rawJson: String?): List<ToolCallReceipt> {
        if (rawJson.isNullOrBlank() || rawJson == "[]") return emptyList()
        val array = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.opt("id") as? String ?: return@mapNotNull null
            val title = item.opt("title") as? String ?: return@mapNotNull null
            val category = ToolReceiptCategory.entries.firstOrNull {
                it.name.equals(item.optString("category"), ignoreCase = true)
            } ?: return@mapNotNull null
            ToolCallReceipt(
                id = id,
                category = category,
                title = title,
                summary = item.opt("summary") as? String ?: "",
                executionTier = item.opt("tier") as? String ?: "",
                verified = item.opt("verified") == true,
            )
        }
    }
}

interface AssistantPersistence {
    var selectedThreadId: String?
    fun loadThreads(): List<AssistantThread>
    fun saveThreadHeader(thread: AssistantThread, updatedEpochSec: Long)
    fun selectNoticeThread(thread: AssistantThread, insertAt: Long?, current: () -> Boolean): Boolean
    fun appendTurn(threadId: String, turn: AssistantTurn, seq: Int)
    fun replaceThreadTurns(threadId: String, turns: List<AssistantTurn>) {
        turns.forEachIndexed { index, turn -> appendTurn(threadId, turn, index) }
    }
}

class InMemoryAssistantPersistence : AssistantPersistence {
    override var selectedThreadId: String? = null
    private val headerOrder = LinkedHashMap<String, Pair<AssistantThread, Long>>()
    private val turnsByThread = LinkedHashMap<String, MutableList<Pair<Int, AssistantTurn>>>()

    override fun loadThreads(): List<AssistantThread> {
        return headerOrder.values
            .sortedByDescending { it.second }
            .map { (header, updatedEpochSec) ->
                val turns = turnsByThread[header.id]
                    ?.sortedBy { it.first }
                    ?.map { it.second }
                    .orEmpty()
                header.copy(turns = turns, updatedEpochSec = updatedEpochSec)
            }
    }

    override fun selectNoticeThread(thread: AssistantThread, insertAt: Long?, current: () -> Boolean): Boolean {
        if (!current()) return false
        if (insertAt != null) {
            if (thread.id in headerOrder) return false
            saveThreadHeader(thread, insertAt)
            replaceThreadTurns(thread.id, thread.turns)
        }
        selectedThreadId = thread.id
        return true
    }

    override fun saveThreadHeader(thread: AssistantThread, updatedEpochSec: Long) {
        headerOrder[thread.id] = thread.copy(turns = emptyList()) to updatedEpochSec
    }

    override fun appendTurn(threadId: String, turn: AssistantTurn, seq: Int) {
        val list = turnsByThread.getOrPut(threadId) { mutableListOf() }
        list.removeAll { it.second.id == turn.id }
        list += seq to turn
    }

    override fun replaceThreadTurns(threadId: String, turns: List<AssistantTurn>) {
        turnsByThread[threadId] = turns.mapIndexed { index, turn -> index to turn }.toMutableList()
    }
}

class AlphaAssistantDatabase(context: Context, internal val session: ResidentSession) : SQLiteOpenHelper(
    context.applicationContext,
    AssistantDbSchema.DB_NAME + "-" + session.ownerScope,
    null,
    AssistantDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(AssistantDbSchema.CREATE_THREADS_SQL)
        db.execSQL(AssistantDbSchema.CREATE_TURNS_SQL)
        db.execSQL(AssistantDbSchema.CREATE_META_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE threads ADD COLUMN resident_conversation_id TEXT")
            db.execSQL("ALTER TABLE threads ADD COLUMN original_thread_id TEXT")
        }
        if (oldVersion < 4) {
            val known = db.rawQuery("SELECT * FROM turns LIMIT 0", null).use { it.columnNames.toSet() }
            for (column in listOf("client_message_id", "calendar_origin", "server_message_id")) {
                if (column !in known) db.execSQL("ALTER TABLE turns ADD COLUMN $column TEXT")
            }
        }
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE ${AssistantDbSchema.TABLE_TURNS} ADD COLUMN quoted_text TEXT")
            }
        }
    }
}

class SqliteAssistantPersistence(
    private val helper: AlphaAssistantDatabase,
) : AssistantPersistence {

    override var selectedThreadId: String?
        get() = helper.readableDatabase.rawQuery(
            "SELECT meta_val FROM meta WHERE meta_key = 'selected_thread'", null,
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        set(value) {
            selectThread(helper.writableDatabase, value)
        }

    private fun selectThread(db: SQLiteDatabase, id: String?): Long {
        val values = ContentValues().apply {
            put("meta_key", "selected_thread")
            put("meta_val", id.orEmpty())
        }
        return db.insertWithOnConflict(AssistantDbSchema.TABLE_META, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // spec/app/assistant/chats.md, "A page of the conversation showing is taken only from the newest asking"
    override fun selectNoticeThread(thread: AssistantThread, insertAt: Long?, current: () -> Boolean): Boolean {
        val db = helper.writableDatabase
        return db.transaction {
            if (insertAt != null) {
                if (db.insertOrThrow(AssistantDbSchema.TABLE_THREADS, null, headerValues(thread, insertAt)) == -1L) return false
                thread.turns.forEachIndexed { seq, turn ->
                    if (db.insertOrThrow(AssistantDbSchema.TABLE_TURNS, null, turnValues(thread.id, turn, seq)) == -1L) return false
                }
            }
            if (!current() || selectThread(db, thread.id) == -1L) return false
            if (selectedThreadId != thread.id || !current()) return false
            true
        }
    }

    override fun loadThreads(): List<AssistantThread> {
        val db = helper.readableDatabase
        val headers = mutableListOf<AssistantThread>()
        db.query(
            AssistantDbSchema.TABLE_THREADS,
            arrayOf("id", "title", "updated_label", "resident_conversation_id", "original_thread_id", "updated_epoch_sec"),
            null,
            null,
            null,
            null,
            "updated_epoch_sec DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                headers += AssistantThread(
                    id = cursor.getString(0),
                    title = cursor.getString(1),
                    updatedLabel = cursor.getString(2),
                    conversationId = cursor.getString(3)?.takeIf { it.isNotBlank() },
                    originalThreadId = cursor.getString(4),
                    updatedEpochSec = cursor.getLong(5),
                    turns = emptyList(),
                )
            }
        }

        val turnsByThread = HashMap<String, MutableList<AssistantTurn>>()
        db.query(
            AssistantDbSchema.TABLE_TURNS,
            arrayOf(
                "id", "thread_id", "author", "body_text", "timestamp_label", "receipts_json", "quoted_text",
                "client_message_id", "calendar_origin", "server_message_id",
            ),
            null,
            null,
            null,
            null,
            "seq ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val threadId = cursor.getString(1)
                val author = if (cursor.getString(2) == TurnAuthor.USER.name) {
                    TurnAuthor.USER
                } else {
                    TurnAuthor.ASSISTANT
                }
                val quotedText = if (cursor.isNull(6)) null else cursor.getString(6)
                val turn = AssistantTurn(
                    id = cursor.getString(0),
                    author = author,
                    text = cursor.getString(3),
                    timestampLabel = cursor.getString(4),
                    receipts = AssistantDbSchema.deserializeReceipts(cursor.getString(5)),
                    quotedText = quotedText,
                    clientMessageId = cursor.getString(7),
                    calendarOrigin = cursor.getString(8)?.let { runCatching { CalendarOrigin.decode(JSONObject(it)) }.getOrNull() },
                    serverMessageId = cursor.getString(9),
                )
                turnsByThread.getOrPut(threadId) { mutableListOf() }.add(turn)
            }
        }

        return headers.map { header ->
            header.copy(turns = turnsByThread[header.id].orEmpty())
        }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    internal fun storedRequest(session: ResidentSession, thread: String, conversation: String, user: AssistantTurn): String? {
        if (helper.session !== session) return null
        val request = user.clientMessageId ?: return null
        return helper.readableDatabase.rawQuery(
            """SELECT 1 FROM turns u JOIN threads t ON t.id = u.thread_id
               WHERE t.id = ? AND t.resident_conversation_id = ? AND u.id = ?
                 AND u.author = 'USER' AND u.client_message_id = ?""",
            arrayOf(thread, conversation, user.id, request),
        ).use { if (it.moveToFirst()) request else null }
    }

    internal fun commitCalendar(
        session: ResidentSession, thread: AssistantThread, index: Int, result: AssistantTurn, current: () -> Boolean,
    ): Boolean {
        val user = thread.turns.getOrNull(index - 1) ?: return false
        val answer = thread.turns.getOrNull(index) ?: return false
        val origin = answer.calendarOrigin ?: return false
        if (!origin.matches(session) || !current()) return false
        val db = helper.writableDatabase
        return db.transaction {
            if (storedRequest(session, thread.id, origin.conversationId, user) != origin.requestId) return false
            val confirmed = db.rawQuery(
                """SELECT a.calendar_origin FROM turns a JOIN turns u ON u.id = ? AND u.seq = a.seq - 1
                   WHERE a.id = ? AND a.author = 'ASSISTANT' AND a.thread_id = ? AND a.seq = ? AND a.server_message_id = ?""",
                arrayOf(user.id, answer.id, thread.id, index.toString(), answer.serverMessageId ?: return false),
            ).use { it.moveToFirst() && CalendarOrigin.decode(JSONObject(it.getString(0))) == origin }
            if (!confirmed) return false
            val seq = index + 1
            val existing = db.rawQuery(
                """SELECT thread_id, seq, id, body_text FROM turns WHERE server_message_id = ?
                   OR (thread_id = ? AND seq = ? AND id LIKE 'calendar-%')""",
                arrayOf(result.serverMessageId ?: return false, thread.id, seq.toString()),
            ).use {
                if (!it.moveToFirst()) false
                else {
                    if (it.count != 1 || it.getString(0) != thread.id || it.getInt(1) != seq ||
                        it.getString(2) != result.id || it.getString(3) != result.text
                    ) return false
                    true
                }
            }
            if (!existing) {
                db.execSQL("UPDATE turns SET seq = seq + 1 WHERE thread_id = ? AND seq >= ?", arrayOf<Any>(thread.id, seq))
                db.insertOrThrow(AssistantDbSchema.TABLE_TURNS, null, turnValues(thread.id, result, seq))
            }
            if (!current()) return false
            true
        }
    }

    private fun headerValues(thread: AssistantThread, updatedEpochSec: Long) =
        ContentValues().apply {
            put("id", thread.id)
            put("title", thread.title)
            put("updated_label", thread.updatedLabel)
            put("updated_epoch_sec", updatedEpochSec)
            put("resident_conversation_id", thread.conversationId)
            put("original_thread_id", thread.originalThreadId)
        }

    override fun saveThreadHeader(thread: AssistantThread, updatedEpochSec: Long) {
        helper.writableDatabase.insertWithOnConflict(
            AssistantDbSchema.TABLE_THREADS, null, headerValues(thread, updatedEpochSec), SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun appendTurn(threadId: String, turn: AssistantTurn, seq: Int) {
        val db = helper.writableDatabase
        insertTurn(db, threadId, turn, seq)
    }

    override fun replaceThreadTurns(threadId: String, turns: List<AssistantTurn>) {
        val db = helper.writableDatabase
        db.transaction {
            db.delete(AssistantDbSchema.TABLE_TURNS, "thread_id = ?", arrayOf(threadId))
            turns.forEachIndexed { index, turn ->
                insertTurn(db, threadId, turn, index)
            }
        }
    }

    private fun turnValues(threadId: String, turn: AssistantTurn, seq: Int) =
        ContentValues().apply {
            put("id", turn.id)
            put("thread_id", threadId)
            put("author", turn.author.name)
            put("body_text", turn.text)
            put("timestamp_label", turn.timestampLabel)
            put("receipts_json", AssistantDbSchema.serializeReceipts(turn.receipts))
            put("seq", seq)
            put("quoted_text", turn.quotedText)
            put("client_message_id", turn.clientMessageId)
            put("calendar_origin", turn.calendarOrigin?.encode()?.toString())
            put("server_message_id", turn.serverMessageId)
        }

    private fun insertTurn(db: SQLiteDatabase, threadId: String, turn: AssistantTurn, seq: Int) {
        db.insertWithOnConflict(
            AssistantDbSchema.TABLE_TURNS, null, turnValues(threadId, turn, seq), SQLiteDatabase.CONFLICT_REPLACE,
        )
    }
}
