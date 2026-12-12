package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import android.view.View
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLogicTest {

    private fun createStore(
        persistence: BrowserPersistence = InMemoryBrowserPersistence(),
        clock: () -> Long = { 1_764_700_000_000L },
        askAlphaDispatcher: BrowserAskAlphaDispatcher? = null,
    ): BrowserStore {
        val probe = object : BinderBrokerProbe {
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
            override fun unbind() = Unit
        }
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        return BrowserStore(
            transport = transport,
            persistence = persistence,
            nowMs = clock,
            askAlphaDispatcher = askAlphaDispatcher,
        )
    }

    @Test
    fun omniboxResolvesUrlsSearchQueriesAndBlocksUnsafeSchemes() {
        val explicitHttps = BrowserUrlEngine.resolveOmniboxInput("https://alphacompute.ai/docs")
        assertTrue(explicitHttps is OmniboxResolution.Navigate)
        assertEquals("https://alphacompute.ai/docs", (explicitHttps as OmniboxResolution.Navigate).url)
        assertFalse(explicitHttps.isSearch)

        val bareDomain = BrowserUrlEngine.resolveOmniboxInput("example.com/news")
        assertTrue(bareDomain is OmniboxResolution.Navigate)
        assertEquals("https://example.com/news", (bareDomain as OmniboxResolution.Navigate).url)
        assertFalse(bareDomain.isSearch)

        val search = BrowserUrlEngine.resolveOmniboxInput("alpha os release notes", BrowserSearchEngine.DUCKDUCKGO)
        assertTrue(search is OmniboxResolution.Navigate)
        assertTrue((search as OmniboxResolution.Navigate).isSearch)
        assertTrue(search.url.startsWith("https://duckduckgo.com/?q="))

        assertTrue(BrowserUrlEngine.resolveOmniboxInput("file:///etc/passwd") is OmniboxResolution.Rejected)
        assertTrue(BrowserUrlEngine.resolveOmniboxInput("javascript:alert(1)") is OmniboxResolution.Rejected)
        assertTrue(BrowserUrlEngine.resolveOmniboxInput("content://media/external/images/1") is OmniboxResolution.Rejected)
        assertTrue(BrowserUrlEngine.resolveOmniboxInput("https://user:secret@example.com/") is OmniboxResolution.Rejected)
        assertTrue(BrowserUrlEngine.resolveOmniboxInput("   ") is OmniboxResolution.Rejected)
    }

    @Test
    fun navigationPolicyDistinguishesWebExternalAndBlockedSchemes() {
        assertEquals(WebNavigationPolicy.ALLOW_IN_WEBVIEW, BrowserUrlEngine.classifyNavigationUrl("https://news.ycombinator.com"))
        assertEquals(WebNavigationPolicy.ALLOW_IN_WEBVIEW, BrowserUrlEngine.classifyNavigationUrl("http://localhost:8080"))
        assertEquals(WebNavigationPolicy.EXTERNAL_HANDOFF, BrowserUrlEngine.classifyNavigationUrl("mailto:team@alphacompute.ai"))
        assertEquals(WebNavigationPolicy.EXTERNAL_HANDOFF, BrowserUrlEngine.classifyNavigationUrl("tel:+14155550100"))
        assertEquals(WebNavigationPolicy.BLOCK, BrowserUrlEngine.classifyNavigationUrl("file:///sdcard/secret.txt"))
        assertEquals(WebNavigationPolicy.BLOCK, BrowserUrlEngine.classifyNavigationUrl("intent://scan/#Intent;end"))
        assertEquals(WebNavigationPolicy.BLOCK, BrowserUrlEngine.classifyNavigationUrl("javascript:void(0)"))
    }

    @Test
    fun privateTabsDoNotRecordHistoryOrPersistAcrossRestartAndTriggerCookieWipe() {
        var now = 1_764_700_000_000L
        val sharedDb = InMemoryBrowserPersistence()
        val store = createStore(persistence = sharedDb, clock = { now += 1_000L; now })

        assertTrue(store.navigateActiveTab("https://developer.android.com/compose"))
        val normalTabId = store.uiState.value.activeTabId
        store.onWebPageFinished(normalTabId, "https://developer.android.com/compose", "Compose Docs", true, false)

        val privateId = store.openNewTab(isPrivate = true)
        assertTrue(store.navigateActiveTab("https://private.example.org/account"))
        store.onWebPageFinished(privateId, "https://private.example.org/account", "Private Account", false, false)

        assertEquals(1, store.uiState.value.history.size)
        assertEquals("https://developer.android.com/compose", store.uiState.value.history.single().url)
        assertEquals(1, sharedDb.loadTabs().size)

        val privateContext = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertTrue(privateContext.sensitive)
        assertFalse(privateContext.toBoundedSnapshotJson().contains("private.example.org"))

        val beforeNonce = store.uiState.value.privateDataClearNonce
        store.closeAllPrivateTabs()
        assertEquals(beforeNonce + 1, store.uiState.value.privateDataClearNonce)
        assertTrue(store.uiState.value.privateTabs.isEmpty())

        val relaunched = createStore(persistence = sharedDb)
        assertEquals(1, relaunched.uiState.value.tabs.size)
        assertEquals("https://developer.android.com/compose", relaunched.uiState.value.tabs.single().url)
        assertEquals(1, relaunched.uiState.value.history.size)
    }

    @Test
    fun bookmarksPersistToggleAndClearDataWipesHistory() {
        val sharedDb = InMemoryBrowserPersistence()
        val store = createStore(persistence = sharedDb)

        assertTrue(store.bookmarksIsEmpty(store.uiState.value))
        assertTrue(store.navigateActiveTab("https://kotlinlang.org"))
        val tabId = store.uiState.value.activeTabId
        store.onWebPageFinished(tabId, "https://kotlinlang.org", "Kotlin", false, false)

        assertTrue(store.toggleBookmarkForActiveTab())
        assertTrue(store.uiState.value.isCurrentPageBookmarked)
        assertEquals(1, sharedDb.loadBookmarks().size)

        assertFalse(store.toggleBookmarkForActiveTab())
        assertFalse(store.uiState.value.isCurrentPageBookmarked)
        assertTrue(sharedDb.loadBookmarks().isEmpty())

        val clearBefore = store.uiState.value.allDataClearNonce
        store.clearAllBrowsingData()
        assertEquals(clearBefore + 1, store.uiState.value.allDataClearNonce)
        assertTrue(store.uiState.value.history.isEmpty())
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/browser/address.md, "Story: Find in page"; spec/app/browser/address.md, "Story: Go where I typed"
    @Test
    fun screenActionsFollowRenderedBrowserLayersAndKeepAddressDraftsUnsubmitted() = runTest {
        val persistence = InMemoryBrowserPersistence()
        val store = createStore(persistence)
        val assistant = Any()
        val frames = BrowserScreenFrames()
        frames.foregroundChanged(true)
        var drawing: SearchPillDrawing? = null
        val field = MountedSearchPill { drawing }
        val actions = ScreenActions<Any, BrowserScreenFrame> { frame ->
            store.browserScreenSurface(frame, frames, store::setActiveSheet) { store.openNewTab(editAddress = true) }
        }
        fun offer() = actions.offer(assistant, frames.current(store.uiState.value))
        fun render() {
            val query = store.uiState.value.activeTab?.homeQuery.orEmpty()
            drawing = SearchPillDrawing(query, clearVisible = query.isNotEmpty(), emptyHintVisible = query.isEmpty())
            frames.rendered(store.uiState.value)
        }
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press) {
            val target = requireNotNull(offer()).targets.single { it.label == label }
            val reply = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(assistant, frames.current(store.uiState.value), target.id, input)
            }
            assertFalse(reply.isCompleted)
            render()
            assertEquals(true, reply.await())
        }

        render()
        val tabId = requireNotNull(store.uiState.value.activeTab).id
        assertFalse(requireNotNull(offer()).targets.any { it.label == BROWSER_HOME_SEARCH })
        frames.homePlaced(tabId, field, true)
        val homeSearch = requireNotNull(offer()).targets.single { it.label == BROWSER_HOME_SEARCH }
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frames.current(store.uiState.value), homeSearch.id, ScreenInput.Fill("local query"))
        }
        frames.rendered(store.uiState.value)
        assertFalse(pending.isCompleted)
        render()
        assertEquals(true, pending.await())
        assertEquals("local query", store.uiState.value.activeTab?.homeQuery)
        assertEquals("", store.uiState.value.omniboxText)
        assertNull(store.uiState.value.activeTab?.lastCommand)
        assertTrue(store.uiState.value.history.isEmpty())
        assertFalse(BrowserContextBuilder.fromState(store.uiState.value, true).toBoundedSnapshotJson().contains("local query"))
        assertEquals("", createStore(persistence).uiState.value.activeTab?.homeQuery)
        val staleClear = requireNotNull(offer()).targets.single { it.label == "Clear search" }
        val privateTab = store.openNewTab(isPrivate = true)
        store.updateHomeQuery(privateTab, "private query")
        render()
        assertNull(offer())
        store.selectTab(tabId)
        render()
        assertEquals("local query", store.uiState.value.activeTab?.homeQuery)
        assertEquals(false, actions.perform(assistant, frames.current(store.uiState.value), staleClear.id, ScreenInput.Press))
        act("Clear search")
        assertEquals("", store.uiState.value.activeTab?.homeQuery)
        assertFalse(requireNotNull(offer()).targets.any { it.label == "Clear search" })
        val again = requireNotNull(offer()).targets.single { it.label == BROWSER_HOME_SEARCH }
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frames.current(store.uiState.value), again.id, ScreenInput.Fill("unsent"))
        }
        frames.foregroundChanged(false)
        frames.foregroundChanged(true)
        render()
        assertNull(interrupted.await())
        store.closeTab(privateTab)
        render()
        act("Edit address")
        assertFalse(requireNotNull(offer()).targets.any { it.label == BROWSER_HOME_SEARCH })
        act("Address", ScreenInput.Fill("example.net"))
        assertEquals("example.net", store.uiState.value.omniboxText)
        assertEquals("", store.uiState.value.activeTab?.url)
        assertTrue(store.uiState.value.history.isEmpty())
        act("Clear address")
        assertEquals("", store.uiState.value.omniboxText)
        act("Cancel editing")

        val url = "https://example.com/"
        assertTrue(store.submitOmnibox(url))
        store.onWebProgressChanged(tabId, 100)
        render()
        assertNull(offer())
        store.onWebPageFinished(tabId, url, "Example Domain", false, false)
        render()
        assertNull(offer())
        store.onWebPageTextExtracted(tabId, url, "Example Domain")
        render()
        act("Edit address")
        act("Address", ScreenInput.Fill("a private draft"))
        assertEquals(url, store.uiState.value.activeTab?.url)
        act("Cancel editing")
        assertEquals(url, store.uiState.value.omniboxText)

        act("Menu")
        act("Close menu")
        assertTrue(store.toggleBookmarkForActiveTab())
        assertNotNull(store.uiState.value.statusBanner)
        render()
        act("Menu")
        act("Find in page")
        assertNull(store.uiState.value.statusBanner)
        act("Find in page", ScreenInput.Fill("domain"))
        assertEquals("domain", store.uiState.value.findState.query)
        assertEquals(tabId, store.uiState.value.activeTabId)
        assertEquals(url, store.uiState.value.activeTab?.url)
        fun findCommand() = requireNotNull(store.uiState.value.activeTab?.lastCommand)
        fun stepLabels() = requireNotNull(offer()).targets.map { it.label }.filter { it.endsWith(" match") }
        fun step(label: String) = async(start = CoroutineStart.UNDISPATCHED) {
            val target = requireNotNull(offer()).targets.single { it.label == label }
            actions.perform(assistant, frames.current(store.uiState.value), target.id, ScreenInput.Press)
        }
        assertTrue(stepLabels().isEmpty())
        val firstSearch = findCommand().seq
        store.onFindMatchesUpdated(tabId, firstSearch, 1, 1)
        render()
        assertTrue(stepLabels().isEmpty())
        act("Find in page", ScreenInput.Fill("example"))
        store.onFindMatchesUpdated(tabId, firstSearch, 1, 4)
        render()
        assertTrue(stepLabels().isEmpty())
        store.onFindMatchesUpdated(tabId, findCommand().seq, 1, 3)
        render()
        assertEquals(listOf("Previous match", "Next match"), stepLabels())
        for ((forward, ordinal) in listOf(false to 3, true to 1, true to 2)) {
            val move = step(if (forward) "Next match" else "Previous match")
            val command = findCommand()
            assertEquals(BrowserNavAction.FindNext(forward), command.action)
            render()
            assertTrue(stepLabels().isEmpty())
            assertFalse(move.isCompleted)
            store.onFindMatchesUpdated(tabId, command.seq, ordinal, 3)
            assertFalse(move.isCompleted)
            render()
            assertEquals(true, move.await())
            assertEquals(ordinal, store.uiState.value.findState.activeMatchOrdinal)
        }
        val wrong = step("Next match")
        store.onFindMatchesUpdated(tabId, findCommand().seq, 1, 3)
        render()
        assertNull(wrong.await())
        val backgrounded = step("Previous match")
        frames.foregroundChanged(false)
        assertNull(offer())
        frames.foregroundChanged(true)
        store.onFindMatchesUpdated(tabId, findCommand().seq, 3, 3)
        render()
        assertNull(backgrounded.await())
        val interruptedStep = step("Next match")
        val retired = findCommand().seq
        store.updateFindQuery("other")
        store.onFindMatchesUpdated(tabId, retired, 1, 3)
        render()
        assertNull(interruptedStep.await())
        assertTrue(stepLabels().isEmpty())
        act("Close find in page")
        assertFalse(store.uiState.value.findState.active)

        act("Menu")
        act("Library")
        act("History")
        val priorHistory = requireNotNull(offer())
        val cover = Any()
        frames.coverChanged(cover, true)
        assertNull(offer())
        frames.coverChanged(cover, false)
        val oldBack = priorHistory.targets.single { it.label == "Back to page" }
        val revealed = requireNotNull(offer())
        assertFalse(oldBack.id in revealed.targets.map { it.id })
        act("Bookmarks")
        act("Back to page")
        assertEquals(url, store.uiState.value.activeTab?.url)

        act("Tabs")
        act("Back to page")
        act("Menu")
        act("New tab")
        assertEquals("", store.uiState.value.omniboxText)
        assertTrue(store.uiState.value.isEditingOmnibox)
        assertEquals(listOf(url, ""), store.uiState.value.normalTabs.map { it.url })
        store.selectTab(tabId)
        store.onWebPageStarted(tabId, url)
        store.onWebPageFinished(tabId, url, "Example Domain", false, false)
        render()
        assertNull(offer())
        store.onWebPageTextExtracted(tabId, url, "", sensitiveWithheld = true)
        render()
        assertNull(offer())
        store.openNewTab(isPrivate = true)
        render()
        assertNull(offer())
    }

    @Test
    fun intentParserAndAgentOpenHandleViewWebSearchAndDeepLinks() = runTest {
        val viewIntent = requireNotNull(BrowserIntentParser.parse(BrowserIntentParser.ACTION_VIEW, "https://alpha.dev/os", null))
        assertEquals("https://alpha.dev/os", viewIntent.url)
        assertNull(BrowserIntentParser.parse(BrowserIntentParser.ACTION_VIEW, "file:///etc/hosts", null))

        val searchIntent = requireNotNull(BrowserIntentParser.parse(BrowserIntentParser.ACTION_WEB_SEARCH, null, "compose multiplatform"))
        assertTrue(searchIntent.url!!.contains("compose+multiplatform"))

        val store = createStore()
        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openUrl = VerifiedAgentOpen(
            uri = "alpha://browser/open?url=https%3A%2F%2Falphacompute.ai",
            claimId = "b-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, openUrl))
        assertEquals("https://alphacompute.ai", store.uiState.value.activeTab?.url)
        assertEquals(true to null, replies.last())

        val rejected = VerifiedAgentOpen(
            uri = "alpha://browser/open?url=file%3A%2F%2F%2Fetc%2Fpasswd",
            claimId = "b-2",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertFalse(BrowserAgentOpenHandler.apply(store, rejected))
        assertEquals(false to "RouteRefused", replies.last())

        val prompt = requireNotNull(store.buildAskAlphaPromptForActivePage())
        assertTrue(prompt.contains("https://alphacompute.ai"))

        assertFalse(store.askAlphaAboutActivePage())
        assertEquals("Ask Alpha overlay is not available right now.", store.uiState.value.statusBanner)
    }

    @Test
    fun askAlphaRoutesThroughPlatformOverlayBridgeWithoutCallingForbiddenChatRoutes() = runTest {
        val recordedBrokerPaths = mutableListOf<String>()
        val probe = object : BinderBrokerProbe {
            override val isConnected: Boolean = true
            override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
                onConnected("""{"model":"Gemma 4 E2B"}""")
                return true
            }
            override fun unbind() = Unit
            override suspend fun request(
                frame: ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame,
                timeoutMs: Long,
            ): ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame {
                recordedBrokerPaths += frame.path
                return ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame(frame.callId, 403, "")
            }
        }
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        val overlayCalls = mutableListOf<Triple<String, String, Boolean>>()
        val dispatcher = object : BrowserAskAlphaDispatcher {
            override suspend fun openOverlay(entrySource: String, initialPrompt: String, startVoice: Boolean): Boolean {
                overlayCalls += Triple(entrySource, initialPrompt, startVoice)
                return true
            }
        }
        val store = BrowserStore(transport = transport, askAlphaDispatcher = dispatcher)
        assertTrue(store.navigateActiveTab("https://alphacompute.ai/docs"))
        store.onWebPageFinished(store.uiState.value.activeTabId, "https://alphacompute.ai/docs", "Alpha Docs", false, false)

        assertTrue(store.askAlphaAboutActivePage())
        assertEquals(1, overlayCalls.size)
        assertEquals("browser", overlayCalls.single().first)
        assertTrue(overlayCalls.single().second.contains("https://alphacompute.ai/docs"))
        assertFalse(overlayCalls.single().third)
        assertFalse(recordedBrokerPaths.any { it.startsWith("/api/conversations") || it.startsWith("/api/chat") })
    }

    @Test
    fun sqliteSchemaDeclaresBookmarksHistoryAndTabsTables() {
        assertTrue(BrowserDbSchema.CREATE_BOOKMARKS_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS bookmarks"))
        assertTrue(BrowserDbSchema.CREATE_HISTORY_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS history"))
        assertTrue(BrowserDbSchema.CREATE_TABS_TABLE_SQL.contains("CREATE TABLE IF NOT EXISTS tabs"))
    }

    @Test
    fun desktopModePersistsAndFindInPageUpdatesAndClearsState() {
        val db = InMemoryBrowserPersistence()
        val store = createStore(persistence = db)
        assertTrue(store.navigateActiveTab("https://developer.android.com"))
        assertFalse(store.uiState.value.activeTab!!.isDesktopMode)

        store.toggleDesktopMode()
        assertTrue(store.uiState.value.activeTab!!.isDesktopMode)
        assertTrue(db.loadTabs().single().isDesktopMode)

        store.openFindInPage()
        assertTrue(store.uiState.value.findState.active)
        store.updateFindQuery("compose")
        assertEquals("compose", store.uiState.value.findState.query)
        val seq = requireNotNull(store.uiState.value.activeTab?.lastCommand).seq
        store.onFindMatchesUpdated("retired-tab", seq, 5, 8)
        assertEquals(0, store.uiState.value.findState.numberOfMatches)
        store.onFindMatchesUpdated(store.uiState.value.activeTabId, seq, 2, 7)
        assertEquals(2, store.uiState.value.findState.activeMatchOrdinal)
        assertEquals(7, store.uiState.value.findState.numberOfMatches)
        store.closeFindInPage()
        assertFalse(store.uiState.value.findState.active)
        assertEquals("", store.uiState.value.findState.query)
    }

    @Test
    fun closingLastTabOpensFreshBlankTabAndClosingLastPrivateTriggersClear() {
        val store = createStore()
        val firstId = store.uiState.value.activeTabId
        val secondId = store.openNewTab(isPrivate = false)
        assertEquals(2, store.uiState.value.normalTabs.size)

        store.closeTab(secondId)
        assertEquals(firstId, store.uiState.value.activeTabId)
        store.closeTab(firstId)
        assertEquals(1, store.uiState.value.tabs.size)
        assertTrue(store.uiState.value.activeTab!!.isBlank)

        val privId = store.openNewTab(isPrivate = true)
        val beforeClear = store.uiState.value.privateDataClearNonce
        store.closeTab(privId)
        assertEquals(beforeClear + 1, store.uiState.value.privateDataClearNonce)
        assertTrue(store.uiState.value.privateTabs.isEmpty())
    }

    @Test
    fun nonPrivateTabPublishesBoundedPageTextFullUrlAndTitleAndClearsOnNavigationOrPrivateSwitch() {
        var now = 1_765_240_000_000L
        val store = createStore(clock = { now += 1_000L; now })
        assertTrue(store.navigateActiveTab("https://example.com"))
        val normalId = store.uiState.value.activeTabId
        store.onWebPageFinished(normalId, "https://example.com", "Example Domain", false, false)

        val longBody = "Example Domain\n\nThis domain is for use in illustrative examples. Code 482910.\n" + "word ".repeat(1_200)
        store.onWebPageTextExtracted(
            tabId = normalId,
            url = "https://example.com/",
            rawText = longBody,
            truncated = false,
            sensitiveWithheld = false,
        )

        val normalContext = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertFalse(normalContext.sensitive)
        val page = requireNotNull(normalContext.browserPage)
        assertEquals(normalId, page.tabId)
        assertEquals("https://example.com/", page.url)
        assertEquals("Example Domain", page.title)
        assertTrue(page.text.length <= AlphaContextContract.MAX_BROWSER_PAGE_TEXT_CHARS)
        assertTrue(page.truncated)
        assertTrue(page.text.contains("[number]"))
        assertFalse(page.text.contains("482910"))
        val normalJson = normalContext.toBoundedSnapshotJson()
        assertTrue(normalJson.toByteArray(StandardCharsets.UTF_8).size <= AlphaContextContract.MAX_SNAPSHOT_BYTES)
        assertTrue(normalJson.contains(""""browserPage":{"""))
        assertTrue(normalJson.contains(""""url":"https://example.com/""""))
        assertTrue(normalJson.contains(""""title":"Example Domain""""))

        val withheld = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = false)
        assertNull(withheld.browserPage)
        assertFalse(withheld.toBoundedSnapshotJson().contains("browserPage"))
        assertFalse(withheld.toBoundedSnapshotJson().contains("illustrative examples"))

        val privateId = store.openNewTab(isPrivate = true)
        assertTrue(store.navigateActiveTab("https://secret-article.example.org/story"))
        store.onWebPageFinished(privateId, "https://secret-article.example.org/story", "Secret Story", false, false)
        store.onWebPageTextExtracted(
            tabId = privateId,
            url = "https://secret-article.example.org/story",
            rawText = "Private page contents that must never leak",
            truncated = false,
            sensitiveWithheld = false,
        )

        val privateContext = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertTrue(privateContext.sensitive)
        assertNull(privateContext.browserPage)
        val privateJson = privateContext.toBoundedSnapshotJson()
        assertFalse(privateJson.contains("browserPage"))
        assertFalse(privateJson.contains("secret-article.example.org"))
        assertFalse(privateJson.contains("Secret Story"))
        assertFalse(privateJson.contains("Private page contents"))
        assertFalse(privateJson.contains("Example Domain"))
        assertEquals("", store.uiState.value.activeTab?.pageText)

        store.selectTab(normalId)
        store.onWebPageStarted(normalId, "https://kotlinlang.org/docs/home.html")
        assertEquals("", store.uiState.value.activeTab?.pageText)
        store.onWebPageTextExtracted(
            tabId = normalId,
            url = "https://example.com/",
            rawText = "Stale previous page text",
            truncated = false,
            sensitiveWithheld = false,
        )
        assertEquals("", store.uiState.value.activeTab?.pageText)
    }

    @Test
    fun sensitivePagesUnsafeSchemesAndCredentialContentAreStrictlyWithheld() {
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("file:///etc/passwd"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("content://media/external/file/1"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("javascript:alert(1)"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("about:blank"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("https://accounts.google.com/v3/signin"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("https://vault.bitwarden.com/"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("https://shop.example.com/checkout"))
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("https://auth.example.com/start"))
        assertTrue(BrowserUrlEngine.isEligibleForPageTextExtraction("https://example.com/taco-night"))
        assertTrue(BrowserUrlEngine.isEligibleForPageTextExtraction("https://id.wikipedia.org/wiki/Taco"))
        assertTrue(BrowserUrlEngine.isEligibleForPageTextExtraction("http://example.com/recipe"))

        val store = createStore()
        assertTrue(store.navigateActiveTab("https://accounts.google.com/signin"))
        val tabId = store.uiState.value.activeTabId
        store.onWebPageFinished(tabId, "https://accounts.google.com/signin", "Sign in", false, false)
        store.onWebPageTextExtracted(tabId, "https://accounts.google.com/signin", "Sign in to Google", false, false)
        val authCtx = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertTrue(authCtx.sensitive)
        assertNull(authCtx.browserPage)
        assertFalse(authCtx.toBoundedSnapshotJson().contains("accounts.google.com"))

        assertTrue(store.navigateActiveTab("https://portal.example.org/home"))
        store.onWebPageFinished(tabId, "https://portal.example.org/home", "Portal", false, false)
        store.onWebPageTextExtracted(tabId, "https://portal.example.org/home", "", false, true)
        val domSensitiveCtx = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertTrue(domSensitiveCtx.sensitive)
        assertNull(domSensitiveCtx.browserPage)

        assertTrue(store.navigateActiveTab("https://docs.example.org/guide"))
        store.onWebPageFinished(tabId, "https://docs.example.org/guide", "Guide", false, false)
        store.onWebPageTextExtracted(
            tabId,
            "https://docs.example.org/guide",
            "My token is api_key: sk_live_1234567890abcdef",
            false,
            false,
        )
        val secretCtx = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertTrue(secretCtx.sensitive)
        assertNull(secretCtx.browserPage)
        assertFalse(secretCtx.toBoundedSnapshotJson().contains("sk_live_"))
    }

    @Test
    fun publishedPageAddressDropsOAuthCallbackCodesAndTokens() {
        val callback = "https://app.example.com/auth/callback?code=4/0AeanS0Z&state=xyz123&access_token=ya29.abc&token=t0k&sig=s1g"
        val store = createStore()
        assertTrue(store.navigateActiveTab(callback))
        val tabId = store.uiState.value.activeTabId
        store.onWebPageFinished(tabId, callback, "Signed in", false, false)
        store.onWebPageTextExtracted(tabId, callback, "You are signed in", false, false)
        val context = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertEquals("https://app.example.com/auth/callback", context.browserPage?.url)
        assertEquals("https://app.example.com/auth/callback", context.metadata["url"])
        val json = context.toBoundedSnapshotJson()
        listOf("code=", "4/0AeanS0Z", "state=", "access_token", "ya29", "token=", "sig=").forEach {
            assertFalse(it, json.contains(it))
        }
    }

    @Test
    fun theOwnersSavedSharesDecideWhetherTheBrowserPageIsShared() {
        assertTrue(AlphaShareChoices.browserPageAllowed("""{"askFirst":false,"images":true,"shares":["AgentLocation","BrowserPage"]}""", null))
        assertFalse(AlphaShareChoices.browserPageAllowed("""{"askFirst":true,"images":false,"shares":["AgentLocation"]}""", null))
        assertFalse(AlphaShareChoices.browserPageAllowed("""{"askFirst":true,"images":false,"shares":[]}""", null))
        assertFalse(AlphaShareChoices.browserPageAllowed("not json", null))
        assertTrue(AlphaShareChoices.browserPageAllowed(null, null))
        assertFalse(AlphaShareChoices.browserPageAllowed(null, """{"agentBrowserPageEnabled":false}"""))
        assertTrue(AlphaShareChoices.browserPageAllowed(null, """{"agentLocationEnabled":false}"""))
    }

    @Test
    fun pageExtractionCodecParsesDirectAndStringEncodedPayloadsAndSensitiveWithhold() {
        val direct = requireNotNull(
            BrowserPageExtractionCodec.parseEvaluateJavascriptResult(
                """{"text":"Hello\n\"Taco\" Night","truncated":false}""",
            ),
        )
        assertEquals("Hello\n\"Taco\" Night", direct.text)
        assertFalse(direct.truncated)
        assertFalse(direct.sensitiveWithheld)

        val wrapped = requireNotNull(
            BrowserPageExtractionCodec.parseEvaluateJavascriptResult(
                """"{\"text\":\"Line 1\\nLine 2\",\"truncated\":true}"""",
            ),
        )
        assertEquals("Line 1\nLine 2", wrapped.text)
        assertTrue(wrapped.truncated)
        assertFalse(wrapped.sensitiveWithheld)

        val withheld = requireNotNull(
            BrowserPageExtractionCodec.parseEvaluateJavascriptResult(
                """{"withheld":"sensitive-page"}""",
            ),
        )
        assertTrue(withheld.sensitiveWithheld)
        assertEquals("", withheld.text)

        assertNull(BrowserPageExtractionCodec.parseEvaluateJavascriptResult("null"))
        assertNull(BrowserPageExtractionCodec.parseEvaluateJavascriptResult(""))
    }

    @Test
    fun agentOpenBackForwardAndReloadDispatchCommandsAndRefusePrivateOrBlankTabs() {
        val store = createStore()
        var blankErr: String? = null
        val blankReload = VerifiedAgentOpen(
            uri = "alpha://browser/reload",
            claimId = "br-blank",
            ticket = 1,
            nonce = "n-blank",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> blankErr = err },
        )
        assertFalse(BrowserAgentOpenHandler.apply(store, blankReload))
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, blankErr)

        assertTrue(store.navigateActiveTab("https://example.org/docs"))
        store.setActiveSheet(BrowserSheet.HISTORY)

        var backReply: String? = null
        val backOpen = VerifiedAgentOpen(
            uri = "alpha://browser/back",
            claimId = "br-back",
            ticket = 2,
            nonce = "n-back",
            payload = null,
            replySink = AgentOpenReplySink { _, _, res, _ -> backReply = res },
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, backOpen))
        assertEquals(BrowserNavAction.GoBack, store.uiState.value.activeTab?.lastCommand?.action)
        assertEquals(BrowserSheet.NONE, store.uiState.value.activeSheet)
        assertTrue(backReply.orEmpty().contains(""""action":"back""""))

        val forwardOpen = VerifiedAgentOpen(
            uri = "alpha://browser/forward",
            claimId = "br-fwd",
            ticket = 3,
            nonce = "n-fwd",
            payload = null,
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, forwardOpen))
        assertEquals(BrowserNavAction.GoForward, store.uiState.value.activeTab?.lastCommand?.action)

        val reloadOpen = VerifiedAgentOpen(
            uri = "alpha://browser/reload",
            claimId = "br-reload",
            ticket = 4,
            nonce = "n-reload",
            payload = null,
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, reloadOpen))
        assertEquals(BrowserNavAction.Reload, store.uiState.value.activeTab?.lastCommand?.action)

        val refreshOpen = VerifiedAgentOpen(
            uri = "alpha://browser/refresh",
            claimId = "br-refresh",
            ticket = 5,
            nonce = "n-refresh",
            payload = null,
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, refreshOpen))
        assertEquals(BrowserNavAction.Reload, store.uiState.value.activeTab?.lastCommand?.action)

        store.openNewTab(isPrivate = true)
        assertTrue(store.navigateActiveTab("https://private.example.org"))
        val commandBeforeRefusal = store.uiState.value.activeTab?.lastCommand
        var refusedErr: String? = null
        val privateBack = VerifiedAgentOpen(
            uri = "alpha://browser/back",
            claimId = "br-priv",
            ticket = 6,
            nonce = "n-priv",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> refusedErr = err },
        )
        assertFalse(BrowserAgentOpenHandler.apply(store, privateBack))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, refusedErr)
        assertEquals(commandBeforeRefusal, store.uiState.value.activeTab?.lastCommand)
    }

    @Test
    fun mobileUserAgentSanitizerStripsWebViewTokensForGoogleOAuth() {
        val pixelWebViewUa =
            "Mozilla/5.0 (Linux; Android 16; Pixel 10a Build/BP2A.250605.031; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/136.0.7103.60 Mobile Safari/537.36"
        val sanitized = BrowserUrlEngine.sanitizeMobileUserAgent(pixelWebViewUa)
        assertEquals(
            "Mozilla/5.0 (Linux; Android 16; Pixel 10a Build/BP2A.250605.031) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.7103.60 Mobile Safari/537.36",
            sanitized,
        )
        assertFalse(sanitized.contains("; wv", ignoreCase = true))
        assertFalse(sanitized.contains("Version/4.0"))

        val midTokenWv =
            "Mozilla/5.0 (Linux; Android 15; WV; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36",
            BrowserUrlEngine.sanitizeMobileUserAgent(midTokenWv),
        )

        val cleanChrome =
            "Mozilla/5.0 (Linux; Android 16; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"
        assertEquals(cleanChrome, BrowserUrlEngine.sanitizeMobileUserAgent(cleanChrome))
        assertEquals(BrowserUrlEngine.MOBILE_FALLBACK_USER_AGENT, BrowserUrlEngine.sanitizeMobileUserAgent(""))
        assertEquals(BrowserUrlEngine.MOBILE_FALLBACK_USER_AGENT, BrowserUrlEngine.sanitizeMobileUserAgent(null))
        assertFalse(BrowserUrlEngine.MOBILE_FALLBACK_USER_AGENT.contains("; wv", ignoreCase = true))
    }

    @Test
    fun verifiedAlphaAppLinksAndOAuthSchemesHandOffWhileDangerousTargetsStayBlocked() {
        val authCallback = "https://cloud.alphaphone.dev/alphaphone/auth/callback?code=4/0AeanS0Z&state=abc123"
        val connectReturn = "https://cloud.alphaphone.dev/alphaphone/connect/return?status=connected"
        val billingReturn = "https://cloud.alphaphone.dev/alphaphone/billing/return?session_id=cs_123"
        val stagingCallback = "https://cloud-staging.alphaphone.dev/alphaphone/auth/callback?code=xyz&state=s1"

        for (url in listOf(authCallback, connectReturn, billingReturn, stagingCallback)) {
            assertTrue(url, BrowserUrlEngine.isAlphaAppLinkCallback(url))
            assertEquals(url, WebNavigationPolicy.EXTERNAL_HANDOFF, BrowserUrlEngine.classifyNavigationUrl(url))
            assertEquals(url, AlphaBinderContract.CORE_PACKAGE, BrowserUrlEngine.targetPackageForExternalHandoff(url))
            assertTrue(url, BrowserUrlEngine.isSensitivePageUrl(url))
            assertFalse(url, BrowserUrlEngine.isEligibleForPageTextExtraction(url))
        }

        val nonCallbackHttps = listOf(
            "https://cloud.alphaphone.dev/docs",
            "https://cloud.alphaphone.dev/alphaphone/other",
            "https://cloud.alphaphone.dev/alphaphone/auth/callback/extra",
            "https://cloud.alphaphone.dev:8443/alphaphone/auth/callback",
            "http://cloud.alphaphone.dev/alphaphone/auth/callback?code=plain",
            "https://cloud.alphaphone.dev.evil.example/alphaphone/auth/callback",
            "https://evil-cloud.alphaphone.dev/alphaphone/auth/callback",
        )
        for (url in nonCallbackHttps) {
            assertFalse(url, BrowserUrlEngine.isAlphaAppLinkCallback(url))
            assertEquals(url, WebNavigationPolicy.ALLOW_IN_WEBVIEW, BrowserUrlEngine.classifyNavigationUrl(url))
            assertNull(url, BrowserUrlEngine.targetPackageForExternalHandoff(url))
        }

        val allowedCustomSchemes = listOf(
            "alphaphone://slack/oauth/standalone?code=xyz&state=state_123456",
            "alphaphone://slack/oauth/callback?code=xyz&state=state_123456",
            "alphaphone://slack/open",
            "slack://channel?team=T1&id=C1",
            "slack://open",
        )
        for (uri in allowedCustomSchemes) {
            assertEquals(uri, WebNavigationPolicy.EXTERNAL_HANDOFF, BrowserUrlEngine.classifyNavigationUrl(uri))
            assertNull(uri, BrowserUrlEngine.targetPackageForExternalHandoff(uri))
            assertTrue(uri, BrowserUrlEngine.resolveOmniboxInput(uri) is OmniboxResolution.Rejected)
        }

        val blockedTargets = listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "intent://scan/#Intent;scheme=zxing;package=com.example;end",
            "android-app://ai.alphacompute.alphaphone",
            "data:text/html,<script>alert(1)</script>",
            "content://ai.alphacompute.alphaphone.preferences/settings",
            "vbscript:msgbox(1)",
            "unknownscheme://launch/payload",
            "alphaphone:",
            "alphaphone://user:secret@slack/oauth/standalone",
            "slack://user:secret@channel?id=C1",
            "https://user:secret@cloud.alphaphone.dev/alphaphone/auth/callback",
        )
        for (uri in blockedTargets) {
            assertEquals(uri, WebNavigationPolicy.BLOCK, BrowserUrlEngine.classifyNavigationUrl(uri))
            assertFalse(uri, BrowserUrlEngine.isAlphaAppLinkCallback(uri))
        }
    }

    @Test
    fun faviconCodecParsesExtractedUrlsAndBuildsSafeCandidates() {
        assertEquals(
            "https://en.wikipedia.org/static/apple-touch/wikipedia.png",
            BrowserFaviconCodec.parseExtractedFaviconUrl("\"https:\\/\\/en.wikipedia.org\\/static\\/apple-touch\\/wikipedia.png\""),
        )
        assertNull(BrowserFaviconCodec.parseExtractedFaviconUrl("\"javascript:alert(1)\""))
        assertNull(BrowserFaviconCodec.parseExtractedFaviconUrl("null"))
        assertEquals("en.wikipedia.org", BrowserFaviconCodec.normalizeHost("https://www.en.wikipedia.org/wiki/Android"))
        assertNull(BrowserFaviconCodec.normalizeHost("evil host/path"))

        val withIcon = BrowserFaviconCodec.candidateUrlsForHost(
            "https://en.wikipedia.org/wiki/Main_Page",
            "https://en.wikipedia.org/static/apple-touch/wikipedia.png",
        )
        assertEquals(
            listOf(
                "https://en.wikipedia.org/static/apple-touch/wikipedia.png",
                "https://en.wikipedia.org/apple-touch-icon.png",
                "https://en.wikipedia.org/favicon.ico",
            ),
            withIcon,
        )

        val skippingSvg = BrowserFaviconCodec.candidateUrlsForHost(
            "https://github.com/AlphaPhone",
            "https://github.githubassets.com/favicons/favicon.svg",
        )
        assertEquals(
            listOf(
                "https://github.com/apple-touch-icon.png",
                "https://github.com/favicon.ico",
            ),
            skippingSvg,
        )
    }

    @Test
    fun privateTabsDisableAutofillAndNormalTabsKeepAutoAutofill() {
        assertEquals(
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS,
            BrowserAutofillPolicy.importantForAutofill(isPrivate = true),
        )
        assertEquals(
            View.IMPORTANT_FOR_AUTOFILL_AUTO,
            BrowserAutofillPolicy.importantForAutofill(isPrivate = false),
        )
    }

    private fun BrowserStore.bookmarksIsEmpty(state: BrowserUiState): Boolean = state.bookmarks.isEmpty()
}
