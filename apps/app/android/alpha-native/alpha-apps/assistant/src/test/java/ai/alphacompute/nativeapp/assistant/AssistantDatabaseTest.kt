package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantDatabaseTest {
    private fun session(owner: Char, epoch: Int): ResidentSession {
        val scope = owner.toString().repeat(64)
        return requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"$scope","epoch":$epoch}"""))
    }

    @Test
    fun ownerScopedVersionTwoHistorySurvivesUpgradeWithoutJoiningTheLatestChat() {
        val context = RuntimeEnvironment.getApplication()
        val a = session('a', 1)
        val dbName = AssistantDbSchema.DB_NAME + "-" + a.ownerScope
        context.openOrCreateDatabase(dbName, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                """CREATE TABLE threads (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL,
                    updated_label TEXT NOT NULL, updated_epoch_sec INTEGER NOT NULL)""",
            )
            db.execSQL("INSERT INTO threads VALUES ('one','private','Today',1)")
            db.execSQL(AssistantDbSchema.CREATE_TURNS_SQL)
            db.version = 2
        }
        AlphaAssistantDatabase(context, a).use { helper ->
            val db = SqliteAssistantPersistence(helper)
            val old = db.loadThreads().single()
            assertNull(old.conversationId)
            assertEquals("private", old.title)
            db.saveThreadHeader(old.copy(conversationId = "chat-1", originalThreadId = "original"), 2L)
            db.selectedThreadId = old.id
            db.appendTurn(old.id, AssistantTurn("prompt", TurnAuthor.USER, "private draft", "Today"), 0)
        }
        AlphaAssistantDatabase(context, session('b', 2)).use { helper ->
            assertTrue(SqliteAssistantPersistence(helper).loadThreads().isEmpty())
        }
        AlphaAssistantDatabase(context, session('a', 3)).use { helper ->
            val db = SqliteAssistantPersistence(helper)
            val restored = db.loadThreads().single()
            assertEquals("one", db.selectedThreadId)
            assertEquals("original", restored.originalThreadId)
            assertEquals("chat-1", restored.conversationId)
            assertEquals("private draft", restored.turns.single().text)
        }
    }
}
