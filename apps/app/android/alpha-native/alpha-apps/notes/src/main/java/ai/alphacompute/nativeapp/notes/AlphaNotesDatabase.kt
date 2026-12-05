package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Pure-Kotlin SQLite schema contract & checklist serializer for `AlphaNotesDatabase`
 * so DDL and JSON checklist persistence are 100% JVM unit-testable.
 */
object NotesDbSchema {
    const val DB_NAME = "alpha_notes.db"
    const val DB_VERSION = 1

    const val TABLE_NOTES = "notes"
    const val TABLE_META = "meta"

    const val COL_ID = "id"
    const val COL_TITLE = "title"
    const val COL_BODY = "body"
    const val COL_CHECKLIST_JSON = "checklist_json"
    const val COL_IS_PINNED = "is_pinned"
    const val COL_TINT = "tint"
    const val COL_UPDATED_EPOCH_SEC = "updated_epoch_sec"
    const val COL_EDITED_LABEL = "edited_label"

    const val COL_META_KEY = "key"
    const val COL_META_VALUE = "value"
    const val META_KEY_SEEDED = "seeded"

    val CREATE_NOTES_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_NOTES (
            $COL_ID TEXT PRIMARY KEY NOT NULL,
            $COL_TITLE TEXT NOT NULL,
            $COL_BODY TEXT NOT NULL,
            $COL_CHECKLIST_JSON TEXT NOT NULL,
            $COL_IS_PINNED INTEGER NOT NULL DEFAULT 0,
            $COL_TINT TEXT NOT NULL DEFAULT 'DEFAULT',
            $COL_UPDATED_EPOCH_SEC INTEGER NOT NULL,
            $COL_EDITED_LABEL TEXT NOT NULL
        )
    """.trimIndent()

    val CREATE_META_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS $TABLE_META (
            $COL_META_KEY TEXT PRIMARY KEY NOT NULL,
            $COL_META_VALUE TEXT NOT NULL
        )
    """.trimIndent()

    private val checklistObjRegex = Regex("""\{(.*?)\}""", RegexOption.DOT_MATCHES_ALL)

    fun serializeChecklist(items: List<ChecklistItem>): String {
        if (items.isEmpty()) return "[]"
        return items.joinToString(prefix = "[", postfix = "]") { item ->
            """{"id":"${BinderJsonCodec.escape(item.id)}","text":"${BinderJsonCodec.escape(item.text)}","checked":${item.checked}}"""
        }
    }

    fun deserializeChecklist(json: String?): List<ChecklistItem> {
        if (json.isNullOrBlank() || json.trim() == "[]") return emptyList()
        return checklistObjRegex.findAll(json).mapNotNull { match ->
            val obj = match.value
            val id = BinderJsonCodec.extractStringField(obj, "id") ?: return@mapNotNull null
            val text = extractStringAllowEmpty(obj, "text") ?: ""
            val checked = obj.contains("\"checked\":true")
            ChecklistItem(id = id, text = text, checked = checked)
        }.toList()
    }

    fun parseTint(raw: String?): NoteTint {
        return NoteTint.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: NoteTint.DEFAULT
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
    fun isSeeded(): Boolean
    fun markSeeded()
    fun loadAll(): List<NoteEntry>
    fun upsert(note: NoteEntry)
    fun upsertAll(notes: List<NoteEntry>)
    fun delete(noteId: String)
}

/**
 * Pure-Kotlin in-memory persistence double for JVM unit tests simulating restart reload.
 */
class InMemoryNotesPersistence : NotesPersistence {
    private var seeded = false
    private val map = LinkedHashMap<String, NoteEntry>()

    override fun isSeeded(): Boolean = seeded
    override fun markSeeded() { seeded = true }
    override fun loadAll(): List<NoteEntry> = map.values.sortedByDescending { it.updatedEpochSec }
    override fun upsert(note: NoteEntry) { map[note.id] = note }
    override fun upsertAll(notes: List<NoteEntry>) { notes.forEach { map[it.id] = it } }
    override fun delete(noteId: String) { map.remove(noteId) }
}

/**
 * Real Android `SQLiteOpenHelper` storing notes, pin state, checklists, tints, and timestamps
 * durably in `alpha_notes.db` across `am force-stop` and process kills.
 */
class AlphaNotesDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    NotesDbSchema.DB_NAME,
    null,
    NotesDbSchema.DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(NotesDbSchema.CREATE_NOTES_TABLE_SQL)
        db.execSQL(NotesDbSchema.CREATE_META_TABLE_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }
}

class SqliteNotesPersistence(
    private val dbHelper: AlphaNotesDatabase,
) : NotesPersistence {

    override fun isSeeded(): Boolean {
        val db = dbHelper.readableDatabase
        db.query(
            NotesDbSchema.TABLE_META,
            arrayOf(NotesDbSchema.COL_META_VALUE),
            "${NotesDbSchema.COL_META_KEY} = ?",
            arrayOf(NotesDbSchema.META_KEY_SEEDED),
            null,
            null,
            null,
        ).use { cursor ->
            return cursor.moveToFirst() && cursor.getString(0) == "1"
        }
    }

    override fun markSeeded() {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put(NotesDbSchema.COL_META_KEY, NotesDbSchema.META_KEY_SEEDED)
            put(NotesDbSchema.COL_META_VALUE, "1")
        }
        db.insertWithOnConflict(
            NotesDbSchema.TABLE_META,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override fun loadAll(): List<NoteEntry> {
        val db = dbHelper.readableDatabase
        val results = mutableListOf<NoteEntry>()
        db.query(
            NotesDbSchema.TABLE_NOTES,
            arrayOf(
                NotesDbSchema.COL_ID,
                NotesDbSchema.COL_TITLE,
                NotesDbSchema.COL_BODY,
                NotesDbSchema.COL_CHECKLIST_JSON,
                NotesDbSchema.COL_IS_PINNED,
                NotesDbSchema.COL_TINT,
                NotesDbSchema.COL_UPDATED_EPOCH_SEC,
                NotesDbSchema.COL_EDITED_LABEL,
            ),
            null,
            null,
            null,
            null,
            "${NotesDbSchema.COL_UPDATED_EPOCH_SEC} DESC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                results += NoteEntry(
                    id = cursor.getString(0),
                    title = cursor.getString(1),
                    body = cursor.getString(2),
                    checklist = NotesDbSchema.deserializeChecklist(cursor.getString(3)),
                    isPinned = cursor.getInt(4) == 1,
                    tint = NotesDbSchema.parseTint(cursor.getString(5)),
                    updatedEpochSec = cursor.getLong(6),
                    editedLabel = cursor.getString(7),
                )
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
        db.beginTransaction()
        try {
            notes.forEach { note ->
                db.insertWithOnConflict(
                    NotesDbSchema.TABLE_NOTES,
                    null,
                    toContentValues(note),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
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

    private fun toContentValues(note: NoteEntry): ContentValues = ContentValues().apply {
        put(NotesDbSchema.COL_ID, note.id)
        put(NotesDbSchema.COL_TITLE, note.title)
        put(NotesDbSchema.COL_BODY, note.body)
        put(NotesDbSchema.COL_CHECKLIST_JSON, NotesDbSchema.serializeChecklist(note.checklist))
        put(NotesDbSchema.COL_IS_PINNED, if (note.isPinned) 1 else 0)
        put(NotesDbSchema.COL_TINT, note.tint.name)
        put(NotesDbSchema.COL_UPDATED_EPOCH_SEC, note.updatedEpochSec)
        put(NotesDbSchema.COL_EDITED_LABEL, note.editedLabel)
    }
}
