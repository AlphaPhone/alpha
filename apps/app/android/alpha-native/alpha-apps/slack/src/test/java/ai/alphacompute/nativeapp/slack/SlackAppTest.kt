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

    private class FakeSlackProbe : BinderBrokerProbe {
        var connectedWorkspace = false
        var onSignOut: () -> Unit = {}
        var threadReply: suspend () -> String = { "Added dark mode slides" }
        var activeState = "state_valid_1234567890abcdef"
        val postedMessages = mutableListOf<String>()
        val markedChannels = mutableListOf<String>()
        val requestTimeouts = mutableListOf<Pair<String, Long>>()
        var draftOpen = true
        var approvedDrafts = 0
        var replyDraft: String? = "Looking at the mockups now, will share notes shortly."

        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val path = frame.path.substringBefore('?')
            requestTimeouts.add(path to timeoutMs)
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            return when (path) {
                "/api/slack/accounts" -> {
                    val list = if (connectedWorkspace) {
                        """[{"accountId":"T1","teamId":"T1","teamName":"Acme","userId":"U1","userName":"nubs"}]"""
                    } else {
                        "[]"
                    }
                    BrokerResponseFrame(frame.callId, 200, """{"accounts":$list,"signIn":"available"}""")
                }
                "/api/slack/oauth/start" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"authorizeUrl":"https://slack.com/oauth/v2/authorize?client_id=1.2&user_scope=chat:write&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fstandalone&code_challenge=abc&code_challenge_method=S256&state=$activeState","state":"$activeState","expiresAt":999999}""",
                )
                "/api/slack/oauth/complete" -> {
                    if (body?.stringOrNull("state") == activeState && !body.stringOrNull("code").isNullOrBlank()) {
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
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true,"revoked":true}""")
                }
                "/api/slack/accounts/T1/conversations" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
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
                    """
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
                    """
                    {
                      "messages": [
                        {"ts":"1700000002.000100","user":"U2","userName":"ana","text":"Can you review mockups?","threadTs":"1700000002.000100","replyCount":1,"reactions":[],"edited":false,"own":false},
                        {"ts":"1700000003.000100","user":"U2","userName":"ana","text":"${threadReply()}","threadTs":"1700000002.000100","replyCount":0,"reactions":[],"edited":false,"own":false}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/slack/accounts/T1/conversations/C1/mark" -> {
                    markedChannels.add("C1@${body?.stringOrNull("ts")}")
                    BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                }
                "/api/slack/accounts/T1/conversations/C1/mute" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                "/api/slack/accounts/T1/messages" -> {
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
                    """{"matches":[{"channel":"C1","channelName":"design","ts":"1700000002.000100","user":"U2","userName":"ana","text":"Can you review mockups?"}],"total":1}""",
                )
                "/api/slack/accounts/T1/users" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"users":[{"id":"U1","name":"nubs","realName":"Nubs Carson"},{"id":"U2","name":"ana","realName":"Ana Lima"}]}""",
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
                    BrokerResponseFrame(frame.callId, 200, """{"id":"d1","phase":"sent"}""")
                }
                "/api/slack/front" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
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
        assertTrue(store.sendMessage(userInitiatedTap = true))
        assertEquals("C1@1700000002.000100:Thread reply", probe.postedMessages.last())

        store.updateSearchQuery("mockups")
        store.runSearch()
        assertEquals(1, store.uiState.value.searchMatches.size)

        assertTrue(store.signOutActiveWorkspace())
        assertFalse(store.uiState.value.isConnected)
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
                state.activeThreadTs != null -> setOf(SLACK_BACK_CHANNEL_LABEL)
                state.activeChannelId != null -> setOf(SLACK_BACK_LABEL) +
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
        probe.draftOpen = false
        store.refreshAll()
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
        assertEquals(true, act("Clear search"))
        store.setWorkspaceSwitcherOpen(false)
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
        assertEquals("C1", ctx.focusedEntityId)
        assertEquals(listOf("Message"), offer()?.targets?.map { it.label })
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
        clipped = setOf(own.threadAnchor)
        frame()
        assertEquals(true, opening.await())
        assertEquals(true, act(SLACK_BACK_CHANNEL_LABEL))
        val back = requireNotNull(offer()).targets.single { it.label == "Back to channels" }
        store.openThread("1700000002.000100")
        assertEquals(false, actions.perform(assistant, frame(), back.id, ScreenInput.Press))
        assertEquals("slack-thread", offer()?.layer)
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
        val disconnectedProbe = object : BinderBrokerProbe {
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
        assertEquals("AN", SlackTextFormatter.workspaceMonogram("Alpha NEXT"))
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
