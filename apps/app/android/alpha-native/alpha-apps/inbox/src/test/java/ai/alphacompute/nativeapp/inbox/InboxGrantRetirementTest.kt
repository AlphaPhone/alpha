// spec/app/inbox/index.md, "Story: See my last list when offline"
package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.MailRevocation
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxGrantRetirementTest {
    private val owner = "a".repeat(64)
    private val other = "b".repeat(64)
    private val account = GoogleMailAccount("grant", "mail@example.test", true, listOf("google.gmail.triage"), "old")
    private val second = account.copy(connectionId = "other")
    private val key = MailRevocation.link(owner, account.connectionId, account.linkedAt, account.email)
    private val request = requireNotNull(MailRevocation.read("$owner:$key"))

    private fun database(scope: String): AlphaInboxCacheDatabase {
        val session = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"$scope","epoch":1}"""))
        return AlphaInboxCacheDatabase(RuntimeEnvironment.getApplication(), session)
    }

    @Test
    fun offlineRetirementOnlyErasesTheGivenOwnerAndLinkInstance() {
        val app = RuntimeEnvironment.getApplication()
        assertNull(MailRevocation.read("../:$key"))
        assertNull(MailRevocation.read("$owner:$key:$key"))
        assertNull(MailRevocation.read("$owner:"))
        for (scope in listOf(owner, other)) {
            database(scope).use {
                val cache = SqliteInboxCachePersistence(it)
                cache.saveAccounts(listOf(account, second))
                cache.saveMessageBody(account.connectionId, "m", "old mail", emptyList())
                cache.saveMessageBody(second.connectionId, "m", "still linked", emptyList())
            }
        }
        AlphaInboxCacheDatabase.forget(app, request)
        database(owner).use {
            val cache = SqliteInboxCachePersistence(it)
            assertEquals(listOf(second), cache.loadAccounts())
            assertNull(cache.loadMessageBody(account.connectionId, "m"))
            assertEquals("still linked", cache.loadMessageBody(second.connectionId, "m")?.first)
            cache.saveAccounts(listOf(account.copy(linkedAt = "new"), second))
            cache.saveMessageBody(account.connectionId, "m", "new mail", emptyList())
        }
        AlphaInboxCacheDatabase.forget(app, request)
        database(owner).use {
            assertEquals("new mail", SqliteInboxCachePersistence(it).loadMessageBody(account.connectionId, "m")?.first)
        }
        database(other).use {
            assertEquals("old mail", SqliteInboxCachePersistence(it).loadMessageBody(account.connectionId, "m")?.first)
        }
    }

    // spec/app/inbox/message.md, "Story: Read a saved message offline"
    @Test
    fun aBodyTooLargeToReadBackIsNotOfferedAsASavedCopy() {
        database(owner).use {
            val cache = SqliteInboxCachePersistence(it)
            cache.saveMessageBody("grant", "long", "x".repeat(1_000_000), emptyList())
            cache.saveMessageBody("grant", "huge", "x".repeat(3_000_000), emptyList())
            assertEquals(1_000_000, cache.loadMessageBody("grant", "long")?.first?.length)
            assertNull(cache.loadMessageBody("grant", "huge"))
        }
    }

    @Test
    fun aReplyFromBeforeTheWithdrawalCannotReopenTheMailboxOrItsDraft() = runTest {
        val release = CompletableDeferred<Unit>()
        val probe = object : InboxCloudProbe {
            override val isConnected = true
            override fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit) = true
            override fun disconnect() = Unit
            override suspend fun cloudRequest(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame {
                assertEquals(AlphaCloudBrokerContract.PATH_GOOGLE_ACCOUNTS, frame.path)
                release.await()
                return CloudResponseFrame(frame.callId, 200,
                    """[{"connected":true,"connectionId":"grant","grantedCapabilities":["google.gmail.triage"]}]""")
            }
        }
        val cache = InMemoryInboxCachePersistence()
        cache.saveAccounts(listOf(account, second))
        val store = InboxStore(InboxCloudClient(probe), cache)
        assertTrue(store.openCompose(ComposeDraft(bodyText = "old draft")))
        val reading = async(start = CoroutineStart.UNDISPATCHED) { store.refreshAll() }
        store.forget(request)
        release.complete(Unit)
        assertFalse(reading.await())
        assertEquals(listOf(second), store.uiState.value.accounts)
        assertEquals(second, store.uiState.value.activeAccount)
        assertEquals(InboxConnectionStatus.OFFLINE_CACHE, store.uiState.value.connectionStatus)
        assertNull(store.uiState.value.composeDraft)
        assertTrue(store.uiState.value.messages.isEmpty())
    }
}
