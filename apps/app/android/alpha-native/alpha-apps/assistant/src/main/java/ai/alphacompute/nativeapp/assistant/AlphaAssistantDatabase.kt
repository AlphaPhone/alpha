package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.ToolCallReceipt
import ai.alphacompute.nativeapp.common.ipc.ToolReceiptCategory
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

object AssistantDbSchema {
    const val DB_NAME = "alpha_assistant.db"
    const val DB_VERSION = 1

    const val TABLE_THREADS = "threads"
    const val TABLE_TURNS = "turns"
    const val TABLE_META = "meta"

    const val CREATE_THREADS_SQL = """
        CREATE TABLE IF NOT EXISTS threads (
            id TEXT PRIMARY KEY NOT NULL,
            title TEXT NOT NULL,
            updated_label TEXT NOT NULL,
            updated_epoch_sec INTEGER NOT NULL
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
            seq INTEGER NOT NULL
        )
    """

    const val CREATE_META_SQL = """
        CREATE TABLE IF NOT EXISTS meta (
            meta_key TEXT PRIMARY KEY NOT NULL,
            meta_val TEXT NOT NULL
        )
    """

    private val receiptObjectRegex = Regex("""\{(.*?)\}""", RegexOption.DOT_MATCHES_ALL)

    fun serializeReceipts(receipts: List<ToolCallReceipt>): String {
        if (receipts.isEmpty()) return "[]"
        return receipts.joinToString(prefix = "[", postfix = "]") { item ->
            buildString {
                append("""{"id":"""")
                append(BinderJsonCodec.escape(item.id))
                append("""","category":"""")
                append(item.category.name)
                append("""","title":"""")
                append(BinderJsonCodec.escape(item.title))
                append("""","summary":"""")
                append(BinderJsonCodec.escape(item.summary))
                append("""","tier":"""")
                append(BinderJsonCodec.escape(item.executionTier))
                append("""","verified":""")
                append(item.verified)
                append('}')
            }
        }
    }

    fun deserializeReceipts(rawJson: String?): List<ToolCallReceipt> {
        if (rawJson.isNullOrBlank() || rawJson.trim() == "[]") return emptyList()
        return receiptObjectRegex.findAll(rawJson).mapNotNull { match ->
            val segment = match.value
            val id = BinderJsonCodec.extractStringField(segment, "id") ?: return@mapNotNull null
            val categoryRaw = BinderJsonCodec.extractStringField(segment, "category")
            val category = ToolReceiptCategory.entries.firstOrNull {
                it.name.equals(categoryRaw, ignoreCase = true)
            } ?: ToolReceiptCategory.PHONE_USE
            val title = BinderJsonCodec.extractStringField(segment, "title") ?: return@mapNotNull null
            val summary = BinderJsonCodec.extractStringField(segment, "summary").orEmpty()
            val tier = BinderJsonCodec.extractStringField(segment, "tier") ?: "Direct OS"
            val verified = !segment.contains("\"verified\":false")
            ToolCallReceipt(
                id = id,
                category = category,
                title = title,
                summary = summary,
                executionTier = tier,
                verified = verified,
            )
        }.toList()
    }
}

interface AssistantPersistence {
    fun isSeeded(): Boolean
    fun markSeeded()
    fun loadThreads(): List<AssistantThread>
    fun saveThreadHeader(thread: AssistantThread, updatedEpochSec: Long)
    fun appendTurn(threadId: String, turn: AssistantTurn, seq: Int)
    fun saveSeedThreads(threads: List<AssistantThread>, baseEpochSec: Long)
}

class InMemoryAssistantPersistence : AssistantPersistence {
    private var seeded = false
    private val headerOrder = LinkedHashMap<String, Pair<AssistantThread, Long>>()
    private val turnsByThread = LinkedHashMap<String, MutableList<Pair<Int, AssistantTurn>>>()

    override fun isSeeded(): Boolean = seeded
    override fun markSeeded() { seeded = true }

    override fun loadThreads(): List<AssistantThread> {
        return headerOrder.values
            .sortedByDescending { it.second }
            .map { (header, _) ->
                val turns = turnsByThread[header.id]
                    ?.sortedBy { it.first }
                    ?.map { it.second }
                    .orEmpty()
                header.copy(turns = turns)
            }
    }

    override fun saveThreadHeader(thread: AssistantThread, updatedEpochSec: Long) {
        headerOrder[thread.id] = thread.copy(turns = emptyList()) to updatedEpochSec
    }

    override fun appendTurn(threadId: String, turn: AssistantTurn, seq: Int) {
        val list = turnsByThread.getOrPut(threadId) { mutableListOf() }
        list.removeAll { it.second.id == turn.id }
        list += seq to turn
    }

    override fun saveSeedThreads(threads: List<AssistantThread>, baseEpochSec: Long) {
        threads.forEachIndexed { idx, thread ->
            val stamp = baseEpochSec - (idx * 120L)
            saveThreadHeader(thread, stamp)
            thread.turns.forEachIndexed { turnIdx, turn ->
                appendTurn(thread.id, turn, turnIdx)
            }
        }
    }
}

class AlphaAssistantDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    AssistantDbSchema.DB_NAME,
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
    }
}

class SqliteAssistantPersistence(
    private val helper: AlphaAssistantDatabase,
) : AssistantPersistence {

    override fun isSeeded(): Boolean {
        val db = helper.readableDatabase
        db.query(
            AssistantDbSchema.TABLE_META,
            arrayOf("meta_val"),
            "meta_key = ?",
            arrayOf("seeded"),
            null,
            null,
            null,
        ).use { cursor ->
            return cursor.moveToFirst() && cursor.getString(0) == "1"
        }
    }

    override fun markSeeded() {
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("meta_key", "seeded")
            put("meta_val", "1")
        }
        db.insertWithOnConflict(
            AssistantDbSchema.TABLE_META,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun loadThreads(): List<AssistantThread> {
        val db = helper.readableDatabase
        val headers = mutableListOf<AssistantThread>()
        db.query(
            AssistantDbSchema.TABLE_THREADS,
            arrayOf("id", "title", "updated_label"),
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
                    turns = emptyList(),
                )
            }
        }

        val turnsByThread = HashMap<String, MutableList<AssistantTurn>>()
        db.query(
            AssistantDbSchema.TABLE_TURNS,
            arrayOf("id", "thread_id", "author", "body_text", "timestamp_label", "receipts_json"),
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
                val turn = AssistantTurn(
                    id = cursor.getString(0),
                    author = author,
                    text = cursor.getString(3),
                    timestampLabel = cursor.getString(4),
                    receipts = AssistantDbSchema.deserializeReceipts(cursor.getString(5)),
                )
                turnsByThread.getOrPut(threadId) { mutableListOf() }.add(turn)
            }
        }

        return headers.map { header ->
            header.copy(turns = turnsByThread[header.id].orEmpty())
        }
    }

    override fun saveThreadHeader(thread: AssistantThread, updatedEpochSec: Long) {
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("id", thread.id)
            put("title", thread.title)
            put("updated_label", thread.updatedLabel)
            put("updated_epoch_sec", updatedEpochSec)
        }
        db.insertWithOnConflict(
            AssistantDbSchema.TABLE_THREADS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun appendTurn(threadId: String, turn: AssistantTurn, seq: Int) {
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("id", turn.id)
            put("thread_id", threadId)
            put("author", turn.author.name)
            put("body_text", turn.text)
            put("timestamp_label", turn.timestampLabel)
            put("receipts_json", AssistantDbSchema.serializeReceipts(turn.receipts))
            put("seq", seq)
        }
        db.insertWithOnConflict(
            AssistantDbSchema.TABLE_TURNS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun saveSeedThreads(threads: List<AssistantThread>, baseEpochSec: Long) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            threads.forEachIndexed { idx, thread ->
                val headerValues = ContentValues().apply {
                    put("id", thread.id)
                    put("title", thread.title)
                    put("updated_label", thread.updatedLabel)
                    put("updated_epoch_sec", baseEpochSec - (idx * 120L))
                }
                db.insertWithOnConflict(
                    AssistantDbSchema.TABLE_THREADS,
                    null,
                    headerValues,
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                thread.turns.forEachIndexed { turnIdx, turn ->
                    val turnValues = ContentValues().apply {
                        put("id", turn.id)
                        put("thread_id", thread.id)
                        put("author", turn.author.name)
                        put("body_text", turn.text)
                        put("timestamp_label", turn.timestampLabel)
                        put("receipts_json", AssistantDbSchema.serializeReceipts(turn.receipts))
                        put("seq", turnIdx)
                    }
                    db.insertWithOnConflict(
                        AssistantDbSchema.TABLE_TURNS,
                        null,
                        turnValues,
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
