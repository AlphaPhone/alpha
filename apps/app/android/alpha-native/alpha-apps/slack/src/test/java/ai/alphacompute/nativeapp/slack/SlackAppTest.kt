package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlackAppTest {

    internal interface VerifiedProbe : BinderBrokerProbe {
        override val ownerSession
            get() = session

        companion object {
            private val session = kotlinx.coroutines.flow.MutableStateFlow(
                ai.alphacompute.nativeapp.common.ipc.ResidentSession.read(
                    """{"state":"running","epoch":1,"ownerScope":"${"a".repeat(64)}"}""",
                    null,
                ),
            )
        }
    }

    private class FakeSlackProbe : VerifiedProbe {
        var historyGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var sendGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var replyDraftGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var completeGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        val frontCalls = mutableListOf<String?>()
        var connectedWorkspace = false
        var secondWorkspace = false
        var historyPage: String? = null
        var searchPage: suspend () -> String? = { null }
        var userPage: suspend (String) -> String? = { null }
        var directGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var userId = "U1"
        var sent = "sent"
        var markAccepted = true
        var signOutGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var startGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var onSignOut: () -> Unit = {}
        var threadReply: suspend () -> String = { "Added dark mode slides" }
        var threadPage: String? = null
        var lastThreadPage: String? = null
        var conversationsFound: suspend (query: String) -> String? = { null }
        var activeState = "state_valid_1234567890abcdef"
        val postedMessages = mutableListOf<String>()
        val markedChannels = mutableListOf<String>()
        val requestTimeouts = mutableListOf<Pair<String, Long>>()
        var draftOpen = true
        var approvedDrafts = 0
        var decisionPhase = "sent"
        var replyDraft: String? = "Looking at the mockups now, will share notes shortly."

        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val path = frame.path.substringBefore('?')
            if (path.endsWith("/history")) historyGate?.await()
            if (path.endsWith("/direct")) directGate?.await()
            if (path == "/api/messages/reply-draft") replyDraftGate?.await()
            requestTimeouts.add(path to timeoutMs)
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            if (path == "/api/slack/oauth/start") startGate?.await()
            return when (path) {
                "/api/slack/accounts" -> {
                    val list = buildList {
                        if (connectedWorkspace) add("""{"accountId":"T1","teamId":"T1","teamName":"Acme","userId":"$userId","userName":"nubs"}""")
                        if (secondWorkspace) add("""{"accountId":"T2","teamId":"T2","teamName":"Second","userId":"U3","userName":"owner"}""")
                    }.joinToString(prefix = "[", postfix = "]")
                    BrokerResponseFrame(frame.callId, 200, """{"accounts":$list,"signIn":"available"}""")
                }
                "/api/slack/oauth/start" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"authorizeUrl":"https://slack.com/oauth/v2/authorize?client_id=1.2&user_scope=chat:write&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fstandalone&code_challenge=abc&code_challenge_method=S256&state=$activeState","state":"$activeState","expiresAt":999999}""",
                )
                "/api/slack/oauth/complete" -> {
                    if (body?.stringOrNull("state") == activeState && !body.stringOrNull("code").isNullOrBlank()) {
                        completeGate?.await()
                        connectedWorkspace = true
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"accountId":"T1","teamId":"T1","teamName":"Acme","userId":"U1","userName":"nubs"}""",
                        )
                    } else {
                        BrokerResponseFrame(frame.callId, 409, """{"error":{"code":"SLACK_SIGN_IN_FAILED","message":"Invalid OAuth state"}}""")
                    }
                }
                "/api/slack/accounts/T1/sign-out" -> {
                    onSignOut()
                    connectedWorkspace = false
                    signOutGate?.await()
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true,"revoked":true}""")
                }
                "/api/slack/accounts/T1/conversations" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    conversationsFound(frame.path.substringAfter("query=", "")) ?: """
                    {
                      "conversations": [
                        {"id":"C1","kind":"channel","name":"design","title":"design","topic":"UI Reviews","latestTs":"1700000002.000100","unread":2,"mentions":1,"threadReplies":0,"muted":false},
                        {"id":"D1","kind":"direct","name":"ana","title":"Ana Lima","latestTs":"1700000001.000100","unread":0,"mentions":0,"threadReplies":0,"muted":false}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/slack/accounts/T1/conversations/C1/history" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    historyPage ?: """
                    {
                      "messages": [
                        {"ts":"1700000002.000100","user":"U2","userName":"ana","text":"Can you review <https://alpha.phone/specs|Specs> <@U1>?","replyCount":1,"latestReply":"1700000003.000100","reactions":[{"name":"fire","count":2,"mine":false}],"edited":false,"own":false},
                        {"ts":"1700000001.000100","user":"U1","userName":"nubs","text":"Morning <!here>","replyCount":1,"reactions":[],"edited":false,"own":true}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/slack/accounts/T1/conversations/C1/replies" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    lastThreadPage?.takeIf { frame.path.endsWith("&cursor=next%3D") } ?: threadPage ?: """
                    {
                      "messages": [
                        {"ts":"1700000002.000100","user":"U2","userName":"ana","text":"Can you review mockups?","threadTs":"1700000002.000100","replyCount":1,"reactions":[],"edited":false,"own":false},
                        {"ts":"1700000003.000100","user":"U2","userName":"ana","text":"${threadReply()}","threadTs":"1700000002.000100","replyCount":0,"reactions":[],"edited":false,"own":false}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/slack/accounts/T1/conversations/C1/mark" -> {
                    if (!markAccepted) return BrokerResponseFrame(frame.callId, 200, """{"ok":false}""")
                    markedChannels.add("C1@${body?.stringOrNull("ts")}")
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/slack/accounts/T1/conversations/C1/mute" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                "/api/slack/accounts/T1/messages" -> {
                    sendGate?.await()
                    if (sent != "sent") return BrokerResponseFrame(frame.callId, 200, """{"kind":"$sent"}""")
                    val ch = body?.stringOrNull("channel").orEmpty()
                    val text = body?.stringOrNull("text").orEmpty()
                    val thread = body?.stringOrNull("threadTs")
                    postedMessages.add(if (thread != null) "$ch@$thread:$text" else "$ch:$text")
                    BrokerResponseFrame(frame.callId, 200, """{"kind":"sent","ts":"1700000009.000100"}""")
                }
                "/api/slack/accounts/T1/reactions" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                "/api/slack/accounts/T1/search" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    searchPage() ?: """{"matches":[{"channel":"C1","channelName":"design","ts":"1700000002.000100","user":"U2","userName":"ana","text":"Can you review mockups?"}],"total":1}""",
                )
                "/api/slack/accounts/T1/users" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    userPage(frame.path.substringAfter("query=", "")) ?: """{"users":[{"id":"U1","name":"nubs","realName":"Nubs Carson"},{"id":"U2","name":"ana","realName":"Ana Lima"}]}""",
                )
                "/api/slack/accounts/T1/direct" -> BrokerResponseFrame(frame.callId, 200, """{"channel":"D1"}""")
                "/api/slack/drafts" -> {
                    val list = if (draftOpen) {
                        """[{"id":"d1","accountId":"T1","teamName":"Acme","channel":"C1","destination":"#design","text":"Joining in five","revision":1,"phase":"open"}]"""
                    } else {
                        "[]"
                    }
                    BrokerResponseFrame(frame.callId, 200, """{"drafts":$list}""")
                }
                "/api/slack/drafts/d1/approve" -> {
                    draftOpen = false
                    approvedDrafts += 1
                    BrokerResponseFrame(frame.callId, 200, """{"id":"d1","accountId":"T1","channel":"C1","revision":1,"phase":"$decisionPhase","ts":"1700.5"}""")
                }
                "/api/slack/front" -> {
                    frontCalls.add(body?.stringOrNull("channel"))
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/messages/reply-draft" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    if (replyDraft != null) """{"draft":"$replyDraft"}""" else """{"draft":null}""",
                )
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"No route"}}""")
            }
        }
    }

    @Test
    fun rejectedReadOrUnconfirmedDeliveryCannotClearTheBadgeOrComposer() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true; markAccepted = false }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "delivery")))
        store.refreshAll()
        store.openConversation("C1")
        assertEquals(2, store.uiState.value.activeConversation?.unread)
        store.updateComposer("keep me")
        for (outcome in listOf("not_sent", "unconfirmed", "unknown")) {
            probe.sent = outcome
            assertFalse(store.sendMessage())
            assertEquals("keep me", store.uiState.value.composerText)
            assertNotNull(store.uiState.value.errorBanner)
        }
    }

    private suspend fun notice(store: SlackStore, path: String): Boolean {
        val replies = mutableListOf<Boolean>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://slack/$path", claimId = "slack-notice", ticket = 1, nonce = "notice", payload = null,
            replySink = AgentOpenReplySink { _, opened, _, _ -> replies += opened },
        )
        val result = SlackAgentOpenHandler.apply(store, verified)
        assertEquals(result, replies.single())
        return result
    }

    // spec/app/slack/index.md, "Story: Open Slack from its notice"
    @Test
    fun noticeSelectsTheExactWorkspaceBeforeReadingItsChannelAndThread() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true; secondWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "notice")))
        store.refreshAll()
        store.selectWorkspace("T2")
        assertTrue(notice(store, "conversations/T1/C1/1700000002.000100"))
        assertEquals("T1", store.uiState.value.activeAccountId)
        assertEquals("C1", store.uiState.value.activeChannelId)
        assertEquals("1700000002.000100", store.uiState.value.activeThreadTs)
        assertTrue(store.uiState.value.repliesLoaded)
        assertEquals(listOf("C1@1700000002.000100"), probe.markedChannels)
        assertTrue(probe.requestTimeouts.none { it.first.startsWith("/api/slack/accounts/T2/conversations/") })
        assertTrue(notice(store, "list"))
        assertNull(store.uiState.value.activeChannelId)
        assertEquals("d1", store.uiState.value.openDrafts.single().id)
        assertEquals(0, probe.approvedDrafts)
    }

    // spec/app/slack/index.md, "Story: Open Slack from its notice"
    @Test
    fun removedWorkspaceFallsBackToListAndNoticesNeverDiscardUnsentText() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "removed")))
        store.refreshAll()
        assertTrue(notice(store, "conversations/T1/C1"))
        store.updateComposer("keep my draft")
        assertFalse(notice(store, "list"))
        assertFalse(notice(store, "conversations/T2/C1"))
        assertEquals("keep my draft", store.uiState.value.composerText)
        store.updateComposer("")
        assertTrue(notice(store, "conversations/T2/C1/1700000002.000100"))
        assertNull(store.uiState.value.activeChannelId)
        assertEquals("T1", store.uiState.value.activeAccountId)
        assertEquals(1, probe.markedChannels.size)
        assertTrue(probe.requestTimeouts.none { it.first.endsWith("/replies") })
        assertTrue(probe.postedMessages.isEmpty())
    }

    // spec/app/slack/index.md, "Story: Open Slack from its notice"
    @Test
    fun failedOrStaleNoticeHistoryNeverOpensAThreadOnTheReplacementWorkspace() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true; secondWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "retired")))
        store.refreshAll()
        val route = "conversations/T1/C1/1700000002.000100"
        assertFalse(notice(store, "conversations/T1/C404/1700000002.000100"))
        assertNull(store.uiState.value.activeChannelId)
        probe.historyPage = "{}"
        assertFalse(notice(store, route))
        assertNull(store.uiState.value.activeChannelId)
        probe.historyPage = null
        val history = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.historyGate = history
        val old = async(start = CoroutineStart.UNDISPATCHED) { notice(store, route) }
        assertEquals("C1", store.uiState.value.activeChannelId)
        store.selectWorkspace("T2")
        history.complete(Unit)
        assertFalse(old.await())
        assertEquals("T2", store.uiState.value.activeAccountId)
        assertNull(store.uiState.value.activeChannelId)
        assertTrue(probe.markedChannels.isEmpty())
        assertTrue(probe.requestTimeouts.none { it.first.endsWith("/replies") })
    }

    @Test
    fun workspaceIdReuseDoesNotRetainAnotherUsersMessagesOrAcceptOldSignOut() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "replacement")))
        store.refreshAll()
        store.openConversation("C1")
        store.updateComposer("private")
        val revision = store.accountRevision
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.signOutGate = gate
        val old = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.signOutActiveWorkspace(revision) }
        assertFalse(store.signOutActiveWorkspace(revision))
        probe.connectedWorkspace = true
        probe.userId = "U2"
        store.refreshAll()
        assertNull(store.uiState.value.activeChannelId)
        assertTrue(store.uiState.value.messages.isEmpty())
        assertEquals("", store.uiState.value.composerText)
        assertFalse(store.signOutActiveWorkspace(revision))
        gate.complete(Unit)
        assertFalse(old.await())
        assertEquals("U2", store.uiState.value.activeAccount?.userId)
    }

    @Test
    fun canceledSignInCannotLaunchTheBrowserOrSaveLateState() = runTest {
        val probe = FakeSlackProbe()
        val state = InMemorySlackOAuthStateStore()
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "oauth")), state)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.startGate = gate
        val start = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.startWorkspaceConnect() }
        store.cancelWorkspaceConnect()
        gate.complete(Unit)
        assertNull(start.await())
        assertNull(state.load())
        assertNull(store.uiState.value.oauthAuthorizeUrlToOpen)
    }

    @Test
    fun workspaceDraftMustStillBeDisplayedAndTheReceiptMustConfirmDelivery() = runTest {
        val probe = FakeSlackProbe().apply {
            connectedWorkspace = true
            decisionPhase = "unconfirmed"
        }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "draft")))
        store.refreshAll()
        val displayed = store.uiState.value.openDrafts.single()
        assertFalse(store.approveDraft(displayed.copy()))
        assertEquals(0, probe.approvedDrafts)
        assertFalse(store.approveDraft(displayed))
        assertEquals(1, probe.approvedDrafts)
        assertFalse(store.uiState.value.draftBusy)
        assertNotNull(store.uiState.value.errorBanner)
        assertFalse(store.approveDraft(displayed))
        assertEquals(1, probe.approvedDrafts)
        store.setWorkspaceSwitcherOpen(true)
        val frames = SlackScreenFrameCache().apply { foregroundChanged(true) }
        assertNull(frames.frame(store.uiState.value, setOf(SLACK_MENU_LABEL)))
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)
    }

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    @Test
    fun delayedReplyCannotCrossProtectedHistoryOrAnInterruptedSlackVisit() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "draft-visit")))
        store.refreshAll()
        store.openConversation("C1")
        store.updateComposer("My own draft")
        val draft = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.replyDraftGate = draft
        val pending = async(start = CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        probe.historyPage = """
            {"messages":[{"ts":"1700000002.000100","user":"U1","userName":"nubs","text":"Login code 123456",
              "replyCount":0,"reactions":[],"edited":false,"own":true}]}
        """.trimIndent()
        store.refreshAll(isBackgroundPoll = true)
        assertTrue(store.uiState.value.messages.single().own)
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)
        assertFalse(store.uiState.value.draftingReply)
        assertFalse(store.generateAiDraftReply())
        probe.historyPage = null
        store.refreshAll(isBackgroundPoll = true)
        assertFalse(SlackContextBuilder.fromState(store.uiState.value).sensitive)
        draft.complete(Unit)
        assertFalse(pending.await())
        assertEquals("My own draft", store.uiState.value.composerText)

        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.replyDraftGate = first
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        store.setResumed(false)
        assertFalse(store.uiState.value.draftingReply)
        store.setResumed(true)
        assertFalse(store.generateAiDraftReply())
        store.refreshAll()
        val second = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.replyDraftGate = second
        val current = async(start = CoroutineStart.UNDISPATCHED) { store.generateAiDraftReply() }
        assertTrue(store.uiState.value.draftingReply)
        first.complete(Unit)
        assertFalse(interrupted.await())
        assertTrue(store.uiState.value.draftingReply)
        assertEquals("My own draft", store.uiState.value.composerText)
        second.complete(Unit)
        assertTrue(current.await())
        assertFalse(store.uiState.value.draftingReply)
        assertEquals(probe.replyDraft, store.uiState.value.composerText)
    }

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    @Test
    fun credentialsInVisibleSlackLabelsOrDraftsWithholdOffersAndContext() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "private-labels")))
        store.refreshAll()
        store.openConversation("C1")
        val ordinary = store.uiState.value
        val conversation = requireNotNull(ordinary.activeConversation)
        val message = ordinary.messages.first()
        val credential = "Login code 123456"
        val account = requireNotNull(ordinary.activeAccount).copy(teamName = credential)
        val frames = SlackScreenFrameCache().apply { foregroundChanged(true) }
        val controls = setOf(SLACK_MESSAGE_FIELD_LABEL)
        assertNotNull(frames.frame(ordinary, controls))
        for (protected in listOf(
            ordinary.copy(accounts = listOf(account)),
            ordinary.copy(conversations = listOf(conversation.copy(name = credential))),
            ordinary.copy(composerText = credential),
            ordinary.copy(messages = listOf(message.copy(text = "Security code A1B2C3"))),
            ordinary.copy(messages = listOf(message.copy(userName = credential))),
            ordinary.copy(messages = listOf(message.copy(files = listOf(SlackFile("f", credential))))),
            ordinary.copy(activeThreadTs = message.ts, repliesLoaded = true, threadReplies = listOf(message.copy(text = credential, own = true))),
        )) {
            assertNull(frames.frame(protected, controls))
            val snapshot = SlackContextBuilder.fromState(protected)
            assertTrue(snapshot.sensitive)
            assertNull(snapshot.focusedEntityId)
            assertFalse(snapshot.toBoundedSnapshotJson().contains(credential))
            assertFalse(snapshot.toBoundedSnapshotJson().contains("A1B2C3"))
        }
        store.updateComposer(credential)
        val before = probe.requestTimeouts.size
        assertFalse(store.generateAiDraftReply())
        assertEquals(before, probe.requestTimeouts.size)
        store.closeConversation()
        val list = store.uiState.value.copy(accounts = listOf(account), drafts = emptyList())
        assertFalse(list.canOfferScreen())
        assertFalse(SlackContextBuilder.fromState(list).toBoundedSnapshotJson().contains(credential))
    }

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    @Test
    fun conversationOpenedDuringABackgroundRefreshIsStillMarkedRead() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "overlap")))
        store.refreshAll()
        val history = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.historyGate = history
        val open = launch(start = CoroutineStart.UNDISPATCHED) { store.openConversation("C1") }
        val poll = launch(start = CoroutineStart.UNDISPATCHED) { store.refreshAll(isBackgroundPoll = true) }
        history.complete(Unit)
        open.join()
        poll.join()
        assertEquals(listOf("C1@1700000002.000100"), probe.markedChannels)
        assertEquals(0, store.uiState.value.activeConversation?.unread)
    }

    @Test
    fun leavingSlackReleasesNoticesAndLateHistoryCannotMarkRead() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "visibility")))
        store.refreshAll()
        val history = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.historyGate = history
        val open = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.openConversation("C1") }
        assertEquals(listOf("C1"), probe.frontCalls)
        store.setResumed(false)
        assertEquals(listOf("C1", null), probe.frontCalls)
        history.complete(Unit)
        open.await()
        assertTrue(probe.markedChannels.isEmpty())
        assertEquals(listOf("C1", null, null), probe.frontCalls)
        store.setResumed(true)
        assertTrue(store.uiState.value.checkingIdentity)
        assertEquals(null, probe.frontCalls.last())
        store.refreshAll()
        assertFalse(store.uiState.value.checkingIdentity)
        assertEquals("C1", probe.frontCalls.last())
        store.setResumed(false)
        val beforeSwitch = probe.frontCalls.size
        probe.userId = "U2"
        store.setResumed(true)
        store.refreshAll()
        assertFalse(store.uiState.value.checkingIdentity)
        assertTrue(probe.frontCalls.drop(beforeSwitch).none { it == "C1" })
        assertNull(probe.frontCalls.last())
        assertNull(store.uiState.value.activeChannelId)
    }

    @Test
    fun lateExchangeCannotCompleteAReplacementSlackSignIn() = runTest {
        val probe = FakeSlackProbe()
        val state = InMemorySlackOAuthStateStore()
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "oauth")), state)
        assertNotNull(store.startWorkspaceConnect())
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.completeGate = gate
        val exchange = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.handleOAuthCallback(ParsedSlackIntent.OAuthCallback("old-code", probe.activeState, null))
        }
        store.cancelWorkspaceConnect()
        probe.activeState = "state_replacement_1234567890"
        assertNotNull(store.startWorkspaceConnect())
        gate.complete(Unit)
        assertFalse(exchange.await())
        assertEquals(probe.activeState, store.uiState.value.oauthPendingState)
        assertEquals(probe.activeState, state.load()?.state)
        assertNull(store.uiState.value.activeAccount)
    }

    // spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"
    @Test
    fun leavingSlackDuringTheExchangeLeavesSignInAvailable() = runTest {
        val probe = FakeSlackProbe()
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "oauth")))
        assertNotNull(store.startWorkspaceConnect())
        probe.completeGate = kotlinx.coroutines.CompletableDeferred()
        val exchange = launch(start = CoroutineStart.UNDISPATCHED) {
            store.handleOAuthCallback(ParsedSlackIntent.OAuthCallback("code", probe.activeState, null))
        }
        assertTrue(store.uiState.value.completingOAuth)
        exchange.cancel()
        exchange.join()
        assertFalse(store.uiState.value.isOAuthInProgress)
        assertNotNull(store.startWorkspaceConnect())
    }

    @Test
    fun delayedSendCannotCrossVisitsOrClearNewerEdits() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val client = BinderResidentAgentClient(probe, "send-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()
        store.openConversation("C1")
        suspend fun checkSend(navigate: suspend () -> Unit) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            probe.sendGate = gate
            store.updateComposer("old message")
            val send = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.sendMessage() }
            assertTrue(store.uiState.value.sendingMessage)
            navigate()
            store.updateComposer("replacement")
            gate.complete(Unit)
            assertTrue(send.await())
            assertFalse(store.uiState.value.sendingMessage)
            assertEquals("replacement", store.uiState.value.composerText)
        }
        checkSend { store.openThread("1700000002.000100") }
        assertFalse(store.uiState.value.messages.any { it.text == "old message" })
        store.openConversation("C1")
        checkSend {
            store.closeConversation()
            store.openConversation("C1")
        }
        assertFalse(store.uiState.value.messages.any { it.text == "old message" })
        checkSend {}
    }

    // spec/app/slack/index.md, "Story: Know who a message mentions"
    @Test
    fun mentionNamesAndEditsPreserveOnlyRealUnchangedTokens() {
        val dir = mapOf("U1" to SlackUser("U1", "ana", "Ana Lima"))
        val raw = "Hi <@U1|Someone> and <@W123|Guest>"
        val editor = SlackMentionEdit(raw, dir, emptySet())
        assertEquals("Hi @Ana Lima and @Guest", editor.text)
        assertEquals("New $raw", editor.edited("New ${editor.text}"))
        assertEquals("Hi <@U1|Someone> and @Ana Lima", editor.edited("Hi @Ana Lima and @Ana Lima"))
        assertEquals("@Slack @Slackbot", SlackTextFormatter.formatMessageText("<@USLACK|USLACK> <@USLACKBOT>"))
        assertEquals("Slackbot", SlackTextFormatter.senderName("USLACKBOT", "USLACKBOT", dir))
        assertEquals("Member", SlackTextFormatter.senderName("U123", "U123", dir))
        assertNull(SlackTextFormatter.namedMember("U2", mapOf("U2" to dir.getValue("U1"))))
        assertEquals("@Looking up…", SlackTextFormatter.formatMessageText("<@U123|U123>", dir))
        assertEquals("@Unknown member", SlackTextFormatter.formatMessageText("<@U123>", dir, setOf("U123")))
        assertTrue(SlackTextFormatter.memberTokens("@Ana Lima &lt;@U1&gt; <https://example.com|@Ana>").none())
    }

    @Test
    fun threadAndSearchLookupsReuseOnlyExactAnswersAndRetryMalformedResults() = runTest {
        val probe = FakeSlackProbe().apply {
            connectedWorkspace = true
            threadReply = { "<@U123|Sam> <@W987> <@U123> <@U777>" }
        }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "mentions")))
        store.refreshAll()
        store.openConversation("C1")
        store.openThread("1700000002.000100")
        val queries = mutableListOf<String>()
        probe.userPage = { id ->
            queries += id
            when (id) {
                "U123" -> """{"users":[{"id":"U123","name":"sam"}]}"""
                "W987" -> """{"users":[{"id":"W988","name":"different"}]}"""
                else -> "{}"
            }
        }
        store.resolveVisibleMentions()
        assertEquals(listOf("U123", "W987", "U777"), queries)
        assertEquals(setOf("W987"), store.uiState.value.unknownMembers)
        assertEquals("sam", store.uiState.value.directory["U123"]?.name)
        assertNull(store.uiState.value.directory["W988"])
        store.closeConversation()
        probe.searchPage = { """{"matches":[{"channel":"C1","ts":"1700000002.000100","text":"<@U123> <@W987> <@U777>"}]}""" }
        store.updateSearchQuery("sam")
        assertTrue(store.runSearch())
        store.resolveVisibleMentions()
        assertEquals(listOf("U123", "W987", "U777", "U777"), queries)
        val current = store.uiState.value
        store.showMemberProfile(current, current.directory.getValue("U123"))
        assertEquals("U123", store.uiState.value.memberProfile?.id)
        store.setResumed(false)
        assertNull(store.uiState.value.memberProfile)
    }

    @Test
    fun profilesArePrivateAndBoundToTheDisplayedMemberAndVisit() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "member")))
        store.refreshAll()
        store.openConversation("C1")
        val source = store.uiState.value
        val person = source.directory.getValue("U1")
        store.showMemberProfile(source, source.directory.getValue("U2"))
        assertNull(store.uiState.value.memberProfile)
        store.showMemberProfile(source, person)
        val opened = store.uiState.value
        val profile = requireNotNull(opened.memberProfile)
        assertFalse(opened.canOfferScreen())
        assertTrue(SlackContextBuilder.fromState(opened).sensitive)
        assertTrue(opened.canMessageProfile(profile))
        assertFalse(opened.copy(composerText = "unsent").canMessageProfile(profile))
        val dm = SlackConversation("D2", "direct", "nubs", "Nubs Carson", peer = person.id)
        assertFalse(opened.copy(activeChannelId = "D2", openedFromConversation = dm).canMessageProfile(profile))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.directGate = gate
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { store.openDirectWithUser("U1", profile) }
        store.showMemberProfile(opened, null)
        gate.complete(Unit)
        pending.join()
        assertEquals("C1", store.uiState.value.activeChannelId)
        store.closeConversation()
        store.openConversation("C1")
        store.showMemberProfile(source, person)
        assertNull(store.uiState.value.memberProfile)
        assertTrue(probe.postedMessages.isEmpty())
    }

    @Test
    fun textFormatterOAuthValidatorAndIntentParserWorkCorrectly() {
        val dir = mapOf("U2" to SlackUser("U2", "ana", "Ana Lima"))
        assertEquals(
            "Hi @Ana Lima, check Specs (https://alpha.phone/specs) & @here in #design",
            SlackTextFormatter.formatMessageText(
                "Hi <@U2>, check <https://alpha.phone/specs|Specs> &amp; <!here> in <#C1|design>",
                dir,
            ),
        )
        assertEquals("\uD83D\uDD25", SlackTextFormatter.reactionDisplay("fire"))
        assertEquals("\uD83D\uDC4D", SlackTextFormatter.reactionDisplay("+1::skin-tone-3"))

        val validUrl = "https://slack.com/oauth/v2/authorize?client_id=1.2&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fstandalone&code_challenge_method=S256&state=state_valid_123456"
        assertTrue(SlackOAuthValidator.isValidAuthorizeUrl(validUrl))
        assertFalse(SlackOAuthValidator.isValidAuthorizeUrl("http://evil.example/oauth/v2/authorize?state=1234"))
        assertFalse(SlackOAuthValidator.isValidAuthorizeUrl("https://slack.com/oauth/v2/authorize?redirect_uri=https://evil&code_challenge_method=S256&state=abcdef"))

        val cb = SlackIntentParser.parse(
            "android.intent.action.VIEW",
            "alphaphone://slack/oauth/standalone?code=xyz&state=state_valid_123456",
        ) as ParsedSlackIntent.OAuthCallback
        assertEquals("xyz", cb.code)
        assertEquals("state_valid_123456", cb.state)

        val deep = SlackIntentParser.parse(
            "android.intent.action.VIEW",
            "slack://channel?team=T1&id=C1",
        ) as ParsedSlackIntent.DeepLink
        assertEquals("T1", deep.teamId)
        assertEquals("C1", deep.channelId)
    }

    @Test
    fun oauthConnectChannelsThreadsDraftsAndSignOutFlowEndToEnd() = runTest {
        val probe = FakeSlackProbe()
        val client = BinderResidentAgentClient(probe, "slack-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        assertFalse(store.uiState.value.isConnected)
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)

        val authUrl = store.startWorkspaceConnect()
        assertNotNull(authUrl)
        assertTrue(store.uiState.value.isOAuthInProgress)

        assertFalse(store.handleOAuthCallback(ParsedSlackIntent.OAuthCallback("code1", "wrong_state", null)))
        assertTrue(store.handleOAuthCallback(ParsedSlackIntent.OAuthCallback("code1", probe.activeState, null)))
        assertTrue(store.uiState.value.isConnected)
        assertEquals("Acme", store.uiState.value.activeAccount?.teamName)
        assertEquals(2, store.uiState.value.conversations.size)
        assertEquals(1, store.uiState.value.openDrafts.size)

        assertTrue(store.approveDraft(store.uiState.value.openDrafts.single()))
        assertEquals(1, probe.approvedDrafts)
        assertTrue(store.uiState.value.openDrafts.isEmpty())

        store.openConversation("C1")
        assertEquals(2, store.uiState.value.messages.size)
        assertTrue(probe.markedChannels.contains("C1@1700000002.000100"))

        assertTrue(store.generateAiDraftReply())
        assertEquals("Looking at the mockups now, will share notes shortly.", store.uiState.value.composerText)

        assertFalse(store.sendMessage(userInitiatedTap = false))
        assertTrue(probe.postedMessages.isEmpty())

        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals(listOf("C1:Looking at the mockups now, will share notes shortly."), probe.postedMessages)

        store.openThread("1700000002.000100")
        assertEquals(2, store.uiState.value.threadReplies.size)
        store.updateComposer("Thread reply")
        fun threadRow(ts: String) =
            """{"ts":"$ts","threadTs":"1700000002.000100","user":"U1","userName":"nubs","text":"Row $ts","replyCount":0,"reactions":[],"edited":false,"own":true}"""
        probe.threadPage = """{"messages":[${threadRow("1700000002.000100")},${threadRow("1700000003.000100")}],"nextCursor":"next="}"""
        probe.lastThreadPage = """{"messages":[${threadRow("1700000002.000100")},${threadRow("1700000009.000100")}]}"""
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals("C1@1700000002.000100:Thread reply", probe.postedMessages.last())
        assertEquals(
            listOf("1700000002.000100", "1700000003.000100", "1700000009.000100"),
            store.uiState.value.threadReplies.map { it.ts },
        )

        store.updateSearchQuery("mockups")
        store.runSearch()
        assertEquals(1, store.uiState.value.searchMatches.size)

        assertTrue(store.signOutActiveWorkspace())
        assertFalse(store.uiState.value.isConnected)
    }

    // spec/app/slack/index.md, "Story: Search my Slack workspace"
    @Test
    fun typingWaitsForTheLastKeyAndAnOlderIdenticalQueryCannotReplaceItsAnswer() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val store = SlackStore(SlackApiClient(BinderResidentAgentClient(probe, "search")))
        store.refreshAll()
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        probe.searchPage = {
            first.complete(Unit)
            release.await()
            """{"matches":[]}"""
        }
        fun type(query: String) = async(start = CoroutineStart.UNDISPATCHED) {
            store.updateSearchQuery(query)
            store.runSearch()
        }
        val initial = type("d")
        kotlinx.coroutines.delay(250)
        val older = type("design")
        kotlinx.coroutines.delay(250)
        assertFalse(first.isCompleted)
        assertFalse(initial.await())
        first.await()
        probe.searchPage = { null }
        val changed = type("other")
        assertTrue(type("design").await())
        assertFalse(changed.await())
        release.complete(Unit)
        assertFalse(older.await())
        assertEquals(2, probe.requestTimeouts.count { it.first.endsWith("/search") })
        assertEquals("design", store.uiState.value.searchMatches.single().channelName)
        probe.conversationsFound = { query ->
            when (query) {
                "" -> null
                "general" -> """{"conversations":[{"id":"C99","kind":"channel","name":"general","title":"general"}]}"""
                else -> """{"conversations":[]}"""
            }
        }
        fun channelsShown() = store.uiState.value.let {
            SlackChannelGrouping.partition(it.conversations, it.section, it.searchQuery).channels.map { channel -> channel.id }
        }
        assertTrue(type("general").await())
        assertEquals(listOf("C99"), channelsShown())
        val byTopic = type("reviews")
        assertEquals(listOf("C1"), channelsShown())
        assertTrue(store.uiState.value.loadingConversations)
        assertTrue(byTopic.await())
        assertEquals(listOf("C1"), channelsShown())
        assertFalse(store.uiState.value.loadingConversations)
        probe.searchPage = { "{}" }
        assertFalse(type("failed").await())
        probe.searchPage = { null }
        val listed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val polling = kotlinx.coroutines.CompletableDeferred<Unit>()
        val polled = kotlinx.coroutines.CompletableDeferred<Unit>()
        var reads = 0
        probe.conversationsFound = {
            when (++reads) {
                1 -> listed.await()
                2 -> {
                    polling.complete(Unit)
                    polled.await()
                }
            }
            null
        }
        val overlapped = type("design")
        kotlinx.coroutines.delay(350)
        val poll = launch { store.refreshAll(isBackgroundPoll = true) }
        polling.await()
        listed.complete(Unit)
        assertTrue(overlapped.await())
        assertNull(store.uiState.value.errorBanner)
        polled.complete(Unit)
        poll.join()
        assertFalse(store.uiState.value.loadingConversations)
        val searches = probe.requestTimeouts.count { it.first.endsWith("/search") }
        val interrupted = type("away")
        store.setResumed(false)
        assertFalse(interrupted.await())
        assertEquals(searches, probe.requestTimeouts.count { it.first.endsWith("/search") })
    }

    @Test
    fun screenActionsAndAgentOpenWorkWithoutAutoSending() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val client = BinderResidentAgentClient(probe, "slack-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()

        val frameCache = SlackScreenFrameCache()
        frameCache.foregroundChanged(true)
        var clipped = emptySet<String>()
        var laidOutQuery: String? = null
        var clearDrawn = true
        var autoDraw = true
        val pill = MountedSearchPill {
            val query = laidOutQuery ?: store.uiState.value.searchQuery
            SearchPillDrawing(query, clearVisible = query.isNotEmpty() && clearDrawn, emptyHintVisible = query.isEmpty())
        }
        frameCache.placeSearch(pill, true)
        fun frame(): SlackScreenFrame? {
            val state = store.uiState.value
            val controls = when {
                state.newDmDialogOpen -> setOf(SLACK_PERSON_LABEL, "Close")
                state.menuOpen -> setOf(SLACK_REFRESH_LABEL)
                state.activeThreadTs != null -> setOf(SLACK_BACK_CHANNEL_LABEL, SLACK_MESSAGE_FIELD_LABEL)
                state.activeChannelId != null -> setOf(SLACK_BACK_LABEL, SLACK_MESSAGE_FIELD_LABEL) +
                    state.messages.filter { it.replyCount > 0 }.map { it.threadAnchor }
                else -> SlackSection.entries.map { it.label }.toSet() + setOf(SLACK_NEW_DM_LABEL, SLACK_MENU_LABEL)
            }
            return frameCache.frame(state, controls - clipped)
        }
        backgroundScope.launch { store.uiState.collect { if (autoDraw) frame() } }
        val actions = ScreenActions<Any, SlackScreenFrame> { drawn ->
            store.slackScreenSurface(drawn, frameCache)
        }
        val assistant = Any()
        fun offer() = actions.offer(assistant, frame())
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press): Boolean? {
            val id = requireNotNull(offer()).targets.single { it.label == label }.id
            return actions.perform(assistant, frame(), id, input)
        }
        assertNull(offer())
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)
        probe.draftOpen = false
        store.refreshAll()
        val listContext = SlackContextBuilder.fromState(store.uiState.value)
        assertEquals("Slack conversations", listContext.summary)
        assertTrue(listContext.metadata.isEmpty())
        val direct = requireNotNull(offer()).targets.single { it.label == "Direct" }
        clipped = setOf("Direct")
        assertEquals(false, actions.perform(assistant, frame(), direct.id, ScreenInput.Press))
        assertEquals(SlackSection.ALL, store.uiState.value.section)
        frameCache.placeSearch(pill, false)
        assertTrue(requireNotNull(offer()).targets.none { it.label == SLACK_SEARCH_LABEL || it.label == "Direct" })
        frameCache.placeSearch(pill, true)
        val listFrame = requireNotNull(frame())
        val listOffer = requireNotNull(actions.offer(assistant, listFrame))
        assertEquals("slack-channels", listOffer.layer)
        val searchId = listOffer.targets.single { it.label == SLACK_SEARCH_LABEL }.id
        assertTrue(actions.perform(assistant, frame(), searchId, ScreenInput.Fill("design")) == true)
        assertEquals("design", store.uiState.value.searchQuery)
        assertEquals(false, actions.perform(assistant, frame(), searchId, ScreenInput.Fill("stale")))
        assertEquals("design", store.uiState.value.searchMatches.single().channelName)
        laidOutQuery = "old text"
        assertTrue(requireNotNull(offer()).targets.none { it.label == SLACK_SEARCH_LABEL || it.label == "Clear search" })
        laidOutQuery = null
        val clear = requireNotNull(offer()).targets.single { it.label == "Clear search" }
        clearDrawn = false
        assertEquals(false, actions.perform(assistant, frame(), clear.id, ScreenInput.Press))
        assertTrue(requireNotNull(offer()).targets.none { it.label == "Clear search" })
        clearDrawn = true
        val beforeRail = requireNotNull(offer()).targets.single { it.label == SLACK_SEARCH_LABEL }
        store.setWorkspaceSwitcherOpen(true)
        assertEquals(false, actions.perform(assistant, frame(), beforeRail.id, ScreenInput.Fill("stale")))
        assertEquals("design", store.uiState.value.searchQuery)
        assertNull(offer())
        store.setWorkspaceSwitcherOpen(false)
        probe.searchPage = { "{}" }
        assertNull(act(SLACK_SEARCH_LABEL, ScreenInput.Fill("failed")))
        assertNotNull(store.uiState.value.errorBanner)
        probe.searchPage = { null }
        assertEquals(true, act("Clear search"))
        assertEquals(true, act("Channels"))
        assertEquals(SlackSection.CHANNELS, store.uiState.value.section)
        assertEquals(true, act("More Slack options"))
        assertEquals(listOf("Refresh"), offer()?.targets?.map { it.label })
        assertEquals(true, act("Refresh"))
        assertEquals(true, act("New message"))
        assertEquals(true, act("Find a person", ScreenInput.Fill("ana")))
        assertEquals("ana", store.uiState.value.newDmQuery)
        autoDraw = false
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            act("Find a person", ScreenInput.Fill("bob"))
        }
        assertFalse(pending.isCompleted)
        store.setNewDmDialogOpen(false)
        store.setNewDmDialogOpen(true)
        store.searchPeopleForDm("bob")
        frame()
        assertNull(pending.await())
        autoDraw = true
        assertEquals(true, act("Close"))
        assertTrue(store.uiState.value.newDmQuery.isEmpty())

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://slack/channel/C1?draft=Reviewing+now",
            claimId = "slk-1",
            ticket = 1,
            nonce = "n-slk",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(SlackAgentOpenHandler.apply(store, verified))
        assertEquals("C1", store.uiState.value.activeChannelId)
        assertEquals("Reviewing now", store.uiState.value.composerText)
        assertTrue(probe.postedMessages.isEmpty())
        assertEquals(true to null, replies.single())

        val ctx = SlackContextBuilder.fromState(store.uiState.value)
        assertFalse(ctx.sensitive)
        assertEquals("Slack conversation", ctx.summary)
        assertEquals("/slack/channel", ctx.route)
        assertNull(ctx.focusedEntityId)
        assertTrue(ctx.metadata.isEmpty())
        val wire = ctx.toBoundedSnapshotJson()
        assertFalse(wire.contains("C1"))
        assertFalse(wire.contains(requireNotNull(store.uiState.value.activeAccount).teamName))
        assertEquals(listOf("Message"), offer()?.targets?.map { it.label })
        val mountedDraft = requireNotNull(offer()).targets.single()
        clipped = setOf(SLACK_MESSAGE_FIELD_LABEL)
        assertEquals(false, actions.perform(assistant, frame(), mountedDraft.id, ScreenInput.Fill("Hidden")))
        assertNull(offer())
        assertEquals("Reviewing now", store.uiState.value.composerText)
        clipped = emptySet()
        assertEquals(true, act("Message", ScreenInput.Fill("Unsent")))
        assertEquals("Unsent", store.uiState.value.composerText)
        val draft = requireNotNull(offer()).targets.single()
        val own = store.uiState.value.messages.first { it.own }
        store.setMessageActionTarget(own)
        assertNull(offer())
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)
        store.setMessageActionTarget(null)
        store.requestDeleteMessage(own)
        assertNull(offer())
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)
        store.dismissDeleteMessage()
        assertEquals(false, actions.perform(assistant, frame(), draft.id, ScreenInput.Fill("stale")))
        assertEquals("Unsent", store.uiState.value.composerText)
        store.beginEditMessage(own)
        assertNull(store.uiState.value.editingMessage)
        assertEquals("Unsent", store.uiState.value.composerText)
        store.updateComposer("")
        store.beginEditMessage(own)
        assertNull(offer())
        assertTrue(SlackContextBuilder.fromState(store.uiState.value).sensitive)
        assertEquals(own.text, store.uiState.value.composerText)
        store.cancelEditMessage()
        assertTrue(requireNotNull(offer()).targets.none { it.label == SLACK_OPEN_THREAD_LABEL })
        val parent = store.uiState.value.messages.single { !it.own }
        clipped = setOf(own.threadAnchor)
        val beforeScroll = requireNotNull(offer()).targets.single { it.label == SLACK_OPEN_THREAD_LABEL }
        clipped = setOf(parent.threadAnchor)
        assertEquals(false, actions.perform(assistant, frame(), beforeScroll.id, ScreenInput.Press))
        val beforeDraft = requireNotNull(offer()).targets.single { it.label == SLACK_OPEN_THREAD_LABEL }
        store.updateComposer("Owner draft")
        assertEquals(false, actions.perform(assistant, frame(), beforeDraft.id, ScreenInput.Press))
        assertEquals("Owner draft", store.uiState.value.composerText)
        store.updateComposer("")
        clipped = setOf(own.threadAnchor)
        val root = """{"ts":"${parent.ts}","user":"U2","userName":"ana","text":"Review","replyCount":0,"reactions":[],"edited":false,"own":false}"""
        for (page in listOf("""{"messages":[]}""", """{"messages":[$root]}""")) {
            probe.threadPage = page
            assertNull(act(SLACK_OPEN_THREAD_LABEL))
            assertTrue(store.uiState.value.repliesLoaded)
            assertEquals(parent.ts, store.uiState.value.activeThreadTs)
            assertEquals(true, act(SLACK_BACK_CHANNEL_LABEL))
        }
        val reply = """{"ts":"1700000003.000100","threadTs":"${parent.ts}","user":"U2","userName":"ana","text":"Reply","replyCount":0,"reactions":[],"edited":false,"own":false}"""
        for (page in listOf(
            "{}",
            """{"messages":[$reply,null]}""",
            """{"messages":[$reply,{}]}""",
            """{"messages":[{"ts":"1700000003.000100","threadTs":"${parent.ts}"}]}""",
            """{"messages":[$reply,$reply]}""",
            """{"messages":[$root,${reply.replace(parent.ts, own.ts)}]}""",
        )) {
            probe.threadPage = page
            assertNull(act(SLACK_OPEN_THREAD_LABEL))
            assertFalse(store.uiState.value.repliesLoaded)
            assertTrue(store.uiState.value.threadReplies.isEmpty())
            assertNull(offer())
            store.closeThread()
        }
        probe.threadPage = null
        probe.threadReply = { "Verification code 123456" }
        assertNull(act(SLACK_OPEN_THREAD_LABEL))
        assertTrue(store.uiState.value.repliesLoaded)
        assertNull(offer())
        store.closeThread()
        probe.threadReply = {
            store.closeThread()
            probe.threadReply = { "New reply" }
            store.openThread(parent.ts)
            "Late reply"
        }
        assertNull(act(SLACK_OPEN_THREAD_LABEL))
        assertTrue(store.uiState.value.threadReplies.any { it.text == "New reply" })
        assertEquals(true, act(SLACK_BACK_CHANNEL_LABEL))
        clipped = setOf(own.threadAnchor, SLACK_BACK_CHANNEL_LABEL)
        val opening = async(start = CoroutineStart.UNDISPATCHED) { act(SLACK_OPEN_THREAD_LABEL) }
        assertEquals(parent.ts, store.uiState.value.activeThreadTs)
        assertTrue(store.uiState.value.repliesLoaded)
        frame()
        assertFalse(opening.isCompleted)
        assertEquals(listOf(SLACK_MESSAGE_FIELD_LABEL), offer()?.targets?.map { it.label })
        clipped = setOf(own.threadAnchor)
        frame()
        assertEquals(true, opening.await())
        assertEquals(true, act(SLACK_BACK_CHANNEL_LABEL))
        val back = requireNotNull(offer()).targets.single { it.label == "Back to channels" }
        store.openThread("1700000002.000100")
        assertEquals(false, actions.perform(assistant, frame(), back.id, ScreenInput.Press))
        assertEquals("slack-thread", offer()?.layer)
        val threadContext = SlackContextBuilder.fromState(store.uiState.value)
        assertEquals("Slack thread", threadContext.summary)
        assertNull(threadContext.focusedEntityId)
        assertTrue(threadContext.metadata.isEmpty())
        assertEquals(true, act("Message", ScreenInput.Fill("Thread draft")))
        assertEquals(listOf("Message"), offer()?.targets?.map { it.label })
        store.updateComposer("")
        assertEquals(true, act("Back to channel"))
        assertEquals("slack-conversation", offer()?.layer)
        assertEquals(true, act("Back to channels"))
        assertEquals("slack-channels", offer()?.layer)
        assertTrue(probe.postedMessages.isEmpty())

        val beforeSignOut = requireNotNull(offer()).targets.single { it.label == SLACK_SEARCH_LABEL }
        store.setSignOutConfirmOpen(true)
        assertNull(offer())
        var withheldWhileSigningOut = false
        probe.onSignOut = {
            withheldWhileSigningOut = offer() == null && SlackContextBuilder.fromState(store.uiState.value).sensitive
        }
        assertTrue(store.signOutActiveWorkspace())
        assertTrue(withheldWhileSigningOut)
        assertNull(offer())
        assertEquals(false, actions.perform(assistant, frame(), beforeSignOut.id, ScreenInput.Fill("stale")))
    }

    @Test
    fun oauthDenialAndCancelClearPendingStateCleanly() = runTest {
        val probe = FakeSlackProbe()
        val client = BinderResidentAgentClient(probe, "slack-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        assertNotNull(store.startWorkspaceConnect())
        assertTrue(store.uiState.value.isOAuthInProgress)

        assertFalse(store.handleOAuthCallback(ParsedSlackIntent.OAuthCallback(null, probe.activeState, "access_denied")))
        assertFalse(store.uiState.value.isOAuthInProgress)
        assertNotNull(store.uiState.value.errorBanner)

        assertNotNull(store.startWorkspaceConnect())
        store.cancelWorkspaceConnect()
        assertFalse(store.uiState.value.isOAuthInProgress)
        assertNull(store.uiState.value.oauthAuthorizeUrlToOpen)
    }

    @Test
    fun muteToggleReactionAndNewDmFlowUpdateState() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val client = BinderResidentAgentClient(probe, "slack-test")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()

        store.openConversation("C1")
        assertFalse(store.uiState.value.activeConversation!!.muted)
        store.toggleMuteActiveConversation()
        assertTrue(store.uiState.value.activeConversation!!.muted)

        store.toggleReaction("1700000002.000100", "fire", currentlyMine = false)
        store.setNewDmDialogOpen(true)
        store.searchPeopleForDm("ana")
        assertEquals(2, store.uiState.value.newDmUsers.size)
        store.openDirectWithUser("U2")
        assertEquals("D1", store.uiState.value.activeChannelId)
        assertFalse(store.uiState.value.newDmDialogOpen)
    }

    @Test
    fun unreachableBrokerSetsUnreachableWithoutFakeWorkspaces() = runTest {
        val disconnectedProbe = object : VerifiedProbe {
            override val isConnected: Boolean = false
            override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() {}
        }
        val client = BinderResidentAgentClient(disconnectedProbe, "slack-offline")
        client.connect()
        val store = SlackStore(SlackApiClient(client))

        store.refreshAll()
        assertTrue(store.uiState.value.unreachable)
        assertTrue(store.uiState.value.accounts.isEmpty())
        assertTrue(store.uiState.value.conversations.isEmpty())
    }

    @Test
    fun channelGroupingWorkspaceMonogramAndThreadPresentationWorkCorrectly() = runTest {
        assertEquals("AC", SlackTextFormatter.workspaceMonogram("Acme"))
        assertEquals("AO", SlackTextFormatter.workspaceMonogram("Alpha OS"))
        assertEquals("SL", SlackTextFormatter.workspaceMonogram("   "))

        val conversations = listOf(
            SlackConversation(id = "C1", kind = "channel", name = "design", title = "design", topic = "UI", unread = 2, mentions = 1),
            SlackConversation(id = "C2", kind = "private", name = "exec", title = "exec", unread = 1),
            SlackConversation(id = "D1", kind = "direct", name = "ana", title = "Ana Lima", unread = 3),
            SlackConversation(id = "G1", kind = "group", name = "mpdm-ana--sam-1", title = "mpdm-ana--sam-1", unread = 0),
        )
        val allGroups = SlackChannelGrouping.partition(conversations, SlackSection.ALL)
        assertEquals(listOf("C1", "C2"), allGroups.channels.map { it.id })
        assertEquals(listOf("D1", "G1"), allGroups.directMessages.map { it.id })
        assertEquals(3, allGroups.channelsUnread)
        assertEquals(3, allGroups.directMessagesUnread)

        val channelsOnly = SlackChannelGrouping.partition(conversations, SlackSection.CHANNELS)
        assertEquals(2, channelsOnly.channels.size)
        assertTrue(channelsOnly.directMessages.isEmpty())

        val directOnly = SlackChannelGrouping.partition(conversations, SlackSection.DIRECT)
        assertTrue(directOnly.channels.isEmpty())
        assertEquals(2, directOnly.directMessages.size)

        val filtered = SlackChannelGrouping.partition(conversations, SlackSection.ALL, searchQuery = "ui")
        assertEquals(listOf("C1"), filtered.channels.map { it.id })
        assertTrue(filtered.directMessages.isEmpty())

        val parent = SlackMessage(ts = "1700000002.000100", user = "U2", userName = "ana", text = "Parent")
        val reply = SlackMessage(ts = "1700000003.000100", user = "U1", userName = "nubs", text = "Reply", threadTs = parent.ts)
        val presentation = SlackChannelGrouping.buildThreadPresentation(
            activeThreadTs = parent.ts,
            channelMessages = listOf(parent),
            threadReplies = listOf(parent, reply),
        )
        assertEquals(parent.ts, presentation.parent?.ts)
        assertEquals(listOf(reply.ts), presentation.replies.map { it.ts })
        assertEquals(1, presentation.replyCount)

        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val client = BinderResidentAgentClient(probe, "slack-sections")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()

        assertFalse(store.uiState.value.channelsCollapsed)
        assertFalse(store.uiState.value.directMessagesCollapsed)
        assertFalse(store.uiState.value.workspaceSwitcherOpen)

        store.toggleChannelsCollapsed()
        store.toggleDirectMessagesCollapsed()
        store.setWorkspaceSwitcherOpen(true)
        assertTrue(store.uiState.value.channelsCollapsed)
        assertTrue(store.uiState.value.directMessagesCollapsed)
        assertTrue(store.uiState.value.workspaceSwitcherOpen)

        store.selectWorkspace("T1")
        assertFalse(store.uiState.value.workspaceSwitcherOpen)
    }

    @Test
    fun bareAgentOpenSucceedsWhenSignedOutWhileChannelAndSearchRequireAuth() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = false }
        val client = BinderResidentAgentClient(probe, "slack-signed-out")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()
        assertFalse(store.uiState.value.isConnected)

        val bareReplies = mutableListOf<Pair<Boolean, String?>>()
        val bareOpen = VerifiedAgentOpen(
            uri = "alpha://slack/",
            claimId = "slk-bare",
            ticket = 1,
            nonce = "n-bare",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> bareReplies.add(switched to err) },
        )
        assertTrue(SlackAgentOpenHandler.apply(store, bareOpen))
        assertEquals(true to null, bareReplies.single())

        val channelReplies = mutableListOf<Pair<Boolean, String?>>()
        val channelOpen = VerifiedAgentOpen(
            uri = "alpha://slack/channel/C1",
            claimId = "slk-chan",
            ticket = 2,
            nonce = "n-chan",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> channelReplies.add(switched to err) },
        )
        assertFalse(SlackAgentOpenHandler.apply(store, channelOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, channelReplies.single())

        val searchReplies = mutableListOf<Pair<Boolean, String?>>()
        val searchOpen = VerifiedAgentOpen(
            uri = "alpha://slack/?search=release",
            claimId = "slk-search",
            ticket = 3,
            nonce = "n-search",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> searchReplies.add(switched to err) },
        )
        assertFalse(SlackAgentOpenHandler.apply(store, searchOpen))
        assertEquals(false to ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract.FAIL_NOT_READY, searchReplies.single())
    }

    @Test
    fun oauthEndpointsUseExtendedTimeoutWhileAccountListingKeepsDefaultTimeout() = runTest {
        val probe = FakeSlackProbe()
        val client = BinderResidentAgentClient(probe, "slack-timeout")
        client.connect()
        val api = SlackApiClient(client)

        api.listAccounts()
        api.startOAuth()
        api.completeOAuth("code-1", probe.activeState)

        val byPath = probe.requestTimeouts.toMap()
        assertEquals(AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS, byPath["/api/slack/accounts"])
        assertEquals(SlackApiClient.OAUTH_TIMEOUT_MS, byPath["/api/slack/oauth/start"])
        assertEquals(SlackApiClient.OAUTH_TIMEOUT_MS, byPath["/api/slack/oauth/complete"])
    }

    @Test
    fun persistedOAuthStateSurvivesRecreationAndExpiresCleanly() = runTest {
        var clockMs = 1_764_750_000_000L
        val probe = FakeSlackProbe()
        val client = BinderResidentAgentClient(probe, "slack-persist")
        client.connect()
        val sharedState = InMemorySlackOAuthStateStore()

        val firstStore = SlackStore(SlackApiClient(client), oauthStateStore = sharedState, nowMs = { clockMs })
        firstStore.refreshAll()
        assertNotNull(firstStore.startWorkspaceConnect())
        assertNotNull(sharedState.load())

        val recreatedStore = SlackStore(SlackApiClient(client), oauthStateStore = sharedState, nowMs = { clockMs })
        assertTrue(recreatedStore.uiState.value.isOAuthInProgress)
        assertEquals(probe.activeState, recreatedStore.uiState.value.oauthPendingState)

        assertTrue(recreatedStore.handleOAuthCallback(ParsedSlackIntent.OAuthCallback("code-recreated", probe.activeState, null)))
        assertTrue(recreatedStore.uiState.value.isConnected)
        assertFalse(recreatedStore.uiState.value.isOAuthInProgress)
        assertNull(sharedState.load())

        assertTrue(recreatedStore.signOutActiveWorkspace())
        assertNotNull(recreatedStore.startWorkspaceConnect())
        recreatedStore.failWorkspaceConnect("No browser available to open Slack sign-in.")
        assertFalse(recreatedStore.uiState.value.isOAuthInProgress)
        assertEquals("No browser available to open Slack sign-in.", recreatedStore.uiState.value.errorBanner)
        assertNull(sharedState.load())

        assertNotNull(recreatedStore.startWorkspaceConnect())
        clockMs += SlackStore.DEFAULT_OAUTH_TTL_MS + 1_000L
        assertFalse(recreatedStore.handleOAuthCallback(ParsedSlackIntent.OAuthCallback("late-code", probe.activeState, null)))
        assertEquals(SlackStore.OAUTH_EXPIRED_MESSAGE, recreatedStore.uiState.value.errorBanner)
        assertFalse(recreatedStore.uiState.value.isOAuthInProgress)
        assertNull(sharedState.load())
    }

    @Test
    fun openingConversationOutsideCurrentListAndBackgroundPollErrorPreservationWork() = runTest {
        val probe = FakeSlackProbe().apply { connectedWorkspace = true }
        val client = BinderResidentAgentClient(probe, "slack-fallback")
        client.connect()
        val store = SlackStore(SlackApiClient(client))
        store.refreshAll()

        store.openConversation("C_UNLISTED", prefillDraft = "Hello team")
        val opened = store.uiState.value.activeConversation
        assertNotNull(opened)
        assertEquals("C_UNLISTED", opened!!.id)
        assertEquals("Hello team", store.uiState.value.composerText)

        store.openConversation("C1")
        store.failWorkspaceConnect("Send failed transiently.")
        store.refreshAll(isBackgroundPoll = true)
        assertEquals("Send failed transiently.", store.uiState.value.errorBanner)

        store.refreshAll(isBackgroundPoll = false)
        assertNull(store.uiState.value.errorBanner)
    }
}
