package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalUiDeSlopTest {

    @Test
    fun railFiltersShowCoreTabsAndOnlyAddRequestsWhenPending() {
        assertEquals(
            listOf(SignalChatFilter.ALL, SignalChatFilter.UNREAD, SignalChatFilter.GROUPS),
            SignalChatFilter.railFilters(0),
        )
        assertEquals(
            listOf(SignalChatFilter.ALL, SignalChatFilter.UNREAD, SignalChatFilter.GROUPS),
            SignalChatFilter.railFilters(-1),
        )
        assertEquals(
            listOf(
                SignalChatFilter.ALL,
                SignalChatFilter.UNREAD,
                SignalChatFilter.GROUPS,
                SignalChatFilter.REQUESTS,
            ),
            SignalChatFilter.railFilters(2),
        )
        assertFalse(SignalChatFilter.railFilters(2).contains(SignalChatFilter.ARCHIVED))
        assertFalse(SignalChatFilter.railFilters(2).contains(SignalChatFilter.NOTE_TO_SELF))
    }

    @Test
    fun syncFromPhoneCallsAccountSyncEndpointAndRefreshesSyncedChats() = runTest {
        val requestedPaths = mutableListOf<String>()
        var synced = false
        var chatResponse: String? = null

        val probe = object : SignalAppTest.VerifiedProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                requestedPaths += "${frame.method} $path"
                return when (path) {
                    "/api/signal/account/status" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"state":"connected","connected":true,"linking":false,"number":"+15550101","websocketConnected":true,"configured":true}""",
                    )
                    "/api/signal/account/sync" -> {
                        synced = true
                        BrokerResponseFrame(frame.callId, 202, """{"ok":true,"requested":true}""")
                    }
                    "/api/signal/account/chats" -> {
                        chatResponse?.let { return BrokerResponseFrame(frame.callId, 200, it) }
                        val chats = if (synced) {
                            """[{"id":"c-1","type":"direct","title":"Alice","number":"+15550102","lastMessage":"Hi","lastMessageAt":1765000000000,"unreadCount":1}]"""
                        } else {
                            """[]"""
                        }
                        BrokerResponseFrame(frame.callId, 200, """{"chats":$chats,"totalUnread":0,"requestCount":0}""")
                    }
                    "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{"proposals":[]}""")
                    else -> BrokerResponseFrame(frame.callId, 404, """{}""")
                }
            }
        }

        val client = BinderResidentAgentClient(probe, "signal-sync-ok-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        store.refreshStatusAndData()
        assertTrue(store.uiState.value.isLinked)
        assertTrue(store.uiState.value.chats.isEmpty())

        requestedPaths.clear()
        assertTrue(store.syncFromPhone())
        assertFalse(store.uiState.value.syncingFromPhone)
        assertTrue(requestedPaths.contains("POST /api/signal/account/sync"))
        assertFalse(requestedPaths.any { it.contains("/api/alpha/signal/sync") })
        assertEquals(listOf("Alice"), store.uiState.value.chats.map { it.title })
        assertEquals("Sync requested from your phone.", store.uiState.value.statusMessage)
        assertTrue(store.refreshChats(isBackgroundPoll = true))
        assertNull(store.uiState.value.statusMessage)
        assertEquals(listOf("Alice"), store.uiState.value.chats.map { it.title })
        assertNull(store.uiState.value.errorBanner)

        val prior = store.uiState.value.chats
        for (invalid in listOf(
            "{}", """{"ok":false,"chats":[]}""", """{"chats":{}}""",
            """{"chats":[null]}""", """{"chats":[{"id":"other"},{}]}""",
            """{"chats":[{"id":"same"},{"chat":"same"}]}""",
        )) {
            chatResponse = invalid
            assertFalse(store.syncFromPhone())
            assertEquals(prior, store.uiState.value.chats)
            assertTrue(!store.uiState.value.errorBanner.isNullOrBlank())
            assertNull(store.uiState.value.statusMessage)
            assertFalse(store.uiState.value.syncingFromPhone)
        }

        chatResponse = """{"chats":[]}"""
        assertTrue(store.syncFromPhone())
        assertTrue(store.uiState.value.chats.isEmpty())
        assertNull(store.uiState.value.errorBanner)

        chatResponse = """{"chats":[{"chat":"aci:fixture","kind":"DirectChat","title":"Fixture"}]}"""
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals(listOf("aci:fixture"), store.uiState.value.chats.map { it.id })
    }

    @Test
    fun syncFromPhoneFallsBackGracefullyOnNotFoundOrRouteRefusedWithoutMarkingUnreachable() = runTest {
        val requestedPaths = mutableListOf<String>()
        var refuseSyncRoute = false

        val probe = object : SignalAppTest.VerifiedProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() {}
            override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
                val path = frame.path.substringBefore('?')
                requestedPaths += "${frame.method} $path"
                return when (path) {
                    "/api/signal/account/status" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"state":"connected","connected":true,"linking":false,"number":"+15550101","websocketConnected":true,"configured":true}""",
                    )
                    "/api/signal/account/sync" -> {
                        if (refuseSyncRoute) {
                            BrokerResponseFrame(
                                callId = frame.callId,
                                status = 0,
                                bodyJson = "",
                                errorCode = "ROUTE_REFUSED",
                                errorMessage = "Route not permitted for ai.alphacompute.native.signal",
                            )
                        } else {
                            BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
                        }
                    }
                    "/api/signal/account/chats" -> BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"chats":[{"id":"c-2","type":"direct","title":"Bob","lastMessage":"Hello","lastMessageAt":1765000001000,"unreadCount":0}],"totalUnread":0,"requestCount":0}""",
                    )
                    "/api/signal/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{"proposals":[]}""")
                    else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
                }
            }
        }

        val client = BinderResidentAgentClient(probe, "signal-sync-fallback-test")
        client.connect()
        val store = SignalStore(SignalApiClient(client))

        assertFalse(store.syncFromPhone())

        store.refreshStatusAndData()
        requestedPaths.clear()
        assertTrue(store.syncFromPhone())
        assertFalse(store.uiState.value.syncingFromPhone)
        assertFalse(store.uiState.value.unreachable)
        assertTrue(requestedPaths.contains("POST /api/signal/account/sync"))
        assertTrue(requestedPaths.contains("GET /api/signal/account/chats"))
        assertEquals(listOf("Bob"), store.uiState.value.chats.map { it.title })
        assertTrue(store.uiState.value.statusMessage.orEmpty().contains("unavailable"))
        assertNull(store.uiState.value.errorBanner)

        refuseSyncRoute = true
        requestedPaths.clear()
        assertTrue(store.syncFromPhone())
        assertFalse(store.uiState.value.syncingFromPhone)
        assertFalse(store.uiState.value.unreachable)
        assertTrue(requestedPaths.contains("GET /api/signal/account/chats"))
        assertTrue(store.uiState.value.statusMessage.orEmpty().contains("unavailable"))
        assertNull(store.uiState.value.errorBanner)
    }
}
