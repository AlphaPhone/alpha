package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlackDmNameResolutionTest {

    private class DmResolutionProbe : SlackAppTest.VerifiedProbe {
        val userQueries = mutableListOf<String>()
        var failStrangerLookupWithUnreachable = false
        var strangerLookupEnabled = true
        var strangerTitle = "U08EXT12345"
        var pauseFirstLookup: (suspend () -> Unit)? = null

        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val basePath = frame.path.substringBefore('?')
            val queryPart = frame.path.substringAfter("query=", "")
            return when (basePath) {
                "/api/slack/accounts" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"accounts":[{"accountId":"T1","teamId":"T1","teamName":"Nubs","userId":"U01SELF1234","userName":"nubs"}],"signIn":"available"}""",
                )
                "/api/slack/accounts/T1/conversations" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                    {
                      "conversations": [
                        {"id":"D_USLACK","kind":"direct","name":"D_USLACK","title":"USLACK","peer":"USLACK","latestTs":"1700000010.000100","unread":1,"mentions":1,"threadReplies":0,"muted":false},
                        {"id":"D_SELF","kind":"direct","name":"D_SELF","title":"nubs (you)","peer":"U01SELF1234","latestTs":"1700000009.000100","unread":0,"mentions":0,"threadReplies":0,"muted":false},
                        {"id":"D_BOT","kind":"direct","name":"D_BOT","title":"Slackbot","peer":"USLACKBOT","latestTs":"1700000008.000100","unread":0,"mentions":0,"threadReplies":0,"muted":false},
                        {"id":"D_STRANGER","kind":"direct","name":"D_STRANGER","title":"$strangerTitle","peer":"U08EXT12345","latestTs":"1700000007.000100","unread":0,"mentions":0,"threadReplies":0,"muted":false},
                        {"id":"D_MISMATCH","kind":"direct","name":"D_MISMATCH","title":"U08MISS9999","peer":"U08MISS9999","latestTs":"1700000006.000100","unread":0,"mentions":0,"threadReplies":0,"muted":false}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/slack/accounts/T1/users" -> {
                    userQueries.add(queryPart)
                    when (queryPart) {
                        "" -> BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"users":[{"id":"U01SELF1234","name":"nubs","realName":"Nubs"},{"id":"USLACKBOT","name":"slackbot","realName":"Slackbot"}]}""",
                        )
                        "USLACK" -> BrokerResponseFrame(frame.callId, 200, """{"users":[]}""")
                        "U08EXT12345" -> {
                            if (failStrangerLookupWithUnreachable) {
                                BrokerResponseFrame(frame.callId, 0, "", errorCode = "UNREACHABLE", errorMessage = "Offline")
                            } else if (strangerLookupEnabled) {
                                pauseFirstLookup?.also { pauseFirstLookup = null }?.invoke()
                                BrokerResponseFrame(
                                    frame.callId,
                                    200,
                                    """{"users":[{"id":"U08EXT12345","name":"maya","realName":"Maya Lin","image":"https://avatars.slack-edge.com/maya_72.jpg"}]}""",
                                )
                            } else {
                                BrokerResponseFrame(frame.callId, 200, """{"users":[]}""")
                            }
                        }
                        "U08MISS9999" -> BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"users":[{"id":"U09OTHER111","name":"other","realName":"Wrong Person"}]}""",
                        )
                        else -> BrokerResponseFrame(frame.callId, 200, """{"users":[]}""")
                    }
                }
                "/api/slack/accounts/T1/conversations/D_USLACK/history" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"messages":[{"ts":"1700000010.000100","user":"USLACK","userName":"Slack","text":"Welcome to your workspace!","replyCount":0,"reactions":[],"edited":false,"own":false}]}""",
                )
                "/api/slack/accounts/T1/conversations/D_USLACK/mark",
                "/api/slack/accounts/T1/sign-out",
                "/api/slack/drafts",
                "/api/slack/front",
                -> BrokerResponseFrame(frame.callId, 200, """{"ok":true,"revoked":true,"drafts":[]}""")
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Missing"}}""")
            }
        }
    }

    @Test
    fun formatTitleResolvesSystemIdsDirectoryHitsSelfFallbackAndPreservesAllCapsHumanNames() {
        val account = SlackAccount("T1", "T1", "Nubs", "U01SELF1234", "nubs")
        val uslackDm = SlackConversation(
            id = "D1",
            kind = "direct",
            name = "D1",
            title = "USLACK",
            peer = "USLACK",
            unread = 1,
            mentions = 1,
        )
        assertEquals("Slack", uslackDm.displayTitle)
        assertEquals(
            "Slack",
            SlackTextFormatter.formatTitle(
                uslackDm,
                directory = mapOf("USLACK" to SlackUser("USLACK", "USLACK", "")),
                activeAccount = account,
            ),
        )

        val uslackNoPeer = SlackConversation(
            id = "D2",
            kind = "direct",
            name = "D2",
            title = "USLACK",
        )
        assertEquals("Slack", uslackNoPeer.displayTitle)

        val uslackbotDm = SlackConversation(
            id = "D3",
            kind = "direct",
            name = "D3",
            title = "USLACKBOT",
            peer = "USLACKBOT",
        )
        assertEquals("Slackbot", uslackbotDm.displayTitle)

        val dirHitDm = SlackConversation(
            id = "D4",
            kind = "direct",
            name = "D4",
            title = "U08EXT12345",
            peer = "U08EXT12345",
        )
        val directory = mapOf("U08EXT12345" to SlackUser("U08EXT12345", "maya", "Maya Lin"))
        assertEquals("Maya Lin", SlackTextFormatter.formatTitle(dirHitDm, directory, account))
        assertEquals("Direct message", SlackTextFormatter.formatTitle(dirHitDm, emptyMap(), account))

        val rawSelfDm = SlackConversation(
            id = "D5",
            kind = "direct",
            name = "D5",
            title = "U01SELF1234 (you)",
            peer = "U01SELF1234",
        )
        assertEquals("nubs (you)", SlackTextFormatter.formatTitle(rawSelfDm, emptyMap(), account))

        val allCapsHumanDm = SlackConversation(
            id = "D6",
            kind = "direct",
            name = "will",
            title = "WILL",
            peer = "U08WILL1234",
        )
        assertEquals("WILL", SlackTextFormatter.formatTitle(allCapsHumanDm, emptyMap(), account))
        assertNull(SlackTextFormatter.unresolvedPeerId(allCapsHumanDm))

        val rawChannelFallback = SlackConversation(
            id = "D09CHAN9876",
            kind = "direct",
            name = "D09CHAN9876",
            title = "D09CHAN9876",
        )
        assertEquals("Direct message", rawChannelFallback.displayTitle)

        val searchMatch = SlackSearchMatch(
            channel = "D1",
            channelName = "USLACK",
            ts = "1700000010.000100",
            user = "USLACK",
            userName = "Slack",
            text = "Welcome",
        )
        assertEquals(
            "Slack",
            SlackTextFormatter.formatSearchChannelTitle(searchMatch, emptyList(), emptyMap(), account),
        )

        val groups = SlackChannelGrouping.partition(
            conversations = listOf(uslackDm, allCapsHumanDm),
            section = SlackSection.DIRECT,
            searchQuery = "slack",
            directory = emptyMap(),
            activeAccount = account,
        )
        assertEquals(listOf("D1"), groups.directMessages.map { it.id })

        assertEquals(
            "Ping @Slack and @Slackbot",
            SlackTextFormatter.formatMessageText("Ping <@USLACK> and <@USLACKBOT>"),
        )
    }

    @Test
    fun aNamedDmOutsideTheFirstDirectoryPageLooksUpItsExactPeerForTheAvatar() = runTest {
        val probe = DmResolutionProbe().apply { strangerTitle = "Already named" }
        val client = BinderResidentAgentClient(probe, clientTag = "slack-dm-avatar")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()
        store.refreshConversations(isBackgroundPoll = true)
        val dm = store.uiState.value.conversations.single { it.id == "D_STRANGER" }
        assertEquals("Already named", dm.title)
        assertEquals("https://avatars.slack-edge.com/maya_72.jpg", dm.peerImage)
        assertEquals(1, probe.userQueries.count { it == "U08EXT12345" })
        assertFalse(probe.userQueries.contains("Already named"))
    }

    @Test
    fun storeResolvesUnresolvedDirectPeersViaTargetedUserLookupOnceAndKeepsUslackClean() = runTest {
        val probe = DmResolutionProbe()
        val client = BinderResidentAgentClient(probe, clientTag = "slack-dm-resolution")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()

        val byId = store.uiState.value.conversations.associateBy { it.id }
        val uslack = byId["D_USLACK"]!!
        val self = byId["D_SELF"]!!
        val bot = byId["D_BOT"]!!
        val stranger = byId["D_STRANGER"]!!
        val mismatch = byId["D_MISMATCH"]!!

        assertEquals("Slack", SlackTextFormatter.formatTitle(uslack, store.uiState.value.directory, store.uiState.value.activeAccount))
        assertEquals("Slack", uslack.displayTitle)
        assertEquals("nubs (you)", self.displayTitle)
        assertEquals("Slackbot", bot.displayTitle)
        assertEquals("Maya Lin", stranger.title)
        assertEquals("Maya Lin", stranger.displayTitle)
        assertEquals("https://avatars.slack-edge.com/maya_72.jpg", stranger.peerImage)
        assertEquals("Direct message", mismatch.displayTitle)

        assertTrue(probe.userQueries.contains("USLACK"))
        assertTrue(probe.userQueries.contains("U08EXT12345"))
        assertTrue(probe.userQueries.contains("U08MISS9999"))
        assertFalse(probe.userQueries.contains("U01SELF1234"))
        assertFalse(probe.userQueries.contains("USLACKBOT"))

        val lookupsAfterFirstRefresh = probe.userQueries.count { it == "USLACK" || it == "U08EXT12345" || it == "U08MISS9999" }
        assertEquals(3, lookupsAfterFirstRefresh)

        store.refreshConversations(isBackgroundPoll = true)
        val lookupsAfterSecondRefresh = probe.userQueries.count { it == "USLACK" || it == "U08EXT12345" || it == "U08MISS9999" }
        assertEquals(3, lookupsAfterSecondRefresh)

        store.openConversation("D_USLACK")
        val state = store.uiState.value
        assertEquals("Nubs", state.activeAccount?.teamName)
        assertEquals("Slack", SlackTextFormatter.formatTitle(requireNotNull(state.activeConversation), state.directory, state.activeAccount))
        val ctx = SlackContextBuilder.fromState(state)
        assertEquals("Slack conversation", ctx.summary)
        assertFalse(ctx.toBoundedSnapshotJson().contains("Nubs"))
    }

    @Test
    fun delayedLookupDoesNotRestoreNamesAfterSameWorkspaceReconnect() = runTest {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val probe = DmResolutionProbe().apply {
            pauseFirstLookup = {
                started.complete(Unit)
                resume.await()
            }
        }
        val client = BinderResidentAgentClient(probe, clientTag = "slack-dm-switch")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        val pending = launch { store.refreshAll() }
        started.await()
        probe.strangerLookupEnabled = false
        assertTrue(store.signOutActiveWorkspace())
        resume.complete(Unit)
        pending.join()
        assertEquals("T1", store.uiState.value.activeAccountId)
        assertNull(store.uiState.value.directory["U08EXT12345"])
        assertEquals("Direct message", store.uiState.value.conversations.first { it.id == "D_STRANGER" }.displayTitle)
    }

    @Test
    fun storeRetriesUnresolvedPeerLookupAfterTransientUnreachableAndClearsOnSignOut() = runTest {
        val probe = DmResolutionProbe().apply {
            failStrangerLookupWithUnreachable = true
        }
        val client = BinderResidentAgentClient(probe, clientTag = "slack-dm-retry")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        val beforeRetry = store.uiState.value.conversations.first { it.id == "D_STRANGER" }
        assertEquals("Direct message", beforeRetry.displayTitle)
        assertEquals(1, probe.userQueries.count { it == "U08EXT12345" })

        probe.failStrangerLookupWithUnreachable = false
        store.refreshConversations(isBackgroundPoll = true)
        val afterRetry = store.uiState.value.conversations.first { it.id == "D_STRANGER" }
        assertEquals("Maya Lin", afterRetry.title)
        assertEquals("Maya Lin", afterRetry.displayTitle)
        assertEquals(2, probe.userQueries.count { it == "U08EXT12345" })

        assertTrue(store.signOutActiveWorkspace())
        assertTrue(probe.userQueries.count { it == "USLACK" } >= 2)
    }

    @Test
    fun parseDraftNormalizesUslackAndUslackbotDestinations() {
        val slackbotDraft = SlackApiClient.parseDraft(
            JsonParser.parseObjectOrNull(
                """{"id":"d-bot","accountId":"T1","teamName":"Alpha","channel":"D_BOT","destination":"USLACKBOT","text":"Hi","revision":1,"phase":"open"}""",
            )!!,
        )
        assertEquals("Slackbot", slackbotDraft?.destination)

        val uslackDraft = SlackApiClient.parseDraft(
            JsonParser.parseObjectOrNull(
                """{"id":"d-sys","accountId":"T1","teamName":"Alpha","channel":"D_SYS","destination":"USLACK","text":"Hi","revision":1,"phase":"open"}""",
            )!!,
        )
        assertEquals("Slack", uslackDraft?.destination)

        val channelDraft = SlackApiClient.parseDraft(
            JsonParser.parseObjectOrNull(
                """{"id":"d-ch","accountId":"T1","teamName":"Alpha","channel":"C123","destination":"#general","text":"Hi","revision":1,"phase":"open"}""",
            )!!,
        )
        assertEquals("#general", channelDraft?.destination)
    }
}
