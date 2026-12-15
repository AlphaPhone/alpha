package ai.alphacompute.nativeapp.notes

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Signature-protected, Core-only, read-only ContentProvider exposing the signed-in owner's
 * validated note folder list (`[{id, name}]`) so Ask Alpha can populate `metadata.notesFolders`
 * for `notes_move` without exposing note contents or cross-owner databases.
 */
class NotesFolderProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "ai.alphacompute.native.notes.folders"
        const val METHOD_LIST_FOLDERS = "list_folders"
        const val KEY_FOLDERS = "folders"
        private val OWNER_SCOPE_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._:@-]{0,127}$")
        private val NO_OP_ERROR_HANDLER = DatabaseErrorHandler { _ -> }

        internal fun validateOwnerScope(raw: String?): String? {
            if (raw.isNullOrEmpty() || ".." in raw) return null
            return raw.takeIf { OWNER_SCOPE_PATTERN.matches(it) }
        }

        internal fun encodeFoldersJson(folders: List<NoteFolder>): String {
            val out = JSONArray()
            val seenIds = HashSet<String>()
            val seenNames = HashSet<String>()
            for (folder in folders) {
                if (out.length() >= NoteFolderRules.MAX_FOLDERS) break
                val id = NotesDbSchema.normalizeStoredFolderId(folder.id) ?: continue
                val name = NoteFolderRules.normalizeName(folder.name) ?: continue
                val nameKey = NoteFolderRules.canonicalNameKey(name)
                if (!seenIds.add(id) || !seenNames.add(nameKey)) continue
                out.put(JSONObject().put("id", id).put("name", name))
            }
            return out.toString()
        }

        internal fun readFoldersFromDatabase(db: SQLiteDatabase): List<NoteFolder> {
            val hasFoldersTable = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                arrayOf(NotesDbSchema.TABLE_FOLDERS),
            ).use { cursor -> cursor.moveToFirst() }
            if (!hasFoldersTable) return emptyList()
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

        /**
         * Reads folders from an existing owner Notes DB strictly without creating, migrating,
         * writing, or deleting on corruption (via [NO_OP_ERROR_HANDLER]). Falls back from
         * [SQLiteDatabase.OPEN_READONLY] to [SQLiteDatabase.OPEN_READWRITE] + `PRAGMA query_only = ON`
         * so Compatibility-WAL DBs remain readable when Notes is cold-stopped and `-shm` is absent.
         */
        internal fun readFoldersFromExistingFile(
            dbFile: File,
            openReadOnly: (File) -> SQLiteDatabase = { file ->
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, NO_OP_ERROR_HANDLER)
            },
            openQueryOnlyFallback: (File) -> SQLiteDatabase = { file ->
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE, NO_OP_ERROR_HANDLER)
            },
        ): List<NoteFolder>? {
            if (!dbFile.exists() || !dbFile.isFile) return emptyList()
            val readOnlyAttempt = runCatching {
                openReadOnly(dbFile).use { db -> readFoldersFromDatabase(db) }
            }
            if (readOnlyAttempt.isSuccess) return readOnlyAttempt.getOrNull()
            if (!dbFile.exists() || !dbFile.isFile) return null
            return runCatching {
                openQueryOnlyFallback(dbFile).use { db ->
                    db.execSQL("PRAGMA query_only = ON")
                    val enforced = db.rawQuery("PRAGMA query_only", null).use { cursor ->
                        cursor.moveToFirst() && cursor.getInt(0) == 1
                    }
                    if (!enforced) return@use null
                    readFoldersFromDatabase(db)
                }
            }.getOrNull()
        }

        internal fun readFoldersForOwner(context: Context, rawOwnerScope: String?): List<NoteFolder>? {
            val ownerScope = validateOwnerScope(rawOwnerScope) ?: return null
            val dbFile = context.applicationContext.getDatabasePath("${ownerScope}_${NotesDbSchema.DB_NAME}")
            return readFoldersFromExistingFile(dbFile)
        }
    }

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context?.applicationContext ?: return null
        val uid = Binder.getCallingUid()
        val pm = app.packageManager
        if (method != METHOD_LIST_FOLDERS || extras != null ||
            UserHandle.getUserHandleForUid(uid) != Process.myUserHandle() ||
            app.checkCallingPermission(AlphaIpcContract.PERMISSION_AGENT_IPC) != PackageManager.PERMISSION_GRANTED ||
            pm.getPackagesForUid(uid)?.singleOrNull() != AlphaIpcContract.CORE_PACKAGE ||
            pm.checkSignatures(Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH ||
            !AlphaCrossAppIntents.isUnlocked(app)
        ) return null
        val ownerScope = validateOwnerScope(arg) ?: return null
        val identity = Binder.clearCallingIdentity()
        val folders = try {
            readFoldersForOwner(app, ownerScope)
        } finally {
            Binder.restoreCallingIdentity(identity)
        } ?: return null
        return Bundle().apply { putString(KEY_FOLDERS, encodeFoldersJson(folders)) }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
