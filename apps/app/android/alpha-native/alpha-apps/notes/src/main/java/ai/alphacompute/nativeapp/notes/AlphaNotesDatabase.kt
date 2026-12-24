package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

/**
 * Pure-Kotlin SQLite schema contract & checklist serializer for `AlphaNotesDatabase`
 * so DDL and JSON checklist persistence are 100% JVM unit-testable.
 */
object NotesDbSchema {
    const val DB_NAME = "alpha_notes.db"
    const val DB_VERSION = 4

    const val TABLE_NOTES = "notes"
    const val TABLE_TRASH = "trash"
    const val COL_DELETED_AT = "deleted_at"
    const val TABLE_META = "meta"
    const val TABLE_FOLDERS = "folders"

    const val COL_ID = "id"
    const val COL_TITLE = "title"
    const val COL_BODY = "body"
    const val COL_CHECKLIST_JSON = "checklist_json"
    const val COL_IS_PINNED = "is_pinned"
    const val COL_TINT = "tint"
    const val COL_UPDATED_EPOCH_SEC = "updated_epoch_sec"
    const val COL_EDITED_LABEL = "edited_label"
    const val COL_VOICE_CLIPS_JSON = "voice_clips_json"
    const val COL_FOLDER_ID = "folder_id"

    const val COL_META_KEY = "key"
    const val COL_META_VALUE = "value"
    const val META_KEY_SEEDED = "seeded"

    const val COL_FOLDER_PK_ID = "id"
    const val COL_FOLDER_NAME = "name"
    const val COL_FOLDER_CREATED_EPOCH_SEC = "created_epoch_sec"

    private val noteColumns = """
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_TITLE TEXT NOT NULL,
            $COL_BODY TEXT NOT NULL,
            $COL_CHECKLIST_JSON TEXT NOT NULL,
            $COL_IS_PINNED INTEGER NOT NULL DEFAULT 0,
            $COL_TINT TEXT NOT NULL DEFAULT 'DEFAULT',
            $COL_UPDATED_EPOCH_SEC INTEGER NOT NULL,
            $COL_EDITED_LABEL TEXT NOT NULL,
            $COL_VOICE_CLIPS_JSON TEXT NOT NULL DEFAULT '[]',
            $COL_FOLDER_ID TEXT DEFAULT NULL
    """.trimIndent()
    val CREATE_NOTES_TABLE_SQL = "CREATE TABLE IF NOT EXISTS $TABLE_NOTES ($noteColumns)"
    val CREATE_TRASH_TABLE_SQL = "CREATE TABLE IF NOT EXISTS $TABLE_TRASH ($noteColumns, $COL_DELETED_AT TEXT NOT NULL)"

    val ALTER_ADD_VOICE_CLIPS_SQL =
        "ALTER TABLE $TABLE_NOTES ADD COLUMN $COL_VOICE_CLIPS_JSON TEXT NOT NULL DEFAULT '[]'"

    val ALTER_ADD_FOLDER_ID_SQL =
        "ALTER TABLE $TABLE_NOTES ADD COLUMN $COL_FOLDER_ID TEXT DEFAULT NULL"

    val CREATE_META_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_META (
            $COL_META_KEY TEXT PRIMARY KEY NOT NULL,
            $COL_META_VALUE TEXT NOT NULL
        )
    """.trimIndent()

    val CREATE_FOLDERS_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_FOLDERS (
            $COL_FOLDER_PK_ID TEXT PRIMARY KEY NOT NULL,
            $COL_FOLDER_NAME TEXT NOT NULL,
            $COL_FOLDER_CREATED_EPOCH_SEC INTEGER NOT NULL DEFAULT 0
        )
    """.trimIndent()

    fun serializeChecklist(items: List<ChecklistItem>): String {
        if (items.isEmpty()) return "[]"
        return items.joinToString(prefix = "[", postfix = "]") { item ->
            """{"id":"${BinderJsonCodec.escape(item.id)}","text":"${BinderJsonCodec.escape(item.text)}","checked":${item.checked}}"""
        }
    }

    fun deserializeChecklist(json: String?): List<ChecklistItem> {
        if (json.isNullOrBlank() || json.trim() == "[]") return emptyList()
        return splitTopLevelObjects(json).mapNotNull { obj ->
            val id = BinderJsonCodec.extractStringField(obj, "id") ?: return@mapNotNull null
            val text = extractStringAllowEmpty(obj, "text") ?: ""
            val checked = extractBooleanField(obj, "checked")
            ChecklistItem(id = id, text = text, checked = checked)
        }.withUniqueIds()
    }

    fun serializeVoiceClips(clips: List<VoiceNoteClip>): String {
        if (clips.isEmpty()) return "[]"
        return clips.joinToString(prefix = "[", postfix = "]") { clip ->
            """{"id":"${BinderJsonCodec.escape(clip.id)}","filePath":"${BinderJsonCodec.escape(clip.filePath)}","durationMs":${clip.durationMs},"createdEpochSec":${clip.createdEpochSec},"transcript":"${BinderJsonCodec.escape(clip.transcript)}","draftTranscript":"${BinderJsonCodec.escape(clip.draftTranscript)}"}"""
        }
    }

    fun deserializeVoiceClips(json: String?): List<VoiceNoteClip> {
        if (json.isNullOrBlank() || json.trim() == "[]") return emptyList()
        return splitTopLevelObjects(json).mapNotNull { obj ->
            val id = BinderJsonCodec.extractStringField(obj, "id") ?: return@mapNotNull null
            val filePath = extractStringAllowEmpty(obj, "filePath") ?: return@mapNotNull null
            val durationMs = extractLongField(obj, "durationMs") ?: 0L
            val createdEpochSec = extractLongField(obj, "createdEpochSec") ?: 0L
            val data = runCatching { org.json.JSONObject(obj) }.getOrNull() ?: return@mapNotNull null
            VoiceNoteClip(
                id = id,
                filePath = filePath,
                durationMs = durationMs,
                createdEpochSec = createdEpochSec,
                transcript = data.opt("transcript") as? String ?: "",
                draftTranscript = data.opt("draftTranscript") as? String ?: "",
            )
        }
    }

    private fun extractLongField(obj: String, key: String): Long? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)""")
        val match = pattern.find(obj) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    fun parseTint(raw: String?): NoteTint {
        return NoteTint.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: NoteTint.DEFAULT
    }

    fun normalizeStoredFolderId(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > NoteFolderRules.MAX_ID_LENGTH || trimmed.contains('\u0000')) {
            return null
        }
        return trimmed
    }

    private fun splitTopLevelObjects(json: String): List<String> {
        val objects = mutableListOf<String>()
        var inString = false
        var escaped = false
        var depth = 0
        var start = -1
        for (i in json.indices) {
            val ch = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth += 1
                }
                '}' -> {
                    if (depth > 0) {
                        depth -= 1
                        if (depth == 0 && start >= 0) {
                            objects += json.substring(start, i + 1)
                            start = -1
                        }
                    }
                }
            }
        }
        return objects
    }

    private fun extractBooleanField(obj: String, key: String): Boolean {
        var i = 0
        while (i < obj.length) {
            if (obj[i] == '"') {
                val endQuote = findStringEnd(obj, i)
                if (endQuote < 0) return false
                val token = BinderJsonCodec.unescape(obj.substring(i + 1, endQuote))
                var cursor = endQuote + 1
                while (cursor < obj.length && obj[cursor].isWhitespace()) cursor += 1
                if (cursor < obj.length && obj[cursor] == ':') {
                    cursor += 1
                    while (cursor < obj.length && obj[cursor].isWhitespace()) cursor += 1
                    if (token == key) {
                        return obj.startsWith("true", cursor)
                    }
                    if (cursor < obj.length && obj[cursor] == '"') {
                        val valEnd = findStringEnd(obj, cursor)
                        if (valEnd < 0) return false
                        i = valEnd + 1
                        continue
                    }
                }
                i = endQuote + 1
            } else {
                i += 1
            }
        }
        return false
    }

    private fun findStringEnd(raw: String, openQuoteIdx: Int): Int {
        var i = openQuoteIdx + 1
        var escaped = false
        while (i < raw.length) {
            val ch = raw[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                return i
            }
            i += 1
        }
        return -1
    }

    private fun extractStringAllowEmpty(json: String, key: String): String? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val match = pattern.find(json) ?: return null
        return BinderJsonCodec.unescape(match.groupValues[1])
    }
}

/**
 * Persistence seam allowing [NotesStore] to run on real Android SQLite in production
 * and an isolated durable in-memory fake in JVM unit tests.
 */
interface NotesPersistence {
    fun loadAll(): List<NoteEntry>
    fun findNote(id: String): NoteEntry? = loadAll().singleOrNull { it.id == id }
    fun loadTrash(): List<TrashedNoteEntry>
    fun putTrash(entry: TrashedNoteEntry)
    fun dropTrash(entry: TrashedNoteEntry)
    fun <T> atomic(operation: () -> T): T
    fun upsert(note: NoteEntry)
    fun upsertAll(notes: List<NoteEntry>)
    fun delete(noteId: String)
    fun loadMeta(key: String): String? = null
    fun putMeta(key: String, value: String) = Unit
    fun loadFolders(): List<NoteFolder> = emptyList()
    fun upsertFolder(folder: NoteFolder) = Unit
    fun upsertFolders(folders: List<NoteFolder>) {
        folders.forEach(::upsertFolder)
    }
    fun deleteFolder(folderId: String) = Unit
}

/**
 * Pure-Kotlin in-memory persistence double for JVM unit tests simulating restart reload.
 */
class InMemoryNotesPersistence : NotesPersistence {
    private val map = LinkedHashMap<String, NoteEntry>()
    private val meta = LinkedHashMap<String, String>()
    private val trash = LinkedHashMap<String, TrashedNoteEntry>()

    override fun loadTrash() = trash.values.sortedByDescending { it.deletedAtIso }
    override fun putTrash(entry: TrashedNoteEntry) {
        check(entry.note.id !in trash)
        trash[entry.note.id] = entry
    }
    override fun dropTrash(entry: TrashedNoteEntry) {
        check(trash.remove(entry.note.id, entry))
    }
    override fun <T> atomic(operation: () -> T): T {
        val notes = map.toMap()
        val deleted = trash.toMap()
        val metadata = meta.toMap()
        return try {
            operation()
        } catch (failure: Throwable) {
            map.clear()
            map.putAll(notes)
            trash.clear()
            trash.putAll(deleted)
            meta.clear()
            meta.putAll(metadata)
            throw failure
        }
    }

    private val folders = LinkedHashMap<String, NoteFolder>()

    override fun loadAll(): List<NoteEntry> = map.values.sortedByDescending { it.updatedEpochSec }
    override fun upsert(note: NoteEntry) { map[note.id] = note }
    override fun upsertAll(notes: List<NoteEntry>) { notes.forEach { map[it.id] = it } }
    override fun delete(noteId: String) { map.remove(noteId) }
    override fun loadMeta(key: String): String? = meta[key]
    override fun putMeta(key: String, value: String) { meta[key] = value }
    override fun loadFolders(): List<NoteFolder> =
        folders.values.sortedWith(compareBy<NoteFolder> { it.createdEpochSec }.thenBy { it.name.lowercase() })
    override fun upsertFolder(folder: NoteFolder) { folders[folder.id] = folder }
    override fun upsertFolders(folders: List<NoteFolder>) { folders.forEach { this.folders[it.id] = it } }
    override fun deleteFolder(folderId: String) { folders.remove(folderId) }
}

/**
 * Real Android `SQLiteOpenHelper` storing notes, folders, pin state, checklists, tints, and timestamps
 * durably in `alpha_notes.db` across `am force-stop` and process kills.
 */
internal fun notesStorageName(name: String, session: ResidentSession?): String =
    if (session == null) name else "${session.ownerScope}_$name"

class AlphaNotesDatabase(context: Context, session: ResidentSession?) : SQLiteOpenHelper(
    context.applicationContext,
    notesStorageName(NotesDbSchema.DB_NAME, session),
    null,
    NotesDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(NotesDbSchema.CREATE_NOTES_TABLE_SQL)
        db.execSQL(NotesDbSchema.CREATE_TRASH_TABLE_SQL)
        db.execSQL(NotesDbSchema.CREATE_META_TABLE_SQL)
        db.execSQL(NotesDbSchema.CREATE_FOLDERS_TABLE_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            runCatching { db.execSQL(NotesDbSchema.ALTER_ADD_VOICE_CLIPS_SQL) }
        }
        if (oldVersion < 3) {
            runCatching { db.execSQL(NotesDbSchema.ALTER_ADD_FOLDER_ID_SQL) }
        }
    }
}

class SqliteNotesPersistence(
    private val dbHelper: AlphaNotesDatabase,
) : NotesPersistence {

    override fun <T> atomic(operation: () -> T): T = dbHelper.writableDatabase.transaction { operation() }

    override fun putTrash(entry: TrashedNoteEntry) {
        val values = toContentValues(entry.note).apply { put(NotesDbSchema.COL_DELETED_AT, entry.deletedAtIso) }
        dbHelper.writableDatabase.insertOrThrow(NotesDbSchema.TABLE_TRASH, null, values)
    }

    override fun dropTrash(entry: TrashedNoteEntry) {
        check(dbHelper.writableDatabase.delete(
            NotesDbSchema.TABLE_TRASH,
            "${NotesDbSchema.COL_ID} = ? AND ${NotesDbSchema.COL_DELETED_AT} = ?",
            arrayOf(entry.note.id, entry.deletedAtIso),
        ) == 1)
    }

    override fun loadAll(): List<NoteEntry> = readRows(false) { note, _ -> note }

    override fun findNote(id: String): NoteEntry? = readRows(false, id) { note, _ -> note }.singleOrNull()

    override fun loadTrash(): List<TrashedNoteEntry> =
        readRows(true) { note, deletedAt -> TrashedNoteEntry(note, requireNotNull(deletedAt)) }

    private fun <T> readRows(trash: Boolean, id: String? = null, convert: (NoteEntry, String?) -> T): List<T> {
        val db = dbHelper.readableDatabase
        val results = mutableListOf<T>()
        val columns = arrayOf(
            NotesDbSchema.COL_ID,
            NotesDbSchema.COL_TITLE,
            NotesDbSchema.COL_BODY,
            NotesDbSchema.COL_CHECKLIST_JSON,
            NotesDbSchema.COL_IS_PINNED,
            NotesDbSchema.COL_TINT,
            NotesDbSchema.COL_UPDATED_EPOCH_SEC,
            NotesDbSchema.COL_EDITED_LABEL,
            NotesDbSchema.COL_VOICE_CLIPS_JSON,
            NotesDbSchema.COL_FOLDER_ID,
        )
        db.query(
            if (trash) NotesDbSchema.TABLE_TRASH else NotesDbSchema.TABLE_NOTES,
            if (trash) columns + NotesDbSchema.COL_DELETED_AT else columns,
            if (id == null) null else "id = ?",
            id?.let { arrayOf(it) },
            null,
            null,
            if (trash) "${NotesDbSchema.COL_DELETED_AT} DESC" else "${NotesDbSchema.COL_UPDATED_EPOCH_SEC} DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val rawFolderId = if (cursor.isNull(9)) null else cursor.getString(9)
                val note = NoteEntry(
                    id = cursor.getString(0),
                    title = cursor.getString(1),
                    body = cursor.getString(2),
                    checklist = NotesDbSchema.deserializeChecklist(cursor.getString(3)),
                    isPinned = cursor.getInt(4) == 1,
                    tint = NotesDbSchema.parseTint(cursor.getString(5)),
                    updatedEpochSec = cursor.getLong(6),
                    editedLabel = cursor.getString(7),
                    voiceClips = NotesDbSchema.deserializeVoiceClips(cursor.getString(8)),
                    folderId = NotesDbSchema.normalizeStoredFolderId(rawFolderId),
                )
                results += convert(note, if (trash) cursor.getString(10) else null)
            }
        }
        return results
    }

    override fun upsert(note: NoteEntry) {
        val db = dbHelper.writableDatabase
        db.insertWithOnConflict(
            NotesDbSchema.TABLE_NOTES,
            null,
            toContentValues(note),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun upsertAll(notes: List<NoteEntry>) {
        val db = dbHelper.writableDatabase
        db.transaction {
            notes.forEach { note ->
                db.insertWithOnConflict(
                    NotesDbSchema.TABLE_NOTES,
                    null,
                    toContentValues(note),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        }
    }

    override fun delete(noteId: String) {
        val db = dbHelper.writableDatabase
        db.delete(
            NotesDbSchema.TABLE_NOTES,
            "${NotesDbSchema.COL_ID} = ?",
            arrayOf(noteId),
        )
    }

    override fun loadMeta(key: String): String? {
        val db = dbHelper.readableDatabase
        db.query(
            NotesDbSchema.TABLE_META,
            arrayOf(NotesDbSchema.COL_META_VALUE),
            "${NotesDbSchema.COL_META_KEY} = ?",
            arrayOf(key),
            null,
            null,
            null,
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    override fun putMeta(key: String, value: String) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put(NotesDbSchema.COL_META_KEY, key)
            put(NotesDbSchema.COL_META_VALUE, value)
        }
        val row = db.insertWithOnConflict(NotesDbSchema.TABLE_META, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        if (db.inTransaction()) check(row != -1L)
    }

    override fun loadFolders(): List<NoteFolder> {
        val db = dbHelper.readableDatabase
        val results = mutableListOf<NoteFolder>()
        db.query(
            NotesDbSchema.TABLE_FOLDERS,
            arrayOf(
                NotesDbSchema.COL_FOLDER_PK_ID,
                NotesDbSchema.COL_FOLDER_NAME,
                NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC,
            ),
            null,
            null,
            null,
            null,
            "${NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC} ASC, ${NotesDbSchema.COL_FOLDER_NAME} COLLATE NOCASE ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = NotesDbSchema.normalizeStoredFolderId(cursor.getString(0)) ?: continue
                val name = NoteFolderRules.normalizeName(cursor.getString(1)) ?: continue
                results += NoteFolder(
                    id = id,
                    name = name,
                    createdEpochSec = cursor.getLong(2),
                )
            }
        }
        return results
    }

    override fun upsertFolder(folder: NoteFolder) {
        val db = dbHelper.writableDatabase
        db.insertWithOnConflict(
            NotesDbSchema.TABLE_FOLDERS,
            null,
            toFolderContentValues(folder),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun upsertFolders(folders: List<NoteFolder>) {
        if (folders.isEmpty()) return
        val db = dbHelper.writableDatabase
        db.transaction {
            folders.forEach { folder ->
                db.insertWithOnConflict(
                    NotesDbSchema.TABLE_FOLDERS,
                    null,
                    toFolderContentValues(folder),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        }
    }

    override fun deleteFolder(folderId: String) {
        val db = dbHelper.writableDatabase
        db.delete(
            NotesDbSchema.TABLE_FOLDERS,
            "${NotesDbSchema.COL_FOLDER_PK_ID} = ?",
            arrayOf(folderId),
        )
    }

    private fun toFolderContentValues(folder: NoteFolder): ContentValues = ContentValues().apply {
        put(NotesDbSchema.COL_FOLDER_PK_ID, folder.id)
        put(NotesDbSchema.COL_FOLDER_NAME, folder.name)
        put(NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC, folder.createdEpochSec)
    }

    private fun toContentValues(note: NoteEntry): ContentValues = ContentValues().apply {
        put(NotesDbSchema.COL_ID, note.id)
        put(NotesDbSchema.COL_TITLE, note.title)
        put(NotesDbSchema.COL_BODY, note.body)
        put(NotesDbSchema.COL_CHECKLIST_JSON, NotesDbSchema.serializeChecklist(note.checklist))
        put(NotesDbSchema.COL_IS_PINNED, if (note.isPinned) 1 else 0)
        put(NotesDbSchema.COL_TINT, note.tint.name)
        put(NotesDbSchema.COL_UPDATED_EPOCH_SEC, note.updatedEpochSec)
        put(NotesDbSchema.COL_EDITED_LABEL, note.editedLabel)
        put(NotesDbSchema.COL_VOICE_CLIPS_JSON, NotesDbSchema.serializeVoiceClips(note.voiceClips))
        val cleanFolderId = NotesDbSchema.normalizeStoredFolderId(note.folderId)
        if (cleanFolderId == null) {
            putNull(NotesDbSchema.COL_FOLDER_ID)
        } else {
            put(NotesDbSchema.COL_FOLDER_ID, cleanFolderId)
        }
    }
}
