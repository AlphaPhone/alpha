package ai.alphacompute.nativeapp.reminders

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

object RemindersDbSchema {
    const val DB_NAME = "alpha_reminders.db"
    const val DB_VERSION = 3

    const val TABLE_LISTS = "reminder_lists"
    const val TABLE_ITEMS = "reminder_items"

    const val COL_LIST_ID = "id"
    const val COL_LIST_NAME = "name"
    const val COL_LIST_COLOR = "color"
    const val COL_LIST_ICON = "icon"
    const val COL_LIST_IS_DEFAULT = "is_default"
    const val COL_LIST_ORDER = "sort_order"
    const val COL_LIST_CREATED = "created_at_ms"
    const val COL_LIST_UPDATED = "updated_at_ms"

    const val COL_ID = "id"
    const val COL_ITEM_LIST_ID = "list_id"
    const val COL_TITLE = "title"
    const val COL_NOTES = "notes"
    const val COL_DUE_DATE = "due_date"
    const val COL_DUE_MINUTE = "due_minute"
    const val COL_ALERT_MINUTES = "alert_minutes"
    const val COL_RECURRENCE = "recurrence"
    const val COL_PRIORITY = "priority"
    const val COL_FLAGGED = "flagged"
    const val COL_SUBTASKS_JSON = "subtasks_json"
    const val COL_COMPLETED = "completed"
    const val COL_HISTORY = "completion_history"
    const val COL_COMPLETED_AT_MS = "completed_at_ms"
    const val COL_SNOOZED_UNTIL_MS = "snoozed_until_ms"
    const val COL_NOTIFIED_AT_MS = "notified_at_ms"
    const val COL_AGENT_TASK_ID = "agent_task_id"
    const val COL_REVISION = "revision"
    const val COL_CREATED_AT_MS = "created_at_ms"
    const val COL_UPDATED_AT_MS = "updated_at_ms"

    val CREATE_LISTS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_LISTS (
            $COL_LIST_ID TEXT PRIMARY KEY NOT NULL,
            $COL_LIST_NAME TEXT NOT NULL,
            $COL_LIST_COLOR TEXT NOT NULL DEFAULT 'accent',
            $COL_LIST_ICON TEXT NOT NULL DEFAULT 'list',
            $COL_LIST_IS_DEFAULT INTEGER NOT NULL DEFAULT 0,
            $COL_LIST_ORDER INTEGER NOT NULL DEFAULT 0,
            $COL_LIST_CREATED INTEGER NOT NULL,
            $COL_LIST_UPDATED INTEGER NOT NULL
        )
    """.trimIndent()

    val CREATE_ITEMS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_ITEMS (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_ITEM_LIST_ID TEXT NOT NULL DEFAULT '$DEFAULT_REMINDER_LIST_ID',
            $COL_TITLE TEXT NOT NULL,
            $COL_NOTES TEXT NOT NULL DEFAULT '',
            $COL_DUE_DATE TEXT,
            $COL_DUE_MINUTE INTEGER,
            $COL_ALERT_MINUTES INTEGER,
            $COL_RECURRENCE TEXT NOT NULL DEFAULT 'none',
            $COL_PRIORITY TEXT NOT NULL DEFAULT 'none',
            $COL_FLAGGED INTEGER NOT NULL DEFAULT 0,
            $COL_SUBTASKS_JSON TEXT NOT NULL DEFAULT '[]',
            $COL_COMPLETED INTEGER NOT NULL DEFAULT 0,
            $COL_HISTORY TEXT NOT NULL DEFAULT '[]',
            $COL_COMPLETED_AT_MS INTEGER,
            $COL_SNOOZED_UNTIL_MS INTEGER,
            $COL_NOTIFIED_AT_MS INTEGER,
            $COL_AGENT_TASK_ID TEXT,
            $COL_REVISION INTEGER NOT NULL DEFAULT 1,
            $COL_CREATED_AT_MS INTEGER NOT NULL,
            $COL_UPDATED_AT_MS INTEGER NOT NULL
        )
    """.trimIndent()

    fun defaultList(nowMs: Long = System.currentTimeMillis()): ReminderList = ReminderList(
        id = DEFAULT_REMINDER_LIST_ID,
        name = DEFAULT_REMINDER_LIST_NAME,
        color = "blue",
        icon = "list",
        isDefault = true,
        order = 0,
        createdAtMs = nowMs,
        updatedAtMs = nowMs,
    )
}

/** Last authoritative remote versions, kept apart from newer local edits and unsent creations. */
data class ReminderRevisions(
    val version: Int = -1,
    val items: Map<String, Int> = emptyMap(),
    val lists: Map<String, Long> = emptyMap(),
) {
    constructor(snapshot: RemindersSnapshot) : this(
        snapshot.version,
        snapshot.items.associate { it.id to it.revision },
        snapshot.lists.associate { it.id to it.updatedAtMs },
    )
}

// spec/app/calendar/index.md, "Only the owner can complete or reschedule a selected reminder"
enum class UndoSource(val slot: Int) { REMINDERS(1), CALENDAR(2) }

interface RemindersPersistence {
    fun <T> atomic(change: () -> T): T
    fun loadUndo(source: UndoSource = UndoSource.REMINDERS): CompletionUndo?
    fun saveUndo(undo: CompletionUndo?, source: UndoSource = UndoSource.REMINDERS)
    fun loadRevisions(): ReminderRevisions
    fun commitSnapshot(lists: List<ReminderList>, items: List<ReminderItem>, revisions: ReminderRevisions)
    fun loadLists(): List<ReminderList>
    fun loadItems(): List<ReminderItem>
    fun upsertList(list: ReminderList)
    fun deleteList(listId: String)
    fun replaceAllLists(lists: List<ReminderList>)
    fun upsertItem(item: ReminderItem)
    fun replaceCurrentItem(before: ReminderItem, after: ReminderItem, confirmedVersion: Int? = null): Boolean
    fun replaceAllItems(items: List<ReminderItem>)
    fun deleteCurrentItem(before: ReminderItem): Boolean
}

/** The agent creates its default list with its store, so another creation time is a new store, whose versions start again. */
internal fun RemindersPersistence.revisionsBefore(snapshot: RemindersSnapshot?): ReminderRevisions {
    fun created(lists: List<ReminderList>) = lists.firstOrNull { it.id == DEFAULT_REMINDER_LIST_ID }?.createdAtMs
    val known = loadRevisions()
    val store = created(snapshot?.lists.orEmpty()) ?: return known
    return if (created(loadLists()) == store) known else known.copy(version = -1)
}

class InMemoryRemindersPersistence : RemindersPersistence {
    override fun <T> atomic(change: () -> T): T = synchronized(this, change)
    private val held = mutableMapOf<UndoSource, CompletionUndo>()
    override fun loadUndo(source: UndoSource) = held[source]
    override fun saveUndo(undo: CompletionUndo?, source: UndoSource) {
        if (undo == null) held.remove(source) else held[source] = undo
    }
    private var remote = ReminderRevisions()
    override fun loadRevisions() = remote

    override fun commitSnapshot(lists: List<ReminderList>, items: List<ReminderItem>, revisions: ReminderRevisions) {
        replaceAllLists(lists)
        replaceAllItems(items)
        remote = revisions
    }

    private val lists = LinkedHashMap<String, ReminderList>()
    private val items = LinkedHashMap<String, ReminderItem>()

    override fun loadLists(): List<ReminderList> {
        if (!lists.containsKey(DEFAULT_REMINDER_LIST_ID)) {
            lists[DEFAULT_REMINDER_LIST_ID] = RemindersDbSchema.defaultList()
        }
        return lists.values.sortedBy { it.order }
    }

    override fun loadItems(): List<ReminderItem> = items.values.sortedByDescending { it.updatedAtMs }

    override fun upsertList(list: ReminderList) {
        lists[list.id] = list
    }

    override fun deleteList(listId: String) {
        if (listId != DEFAULT_REMINDER_LIST_ID) {
            lists.remove(listId)
        }
    }

    override fun replaceAllLists(lists: List<ReminderList>) {
        this.lists.clear()
        lists.forEach { this.lists[it.id] = it }
        if (!this.lists.containsKey(DEFAULT_REMINDER_LIST_ID)) {
            this.lists[DEFAULT_REMINDER_LIST_ID] = RemindersDbSchema.defaultList()
        }
    }

    override fun upsertItem(item: ReminderItem) {
        items[item.id] = item
    }

    @Synchronized
    override fun replaceCurrentItem(before: ReminderItem, after: ReminderItem, confirmedVersion: Int?): Boolean {
        if (before.id != after.id || items[before.id] != before) return false
        if (confirmedVersion != null) {
            if (confirmedVersion < remote.version) return false
            remote = remote.copy(version = confirmedVersion, items = remote.items + (after.id to after.revision))
        }
        upsertItem(after)
        return true
    }

    override fun replaceAllItems(items: List<ReminderItem>) {
        this.items.clear()
        items.forEach { this.items[it.id] = it }
    }

    override fun deleteCurrentItem(before: ReminderItem): Boolean = items.remove(before.id, before)
}

/** Probe existing owner storage without creating a database, migrating it or scheduling its alerts. */
internal fun hasStoredReminders(context: Context, ownerScope: String): Boolean {
    val name = ai.alphacompute.nativeapp.common.ipc.alertDatabaseName(RemindersDbSchema.DB_NAME, ownerScope)
    val file = context.getDatabasePath(name)
    if (!file.exists()) return false
    return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, { _ -> }).use { db ->
        db.rawQuery(
            "SELECT 1 FROM reminder_items UNION ALL SELECT 1 FROM reminder_lists WHERE id != ? LIMIT 1",
            arrayOf(DEFAULT_REMINDER_LIST_ID),
        ).use { it.moveToFirst() }
    }
}

class AlphaRemindersDatabase(context: Context, ownerScope: String? = null) : SQLiteOpenHelper(
    context.applicationContext,
    ai.alphacompute.nativeapp.common.ipc.alertDatabaseName(RemindersDbSchema.DB_NAME, ownerScope),
    null,
    RemindersDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(RemindersDbSchema.CREATE_LISTS_TABLE_SQL)
        db.execSQL(RemindersDbSchema.CREATE_ITEMS_TABLE_SQL)
        db.execSQL("CREATE TABLE IF NOT EXISTS reminder_sync (key TEXT PRIMARY KEY NOT NULL, value INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS reminder_undo (slot INTEGER PRIMARY KEY, held TEXT NOT NULL)")
        val def = RemindersDbSchema.defaultList()
        val cv = ContentValues().apply {
            put(RemindersDbSchema.COL_LIST_ID, def.id)
            put(RemindersDbSchema.COL_LIST_NAME, def.name)
            put(RemindersDbSchema.COL_LIST_COLOR, def.color)
            put(RemindersDbSchema.COL_LIST_ICON, def.icon)
            put(RemindersDbSchema.COL_LIST_IS_DEFAULT, 1)
            put(RemindersDbSchema.COL_LIST_ORDER, 0)
            put(RemindersDbSchema.COL_LIST_CREATED, def.createdAtMs)
            put(RemindersDbSchema.COL_LIST_UPDATED, def.updatedAtMs)
        }
        db.insertWithOnConflict(RemindersDbSchema.TABLE_LISTS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 3) {
            val table = RemindersDbSchema.TABLE_ITEMS
            val history = RemindersDbSchema.COL_HISTORY
            val exists = db.rawQuery("PRAGMA table_info($table)", null).use { rows ->
                val name = rows.getColumnIndexOrThrow("name")
                generateSequence { if (rows.moveToNext()) rows.getString(name) else null }.any { it == history }
            }
            if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $history TEXT NOT NULL DEFAULT '[]'")
        }
    }
}

class SqliteRemindersPersistence(
    private val dbHelper: AlphaRemindersDatabase,
) : RemindersPersistence {

    override fun <T> atomic(change: () -> T): T = dbHelper.writableDatabase.transaction { change() }

    override fun loadUndo(source: UndoSource): CompletionUndo? =
        dbHelper.readableDatabase.rawQuery("SELECT held FROM reminder_undo WHERE slot = ?", arrayOf(source.slot.toString())).use { rows ->
            if (rows.moveToFirst()) CompletionUndo.decode(rows.getString(0)) else null
        }

    override fun saveUndo(undo: CompletionUndo?, source: UndoSource) {
        val db = dbHelper.writableDatabase
        if (undo == null) db.delete("reminder_undo", "slot = ?", arrayOf(source.slot.toString()))
        else db.execSQL("INSERT OR REPLACE INTO reminder_undo(slot,held) VALUES(?,?)", arrayOf(source.slot, undo.encode()))
    }

    override fun loadRevisions(): ReminderRevisions {
        val items = mutableMapOf<String, Int>()
        val lists = mutableMapOf<String, Long>()
        var version = -1
        dbHelper.readableDatabase.rawQuery("SELECT key,value FROM reminder_sync", null).use { rows ->
            while (rows.moveToNext()) {
                val key = rows.getString(0)
                when {
                    key == "version" -> version = rows.getInt(1)
                    key.startsWith("item:") -> items[key.removePrefix("item:")] = rows.getInt(1)
                    key.startsWith("list:") -> lists[key.removePrefix("list:")] = rows.getLong(1)
                }
            }
        }
        return ReminderRevisions(version, items, lists)
    }

    override fun commitSnapshot(lists: List<ReminderList>, items: List<ReminderItem>, revisions: ReminderRevisions) {
        val db = dbHelper.writableDatabase
        db.transaction {
            replaceAllLists(lists)
            replaceAllItems(items)
            db.delete("reminder_sync", null, null)
            db.compileStatement("INSERT INTO reminder_sync(key,value) VALUES(?,?)").use { stmt ->
                fun save(key: String, value: Long) {
                    stmt.bindString(1, key)
                    stmt.bindLong(2, value)
                    stmt.executeInsert()
                }
                save("version", revisions.version.toLong())
                revisions.items.forEach { (id, revision) -> save("item:$id", revision.toLong()) }
                revisions.lists.forEach { (id, updated) -> save("list:$id", updated) }
            }
        }
    }

    override fun loadLists(): List<ReminderList> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<ReminderList>()
        db.query(
            RemindersDbSchema.TABLE_LISTS,
            arrayOf(
                RemindersDbSchema.COL_LIST_ID,
                RemindersDbSchema.COL_LIST_NAME,
                RemindersDbSchema.COL_LIST_COLOR,
                RemindersDbSchema.COL_LIST_ICON,
                RemindersDbSchema.COL_LIST_IS_DEFAULT,
                RemindersDbSchema.COL_LIST_ORDER,
                RemindersDbSchema.COL_LIST_CREATED,
                RemindersDbSchema.COL_LIST_UPDATED,
            ),
            null,
            null,
            null,
            null,
            "${RemindersDbSchema.COL_LIST_ORDER} ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += ReminderList(
                    id = cursor.getString(0),
                    name = cursor.getString(1),
                    color = cursor.getString(2),
                    icon = cursor.getString(3),
                    isDefault = cursor.getInt(4) == 1,
                    order = cursor.getInt(5),
                    createdAtMs = cursor.getLong(6),
                    updatedAtMs = cursor.getLong(7),
                )
            }
        }
        if (out.none { it.id == DEFAULT_REMINDER_LIST_ID }) {
            val def = RemindersDbSchema.defaultList()
            upsertList(def)
            out.add(0, def)
        }
        return out
    }

    override fun loadItems(): List<ReminderItem> = readItems(null)

    fun loadItem(id: String): ReminderItem? = readItems(id).singleOrNull()

    private fun readItems(id: String?): List<ReminderItem> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<ReminderItem>()
        db.query(
            RemindersDbSchema.TABLE_ITEMS,
            arrayOf(
                RemindersDbSchema.COL_ID,
                RemindersDbSchema.COL_ITEM_LIST_ID,
                RemindersDbSchema.COL_TITLE,
                RemindersDbSchema.COL_NOTES,
                RemindersDbSchema.COL_DUE_DATE,
                RemindersDbSchema.COL_DUE_MINUTE,
                RemindersDbSchema.COL_ALERT_MINUTES,
                RemindersDbSchema.COL_RECURRENCE,
                RemindersDbSchema.COL_PRIORITY,
                RemindersDbSchema.COL_FLAGGED,
                RemindersDbSchema.COL_SUBTASKS_JSON,
                RemindersDbSchema.COL_COMPLETED,
                RemindersDbSchema.COL_COMPLETED_AT_MS,
                RemindersDbSchema.COL_SNOOZED_UNTIL_MS,
                RemindersDbSchema.COL_NOTIFIED_AT_MS,
                RemindersDbSchema.COL_AGENT_TASK_ID,
                RemindersDbSchema.COL_REVISION,
                RemindersDbSchema.COL_CREATED_AT_MS,
                RemindersDbSchema.COL_UPDATED_AT_MS,
                RemindersDbSchema.COL_HISTORY,
            ),
            id?.let { "${RemindersDbSchema.COL_ID} = ?" },
            id?.let { arrayOf(it) },
            null,
            null,
            "${RemindersDbSchema.COL_UPDATED_AT_MS} DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += ReminderItem(
                    id = cursor.getString(0),
                    listId = cursor.getString(1),
                    title = cursor.getString(2),
                    notes = cursor.getString(3),
                    dueDate = if (cursor.isNull(4)) null else cursor.getString(4),
                    dueMinute = if (cursor.isNull(5)) null else cursor.getInt(5),
                    alertMinutes = if (cursor.isNull(6)) null else cursor.getInt(6),
                    recurrence = ReminderRecurrence.fromWire(cursor.getString(7)),
                    priority = ReminderPriority.fromWire(cursor.getString(8)),
                    flagged = cursor.getInt(9) == 1,
                    subtasks = RemindersJsonCodec.deserializeSubtasks(cursor.getString(10)),
                    completed = cursor.getInt(11) == 1,
                    completedAtMs = if (cursor.isNull(12)) null else cursor.getLong(12),
                    snoozedUntilMs = if (cursor.isNull(13)) null else cursor.getLong(13),
                    notifiedAtMs = if (cursor.isNull(14)) null else cursor.getLong(14),
                    agentTaskId = if (cursor.isNull(15)) null else cursor.getString(15),
                    revision = cursor.getInt(16).coerceAtLeast(1),
                    createdAtMs = cursor.getLong(17),
                    updatedAtMs = cursor.getLong(18),
                    history = requireNotNull(RemindersJsonCodec.decodeHistory(cursor.getString(19))),
                )
            }
        }
        return out
    }

    override fun upsertList(list: ReminderList) {
        dbHelper.writableDatabase.insertWithOnConflict(
            RemindersDbSchema.TABLE_LISTS,
            null,
            listToValues(list),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun deleteList(listId: String) {
        if (listId == DEFAULT_REMINDER_LIST_ID) return
        dbHelper.writableDatabase.delete(
            RemindersDbSchema.TABLE_LISTS,
            "${RemindersDbSchema.COL_LIST_ID} = ?",
            arrayOf(listId),
        )
    }

    override fun replaceAllLists(lists: List<ReminderList>) {
        val db = dbHelper.writableDatabase
        db.transaction {
            db.delete(RemindersDbSchema.TABLE_LISTS, null, null)
            val effective = if (lists.any { it.id == DEFAULT_REMINDER_LIST_ID }) {
                lists
            } else {
                listOf(RemindersDbSchema.defaultList()) + lists
            }
            effective.forEachIndexed { idx, list ->
                db.insertOrThrow(RemindersDbSchema.TABLE_LISTS, null, listToValues(list.copy(order = idx)))
            }
        }
    }

    override fun upsertItem(item: ReminderItem) {
        dbHelper.writableDatabase.insertWithOnConflict(
            RemindersDbSchema.TABLE_ITEMS,
            null,
            itemToValues(item),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun replaceCurrentItem(before: ReminderItem, after: ReminderItem, confirmedVersion: Int?): Boolean {
        if (before.id != after.id) return false
        val db = dbHelper.writableDatabase
        return db.transaction {
            if (loadItem(before.id) != before) return false
            if (confirmedVersion != null) {
                db.rawQuery("SELECT value FROM reminder_sync WHERE key = 'version'", null).use { rows ->
                    if (rows.moveToFirst() && rows.getInt(0) > confirmedVersion) return false
                }
                db.execSQL("INSERT OR REPLACE INTO reminder_sync(key,value) VALUES('version',?)", arrayOf(confirmedVersion))
                db.execSQL("INSERT OR REPLACE INTO reminder_sync(key,value) VALUES(?,?)", arrayOf("item:${after.id}", after.revision))
            }
            db.replaceOrThrow(RemindersDbSchema.TABLE_ITEMS, null, itemToValues(after))
            true
        }
    }

    override fun replaceAllItems(items: List<ReminderItem>) {
        val db = dbHelper.writableDatabase
        db.transaction {
            db.delete(RemindersDbSchema.TABLE_ITEMS, null, null)
            items.forEach { item ->
                db.insertOrThrow(RemindersDbSchema.TABLE_ITEMS, null, itemToValues(item))
            }
        }
    }

    override fun deleteCurrentItem(before: ReminderItem): Boolean {
        val db = dbHelper.writableDatabase
        return db.transaction {
            loadItem(before.id) == before &&
                db.delete(RemindersDbSchema.TABLE_ITEMS, "${RemindersDbSchema.COL_ID} = ?", arrayOf(before.id)) == 1
        }
    }

    private fun listToValues(list: ReminderList): ContentValues = ContentValues().apply {
        put(RemindersDbSchema.COL_LIST_ID, list.id)
        put(RemindersDbSchema.COL_LIST_NAME, list.name)
        put(RemindersDbSchema.COL_LIST_COLOR, list.color)
        put(RemindersDbSchema.COL_LIST_ICON, list.icon)
        put(RemindersDbSchema.COL_LIST_IS_DEFAULT, if (list.isDefault) 1 else 0)
        put(RemindersDbSchema.COL_LIST_ORDER, list.order)
        put(RemindersDbSchema.COL_LIST_CREATED, list.createdAtMs)
        put(RemindersDbSchema.COL_LIST_UPDATED, list.updatedAtMs)
    }

    private fun itemToValues(item: ReminderItem): ContentValues = ContentValues().apply {
        put(RemindersDbSchema.COL_ID, item.id)
        put(RemindersDbSchema.COL_ITEM_LIST_ID, item.listId)
        put(RemindersDbSchema.COL_TITLE, item.title)
        put(RemindersDbSchema.COL_NOTES, item.notes)
        if (item.dueDate == null) putNull(RemindersDbSchema.COL_DUE_DATE) else put(RemindersDbSchema.COL_DUE_DATE, item.dueDate)
        if (item.dueMinute == null) putNull(RemindersDbSchema.COL_DUE_MINUTE) else put(RemindersDbSchema.COL_DUE_MINUTE, item.dueMinute)
        if (item.alertMinutes == null) putNull(RemindersDbSchema.COL_ALERT_MINUTES) else put(RemindersDbSchema.COL_ALERT_MINUTES, item.alertMinutes)
        put(RemindersDbSchema.COL_RECURRENCE, item.recurrence.wire)
        put(RemindersDbSchema.COL_PRIORITY, item.priority.wire)
        put(RemindersDbSchema.COL_FLAGGED, if (item.flagged) 1 else 0)
        put(RemindersDbSchema.COL_SUBTASKS_JSON, RemindersJsonCodec.serializeSubtasks(item.subtasks))
        put(RemindersDbSchema.COL_COMPLETED, if (item.completed) 1 else 0)
        if (item.completedAtMs == null) putNull(RemindersDbSchema.COL_COMPLETED_AT_MS) else put(RemindersDbSchema.COL_COMPLETED_AT_MS, item.completedAtMs)
        if (item.snoozedUntilMs == null) putNull(RemindersDbSchema.COL_SNOOZED_UNTIL_MS) else put(RemindersDbSchema.COL_SNOOZED_UNTIL_MS, item.snoozedUntilMs)
        if (item.notifiedAtMs == null) putNull(RemindersDbSchema.COL_NOTIFIED_AT_MS) else put(RemindersDbSchema.COL_NOTIFIED_AT_MS, item.notifiedAtMs)
        if (item.agentTaskId == null) putNull(RemindersDbSchema.COL_AGENT_TASK_ID) else put(RemindersDbSchema.COL_AGENT_TASK_ID, item.agentTaskId)
        put(RemindersDbSchema.COL_REVISION, item.revision)
        put(RemindersDbSchema.COL_HISTORY, RemindersJsonCodec.encodeHistory(item.history))
        put(RemindersDbSchema.COL_CREATED_AT_MS, item.createdAtMs)
        put(RemindersDbSchema.COL_UPDATED_AT_MS, item.updatedAtMs)
    }
}
