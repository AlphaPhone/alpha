package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.MailRevocation
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

object InboxCacheSchema {
    const val DB_NAME = "alpha_inbox_cache.db"
    const val DB_VERSION = 2

    const val TABLE_ACCOUNTS = "accounts"
    const val TABLE_MESSAGES = "messages"
    const val TABLE_BODIES = "bodies"

    val CREATE_ACCOUNTS_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_ACCOUNTS (
            connection_id TEXT PRIMARY KEY NOT NULL,
            email TEXT NOT NULL,
            capabilities_json TEXT NOT NULL,
            linked_at TEXT
        )
    """.trimIndent()

    val CREATE_MESSAGES_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES (
            cache_key TEXT PRIMARY KEY NOT NULL,
            account_id TEXT NOT NULL,
            folder TEXT NOT NULL,
            message_id TEXT NOT NULL,
            thread_id TEXT NOT NULL,
            subject TEXT NOT NULL,
            sender TEXT NOT NULL,
            to_json TEXT NOT NULL,
            cc_json TEXT NOT NULL,
            snippet TEXT NOT NULL,
            received_at TEXT NOT NULL,
            labels_json TEXT NOT NULL,
            is_unread INTEGER NOT NULL DEFAULT 0,
            is_starred INTEGER NOT NULL DEFAULT 0,
            has_attachments INTEGER NOT NULL DEFAULT 0,
            history_id TEXT,
            draft_id TEXT,
            sort_index INTEGER NOT NULL DEFAULT 0
        )
    """.trimIndent()

    val CREATE_BODIES_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_BODIES (
            cache_key TEXT PRIMARY KEY NOT NULL,
            account_id TEXT NOT NULL,
            message_id TEXT NOT NULL,
            body_text TEXT NOT NULL,
            attachments_json TEXT NOT NULL,
            cached_at_ms INTEGER NOT NULL
        )
    """.trimIndent()
}

// spec/app/inbox/index.md, "Story: See my last list when offline"
private fun retiredGrants(before: List<GoogleMailAccount>, after: List<GoogleMailAccount>): List<String> {
    val readable = after.filter { it.canRead }.associateBy { it.connectionId }
    return before.mapNotNull { previous ->
        val next = readable[previous.connectionId]
        if (next == null || next.email != previous.email || next.linkedAt != previous.linkedAt) previous.connectionId else null
    }
}

interface InboxCachePersistence {
    fun loadAccounts(): List<GoogleMailAccount>
    fun saveAccounts(accounts: List<GoogleMailAccount>)
    fun loadFolderMessages(accountId: String, folder: MailFolder): List<MailSummary>
    fun saveFolderMessages(accountId: String, folder: MailFolder, messages: List<MailSummary>)
    fun loadMessageBody(accountId: String, messageId: String): Pair<String, List<MailAttachment>>?
    fun saveMessageBody(accountId: String, messageId: String, bodyText: String, attachments: List<MailAttachment>)
    fun clearAll()
}

class InMemoryInboxCachePersistence : InboxCachePersistence {
    private var accounts: List<GoogleMailAccount> = emptyList()
    private val folderCache = LinkedHashMap<String, List<MailSummary>>()
    private val bodyCache = LinkedHashMap<String, Pair<String, List<MailAttachment>>>()

    override fun loadAccounts(): List<GoogleMailAccount> = accounts

    override fun saveAccounts(accounts: List<GoogleMailAccount>) {
        for (grant in retiredGrants(this.accounts, accounts)) {
            folderCache.keys.removeAll { it.startsWith("$grant/") }
            bodyCache.keys.removeAll { it.startsWith("$grant/") }
        }
        this.accounts = accounts
    }

    override fun loadFolderMessages(accountId: String, folder: MailFolder): List<MailSummary> =
        folderCache["$accountId/${folder.name}"].orEmpty()

    override fun saveFolderMessages(accountId: String, folder: MailFolder, messages: List<MailSummary>) {
        folderCache["$accountId/${folder.name}"] = messages
    }

    override fun loadMessageBody(accountId: String, messageId: String): Pair<String, List<MailAttachment>>? =
        bodyCache["$accountId/$messageId"]

    override fun saveMessageBody(
        accountId: String,
        messageId: String,
        bodyText: String,
        attachments: List<MailAttachment>,
    ) {
        bodyCache["$accountId/$messageId"] = bodyText to attachments
    }

    override fun clearAll() {
        accounts = emptyList()
        folderCache.clear()
        bodyCache.clear()
    }
}

class AlphaInboxCacheDatabase private constructor(context: Context, name: String) : SQLiteOpenHelper(
    context.applicationContext, name, null, InboxCacheSchema.DB_VERSION,
) {
    constructor(context: Context, session: ResidentSession) : this(context, "${session.ownerScope}_${InboxCacheSchema.DB_NAME}")

    companion object {
        internal fun forget(context: Context, request: MailRevocation) {
            val name = "${request.owner}_${InboxCacheSchema.DB_NAME}"
            if (!context.getDatabasePath(name).exists()) return
            AlphaInboxCacheDatabase(context, name).use { helper ->
                val store = SqliteInboxCachePersistence(helper)
                helper.writableDatabase.transaction {
                    val before = store.loadAccounts()
                    val kept = before.filterNot { request.matches(it.connectionId, it.linkedAt, it.email) }
                    if (kept.size != before.size) store.saveAccounts(kept)
                }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(InboxCacheSchema.CREATE_ACCOUNTS_SQL)
        db.execSQL(InboxCacheSchema.CREATE_MESSAGES_SQL)
        db.execSQL(InboxCacheSchema.CREATE_BODIES_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE ${InboxCacheSchema.TABLE_MESSAGES} ADD COLUMN draft_id TEXT")
            } catch (e: SQLiteException) {
                if (e.message?.contains("duplicate column", ignoreCase = true) != true) throw e
            }
        }
        onCreate(db)
    }
}

/** A row must fit Android's 2 MB cursor window to be read back. */
private const val MAX_CACHED_BODY_BYTES = 1_500_000

class SqliteInboxCachePersistence(
    private val dbHelper: AlphaInboxCacheDatabase,
) : InboxCachePersistence {

    override fun loadAccounts(): List<GoogleMailAccount> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<GoogleMailAccount>()
        db.query(
            InboxCacheSchema.TABLE_ACCOUNTS,
            arrayOf("connection_id", "email", "capabilities_json", "linked_at"),
            null,
            null,
            null,
            null,
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += GoogleMailAccount(
                    connectionId = cursor.getString(0),
                    email = cursor.getString(1),
                    connected = true,
                    capabilities = InboxJsonCodec.decodeStringList(cursor.getString(2)),
                    linkedAt = if (cursor.isNull(3)) null else cursor.getString(3),
                )
            }
        }
        return out
    }

    override fun saveAccounts(accounts: List<GoogleMailAccount>) {
        val db = dbHelper.writableDatabase
        db.transaction {
            for (grant in retiredGrants(loadAccounts(), accounts)) {
                db.delete(InboxCacheSchema.TABLE_MESSAGES, "account_id=?", arrayOf(grant))
                db.delete(InboxCacheSchema.TABLE_BODIES, "account_id=?", arrayOf(grant))
            }
            db.delete(InboxCacheSchema.TABLE_ACCOUNTS, null, null)
            for (acc in accounts) {
                val cv = ContentValues().apply {
                    put("connection_id", acc.connectionId)
                    put("email", acc.email)
                    put("capabilities_json", InboxJsonCodec.encodeStringList(acc.capabilities))
                    if (acc.linkedAt == null) putNull("linked_at") else put("linked_at", acc.linkedAt)
                }
                db.insertWithOnConflict(InboxCacheSchema.TABLE_ACCOUNTS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    override fun loadFolderMessages(accountId: String, folder: MailFolder): List<MailSummary> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<MailSummary>()
        db.query(
            InboxCacheSchema.TABLE_MESSAGES,
            arrayOf(
                "message_id", "thread_id", "subject", "sender", "to_json", "cc_json",
                "snippet", "received_at", "labels_json", "is_unread", "is_starred",
                "has_attachments", "history_id", "draft_id",
            ),
            "account_id = ? AND folder = ?",
            arrayOf(accountId, folder.name),
            null,
            null,
            "sort_index ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += MailSummary(
                    id = cursor.getString(0),
                    threadId = cursor.getString(1),
                    subject = cursor.getString(2),
                    from = cursor.getString(3),
                    to = InboxJsonCodec.decodeStringList(cursor.getString(4)),
                    cc = InboxJsonCodec.decodeStringList(cursor.getString(5)),
                    snippet = cursor.getString(6),
                    receivedAt = cursor.getString(7),
                    labels = InboxJsonCodec.decodeStringList(cursor.getString(8)),
                    isUnread = cursor.getInt(9) == 1,
                    isStarred = cursor.getInt(10) == 1,
                    hasAttachments = cursor.getInt(11) == 1,
                    historyId = if (cursor.isNull(12)) null else cursor.getString(12),
                    draftId = if (cursor.isNull(13)) null else cursor.getString(13),
                )
            }
        }
        return out
    }

    override fun saveFolderMessages(accountId: String, folder: MailFolder, messages: List<MailSummary>) {
        val db = dbHelper.writableDatabase
        db.transaction {
            db.delete(
                InboxCacheSchema.TABLE_MESSAGES,
                "account_id = ? AND folder = ?",
                arrayOf(accountId, folder.name),
            )
            messages.take(100).forEachIndexed { idx, msg ->
                val cv = ContentValues().apply {
                    put("cache_key", "$accountId/${folder.name}/${msg.id}")
                    put("account_id", accountId)
                    put("folder", folder.name)
                    put("message_id", msg.id)
                    put("thread_id", msg.threadId)
                    put("subject", msg.subject)
                    put("sender", msg.from)
                    put("to_json", InboxJsonCodec.encodeStringList(msg.to))
                    put("cc_json", InboxJsonCodec.encodeStringList(msg.cc))
                    put("snippet", msg.snippet)
                    put("received_at", msg.receivedAt)
                    put("labels_json", InboxJsonCodec.encodeStringList(msg.labels))
                    put("is_unread", if (msg.isUnread) 1 else 0)
                    put("is_starred", if (msg.isStarred) 1 else 0)
                    put("has_attachments", if (msg.hasAttachments) 1 else 0)
                    if (msg.historyId == null) putNull("history_id") else put("history_id", msg.historyId)
                    if (msg.draftId == null) putNull("draft_id") else put("draft_id", msg.draftId)
                    put("sort_index", idx)
                }
                db.insertWithOnConflict(InboxCacheSchema.TABLE_MESSAGES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    override fun loadMessageBody(accountId: String, messageId: String): Pair<String, List<MailAttachment>>? {
        val db = dbHelper.readableDatabase
        db.query(
            InboxCacheSchema.TABLE_BODIES,
            arrayOf("body_text", "attachments_json"),
            "cache_key = ? AND length(CAST(body_text AS BLOB)) + length(CAST(attachments_json AS BLOB)) <= $MAX_CACHED_BODY_BYTES",
            arrayOf("$accountId/$messageId"),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            val body = cursor.getString(0)
            val attachments = InboxJsonCodec.decodeAttachments(cursor.getString(1))
            return body to attachments
        }
    }

    override fun saveMessageBody(
        accountId: String,
        messageId: String,
        bodyText: String,
        attachments: List<MailAttachment>,
    ) {
        val cv = ContentValues().apply {
            put("cache_key", "$accountId/$messageId")
            put("account_id", accountId)
            put("message_id", messageId)
            put("body_text", bodyText)
            put("attachments_json", InboxJsonCodec.encodeAttachments(attachments))
            put("cached_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.insertWithOnConflict(
            InboxCacheSchema.TABLE_BODIES,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun clearAll() {
        val db = dbHelper.writableDatabase
        db.transaction {
            db.delete(InboxCacheSchema.TABLE_ACCOUNTS, null, null)
            db.delete(InboxCacheSchema.TABLE_MESSAGES, null, null)
            db.delete(InboxCacheSchema.TABLE_BODIES, null, null)
        }
    }
}
