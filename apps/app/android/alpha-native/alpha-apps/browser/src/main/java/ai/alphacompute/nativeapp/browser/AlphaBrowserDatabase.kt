package ai.alphacompute.nativeapp.browser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine

data class BookmarkEntry(
    val id: String,
    val url: String,
    val title: String,
    val createdEpochMs: Long,
)

data class HistoryEntry(
    val id: String,
    val url: String,
    val title: String,
    val visitedEpochMs: Long,
)

data class PersistedTabEntry(
    val id: String,
    val url: String,
    val title: String,
    val isDesktopMode: Boolean,
    val position: Int,
    val updatedEpochMs: Long,
    val selected: Boolean = false,
)

object BrowserDbSchema {
    const val DB_NAME = "alpha_browser.db"
    const val DB_VERSION = 2
    const val MAX_HISTORY_ENTRIES = 100
    const val MAX_BOOKMARKS = 100

    const val TABLE_BOOKMARKS = "bookmarks"
    const val TABLE_HISTORY = "history"
    const val TABLE_TABS = "tabs"

    const val COL_ID = "id"
    const val COL_URL = "url"
    const val COL_TITLE = "title"
    const val COL_CREATED_MS = "created_epoch_ms"
    const val COL_VISITED_MS = "visited_epoch_ms"
    const val COL_IS_DESKTOP = "is_desktop_mode"
    const val COL_POSITION = "position"
    const val COL_SELECTED = "is_selected"
    const val COL_UPDATED_MS = "updated_epoch_ms"

    val CREATE_BOOKMARKS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_BOOKMARKS (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_URL TEXT NOT NULL UNIQUE,
            $COL_TITLE TEXT NOT NULL,
            $COL_CREATED_MS INTEGER NOT NULL
        )
    """.trimIndent()

    val CREATE_HISTORY_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_HISTORY (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_URL TEXT NOT NULL,
            $COL_TITLE TEXT NOT NULL,
            $COL_VISITED_MS INTEGER NOT NULL
        )
    """.trimIndent()

    val CREATE_TABS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_TABS (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_URL TEXT NOT NULL,
            $COL_TITLE TEXT NOT NULL,
            $COL_IS_DESKTOP INTEGER NOT NULL DEFAULT 0,
            $COL_POSITION INTEGER NOT NULL DEFAULT 0,
            $COL_SELECTED INTEGER NOT NULL DEFAULT 0,
            $COL_UPDATED_MS INTEGER NOT NULL
        )
    """.trimIndent()
}

enum class BrowserLibraryStatus { READY, FAILED, RETRYING, DAMAGED }

data class BrowserLibraryRead(
    val status: BrowserLibraryStatus,
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
) {
    companion object {
        fun load(
            bookmarks: () -> List<BookmarkEntry>,
            history: () -> List<HistoryEntry>,
        ): BrowserLibraryRead = try {
            val saved = bookmarks()
            val damaged = saved.any { it.id.isBlank() || BrowserUrlEngine.sanitizeWebUrl(it.url) == null } ||
                saved.distinctBy { it.url }.size != saved.size
            BrowserLibraryRead(
                if (damaged) BrowserLibraryStatus.DAMAGED else BrowserLibraryStatus.READY,
                saved,
                history().take(BrowserDbSchema.MAX_HISTORY_ENTRIES),
            )
        } catch (_: Exception) {
            BrowserLibraryRead(BrowserLibraryStatus.FAILED)
        }
    }
}

interface BrowserPersistence {
    suspend fun retryLibrary(): BrowserLibraryRead = BrowserLibraryRead.load(::loadBookmarks, ::loadHistory)
    fun replaceDamagedBookmarks(expected: List<BookmarkEntry>): Boolean
    fun loadBookmarks(): List<BookmarkEntry>
    fun upsertBookmark(entry: BookmarkEntry)
    fun deleteBookmarkByUrl(url: String)

    fun loadHistory(): List<HistoryEntry>
    fun recordHistory(entry: HistoryEntry)
    fun historyIds(window: LongRange?): Set<String> = loadHistory()
        .filter { window == null || it.visitedEpochMs in window }.mapTo(mutableSetOf()) { it.id }
    fun deleteHistoryEntries(ids: Set<String>)
    fun clearHistoryAndTabs()

    fun loadTabs(): List<PersistedTabEntry>
    fun replaceTabs(tabs: List<PersistedTabEntry>)
    fun updateTabs(previous: List<PersistedTabEntry>, tabs: List<PersistedTabEntry>) = replaceTabs(tabs)
}

class InMemoryBrowserPersistence : BrowserPersistence {
    private val bookmarks = LinkedHashMap<String, BookmarkEntry>()
    private val history = ArrayList<HistoryEntry>()
    private val tabs = ArrayList<PersistedTabEntry>()

    override fun loadBookmarks(): List<BookmarkEntry> =
        bookmarks.values.sortedByDescending { it.createdEpochMs }

    override fun replaceDamagedBookmarks(expected: List<BookmarkEntry>): Boolean {
        if (expected != loadBookmarks()) return false
        bookmarks.clear()
        return true
    }

    override fun upsertBookmark(entry: BookmarkEntry) {
        bookmarks[entry.url] = entry
    }

    override fun deleteBookmarkByUrl(url: String) {
        bookmarks.remove(url)
    }

    override fun loadHistory(): List<HistoryEntry> =
        history.sortedByDescending { it.visitedEpochMs }

    override fun recordHistory(entry: HistoryEntry) {
        history.removeAll { it.url == entry.url }
        history.add(0, entry)
        if (history.size > BrowserDbSchema.MAX_HISTORY_ENTRIES) {
            history.subList(BrowserDbSchema.MAX_HISTORY_ENTRIES, history.size).clear()
        }
    }

    override fun deleteHistoryEntries(ids: Set<String>) {
        history.removeAll { it.id in ids }
    }

    override fun clearHistoryAndTabs() {
        history.clear()
        tabs.clear()
    }

    override fun loadTabs(): List<PersistedTabEntry> =
        tabs.sortedBy { it.position }

    override fun replaceTabs(tabs: List<PersistedTabEntry>) {
        this.tabs.clear()
        this.tabs.addAll(tabs)
    }
}

class AlphaBrowserDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    BrowserDbSchema.DB_NAME,
    null,
    BrowserDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(BrowserDbSchema.CREATE_BOOKMARKS_TABLE_SQL)
        db.execSQL(BrowserDbSchema.CREATE_HISTORY_TABLE_SQL)
        db.execSQL(BrowserDbSchema.CREATE_TABS_TABLE_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE ${BrowserDbSchema.TABLE_TABS} ADD COLUMN ${BrowserDbSchema.COL_SELECTED} INTEGER NOT NULL DEFAULT 0")
        }
    }
}

class SqliteBrowserPersistence(
    private val dbHelper: AlphaBrowserDatabase,
) : BrowserPersistence {

    private val reading = AtomicBoolean()

    // Cancellation releases the UI immediately and also interrupts a pending SQLite scan.
    // Do not queue a second scan while the prior one is still unwinding.
    override suspend fun retryLibrary(): BrowserLibraryRead = suspendCancellableCoroutine { result ->
        if (!reading.compareAndSet(false, true)) {
            result.resume(BrowserLibraryRead(BrowserLibraryStatus.FAILED))
            return@suspendCancellableCoroutine
        }
        val signal = CancellationSignal()
        result.invokeOnCancellation { signal.cancel() }
        Dispatchers.IO.asExecutor().execute {
            val read = try {
                BrowserLibraryRead.load({ loadBookmarks(signal) }, { loadHistory(signal) })
            } finally {
                reading.set(false)
            }
            if (result.isActive) result.resume(read)
        }
    }

    override fun replaceDamagedBookmarks(expected: List<BookmarkEntry>): Boolean {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            if (expected != loadBookmarks()) return false
            db.delete(BrowserDbSchema.TABLE_BOOKMARKS, null, null)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    override fun loadBookmarks(): List<BookmarkEntry> = loadBookmarks(null)

    private fun loadBookmarks(signal: CancellationSignal?): List<BookmarkEntry> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<BookmarkEntry>()
        db.query(
            false,
            BrowserDbSchema.TABLE_BOOKMARKS,
            arrayOf(
                BrowserDbSchema.COL_ID,
                BrowserDbSchema.COL_URL,
                BrowserDbSchema.COL_TITLE,
                BrowserDbSchema.COL_CREATED_MS,
            ),
            null,
            null,
            null,
            null,
            "${BrowserDbSchema.COL_CREATED_MS} DESC, rowid DESC",
            null,
            signal,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += BookmarkEntry(
                    id = cursor.getString(0),
                    url = cursor.getString(1),
                    title = cursor.getString(2),
                    createdEpochMs = cursor.getLong(3),
                )
            }
        }
        return out
    }

    override fun upsertBookmark(entry: BookmarkEntry) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put(BrowserDbSchema.COL_ID, entry.id)
            put(BrowserDbSchema.COL_URL, entry.url)
            put(BrowserDbSchema.COL_TITLE, entry.title)
            put(BrowserDbSchema.COL_CREATED_MS, entry.createdEpochMs)
        }
        db.insertWithOnConflict(
            BrowserDbSchema.TABLE_BOOKMARKS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun deleteBookmarkByUrl(url: String) {
        val db = dbHelper.writableDatabase
        db.delete(
            BrowserDbSchema.TABLE_BOOKMARKS,
            "${BrowserDbSchema.COL_URL} = ?",
            arrayOf(url),
        )
    }

    override fun loadHistory(): List<HistoryEntry> = loadHistory(null)

    private fun loadHistory(signal: CancellationSignal?): List<HistoryEntry> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<HistoryEntry>()
        db.query(
            false,
            BrowserDbSchema.TABLE_HISTORY,
            arrayOf(
                BrowserDbSchema.COL_ID,
                BrowserDbSchema.COL_URL,
                BrowserDbSchema.COL_TITLE,
                BrowserDbSchema.COL_VISITED_MS,
            ),
            null,
            null,
            null,
            null,
            "${BrowserDbSchema.COL_VISITED_MS} DESC, rowid DESC",
            BrowserDbSchema.MAX_HISTORY_ENTRIES.toString(),
            signal,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += HistoryEntry(
                    id = cursor.getString(0),
                    url = cursor.getString(1),
                    title = cursor.getString(2),
                    visitedEpochMs = cursor.getLong(3),
                )
            }
        }
        return out
    }

    override fun recordHistory(entry: HistoryEntry) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                BrowserDbSchema.TABLE_HISTORY,
                "${BrowserDbSchema.COL_URL} = ?",
                arrayOf(entry.url),
            )
            val values = ContentValues().apply {
                put(BrowserDbSchema.COL_ID, entry.id)
                put(BrowserDbSchema.COL_URL, entry.url)
                put(BrowserDbSchema.COL_TITLE, entry.title)
                put(BrowserDbSchema.COL_VISITED_MS, entry.visitedEpochMs)
            }
            db.insertWithOnConflict(
                BrowserDbSchema.TABLE_HISTORY,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.execSQL(
                """
                DELETE FROM ${BrowserDbSchema.TABLE_HISTORY}
                WHERE ${BrowserDbSchema.COL_ID} NOT IN (
                    SELECT ${BrowserDbSchema.COL_ID} FROM ${BrowserDbSchema.TABLE_HISTORY}
                    ORDER BY ${BrowserDbSchema.COL_VISITED_MS} DESC, rowid DESC
                    LIMIT ${BrowserDbSchema.MAX_HISTORY_ENTRIES}
                )
                """.trimIndent(),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Includes older stored visits beyond the display limit, identified once before confirmation. */
    override fun historyIds(window: LongRange?): Set<String> {
        val ids = mutableSetOf<String>()
        dbHelper.readableDatabase.query(
            BrowserDbSchema.TABLE_HISTORY,
            arrayOf(BrowserDbSchema.COL_ID),
            window?.let { "${BrowserDbSchema.COL_VISITED_MS} BETWEEN ? AND ?" },
            window?.let { arrayOf(it.first.toString(), it.last.toString()) },
            null, null, null,
        ).use { cursor ->
            while (cursor.moveToNext()) ids.add(cursor.getString(0))
        }
        return ids
    }

    override fun deleteHistoryEntries(ids: Set<String>) {
        if (ids.isEmpty()) return
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            ids.chunked(BrowserDbSchema.MAX_HISTORY_ENTRIES).forEach { batch ->
                val slots = batch.joinToString(",") { "?" }
                db.delete(BrowserDbSchema.TABLE_HISTORY, "${BrowserDbSchema.COL_ID} IN ($slots)", batch.toTypedArray())
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun clearHistoryAndTabs() {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete(BrowserDbSchema.TABLE_HISTORY, null, null)
            db.delete(BrowserDbSchema.TABLE_TABS, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun loadTabs(): List<PersistedTabEntry> {
        val db = dbHelper.readableDatabase
        val out = mutableListOf<PersistedTabEntry>()
        db.query(
            BrowserDbSchema.TABLE_TABS,
            arrayOf(
                BrowserDbSchema.COL_ID,
                BrowserDbSchema.COL_URL,
                BrowserDbSchema.COL_TITLE,
                BrowserDbSchema.COL_IS_DESKTOP,
                BrowserDbSchema.COL_POSITION,
                BrowserDbSchema.COL_UPDATED_MS,
                BrowserDbSchema.COL_SELECTED,
            ),
            null,
            null,
            null,
            null,
            "${BrowserDbSchema.COL_POSITION} ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += PersistedTabEntry(
                    id = cursor.getString(0),
                    url = cursor.getString(1),
                    title = cursor.getString(2),
                    isDesktopMode = cursor.getInt(3) == 1,
                    position = cursor.getInt(4),
                    updatedEpochMs = cursor.getLong(5),
                    selected = cursor.getInt(6) == 1,
                )
            }
        }
        return out
    }

    override fun replaceTabs(tabs: List<PersistedTabEntry>) = updateTabs(loadTabs(), tabs)

    override fun updateTabs(previous: List<PersistedTabEntry>, tabs: List<PersistedTabEntry>) {
        val old = previous.associateBy { it.id }
        val retained = tabs.mapTo(mutableSetOf()) { it.id }
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (id in old.keys) {
                if (id !in retained) db.delete(BrowserDbSchema.TABLE_TABS, "${BrowserDbSchema.COL_ID}=?", arrayOf(id))
            }
            for (tab in tabs) {
                if (old[tab.id] == tab) continue
                val values = ContentValues().apply {
                    put(BrowserDbSchema.COL_ID, tab.id)
                    put(BrowserDbSchema.COL_URL, tab.url)
                    put(BrowserDbSchema.COL_TITLE, tab.title)
                    put(BrowserDbSchema.COL_IS_DESKTOP, if (tab.isDesktopMode) 1 else 0)
                    put(BrowserDbSchema.COL_POSITION, tab.position)
                    put(BrowserDbSchema.COL_UPDATED_MS, tab.updatedEpochMs)
                    put(BrowserDbSchema.COL_SELECTED, if (tab.selected) 1 else 0)
                }
                check(db.replaceOrThrow(BrowserDbSchema.TABLE_TABS, null, values) != -1L)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
