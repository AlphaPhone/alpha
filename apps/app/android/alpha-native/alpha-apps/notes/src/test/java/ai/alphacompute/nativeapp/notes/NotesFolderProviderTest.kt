package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotesFolderProviderTest {
    @Test
    fun validateOwnerScopeAcceptsSafeScopesAndRejectsTraversalOrControlChars() {
        assertEquals("owner-1", NotesFolderProvider.validateOwnerScope("owner-1"))
        assertEquals("acct_42:scope.v1@host", NotesFolderProvider.validateOwnerScope("acct_42:scope.v1@host"))
        assertNull(NotesFolderProvider.validateOwnerScope(null))
        assertNull(NotesFolderProvider.validateOwnerScope(""))
        assertNull(NotesFolderProvider.validateOwnerScope(" "))
        assertNull(NotesFolderProvider.validateOwnerScope("../escape"))
        assertNull(NotesFolderProvider.validateOwnerScope("a..b"))
        assertNull(NotesFolderProvider.validateOwnerScope("a/b"))
        assertNull(NotesFolderProvider.validateOwnerScope("a\\b"))
        assertNull(NotesFolderProvider.validateOwnerScope("owner\u0000"))
        assertNull(NotesFolderProvider.validateOwnerScope("x".repeat(129)))
    }

    @Test
    fun encodeFoldersJsonFiltersInvalidEntriesDeduplicatesNamesAndCapsCount() {
        val raw = mutableListOf(
            NoteFolder("folder-main", "  main   notes folder  ", 1L),
            NoteFolder("folder-dup-id", "Another", 2L),
            NoteFolder("folder-dup-id", "Duplicate ID", 3L),
            NoteFolder("folder-dup-name", "MAIN NOTES FOLDER", 4L),
            NoteFolder("bad/id", "Bad ID", 5L),
            NoteFolder("folder-blank", "   ", 6L),
            NoteFolder("folder-long", "x".repeat(NoteFolderRules.MAX_NAME_LENGTH + 1), 7L),
        )
        for (i in 1..110) {
            raw += NoteFolder("extra-$i", "Folder $i", 10L + i)
        }
        val encoded = NotesFolderProvider.encodeFoldersJson(raw)
        val parsed = JSONArray(encoded)
        assertEquals(NoteFolderRules.MAX_FOLDERS, parsed.length())
        val first = parsed.getJSONObject(0)
        assertEquals("folder-main", first.getString("id"))
        assertEquals("main notes folder", first.getString("name"))
        assertEquals(2, first.length())
        val second = parsed.getJSONObject(1)
        assertEquals("folder-dup-id", second.getString("id"))
        assertEquals("Another", second.getString("name"))
        assertNotNull(parsed.getJSONObject(NoteFolderRules.MAX_FOLDERS - 1))
    }

    @Test
    fun readFoldersForOwnerReadsWalDbHandlesFallbackMissingPreV3CorruptAndOwnerIsolation() {
        val app = RuntimeEnvironment.getApplication()
        val ownerA = "a".repeat(64)
        val ownerB = "b".repeat(64)
        val sessionA = requireNotNull(ResidentSession.read("""{"state":"running","epoch":1,"ownerScope":"$ownerA"}"""))
        val sessionB = requireNotNull(ResidentSession.read("""{"state":"running","epoch":2,"ownerScope":"$ownerB"}"""))

        // Missing owner DB returns empty list without creating a database file on disk.
        val missingFile = app.getDatabasePath("${ownerA}_${NotesDbSchema.DB_NAME}")
        assertFalse(missingFile.exists())
        assertEquals(emptyList<NoteFolder>(), NotesFolderProvider.readFoldersForOwner(app, ownerA))
        assertFalse(missingFile.exists())

        // Populate owner A (WAL mode), owner B, and unscoped device DB to prove strict isolation.
        AlphaNotesDatabase(app, sessionA).use { helper ->
            val db = helper.writableDatabase
            db.enableWriteAheadLogging()
            db.insertOrThrow(
                NotesDbSchema.TABLE_FOLDERS,
                null,
                ContentValues().apply {
                    put(NotesDbSchema.COL_FOLDER_PK_ID, "folder-main")
                    put(NotesDbSchema.COL_FOLDER_NAME, "main notes folder")
                    put(NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC, 100L)
                },
            )
            db.insertOrThrow(
                NotesDbSchema.TABLE_FOLDERS,
                null,
                ContentValues().apply {
                    put(NotesDbSchema.COL_FOLDER_PK_ID, "folder-work")
                    put(NotesDbSchema.COL_FOLDER_NAME, "Work")
                    put(NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC, 200L)
                },
            )
        }
        AlphaNotesDatabase(app, sessionB).use { helper ->
            helper.writableDatabase.insertOrThrow(
                NotesDbSchema.TABLE_FOLDERS,
                null,
                ContentValues().apply {
                    put(NotesDbSchema.COL_FOLDER_PK_ID, "folder-other")
                    put(NotesDbSchema.COL_FOLDER_NAME, "Other Owner")
                    put(NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC, 50L)
                },
            )
        }
        AlphaNotesDatabase(app, null).use { helper ->
            helper.writableDatabase.insertOrThrow(
                NotesDbSchema.TABLE_FOLDERS,
                null,
                ContentValues().apply {
                    put(NotesDbSchema.COL_FOLDER_PK_ID, "folder-device")
                    put(NotesDbSchema.COL_FOLDER_NAME, "Device Only")
                    put(NotesDbSchema.COL_FOLDER_CREATED_EPOCH_SEC, 10L)
                },
            )
        }

        // Remove -shm file to simulate WAL cold-stop, then verify direct + fallback reads.
        File("${missingFile.path}-shm").delete()
        val foldersA = requireNotNull(NotesFolderProvider.readFoldersForOwner(app, ownerA))
        assertEquals(listOf("folder-main", "folder-work"), foldersA.map { it.id })
        assertEquals(listOf("main notes folder", "Work"), foldersA.map { it.name })

        // Explicitly exercise the OPEN_READONLY failure -> OPEN_READWRITE + PRAGMA query_only = ON fallback.
        var fallbackUsed = false
        val viaFallback = requireNotNull(
            NotesFolderProvider.readFoldersFromExistingFile(
                dbFile = missingFile,
                openReadOnly = { throw SQLiteReadOnlyDatabaseException("simulated SQLITE_READONLY_CANTINIT") },
                openQueryOnlyFallback = { file ->
                    fallbackUsed = true
                    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE) { _ -> }
                },
            ),
        )
        assertTrue(fallbackUsed)
        assertEquals(listOf("folder-main", "folder-work"), viaFallback.map { it.id })

        // Pre-v3 DB without folders table returns emptyList() without migrating or adding tables.
        val uninitializedOwner = "c".repeat(64)
        val uninitializedFile = app.getDatabasePath("${uninitializedOwner}_${NotesDbSchema.DB_NAME}")
        uninitializedFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(uninitializedFile, null).use { db ->
            db.execSQL(NotesDbSchema.CREATE_NOTES_TABLE_SQL)
            db.version = 2
        }
        assertEquals(emptyList<NoteFolder>(), NotesFolderProvider.readFoldersForOwner(app, uninitializedOwner))
        SQLiteDatabase.openDatabase(uninitializedFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(2, db.version)
            val hasFolders = db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                arrayOf(NotesDbSchema.TABLE_FOLDERS),
            ).use { it.moveToFirst() }
            assertFalse(hasFolders)
        }

        // Corrupt DB file returns null and is NEVER deleted (no-op DatabaseErrorHandler).
        val corruptOwner = "d".repeat(64)
        val corruptFile = app.getDatabasePath("${corruptOwner}_${NotesDbSchema.DB_NAME}")
        corruptFile.parentFile?.mkdirs()
        val corruptPayload = "not-a-valid-sqlite-database".toByteArray()
        corruptFile.writeBytes(corruptPayload)
        assertNull(NotesFolderProvider.readFoldersForOwner(app, corruptOwner))
        assertTrue(corruptFile.exists())
        assertEquals(corruptPayload.size.toLong(), corruptFile.length())
    }
}
