package ai.alphacompute.nativeapp.browser

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextContract
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ForegroundContextSnapshot
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.SearchPillDrawing
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import android.view.View
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLogicTest {
    @Test
    fun publicReleaseDownloadsUseTheOriginalGitHubLinkAndOnlyASingleSafeFileName() {
        val base = "https://github.com/AlphaPhone/alpha/releases/download"
        val launcher = "$base/app-stable-alphacompute/alpha-phone-1621.apk"
        val core = "$base/suite-v1630/alpha-core-headless-release.apk"
        val os = "$base/alpha-v1532/alpha-os-48757063906-1.zip"
        val stable = os.replace("alpha-v1532", "os-stable")
        val osOnly = os.replace("alpha-v1532", "alpha-os-alpha.48757063906.1")
        listOf(launcher, core, os, stable, osOnly).forEach { url ->
            assertEquals(url.substringAfterLast('/'), BrowserUrlEngine.releaseDownloadName(url))
        }
        listOf(
            launcher.replace("https:", "http:"), launcher.replace("github.com", "github.com.example.net"),
            launcher.replace("github.com", "user@github.com"), launcher.replace("AlphaPhone", "another"),
            launcher + "?token=secret", launcher + "#part", launcher + ".html", launcher.replace("1621", "../next"),
            stable.replace("os-stable", "os-private"), osOnly.replace(".1/", ".0/"),
            core.replace("-headless", "%2F"), os.replace("alpha-os", "alpha-.."), "$base/alpha-v0/alpha-1.zip",
        ).forEach { url -> assertNull(url, BrowserUrlEngine.releaseDownloadName(url)) }
    }


    private fun BrowserStore.onWebPageFinished(
        tabId: String,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) {
        val existing = uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val load = if (existing.isLoading && url == existing.url) BrowserLoad(tabId, existing.navigationGeneration, url)
            else requireNotNull(onWebPageStarted(tabId, url))
        assertTrue(onWebPageFinished(load, url, title, canGoBack, canGoForward, BrowserUrlEngine.isSecureUrl(url)))
    }

    private fun createStore(
        persistence: BrowserPersistence = InMemoryBrowserPersistence(),
        clock: () -> Long = { 1_764_700_000_000L },
        askAlphaDispatcher: BrowserAskAlphaDispatcher? = null,
        sessions: StateFlow<ResidentSession?> = MutableStateFlow(null),
    ): BrowserStore {
        val probe = object : BinderBrokerProbe {
            override val ownerSession = sessions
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

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun recreationSelectsTheSameNormalPageWithoutRepeatingTheLaunchOrApprovingTheReload() {
        val db = InMemoryBrowserPersistence()
        var launches = 0
        val first = createStore(db)
        val url = "https://example.org/docs"
        first.enter(false, null) {
            launches++
            assertNotNull(first.openUrlInNewTab(url))
        }
        val id = first.uiState.value.activeTabId
        first.onWebPageFinished(id, url, "Docs", true, false)
        first.onWebPageTextExtracted(id, url, "Text from the previous visit")
        first.setEditingOmnibox(true)
        for (address in listOf("unfinished address", "")) {
            first.editAddress(id, address)
            val pending = requireNotNull(first.forRecreation())
            val next = createStore(db)
            next.enter(true, pending) { launches++ }
            val state = next.uiState.value
            assertEquals(id, state.activeTabId)
            assertEquals(2, state.tabs.size)
            assertTrue(state.isEditingOmnibox)
            assertEquals(address, state.omniboxText)
            val page = requireNotNull(state.activeTab)
            assertEquals(url, page.url)
            assertFalse(page.committed)
            assertFalse(page.canAskAlpha)
            assertEquals("", page.pageText)
            assertTrue(page.isLoading)
        }
        val cold = createStore(db)
        cold.enter(true, null) { launches++ }
        assertEquals(1, launches)
        assertFalse(cold.uiState.value.isEditingOmnibox)
        assertEquals(1, db.loadHistory().size)
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun aLocalBlankDraftSurvivesTheFirstHandshakeButNeverMovesToAnotherSessionOrSavedTab() {
        val db = InMemoryBrowserPersistence()
        val sessions = MutableStateFlow<ResidentSession?>(null)
        val first = createStore(db, sessions = sessions)
        val id = first.uiState.value.activeTabId
        first.updateHomeQuery(id, "local words")
        first.setEditingOmnibox(true)
        first.editAddress(id, "new address")
        assertTrue(db.loadTabs().isEmpty())
        val local = requireNotNull(first.forRecreation())
        fun restored(pending: BrowserRecreation): BrowserUiState {
            val next = createStore(db, sessions = sessions)
            next.enter(true, pending) { error("Replayed the launch") }
            return next.uiState.value
        }
        assertEquals("local words", restored(local).activeTab?.homeQuery)
        sessions.value = session()
        first.ownerChanged()
        val bound = requireNotNull(first.forRecreation())
        assertEquals("new address", restored(bound).omniboxText)
        assertFalse(restored(local).isEditingOmnibox)
        assertTrue(db.loadTabs().isEmpty())
        sessions.value = null
        first.ownerChanged()
        sessions.value = session(2L)
        first.ownerChanged()
        assertEquals("new address", first.uiState.value.omniboxText)
        assertEquals("local words", first.uiState.value.activeTab?.homeQuery)
        for (replacement in listOf(session(owner = "b"), null, session())) {
            sessions.value = replacement
            first.ownerChanged()
            assertFalse(first.uiState.value.isEditingOmnibox)
            assertEquals("", first.uiState.value.omniboxText)
            assertEquals("", first.uiState.value.activeTab?.homeQuery)
            assertFalse(first.submitAddress(id, null))
            assertFalse(first.submitAddress(id, "local words"))
            assertNull(first.forRecreation())
            assertFalse(restored(bound).isEditingOmnibox)
            assertEquals("", restored(bound).activeTab?.homeQuery)
        }
        first.setEditingOmnibox(false)
        first.updateHomeQuery(id, "")
        first.setEditingOmnibox(true)
        first.editAddress(id, "new owner's draft")
        assertEquals("new owner's draft", requireNotNull(first.forRecreation()).address)
        sessions.value = null
        assertNotNull(createStore(db).openNewTab())
        assertFalse(restored(local).isEditingOmnibox)
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun aReplacementRowUnreadSessionPrivateTabOrUnconfirmedAgentSearchCannotSupplyAnEditor() {
        val db = InMemoryBrowserPersistence()
        val owner = session()
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val first = createStore(db, sessions = sessions)
        val id = requireNotNull(first.openNewTab(editAddress = true))
        first.editAddress(id, "verification code: 123456")
        assertNull(requireNotNull(first.forRecreation()).address)
        first.editAddress(id, "local")
        val pending = requireNotNull(first.forRecreation())
        db.replaceTabs(db.loadTabs().map { if (it.id == id) it.copy(updatedEpochMs = it.updatedEpochMs + 1) else it })
        val unread = object : BrowserPersistence by db {
            override fun loadTabs(): List<PersistedTabEntry> = error("Unread")
        }
        for (source in listOf(db, unread)) {
            val next = createStore(source, sessions = sessions)
            val initial = next.uiState.value
            next.enter(true, pending) { error("Replayed the launch") }
            // A replacement can still be selected on disk. It must never inherit the old editor.
            assertTrue(initial === next.uiState.value)
            assertEquals(source === db, initial.activeTabId == id)
            assertFalse(initial.isEditingOmnibox)
            assertEquals("", initial.omniboxText)
            assertEquals("", initial.activeTab?.homeQuery)
        }
        assertNotNull(first.openNewTab(isPrivate = true, editAddress = true))
        assertNull(first.forRecreation())
        assertTrue(first.searchFromAgent("private request", null, owner))
        assertNull(first.forRecreation())
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun delayedPrivateInputCannotEditOrSubmitOnTheNewNormalTab() {
        val store = createStore()
        val hidden = requireNotNull(store.openNewTab(isPrivate = true))
        store.updateHomeQuery(hidden, "private search")
        val normal = requireNotNull(store.openNewTab(editAddress = true))
        store.editAddress(normal, "unfinished")
        val shown = store.uiState.value
        store.editAddress(hidden, "private address")
        assertFalse(store.submitAddress(hidden, null))
        assertFalse(store.submitAddress(hidden, "private search"))
        assertEquals(shown, store.uiState.value)
        store.setEditingOmnibox(false)
        store.updateHomeQuery(normal, "current")
        assertFalse(store.submitAddress(normal, "outdated"))
        assertTrue(store.submitAddress(normal, "current"))
        assertEquals(BrowserSearchEngine.GOOGLE.buildSearchUrl("current"), store.uiState.value.activeTab?.url)
    }

    @Test
    fun newTabsAndApprovedRequestsPreserveEarlierTabsBeyondTheOriginalEight() {
        val db = InMemoryBrowserPersistence()
        val owner = session()
        val store = createStore(db, sessions = MutableStateFlow(owner))
        val ids = (1..120).map { requireNotNull(store.openUrlInNewTab("https://example.org/$it")) }
        val previous = store.uiState.value.tabs
        val normal = requireNotNull(store.openUrlInNewTab("https://example.org/extra"))
        val secret = requireNotNull(store.openUrlInNewTab("https://private.example.org/page", isPrivate = true))
        assertEquals(previous, store.uiState.value.tabs.take(previous.size))
        val search = VerifiedAgentOpen("alpha://browser/search?q=late", "id", 1, "nonce", null)
        assertTrue(BrowserAgentOpenHandler.apply(store, search, owner))
        val active = requireNotNull(store.uiState.value.activeTab)
        assertTrue(active.url.contains("late"))
        assertFalse(active.isPrivate)
        assertNull(store.uiState.value.statusBanner)
        assertEquals(124, store.uiState.value.tabs.size)
        store.selectTab(ids[8])
        assertEquals("https://example.org/9", store.uiState.value.activeTab?.url)
        store.closeTab(ids[1])
        val restored = createStore(db).uiState.value
        assertEquals(store.uiState.value.tabs.filterNot { it.isPrivate }.map { it.id }, restored.tabs.map { it.id })
        assertEquals(122, restored.tabs.size)
        assertEquals(ids[8], restored.activeTabId)
        store.selectTab(secret)
        assertEquals(ids[8], createStore(db).uiState.value.activeTabId)
        assertEquals("https://example.org/extra", restored.tabs.single { it.id == normal }.url)
        assertTrue(restored.tabs.none { it.id == secret || it.isPrivate || it.url.contains("private.example.org") })
        assertTrue(restored.tabs.single { it.id == active.id }.isBlank)
    }

    @Test
    fun releasingABackgroundPageResumesItsFinalAddressWithoutReplayingOldCommandsOrContent() {
        val store = createStore()
        val id = requireNotNull(store.openUrlInNewTab("https://example.org/start"))
        val old = requireNotNull(store.onWebPageStarted(id, "https://example.org/redirect"))
        assertTrue(store.onWebPageFinished(old, "https://example.org/final", "Final", true, false, true))
        store.onWebPageTextExtracted(id, "https://example.org/final", "Example body", false, false)
        assertTrue(requireNotNull(store.uiState.value.activeTab).canAskAlpha)
        assertNull(store.releaseBackgroundPage(id))
        store.openNewTab()
        val next = requireNotNull(store.releaseBackgroundPage(id))
        assertEquals(BrowserNavAction.LoadUrl("https://example.org/final"), next.lastCommand?.action)
        assertFalse(next.committed || next.canGoBack || next.canGoForward || next.canAskAlpha)
        assertEquals("", next.pageText)
        assertFalse(store.onWebPageFinished(old, "https://example.org/stale", "Stale", true, true, true))
        store.selectTab(id)
        val current = requireNotNull(store.onWebPageStarted(id, next.url, next.lastCommand?.seq))
        assertTrue(store.onWebPageFinished(current, next.url, "Final", true, false, true))
        assertTrue(requireNotNull(store.uiState.value.activeTab).canGoBack)
    }

    @Test
    fun releasedTabsNeverRestartAnUnfinishedOwnerSearchOrAStoppedPage() {
        val owner = session()
        val db = InMemoryBrowserPersistence()
        val store = createStore(db, sessions = MutableStateFlow(owner))
        assertTrue(store.searchFromAgent("before", null, owner))
        val pending = requireNotNull(store.uiState.value.activeTab)
        val stopped = requireNotNull(store.openUrlInNewTab("https://example.org/paused"))
        store.reloadOrStop()
        val secret = requireNotNull(store.openUrlInNewTab("https://example.org/private", isPrivate = true))
        store.openNewTab()
        assertTrue(requireNotNull(store.releaseBackgroundPage(stopped)).stopped)
        val released = requireNotNull(store.releaseBackgroundPage(pending.id))
        assertTrue(released.isBlank)
        assertNull(released.pendingSearch)
        assertNull(released.lastCommand)
        assertTrue(requireNotNull(store.releaseBackgroundPage(secret)).isPrivate)
        assertTrue(createStore(db).uiState.value.tabs.none { it.id == secret || it.url.contains("before") })
        store.selectTab(pending.id)
        assertFalse(store.isCurrentSearch(pending.id, requireNotNull(pending.lastCommand).seq))
    }

    @Test
    fun clearClosesNormalTabsAndDropsOldCallbacksButRetainsBookmarksAndLivePrivateTabs() {
        val db = InMemoryBrowserPersistence()
        val store = createStore(db)
        val id = requireNotNull(store.openUrlInNewTab("https://example.org/page"))
        store.onWebPageFinished(id, "https://example.org/page", "Example", false, false)
        assertTrue(store.toggleBookmarkForActiveTab())
        val privateId = requireNotNull(store.openUrlInNewTab("https://private.example.org", isPrivate = true))
        val active = store.uiState.value.activeTab
        val request = requireNotNull(store.clearAllBrowsingData())
        assertNull(store.clearAllBrowsingData())
        assertNull(store.openNewTab())
        assertTrue(db.loadTabs().isEmpty())
        store.finishClearingData(request - 1, true)
        assertTrue(store.uiState.value.clearing)
        store.finishClearingData(request, true)
        assertFalse(store.uiState.value.clearing)
        store.onWebPageFinished(id, "https://example.org/page", "Page", false, false)
        val restored = createStore(db).uiState.value
        assertTrue(restored.tabs.single().isBlank)
        assertTrue(restored.history.isEmpty())
        assertEquals("https://example.org/page", restored.bookmarks.single().url)
        assertEquals(privateId, store.uiState.value.activeTabId)
        assertTrue(store.uiState.value.privateTabs.single() === active)
        assertTrue(store.uiState.value.normalTabs.isEmpty())
    }

    @Test
    fun clearingNormalPageRetainsOtherPrivatePagesAndFailedErasePreservesTheSession() {
        val store = createStore()
        val privateId = store.openUrlInNewTab("https://private.example.org/", isPrivate = true)
        assertNotNull(store.openUrlInNewTab("https://example.org/"))
        val request = requireNotNull(store.clearAllBrowsingData())
        store.finishClearingData(request, true)
        assertTrue(store.uiState.value.normalTabs.single().isBlank)
        assertEquals(privateId, store.uiState.value.privateTabs.single().id)
        assertFalse(requireNotNull(store.uiState.value.activeTab).isPrivate)

        val failedDb = object : BrowserPersistence by InMemoryBrowserPersistence() {
            override fun clearHistoryAndTabs() = error("DB unavailable")
        }
        val failed = createStore(failedDb)
        assertTrue(failed.navigateActiveTab("https://example.org/"))
        val prior = failed.uiState.value.tabs
        assertNull(failed.clearAllBrowsingData())
        assertFalse(failed.uiState.value.clearing)
        assertEquals(prior, failed.uiState.value.tabs)
    }

    @Test
    fun aRedirectNeedsReviewAndAnOldApprovalCannotSearchAnotherPage() {
        val owner = session()
        val store = createStore(sessions = MutableStateFlow(owner))
        fun propose(): () -> Unit {
            assertTrue(store.searchFromAgent("cats & dogs", "https://old.test/", owner))
            val tab = requireNotNull(store.uiState.value.activeTab)
            val command = requireNotNull(tab.lastCommand)
            val page = "https://new.test/"
            val load = requireNotNull(store.onWebPageStarted(tab.id, page, command.seq))
            assertTrue(store.onWebPageFinished(load, page, "Search", false, false, true))
            var choice: (() -> Unit)? = null
            store.completeSiteSearch(tab.id, command.seq, page + "find", "q") { from, to, words, proceed ->
                assertEquals("old.test", from)
                assertEquals("new.test", to)
                assertEquals("cats & dogs", words)
                choice = proceed
            }
            assertEquals(page, store.uiState.value.activeTab?.url)
            return requireNotNull(choice)
        }
        val first = propose()
        assertTrue(store.navigateActiveTab("https://elsewhere.test/"))
        first()
        assertEquals("https://elsewhere.test/", store.uiState.value.activeTab?.url)
        val fresh = propose()
        fresh()
        assertEquals("https://new.test/find?q=cats+%26+dogs", store.uiState.value.activeTab?.url)
        val done = store.uiState.value.activeTab
        fresh()
        assertEquals(done, store.uiState.value.activeTab)
    }

    @Test
    fun canonicalWwwRedirectCompletesSiteSearchWithoutExtraReviewWhileRealRedirectsStillPrompt() {
        val owner = session()
        val store = createStore(sessions = MutableStateFlow(owner))
        store.setSearchEngine(BrowserSearchEngine.DUCKDUCKGO)

        // Apex -> www. on the same domain (e.g., https://wikipedia.org/ -> https://www.wikipedia.org/)
        // auto-submits the site's own search form without a redundant second confirmation dialog.
        assertTrue(store.searchFromAgent("felines", "https://wikipedia.org/", owner))
        val wikiTab = requireNotNull(store.uiState.value.activeTab)
        val wikiSeq = requireNotNull(wikiTab.lastCommand).seq
        val wikiPage = "https://www.wikipedia.org/"
        val wikiLoad = requireNotNull(store.onWebPageStarted(wikiTab.id, wikiPage, wikiSeq))
        assertTrue(store.onWebPageFinished(wikiLoad, wikiPage, "Wikipedia", false, false, true))
        store.completeSiteSearch(
            wikiTab.id,
            wikiSeq,
            "https://www.wikipedia.org/search-redirect.php",
            "search",
        ) { from, to, _, _ -> error("Unexpected redirect review from $from to $to") }
        assertEquals(
            "https://www.wikipedia.org/search-redirect.php?search=felines",
            store.uiState.value.activeTab?.url,
        )

        // Reverse www. -> apex on the same domain also auto-submits cleanly.
        assertTrue(store.searchFromAgent("felines", "https://www.example.test/", owner))
        val apexTab = requireNotNull(store.uiState.value.activeTab)
        val apexSeq = requireNotNull(apexTab.lastCommand).seq
        val apexPage = "https://example.test/"
        val apexLoad = requireNotNull(store.onWebPageStarted(apexTab.id, apexPage, apexSeq))
        assertTrue(store.onWebPageFinished(apexLoad, apexPage, "Example", false, false, true))
        store.completeSiteSearch(apexTab.id, apexSeq, "https://example.test/find", "q") { from, to, _, _ ->
            error("Unexpected redirect review from $from to $to")
        }
        assertEquals("https://example.test/find?q=felines", store.uiState.value.activeTab?.url)

        // Missing search form after apex -> www. redirect still reaches the search-engine fallback review.
        assertTrue(store.searchFromAgent("felines", "https://example.test/", owner))
        val fallbackTab = requireNotNull(store.uiState.value.activeTab)
        val fallbackSeq = requireNotNull(fallbackTab.lastCommand).seq
        val fallbackPage = "https://www.example.test/"
        val fallbackLoad = requireNotNull(store.onWebPageStarted(fallbackTab.id, fallbackPage, fallbackSeq))
        assertTrue(store.onWebPageFinished(fallbackLoad, fallbackPage, "Example", false, false, true))
        var fallbackApprove: (() -> Unit)? = null
        store.completeSiteSearch(fallbackTab.id, fallbackSeq, null, null) { from, to, words, proceed ->
            assertEquals("example.test", from)
            assertEquals("duckduckgo.com", to)
            assertEquals("felines example.test", words)
            fallbackApprove = proceed
        }
        requireNotNull(fallbackApprove).invoke()
        assertEquals(
            BrowserSearchEngine.DUCKDUCKGO.buildSearchUrl("felines example.test"),
            store.uiState.value.activeTab?.url,
        )

        // Cross-TLD, arbitrary subdomain, non-default port, and double-www redirects MUST still require review.
        for ((requestedSite, redirectedPage, expectedFrom, expectedTo) in listOf(
            listOf("https://wikipedia.com/", "https://www.wikipedia.org/", "wikipedia.com", "www.wikipedia.org"),
            listOf("https://wikipedia.org/", "https://evil.wikipedia.org/", "wikipedia.org", "evil.wikipedia.org"),
            listOf("https://wikipedia.org/", "https://www.wikipedia.org:8443/", "wikipedia.org", "www.wikipedia.org:8443"),
            listOf("https://www.wikipedia.org/", "https://www.www.wikipedia.org/", "www.wikipedia.org", "www.www.wikipedia.org"),
        )) {
            assertTrue(store.searchFromAgent("felines", requestedSite, owner))
            val tab = requireNotNull(store.uiState.value.activeTab)
            val seq = requireNotNull(tab.lastCommand).seq
            val load = requireNotNull(store.onWebPageStarted(tab.id, redirectedPage, seq))
            assertTrue(store.onWebPageFinished(load, redirectedPage, "Site", false, false, true))
            var prompted = false
            store.completeSiteSearch(tab.id, seq, redirectedPage + "search", "q") { from, to, words, _ ->
                assertEquals(expectedFrom, from)
                assertEquals(expectedTo, to)
                assertEquals("felines", words)
                prompted = true
            }
            assertTrue("Expected redirect review for $requestedSite -> $redirectedPage", prompted)
            assertEquals(redirectedPage, store.uiState.value.activeTab?.url)
        }

        // Form action pointing at a different origin than the shown page (even apex vs www.) is still refused.
        assertTrue(store.searchFromAgent("felines", "https://wikipedia.org/", owner))
        val formTab = requireNotNull(store.uiState.value.activeTab)
        val formSeq = requireNotNull(formTab.lastCommand).seq
        val formLoad = requireNotNull(store.onWebPageStarted(formTab.id, "https://www.wikipedia.org/", formSeq))
        assertTrue(store.onWebPageFinished(formLoad, "https://www.wikipedia.org/", "Wikipedia", false, false, true))
        store.completeSiteSearch(formTab.id, formSeq, "https://wikipedia.org/search", "search") { _, _, _, _ ->
            error("Mismatched form origin should refuse rather than prompt")
        }
        assertEquals("https://www.wikipedia.org/", store.uiState.value.activeTab?.url)
        assertEquals("Check the site and use its search field to continue.", store.uiState.value.statusBanner)
    }

    @Test
    fun missingSiteSearchUsesTheSameNormalTab() {
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val store = createStore(sessions = sessions)
        val original = requireNotNull(store.uiState.value.activeTabId)
        val engine = BrowserSearchEngine.DUCKDUCKGO
        store.setSearchEngine(engine)
        fun propose(): () -> Unit {
            assertTrue(store.searchFromAgent("cats & dogs", "https://example.test/", sessions.value))
            val tab = requireNotNull(store.uiState.value.activeTab)
            val seq = requireNotNull(tab.lastCommand).seq
            val load = requireNotNull(store.onWebPageStarted(tab.id, tab.url, seq))
            assertTrue(store.onWebPageFinished(load, tab.url, "Example", false, false, true))
            var approval: (() -> Unit)? = null
            store.completeSiteSearch(tab.id, seq, null, null) { from, to, words, proceed ->
                assertEquals("example.test", from)
                assertEquals("duckduckgo.com", to)
                assertEquals("cats & dogs example.test", words)
                approval = proceed
            }
            assertEquals(tab.url, store.uiState.value.activeTab?.url)
            return requireNotNull(approval)
        }
        val switched = propose()
        val previous = requireNotNull(store.uiState.value.activeTabId)
        store.selectTab(original)
        store.selectTab(previous)
        switched()
        assertEquals("https://example.test/", store.uiState.value.activeTab?.url)

        val navigated = propose()
        assertTrue(store.navigateActiveTab("https://elsewhere.test/"))
        navigated()
        assertEquals("https://elsewhere.test/", store.uiState.value.activeTab?.url)

        val changedOwner = propose()
        sessions.value = session(2, "b")
        changedOwner()
        assertEquals("https://example.test/", store.uiState.value.activeTab?.url)

        val changedEngine = propose()
        store.setSearchEngine(BrowserSearchEngine.GOOGLE)
        changedEngine()
        assertEquals("https://example.test/", store.uiState.value.activeTab?.url)

        store.setSearchEngine(engine)
        val approved = propose()
        val tabId = store.uiState.value.activeTabId
        approved()
        assertEquals(tabId, store.uiState.value.activeTabId)
        assertEquals(engine.buildSearchUrl("cats & dogs example.test"), store.uiState.value.activeTab?.url)
        val done = store.uiState.value.activeTab
        approved()
        assertEquals(done, store.uiState.value.activeTab)
    }

    @Test
    fun closeLabelsIdentifyTheRightTabWithoutReadingOutPrivatePageTitles() {
        assertEquals("Close current tab", closeTabLabel(7, "Trip", true, false))
        assertEquals("Close tab 12, Trip", closeTabLabel(12, "Trip", false, false))
        assertEquals("Close tab 13, Trip", closeTabLabel(13, "Trip", false, false))
        assertEquals("Close private tab 14", closeTabLabel(14, "Private title", false, true))
    }

    @Test
    fun anAlphaReturnIsNeverReopenedFromDiskOrAddedToTheLibrary() {
        val callback = "https://cloud.alphaphone.dev/alphaphone/connect/return#state=fixture"
        val db = InMemoryBrowserPersistence()
        db.replaceTabs(listOf(
            PersistedTabEntry("first", "https://example.org/", "Guide", false, 0, 1),
            PersistedTabEntry("return", callback, "Old callback", false, 1, 2, selected = true),
        ))
        val store = createStore(db)
        val active = requireNotNull(store.uiState.value.activeTab)
        assertEquals("return", active.id)
        assertTrue(active.isBlank)
        assertNull(active.lastCommand)
        assertTrue(db.loadTabs().last().url.isEmpty())
        assertEquals("Guide", db.loadTabs().first().title)
        assertTrue(store.navigateActiveTab(callback))
        assertTrue(db.loadTabs().last().url.isEmpty())
        store.onWebPageFinished("return", callback, "Callback", false, false)
        assertFalse(store.toggleBookmarkForActiveTab())
        assertTrue(db.loadBookmarks().isEmpty())
        assertTrue(db.loadHistory().isEmpty())
        assertTrue(db.loadTabs().last().url.isEmpty())
        assertFalse(db.loadTabs().last().title.contains("Callback"))
    }

    @Test
    fun approvedBrowserUrlsMustRemainLoadableAfterEncoding() {
        val store = createStore()
        var reply: String? = null
        fun open(url: String) = BrowserAgentOpenHandler.apply(store, VerifiedAgentOpen(
            uri = "alpha://browser/open?url=" + java.net.URLEncoder.encode(url, "UTF-8"),
            claimId = "open", ticket = 1, nonce = "nonce", payload = null,
            replySink = AgentOpenReplySink { _, ok, result, _ -> reply = if (ok) result else null },
        ))
        assertTrue(open("https://example.org/café?q=a%2Fb#menu"))
        val encoded = "https://example.org/caf%C3%A9?q=a%2Fb#menu"
        assertEquals(encoded, org.json.JSONObject(requireNotNull(reply)).getString("url"))
        assertEquals(encoded, store.uiState.value.activeTab?.url)
        val before = store.uiState.value.tabs
        // Fits as input, but exceeds the WebView command limit as UTF-8 escapes.
        assertFalse(open("https://example.org/" + "é".repeat(1_500)))
        assertNull(reply)
        assertEquals(before, store.uiState.value.tabs)
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun incomingLinksAndApprovedOpensLeaveAnUnsubmittedSearchOnItsOwnTab() {
        val destination = "https://example.org/next"
        for (source in listOf("view", "web-search", "approved")) {
            val store = createStore()
            val id = store.uiState.value.activeTabId
            store.updateHomeQuery(id, "not submitted")
            val original = requireNotNull(store.uiState.value.activeTab)
            val target = if (source == "approved") {
                val intent = VerifiedAgentOpen(
                    uri = "alpha://browser/open?url=https%3A%2F%2Fexample.org%2Fnext",
                    claimId = "open", ticket = 1, nonce = "nonce", payload = """{"newTab":false}""",
                )
                assertTrue(BrowserAgentOpenHandler.apply(store, intent, existingWindow = true))
                destination
            } else {
                val parsed = requireNotNull(if (source == "view") {
                    BrowserIntentParser.parse(BrowserIntentParser.ACTION_VIEW, destination, null)
                } else {
                    BrowserIntentParser.parse(BrowserIntentParser.ACTION_WEB_SEARCH, null, "other search")
                })
                val url = requireNotNull(parsed.url)
                assertTrue(store.openIncomingUrl(url, allowCurrentPage = !parsed.openInNewTab))
                url
            }
            val next = store.uiState.value
            assertEquals(2, next.tabs.size)
            assertEquals(target, next.activeTab?.url)
            assertFalse(store.submitAddress(id, "not submitted"))
            store.selectTab(id)
            assertEquals(original, store.uiState.value.activeTab)
            assertTrue(store.uiState.value.history.isEmpty())
        }
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun externalLaunchReusesOnlyAnIdleNormalBlankTab() {
        val store = createStore()
        val first = store.uiState.value.activeTabId
        val destination = "https://example.org/page"
        assertTrue(store.openIncomingUrl(destination, allowCurrentPage = false))
        assertEquals(first, store.uiState.value.activeTabId)
        assertTrue(store.openIncomingUrl(destination, allowCurrentPage = false))
        assertEquals(2, store.uiState.value.tabs.size)
        for (privateTab in listOf(false, true)) {
            val id = requireNotNull(store.openNewTab(isPrivate = privateTab, editAddress = !privateTab))
            assertTrue(store.openIncomingUrl(destination, allowCurrentPage = false))
            assertTrue(store.uiState.value.tabs.single { it.id == id }.isBlank)
            assertFalse(requireNotNull(store.uiState.value.activeTab).isPrivate)
        }
    }

    // spec/app/browser/index.md, "Story: Open, pick and close tabs"
    @Test
    fun approvedNavigationReusesOnlyTheVisibleNormalTabAndConfirmsTheExactTarget() {
        val owner = session()
        val store = createStore(sessions = MutableStateFlow(owner))
        val first = store.uiState.value.activeTabId
        var reply: String? = null
        fun open(existing: Boolean, payload: String?) {
            val intent = VerifiedAgentOpen(
                uri = "alpha://browser/open?url=https%3A%2F%2Fexample.org%2Fnext",
                claimId = "open", ticket = 1, nonce = "nonce", payload = payload,
                replySink = AgentOpenReplySink { _, switched, result, _ -> if (switched) reply = result },
            )
            assertTrue(BrowserAgentOpenHandler.apply(store, intent, existingWindow = existing))
        }
        val current = """{"newTab":false}"""
        open(true, current)
        assertEquals(first, store.uiState.value.activeTabId)
        assertEquals("https://example.org/next", org.json.JSONObject(requireNotNull(reply)).getString("url"))
        open(true, """{"newTab":true}""")
        open(false, current)
        open(true, null)
        open(true, """{"newTab":"false"}""")
        assertEquals(5, store.uiState.value.tabs.size)
        val secret = requireNotNull(store.openNewTab(isPrivate = true))
        open(true, current)
        assertEquals(7, store.uiState.value.tabs.size)
        assertTrue(store.uiState.value.tabs.single { it.id == secret }.isBlank)
        assertFalse(requireNotNull(store.uiState.value.activeTab).isPrivate)
        store.setEditingOmnibox(true)
        open(true, current)
        assertEquals(8, store.uiState.value.tabs.size)
        for (site in listOf(null, "https://example.org/")) {
            assertTrue(store.searchFromAgent("waiting", site, owner))
            val pending = requireNotNull(store.uiState.value.activeTab)
            open(true, current)
            assertFalse(pending.id == store.uiState.value.activeTabId)
            assertEquals(pending, store.uiState.value.tabs.single { it.id == pending.id })
            assertFalse(store.isCurrentSearch(pending.id, requireNotNull(pending.lastCommand).seq))
        }
    }

    @Test
    fun namedSiteSearchUsesOnlyTheRequestedHostAndSameTab() = runTest {
        val sessions = MutableStateFlow<ResidentSession?>(null)
        val db = InMemoryBrowserPersistence()
        val store = createStore(db, sessions = sessions)
        val owner = session()
        val cold = async(start = CoroutineStart.UNDISPATCHED) {
            store.awaitSearchOwner { it.ownerScope == owner.ownerScope && it.epoch == owner.epoch }
        }
        assertFalse(cold.isCompleted)
        sessions.value = owner
        val before = store.uiState.value.tabs.size
        var confirmed: String? = null
        val handoff = VerifiedAgentOpen(
            "alpha://browser/search?q=felines&site=https%3A%2F%2Fwikipedia.com%2F", "open", 1, "nonce", null,
            AgentOpenReplySink { _, success, result, _ -> if (success) confirmed = result },
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, handoff, cold.await()))
        val receipt = org.json.JSONObject(requireNotNull(confirmed))
        assertEquals("felines", receipt.getString("query"))
        assertEquals("https://wikipedia.com/", receipt.getString("site"))
        val first = requireNotNull(store.uiState.value.activeTab)
        val command = requireNotNull(first.lastCommand)
        assertEquals("https://wikipedia.com/", first.url)
        assertEquals("felines", (command.action as BrowserNavAction.LoadUrl).search?.siteQuery)
        assertEquals(before + 1, store.uiState.value.tabs.size)
        val load = requireNotNull(store.onWebPageStarted(first.id, first.url, command.seq))
        assertTrue(store.onWebPageFinished(load, first.url, "Wiki", false, false, true))
        store.completeSiteSearch(first.id, command.seq, "https://other.test/", "search")
        store.completeSiteSearch(first.id, command.seq, first.url, "email")
        assertEquals(first.url, store.uiState.value.activeTab?.url)
        store.completeSiteSearch(first.id, command.seq, first.url, "search")
        assertEquals(first.id, store.uiState.value.activeTabId)
        assertEquals(before + 1, store.uiState.value.tabs.size)
        assertEquals("https://wikipedia.com/?search=felines", store.uiState.value.activeTab?.url)
        val dispatch = requireNotNull(store.uiState.value.activeTab?.lastCommand).seq
        assertTrue(store.isCurrentSearch(first.id, dispatch))
        assertEquals(first.url, db.loadTabs().single { it.id == first.id }.url)
        sessions.value = session(2)
        assertFalse(store.isCurrentSearch(first.id, dispatch))
        assertTrue(store.navigateActiveTab("https://example.test/other"))
        store.completeSiteSearch(first.id, command.seq, first.url, "search")
        assertEquals("https://example.test/other", store.uiState.value.activeTab?.url)
        assertFalse(store.searchFromAgent("term", "https://user@example.test/", sessions.value))
        assertFalse(store.searchFromAgent("term", "http://example.test/", sessions.value))
        assertEquals(before + 1, store.uiState.value.tabs.size)
    }

    @Test
    fun aSearchCannotSendOrDisplayThePriorOwnersWordsAfterTheSessionChangesDuringLoad() = runTest {
        for (replacement in listOf(null, session(), session(2), session(owner = "b"))) {
            val owner = session()
            val sessions = MutableStateFlow<ResidentSession?>(owner)
            val store = createStore(sessions = sessions)
            val site = "https://example.test/"
            assertTrue(store.searchFromAgent("private words", site, owner))
            val tab = requireNotNull(store.uiState.value.activeTab)
            val seq = requireNotNull(tab.lastCommand).seq
            val load = requireNotNull(store.onWebPageStarted(tab.id, site, seq))
            sessions.value = replacement
            assertTrue(store.onWebPageFinished(load, site, "Example", false, false, true))
            store.completeSiteSearch(tab.id, seq, null, null) { _, _, _, _ -> error("Stale search review") }
            store.completeSiteSearch(tab.id, seq, site, "q")
            assertEquals(site, store.uiState.value.activeTab?.url)
            assertFalse(store.searchFromAgent("private words", site, owner))
            assertNull(store.awaitSearchOwner { it === owner })
        }
    }

    @Test
    fun queryAliasesUseTheSameVerifiedOwnerAndNeverTreatWordsAsAnAddress() {
        val owner = session()
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val store = createStore(sessions = sessions)
        val words = "private.example"
        for (path in listOf("/search?q=", "/open?query=", "/go?search=", "?q=")) {
            val request = VerifiedAgentOpen("alpha://browser$path$words", "open", 1, "nonce", null)
            assertTrue(requireNotNull(request.parseTarget()).isBrowserSearch())
            val before = store.uiState.value
            assertFalse(BrowserAgentOpenHandler.apply(store, request))
            assertFalse(BrowserAgentOpenHandler.apply(store, request, session()))
            assertEquals(before, store.uiState.value)
            assertTrue(BrowserAgentOpenHandler.apply(store, request, owner))
            val tab = requireNotNull(store.uiState.value.activeTab)
            assertEquals(before.searchEngine.buildSearchUrl(words), tab.url)
            assertTrue(store.isCurrentSearch(tab.id, requireNotNull(tab.lastCommand).seq))
        }
    }

    @Test
    fun expiredSearchCannotCommitRetryOrSurviveAsABackgroundTab() {
        for (site in listOf(null, "https://example.test/")) {
            for (failure in listOf("dispatch", "finish", "retry", "stop", "background")) {
                val owner = session()
                val sessions = MutableStateFlow<ResidentSession?>(owner)
                val db = InMemoryBrowserPersistence()
                val store = createStore(db, sessions = sessions)
                val original = requireNotNull(store.uiState.value.activeTab)
                assertTrue(store.searchFromAgent("confidential", site, owner))
                if (site != null) {
                    val tab = requireNotNull(store.uiState.value.activeTab)
                    val seq = requireNotNull(tab.lastCommand).seq
                    val first = requireNotNull(store.onWebPageStarted(tab.id, site, seq))
                    assertTrue(store.onWebPageFinished(first, site, "Site", false, false, true))
                    store.completeSiteSearch(tab.id, seq, site + "find", "q")
                }
                val pending = requireNotNull(store.uiState.value.activeTab)
                val seq = requireNotNull(pending.lastCommand).seq
                assertTrue(pending.url.contains("confidential"))
                val load = if (failure == "dispatch") BrowserLoad(pending.id, pending.navigationGeneration, pending.url)
                    else requireNotNull(store.onWebPageStarted(pending.id, pending.url, seq))
                when (failure) {
                    "retry" -> store.onWebNavigationError(pending.id, "Offline", load)
                    "stop" -> store.reloadOrStop()
                    "background" -> store.selectTab(original.id)
                }
                sessions.value = if (failure == "stop") null else session(2, "b")
                when (failure) {
                    "dispatch" -> store.onWebNavigationError(pending.id, "Search cancelled.", load)
                    "finish" -> assertFalse(store.onWebPageFinished(load, pending.url, "Private", false, false, true))
                    "retry" -> store.reloadOrStop()
                    "stop" -> assertFalse(store.reloadActiveTab())
                    "background" -> {
                        assertFalse(store.revokeStaleSearches())
                        assertEquals(original, store.uiState.value.activeTab)
                    }
                }
                val state = store.uiState.value
                assertTrue(state.tabs.none { it.id == pending.id || it.url.contains("confidential") })
                assertEquals("", state.omniboxText)
                assertFalse(store.reloadActiveTab())
                assertNull(store.onWebPageStarted(pending.id, pending.url, seq))
                assertFalse(store.onWebPageFinished(load, pending.url, "Private", false, false, true))
                assertFalse(db.loadTabs().any { it.url.contains("confidential") })
                assertEquals(listOfNotNull(site), db.loadHistory().map { it.url })
            }
        }
    }

    @Test
    fun sameOwnerRetryKeepsItsAuthorityUntilTheQueryCommits() {
        val owner = session()
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val db = InMemoryBrowserPersistence()
        val store = createStore(db, sessions = sessions)
        assertTrue(store.searchFromAgent("confidential", null, owner))
        val tab = requireNotNull(store.uiState.value.activeTab)
        store.reloadOrStop()
        store.openNewTab()
        assertTrue(db.loadTabs().none { it.url.contains("confidential") })
        store.selectTab(tab.id)
        store.reloadOrStop()
        val retry = requireNotNull(store.uiState.value.activeTab?.lastCommand)
        assertTrue(store.isCurrentSearch(tab.id, retry.seq))
        val load = requireNotNull(store.onWebPageStarted(tab.id, tab.url, retry.seq))
        assertTrue(store.onWebPageFinished(load, tab.url, "Results", false, false, true))
        sessions.value = null
        assertFalse(store.revokeStaleSearches())
        assertEquals(tab.url, store.uiState.value.activeTab?.url)
        assertEquals(tab.url, db.loadHistory().single().url)
        assertEquals(tab.url, db.loadTabs().single { it.id == tab.id }.url)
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

        val privateId = requireNotNull(store.openNewTab(isPrivate = true))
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

    @Test
    fun historyRangesAreInclusiveAndAllTimeIsExplicit() {
        val now = 1_780_000_000_000L
        for ((range, minutes) in listOf(
            BrowserHistoryRange.FIFTEEN_MINUTES to 15,
            BrowserHistoryRange.HOUR to 60,
            BrowserHistoryRange.DAY to 1_440,
            BrowserHistoryRange.WEEK to 10_080,
            BrowserHistoryRange.YEAR to 525_600,
        )) {
            val cutoff = now - minutes * 60_000L
            val window = requireNotNull(range.window(now))
            assertTrue(cutoff in window)
            assertFalse(cutoff - 1 in window)
            assertTrue(now in window)
            assertFalse(now + 1 in window)
        }
        assertNull(BrowserHistoryRange.ALL.window(now))
    }

    @Test
    fun clearingOnlySelectedVisitsRetainsLaterVisitsBookmarksAndOpenTabsWithoutTriggeringSiteClear() {
        val db = InMemoryBrowserPersistence()
        var now = 1_780_000_000_000L
        val store = createStore(db, clock = { now })
        val tab = store.uiState.value.activeTabId
        fun visit(path: String) = store.onWebPageFinished(tab, "https://example.org/$path", "Example", false, false)
        visit("older")
        now += 16 * 60_000L
        visit("chosen")
        assertTrue(store.toggleBookmarkForActiveTab())
        visit("repeated")
        val saved = db.loadBookmarks()
        store.setActiveSheet(BrowserSheet.HISTORY)
        val ticket = requireNotNull(store.reviewHistory(BrowserHistoryRange.FIFTEEN_MINUTES))
        assertEquals(2, ticket.count)
        assertNull(store.reviewHistory(BrowserHistoryRange.ALL))
        assertNull(store.clearAllBrowsingData())
        visit("repeated")
        visit("later")
        val tabs = db.loadTabs()
        val normal = store.uiState.value.tabs
        assertTrue(store.confirmHistoryReview(ticket))
        assertFalse(store.confirmHistoryReview(ticket))
        assertEquals(listOf("later", "repeated", "older"), db.loadHistory().map { it.url.substringAfterLast('/') })
        assertEquals(db.loadHistory(), store.uiState.value.history)
        assertEquals(saved, db.loadBookmarks())
        assertEquals(tabs, db.loadTabs())
        assertEquals(normal, store.uiState.value.tabs)
        assertEquals(0L, store.uiState.value.allDataClearNonce)
        assertFalse(store.uiState.value.clearing)
        val all = requireNotNull(store.reviewHistory(BrowserHistoryRange.ALL))
        assertTrue(store.confirmHistoryReview(all))
        assertTrue(db.loadHistory().isEmpty())
        assertEquals(tabs, db.loadTabs())
        assertEquals(saved, db.loadBookmarks())
        assertNull(store.reviewHistory(BrowserHistoryRange.ALL))
        assertNotNull(store.clearAllBrowsingData())
        assertTrue(db.loadTabs().isEmpty())
        assertEquals(saved, db.loadBookmarks())
    }

    @Test
    fun historyEraseRequiresTheSameReviewOwnerAndSectionAndFailedWritesDoNotErase() {
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val db = object : BrowserPersistence by InMemoryBrowserPersistence() {
            override fun deleteHistoryEntries(ids: Set<String>) = error("Read only")
        }
        db.recordHistory(HistoryEntry("one", "https://example.org/", "Example", 1L))
        val store = createStore(db, sessions = sessions)
        assertNull(store.reviewHistory(BrowserHistoryRange.ALL))
        store.setActiveSheet(BrowserSheet.HISTORY)
        assertNull(store.reviewHistory(BrowserHistoryRange.YEAR))
        val cancel = requireNotNull(store.reviewHistory(BrowserHistoryRange.ALL))
        store.cancelHistoryReview(cancel)
        val replacement = requireNotNull(store.reviewHistory(BrowserHistoryRange.ALL))
        assertFalse(store.confirmHistoryReview(cancel))
        sessions.value = session(2, "b")
        assertFalse(store.confirmHistoryReview(replacement))
        val old = requireNotNull(store.reviewHistory(BrowserHistoryRange.ALL))
        store.setActiveSheet(BrowserSheet.NONE)
        store.setActiveSheet(BrowserSheet.HISTORY)
        assertFalse(store.confirmHistoryReview(old))
        val blocked = requireNotNull(store.reviewHistory(BrowserHistoryRange.ALL))
        assertFalse(store.confirmHistoryReview(blocked))
        assertEquals("Could not clear history.", store.uiState.value.statusBanner)
        assertEquals("one", db.loadHistory().single().id)
        assertEquals(db.loadHistory(), store.uiState.value.history)
    }

    @Test
    fun unreadStorageDoesNotOverwriteSavedTabsOrPretendAHistoryOrBookmarkWriteSucceeded() {
        var writes = 0
        val db = object : BrowserPersistence by InMemoryBrowserPersistence() {
            override fun loadTabs(): List<PersistedTabEntry> = error("Cannot open")
            override fun loadHistory(): List<HistoryEntry> = error("Cannot read")
            override fun recordHistory(entry: HistoryEntry) { writes++ }
            override fun upsertBookmark(entry: BookmarkEntry) { writes++ }
            override fun replaceTabs(tabs: List<PersistedTabEntry>) { writes++ }
            override fun clearHistoryAndTabs() { writes++ }
        }
        val store = createStore(db)
        assertTrue(store.navigateActiveTab("https://example.org/"))
        store.onWebPageFinished(store.uiState.value.activeTabId, "https://example.org/", "Example", false, false)
        assertEquals(BrowserLibraryStatus.FAILED, store.uiState.value.libraryStatus)
        assertFalse(store.toggleBookmarkForActiveTab())
        assertNull(store.clearAllBrowsingData())
        assertEquals(0, writes)
    }

    @Test
    fun failedWritesLeaveTheVisibleLibraryAndSessionIntact() {
        val db = object : BrowserPersistence by InMemoryBrowserPersistence() {
            override fun recordHistory(entry: HistoryEntry) = error("Full")
            override fun upsertBookmark(entry: BookmarkEntry) = error("Full")
            override fun replaceTabs(tabs: List<PersistedTabEntry>) = error("Full")
        }
        val store = createStore(db)
        val url = "https://example.org/"
        assertTrue(store.navigateActiveTab(url))
        store.onWebPageFinished(store.uiState.value.activeTabId, url, "Example", false, false)
        assertFalse(store.toggleBookmarkForActiveTab())
        assertTrue(store.uiState.value.history.isEmpty())
        assertTrue(store.uiState.value.bookmarks.isEmpty())
        assertEquals(url, store.uiState.value.activeTab?.url)
        assertEquals("Could not save bookmark.", store.uiState.value.statusBanner)
    }

    @Test
    fun libraryRequiresAShownSecureNormalPageAndRetainsOnlyTheNewestHundredVisits() {
        val db = InMemoryBrowserPersistence()
        val store = createStore(db)
        val id = store.uiState.value.activeTabId
        assertTrue(store.navigateActiveTab("https://example.org/"))
        assertFalse(store.toggleBookmarkForActiveTab())
        assertFalse(store.navigateActiveTab("https://user:secret@example.org/"))
        store.onWebPageFinished(id, "http://example.org/", "Insecure", false, false)
        assertFalse(store.toggleBookmarkForActiveTab())
        repeat(100) { i ->
            store.onWebPageFinished(id, "https://example.org/$i", "Page", false, false)
            assertTrue(store.toggleBookmarkForActiveTab())
        }
        store.onWebPageFinished(id, "https://example.org/100", "Next", false, false)
        assertFalse(store.toggleBookmarkForActiveTab())
        assertEquals(100, db.loadBookmarks().size)
        assertEquals(100, db.loadHistory().size)
        assertEquals("https://example.org/100", db.loadHistory().first().url)
        assertEquals("https://example.org/1", db.loadHistory().last().url)
        val privateId = requireNotNull(store.openNewTab(true))
        store.onWebPageFinished(privateId, "https://example.org/99", "Private", false, false)
        assertFalse(store.toggleBookmarkForActiveTab())
        assertEquals(100, db.loadBookmarks().size)
        assertEquals(100, db.loadHistory().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun libraryRetryIsVisibleOnlyForAnOrdinaryFailedReadAndWaitsForTheNewResult() = runTest {
        val reply = CompletableDeferred<BrowserLibraryRead>()
        val db = object : BrowserPersistence by InMemoryBrowserPersistence() {
            override fun loadBookmarks(): List<BookmarkEntry> = error("Read unavailable")
            override suspend fun retryLibrary() = reply.await()
        }
        val store = createStore(db)
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/"
        store.onWebPageFinished(id, url, "Example", false, false)
        store.onWebPageTextExtracted(id, url, "Example")
        store.setActiveSheet(BrowserSheet.HISTORY)
        val frames = BrowserScreenFrames(visibleRows = { setOf(BROWSER_LIBRARY) }).apply { foregroundChanged(true) }
        val actions = ScreenActions<Any, BrowserScreenFrame> { frame -> store.browserScreenSurface(frame, frames) }
        val caller = Any()
        fun frame() = frames.capture(store.uiState.value)
        fun offer() = requireNotNull(actions.offer(caller, frame()))
        assertEquals("browser-library", offer().layer)
        val retry = offer().targets.single { it.label == "Retry" }
        val press = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(caller, frame(), retry.id, ScreenInput.Press)
        }
        assertFalse(press.isCompleted)
        assertEquals(BrowserLibraryStatus.RETRYING, store.uiState.value.libraryStatus)
        assertFalse(store.retryLibrary(store.uiState.value))
        assertFalse(offer().targets.any { it.label == "Retry" })
        reply.complete(BrowserLibraryRead(BrowserLibraryStatus.READY,
            history = listOf(HistoryEntry("1", url, "Local history title", 123))))
        runCurrent()
        assertEquals(BrowserLibraryStatus.READY, store.uiState.value.libraryStatus)
        assertFalse(press.isCompleted)
        val ready = requireNotNull(frame()).state
        frames.libraryDrawn(ready.copy())
        runCurrent()
        assertFalse(press.isCompleted)
        frames.libraryDrawn(ready)
        assertEquals(true, press.await())
        assertEquals(BrowserSheet.HISTORY, store.uiState.value.activeSheet)
        assertEquals("Local history title", store.uiState.value.history.single().title)
        assertEquals("browser-history", offer().layer)
        assertFalse(offer().toString().contains("Local history title"))
        assertFalse(offer().toString().contains("example.org"))
        assertFalse(offer().targets.any { it.label == "Retry" })
        store.setActiveSheet(BrowserSheet.MENU)
        val library = offer().targets.single { it.label == "Library" }
        val reopen = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(caller, frame(), library.id, ScreenInput.Press)
        }
        frame()
        assertEquals(true, reopen.await())
        assertEquals(BrowserSheet.HISTORY, store.uiState.value.activeSheet)
    }

    @Test
    fun librarySuccessRequiresTheExactDrawnSectionInTheSameVisit() = runTest {
        for (change in listOf("never-drawn", "covered", "reapproved", "after-draw", "owner", "section")) {
            val sessions = MutableStateFlow<ResidentSession?>(session())
            val db = object : BrowserPersistence by InMemoryBrowserPersistence() {
                override fun loadHistory(): List<HistoryEntry> = error("Try again")
                override suspend fun retryLibrary() = BrowserLibraryRead(BrowserLibraryStatus.READY)
            }
            val store = createStore(db, sessions = sessions)
            store.setActiveSheet(BrowserSheet.BOOKMARKS)
            val frames = BrowserScreenFrames().apply { foregroundChanged(true) }
            val failed = requireNotNull(frames.capture(store.uiState.value))
            val press = async(start = CoroutineStart.UNDISPATCHED) {
                store.retryLibraryControl(failed.state, frames)
            }
            val ready = requireNotNull(frames.capture(store.uiState.value)).state
            assertEquals(BrowserLibraryStatus.READY, ready.libraryStatus)
            assertFalse(press.isCompleted)
            when (change) {
                "covered" -> {
                    val token = Any()
                    frames.coverChanged(token, true)
                    frames.coverChanged(token, false)
                    frames.capture(ready)
                }
                "reapproved" -> {
                    frames.capture(null)
                    frames.capture(ready)
                }
                "after-draw" -> {
                    frames.libraryDrawn(ready)
                    frames.capture(null)
                    frames.capture(ready)
                }
                "owner" -> sessions.value = session(2, "b")
                "section" -> store.setActiveSheet(BrowserSheet.HISTORY)
            }
            if (change != "never-drawn") frames.libraryDrawn(ready)
            assertNull(change, press.await())
        }
    }

    @Test
    fun retryRefusesChangedOwnerSectionPageAndExpiredOrCancelledRequests() = runTest {
        val sessions = MutableStateFlow<ResidentSession?>(session())
        var reply = CompletableDeferred<BrowserLibraryRead>()
        val db = object : BrowserPersistence by InMemoryBrowserPersistence() {
            override fun loadHistory(): List<HistoryEntry> = error("Unavailable")
            override suspend fun retryLibrary() = reply.await()
        }
        val store = createStore(db, sessions = sessions)
        val recovered = BrowserLibraryRead(BrowserLibraryStatus.READY,
            history = listOf(HistoryEntry("secret", "https://example.org/", "Prior library", 123)))
        for (change in listOf("owner", "section", "navigation", "revoked", "timeout", "cancelled")) {
            store.setActiveSheet(BrowserSheet.BOOKMARKS)
            reply = CompletableDeferred()
            val retry = async(start = CoroutineStart.UNDISPATCHED) { store.retryLibrary(store.uiState.value) }
            when (change) {
                "owner" -> sessions.value = session(2, "b")
                "section" -> {
                    store.setActiveSheet(BrowserSheet.HISTORY)
                    store.setActiveSheet(BrowserSheet.BOOKMARKS)
                }
                "navigation" -> store.navigateActiveTab("https://example.org/new")
                "revoked" -> store.cancelLibraryRead()
                "timeout" -> assertFalse(retry.await())
                "cancelled" -> {
                    retry.cancel()
                    retry.join()
                }
            }
            reply.complete(recovered)
            if (!retry.isCancelled) assertFalse(change, retry.await())
            assertEquals(change, BrowserLibraryStatus.FAILED, store.uiState.value.libraryStatus)
            assertTrue(change, store.uiState.value.history.isEmpty())
        }
        reply = CompletableDeferred(recovered)
        assertTrue(store.retryLibrary(store.uiState.value))
    }

    @Test
    fun damagedBookmarksRequireAnExactOwnerReviewAndNeverOfferRecoveryToAlpha() = runTest {
        val db = InMemoryBrowserPersistence()
        val invalid = BookmarkEntry("bad", "file:///unavailable", "Damaged", 1)
        db.upsertBookmark(invalid)
        val store = createStore(db)
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/"
        store.onWebPageFinished(id, url, "Example", false, false)
        store.onWebPageTextExtracted(id, url, "Example")
        store.setActiveSheet(BrowserSheet.BOOKMARKS)
        val state = store.uiState.value
        assertEquals(BrowserLibraryStatus.DAMAGED, state.libraryStatus)
        assertFalse(store.retryLibrary(state))
        val frames = BrowserScreenFrames().apply { foregroundChanged(true) }
        val controls = requireNotNull(store.browserScreenSurface(requireNotNull(frames.capture(state)), frames))
        assertEquals(setOf("Bookmarks", "History", "Back to page"), controls.controls.map { it.label }.toSet())
        store.setActiveSheet(BrowserSheet.HISTORY)
        assertFalse(store.replaceDamagedBookmarks(state))
        store.setActiveSheet(BrowserSheet.BOOKMARKS)
        db.upsertBookmark(BookmarkEntry("new", url, "New entry", 2))
        assertFalse(store.replaceDamagedBookmarks(store.uiState.value))
        assertEquals(2, db.loadBookmarks().size)
        assertFalse(store.retryLibrary(store.uiState.value))
        assertEquals(BrowserLibraryStatus.DAMAGED, store.uiState.value.libraryStatus)
        assertTrue(store.replaceDamagedBookmarks(store.uiState.value))
        assertTrue(db.loadBookmarks().isEmpty())
        assertEquals(BrowserLibraryStatus.READY, store.uiState.value.libraryStatus)
    }

    // spec/app/browser/address.md, "Story: Go where I typed"
    @Test
    fun failedAddressOnlyOffersEditingAndNeverSubmitsOrReusesAVisit() = runTest {
        val store = createStore()
        val assistant = Any()
        val frames = BrowserScreenFrames().apply { foregroundChanged(true) }
        val actions = ScreenActions<Any, BrowserScreenFrame> { store.browserScreenSurface(it, frames) }
        fun render() = frames.capture(store.uiState.value)
        fun offer() = requireNotNull(actions.offer(assistant, render()))
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press) {
            val target = offer().targets.single { it.label == label }
            val completion = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(assistant, render(), target.id, input)
            }
            assertFalse(completion.isCompleted)
            render()
            assertEquals(true, completion.await())
        }

        val tab = store.uiState.value.activeTabId
        val url = "https://example.org/article"
        fun fail() {
            assertTrue(store.navigateActiveTab(url))
            val load = requireNotNull(store.onWebPageStarted(tab, url))
            assertNull(render())
            store.onWebNavigationError(tab, "Offline", load)
        }
        fail()
        val failed = requireNotNull(store.uiState.value.activeTab)
        val first = offer()
        assertEquals("browser-failed", first.layer)
        assertEquals(listOf("Edit address"), first.targets.map { it.label })
        assertFalse(first.toString().contains("example.org"))
        assertFalse(first.toString().contains("Offline"))
        assertFalse(failed.canAskAlpha)
        assertNull(BrowserContextBuilder.fromState(store.uiState.value, true).browserPage)
        act("Edit address")
        assertEquals(url, store.uiState.value.omniboxText)
        assertEquals(listOf("Address", "Clear address", "Cancel editing"), offer().targets.map { it.label })
        act("Address", ScreenInput.Fill("draft.example"))
        assertEquals("draft.example", store.uiState.value.omniboxText)
        assertFalse(offer().toString().contains("draft.example"))
        act("Clear address")
        assertEquals("", store.uiState.value.omniboxText)
        act("Cancel editing")
        assertEquals("browser-failed", offer().layer)
        assertEquals(url, store.uiState.value.omniboxText)
        assertEquals(failed, store.uiState.value.activeTab)
        assertTrue(store.uiState.value.history.isEmpty())

        val oldEdit = offer().targets.single().id
        fail()
        assertEquals(false, actions.perform(assistant, render(), oldEdit, ScreenInput.Press))
        act("Edit address")
        val oldField = offer().targets.single { it.label == "Address" }.id
        fail()
        store.setEditingOmnibox(true)
        assertEquals(false, actions.perform(assistant, render(), oldField, ScreenInput.Fill("retired")))
        assertEquals(url, store.uiState.value.omniboxText)
        val field = offer().targets.single { it.label == "Address" }.id
        assertEquals(false, actions.perform(assistant, render(), field, ScreenInput.Fill("https://example.org/login")))
        assertEquals(url, store.uiState.value.omniboxText)
        store.updateOmniboxText("password: withheld")
        assertNull(render())
        store.setEditingOmnibox(false)
        val covered = offer().targets.single().id
        frames.foregroundChanged(false)
        assertNull(render())
        frames.foregroundChanged(true)
        assertEquals(false, actions.perform(assistant, render(), covered, ScreenInput.Press))
        val switched = offer().targets.single().id
        requireNotNull(store.openNewTab(isPrivate = true))
        assertNull(render())
        store.selectTab(tab)
        assertEquals(false, actions.perform(assistant, render(), switched, ScreenInput.Press))
    }

    // spec/app/browser/address.md, "Story: Go where I typed"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedAddressRequiresARealOrdinaryLoadAndCurrentSharingConsent() = runTest {
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val store = createStore(sessions = sessions)
        val tab = store.uiState.value.activeTabId
        val url = "https://example.org/article"
        val frames = BrowserScreenFrames().apply { foregroundChanged(true) }
        var allowed = false
        val sharing = BrowserPageSharing(backgroundScope, sessions, store.uiState, { allowed }, {}, {})
        fun start(address: String = url): BrowserLoad {
            assertTrue(store.navigateActiveTab(address))
            return requireNotNull(store.onWebPageStarted(tab, address))
        }
        sharing.resume()
        runCurrent()
        store.onWebNavigationError(tab, "Unattributed", null)
        assertNull(frames.capture(store.uiState.value))
        for (address in listOf("http://example.org/article", "https://example.org/login")) {
            store.onWebNavigationError(tab, "Offline", start(address))
            assertNull(frames.capture(store.uiState.value))
        }
        // spec/app/browser/index.md, "A tab gets its native tab when it is the one shown and loads a page, and loses it if Android cannot make one"
        assertTrue(store.navigateActiveTab(url))
        val requested = requireNotNull(store.uiState.value.activeTab)
        assertNull(requested.createNativePage<Any>(store::onWebNavigationError) {
            throw IllegalStateException("WebView provider missing")
        })
        val first = store.uiState.value
        val unavailable = requireNotNull(first.activeTab)
        assertEquals(url, unavailable.url)
        assertTrue(unavailable.errorMessage.orEmpty().startsWith("Browser unavailable."))
        assertEquals("browser-failed", frames.capture(first)?.layer?.key)
        assertFalse(sharing.permitsScreen(unavailable))
        assertNull(BrowserContextBuilder.fromState(first, true).browserPage)
        assertNull(unavailable.createNativePage<Any>(store::onWebNavigationError) {
            throw AssertionError("An ordinary redraw must not create a new tab")
        })
        assertTrue(first === store.uiState.value)
        val other = requireNotNull(store.openUrlInNewTab("https://example.com/other"))
        val changed = store.uiState.value
        store.retryFailedPage(first)
        assertTrue(changed === store.uiState.value)
        store.closeTab(other)
        val returned = store.uiState.value
        assertEquals(tab, returned.activeTabId)
        store.retryFailedPage(returned)
        val retry = requireNotNull(store.uiState.value.activeTab)
        assertTrue(retry.isLoading)
        assertEquals(BrowserNavAction.LoadUrl(url), retry.lastCommand?.action)
        assertTrue(retry.navigationGeneration > unavailable.navigationGeneration)
        store.retryFailedPage(returned)
        assertTrue(retry === store.uiState.value.activeTab)
        assertTrue(retry.createNativePage(store::onWebNavigationError) { true } == true)
        val started = requireNotNull(store.onWebPageStarted(tab, url, retry.lastCommand?.seq))
        store.onWebNavigationError(tab, "Offline", started)
        val page = requireNotNull(store.uiState.value.activeTab)
        assertFalse(sharing.permitsScreen(page))
        allowed = true
        sharing.choiceChanged()
        runCurrent()
        assertTrue(sharing.permitsScreen(page))
        assertFalse(sharing.permits(page))
        assertFalse(sharing.permitsReview(page))
        assertFalse(sharing.permitsSelection(page))
        store.setActiveSheet(BrowserSheet.MENU)
        assertNull(frames.capture(store.uiState.value))
        store.setActiveSheet(BrowserSheet.NONE)
        val previous = start()
        sessions.value = session(2L, "b")
        runCurrent()
        store.onWebNavigationError(tab, "Late", previous)
        assertFalse(sharing.permitsScreen(requireNotNull(store.uiState.value.activeTab)))
        assertTrue(store.navigateActiveTab(url))
        val seq = requireNotNull(store.uiState.value.activeTab?.lastCommand).seq
        sessions.value = session(3L, "c")
        runCurrent()
        val delayed = requireNotNull(store.onWebPageStarted(tab, url, seq))
        store.onWebNavigationError(tab, "Late start", delayed)
        assertFalse(sharing.permitsScreen(requireNotNull(store.uiState.value.activeTab)))
        store.onWebNavigationError(tab, "Offline", start())
        val fresh = requireNotNull(store.uiState.value.activeTab)
        assertTrue(sharing.permitsScreen(fresh))
        sharing.pause()
        assertFalse(sharing.permitsScreen(fresh))
        val privateTab = requireNotNull(store.openNewTab(isPrivate = true))
        assertTrue(store.navigateActiveTab(url))
        store.onWebNavigationError(privateTab, "Private", requireNotNull(store.onWebPageStarted(privateTab, url)))
        assertNull(frames.capture(store.uiState.value))
    }

    // spec/app/browser/index.md, "Picking another open tab shows it and uncovers the page"
    @Test
    fun screenActionsFollowRenderedBrowserLayersAndKeepAddressDraftsUnsubmitted() = runTest {
        val persistence = InMemoryBrowserPersistence()
        val store = createStore(persistence)
        val assistant = Any()
        val visible = mutableSetOf<String>()
        val retained = mutableMapOf<String, RetainedPage>()
        val frames = BrowserScreenFrames(
            visibleRows = { if (it == BrowserSheet.MENU) setOf(BROWSER_NEW_TAB, BROWSER_LIBRARY, BROWSER_FIND) else visible },
            retainedPage = { retained[it.id] },
        ).apply { foregroundChanged(true) }
        var drawing: SearchPillDrawing? = null
        val field = MountedSearchPill { drawing }
        val actions = ScreenActions<Any, BrowserScreenFrame> { frame ->
            store.browserScreenSurface(frame, frames)
        }
        fun offer() = actions.offer(assistant, frames.capture(store.uiState.value))
        fun render() {
            val query = store.uiState.value.activeTab?.homeQuery.orEmpty()
            drawing = SearchPillDrawing(query, clearVisible = query.isNotEmpty(), emptyHintVisible = query.isEmpty())
            frames.capture(store.uiState.value)
        }
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press) {
            val target = requireNotNull(offer()).targets.single { it.label == label }
            val reply = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(assistant, frames.capture(store.uiState.value), target.id, input)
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
            actions.perform(assistant, frames.capture(store.uiState.value), homeSearch.id, ScreenInput.Fill("local query"))
        }
        frames.capture(store.uiState.value)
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
        val privateTab = requireNotNull(store.openNewTab(isPrivate = true))
        store.updateHomeQuery(privateTab, "private query")
        render()
        assertNull(offer())
        store.selectTab(tabId)
        render()
        assertEquals("local query", store.uiState.value.activeTab?.homeQuery)
        assertEquals(false, actions.perform(assistant, frames.capture(store.uiState.value), staleClear.id, ScreenInput.Press))
        act("Clear search")
        assertEquals("", store.uiState.value.activeTab?.homeQuery)
        assertFalse(requireNotNull(offer()).targets.any { it.label == "Clear search" })
        val again = requireNotNull(offer()).targets.single { it.label == BROWSER_HOME_SEARCH }
        val interrupted = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, frames.capture(store.uiState.value), again.id, ScreenInput.Fill("unsent"))
        }
        frames.foregroundChanged(false)
        render()
        assertNull(interrupted.await())
        store.closeTab(privateTab)
        render()
        assertNull(offer())
        frames.foregroundChanged(true)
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
            actions.perform(assistant, frames.capture(store.uiState.value), target.id, ScreenInput.Press)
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
        val blank = store.uiState.value.activeTabId
        val other = requireNotNull(store.openNewTab())
        val otherUrl = "https://example.org/other"
        store.onWebPageFinished(other, otherUrl, "Example Domain", false, false)
        store.onWebPageTextExtracted(other, otherUrl, "Other article")
        visible.addAll(listOf(tabId, blank, other))
        retained[other] = RetainedPage(Any(), 1)
        store.selectTab(blank)
        store.setActiveSheet(BrowserSheet.TABS)
        assertEquals(setOf("Back to page", "New tab"), requireNotNull(offer()).targets.map { it.label }.toSet())
        store.selectTab(tabId)
        act("Tabs")
        val card = "Open tab in position 3"
        fun target(label: String) = requireNotNull(offer()).targets.single { it.label == label }.id
        assertFalse(requireNotNull(offer()).targets.any { it.label == card })
        val origin = RetainedPage(Any(), 1)
        retained[tabId] = origin
        val oldAddress = target(card)
        retained[tabId] = origin.copy(navigation = 2)
        assertEquals(false, actions.perform(assistant, frames.capture(store.uiState.value), oldAddress, ScreenInput.Press))
        val unshared = target(card)
        retained.remove(tabId)
        assertEquals(false, actions.perform(assistant, frames.capture(store.uiState.value), unshared, ScreenInput.Press))
        assertFalse(requireNotNull(offer()).targets.any { it.label == card })
        retained[tabId] = origin.copy(navigation = 3)
        val covered = target(card)
        visible.remove(other)
        assertEquals(false, actions.perform(assistant, frames.capture(store.uiState.value), covered, ScreenInput.Press))
        assertFalse(requireNotNull(offer()).targets.any { it.label == card })
        visible.add(other)
        assertEquals(false, actions.perform(assistant, frames.capture(store.uiState.value), covered, ScreenInput.Press))
        val replaced = target(card)
        val page = requireNotNull(retained[other]).copy(navigation = 2)
        retained[other] = page
        assertEquals(false, actions.perform(assistant, frames.capture(store.uiState.value), replaced, ScreenInput.Press))
        assertEquals(tabId, store.uiState.value.activeTabId)
        assertEquals(setOf("Back to page", "New tab", card), requireNotNull(offer()).targets.map { it.label }.toSet())
        val before = store.uiState.value
        fun pick(label: String) = async(start = CoroutineStart.UNDISPATCHED) {
            val id = target(label)
            actions.perform(assistant, frames.capture(store.uiState.value), id, ScreenInput.Press)
        }
        val selected = pick(card)
        render()
        frames.pageDrawn(before, page.view)
        frames.pageDrawn(store.uiState.value, Any())
        testScheduler.runCurrent()
        assertFalse(selected.isCompleted)
        frames.pageDrawn(store.uiState.value, page.view)
        assertEquals(true, selected.await())
        assertEquals(other, store.uiState.value.activeTabId)
        assertEquals(BrowserSheet.NONE, store.uiState.value.activeSheet)
        assertEquals(before.tabs, store.uiState.value.tabs)
        assertEquals(before.history, store.uiState.value.history)
        retained.remove(tabId)
        act("Tabs")
        assertEquals(setOf("Back to page", "New tab"), requireNotNull(offer()).targets.map { it.label }.toSet())
        retained[tabId] = RetainedPage(Any(), 1)
        val neverDrawn = pick("Open tab in position 1")
        render()
        assertNull(neverDrawn.await())
        assertEquals(tabId, store.uiState.value.activeTabId)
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

    // spec/app/browser/index.md, "Picking another open tab shows it and uncovers the page"
    @Test
    fun tabCardsKeepOriginalPositionsWithinTheSignedControlsEvenWithLaterTabs() = runTest {
        val store = createStore()
        repeat(6) { requireNotNull(store.openNewTab()) }
        val retained = mutableMapOf<String, RetainedPage>()
        fun addPage(index: Int): String {
            val url = "https://example.org/page/$index"
            val id = requireNotNull(store.openUrlInNewTab(url))
            store.onWebPageFinished(id, url, "Page $index", false, false)
            store.onWebPageTextExtracted(id, url, "Local page")
            retained[id] = RetainedPage(Any(), 1)
            return id
        }
        val eighth = addPage(8)
        val ninth = addPage(9)
        val current = addPage(10)
        val visible = mutableSetOf(eighth, ninth)
        val frames = BrowserScreenFrames({ visible }, { retained[it.id] }).apply { foregroundChanged(true) }
        val assistant = Any()
        val actions = ScreenActions<Any, BrowserScreenFrame> { store.browserScreenSurface(it, frames) }
        fun offer() = actions.offer(assistant, frames.capture(store.uiState.value))
        fun labels() = requireNotNull(offer()).targets.map { it.label }.toSet()
        fun ninthTarget() = requireNotNull(offer()).targets.single { it.label == "Open tab in position 9" }.id
        suspend fun press(id: String) = actions.perform(assistant, frames.capture(store.uiState.value), id, ScreenInput.Press)
        store.setActiveSheet(BrowserSheet.TABS)
        val switcher = setOf("New tab", "Back to page")
        assertEquals(switcher + setOf("Open tab in position 8", "Open tab in position 9"), labels())
        visible.remove(eighth)
        assertEquals(switcher + "Open tab in position 9", labels())
        val stale = ninthTarget()
        val page = requireNotNull(retained.remove(ninth))
        assertEquals(false, press(stale))
        assertEquals(switcher, labels())
        assertEquals(current, store.uiState.value.activeTabId)
        retained[ninth] = page
        val selected = async(start = CoroutineStart.UNDISPATCHED) { press(ninthTarget()) }
        frames.capture(store.uiState.value)
        assertFalse(selected.isCompleted)
        frames.pageDrawn(store.uiState.value, page.view)
        assertEquals(true, selected.await())
        assertEquals(ninth, store.uiState.value.activeTabId)
        visible.addAll(listOf(eighth, current))
        for (position in 11..16) visible.add(addPage(position))
        store.setActiveSheet(BrowserSheet.TABS)
        assertEquals(switcher + (8..14).map { "Open tab in position $it" }, labels())
        visible.remove(eighth)
        assertEquals(switcher + (9..15).map { "Open tab in position $it" }, labels())
        requireNotNull(store.openNewTab(isPrivate = true))
        store.selectTab(ninth)
        assertEquals(ninth, store.uiState.value.activeTabId)
        store.setActiveSheet(BrowserSheet.TABS)
        assertNull(offer())
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun directBrowserControlsFollowMountedMenuLibraryAndFindWithoutReadingPageOrRecords() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/guide"
        store.onWebPageFinished(id, url, "Private page title", false, false)
        store.onWebPageTextExtracted(id, url, "Page text")
        val assistant = Any()
        val menu = mutableSetOf<String>()
        val frames = BrowserScreenFrames(visibleRows = { menu }).apply { foregroundChanged(true) }
        val actions = ScreenActions<Any, BrowserScreenFrame> { frame -> store.browserScreenSurface(frame, frames) }
        fun current() = frames.capture(store.uiState.value)
        fun offer() = requireNotNull(actions.offer(assistant, current()))
        fun labels() = offer().targets.map { it.label }.toSet()
        suspend fun perform(label: String, input: ScreenInput = ScreenInput.Press): Boolean? {
            val action = offer().targets.single { it.label == label }
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(assistant, current(), action.id, input)
            }
            current()
            return result.await()
        }

        assertEquals(true, perform("Menu"))
        assertEquals("browser-menu", offer().layer)
        assertEquals(setOf("Close menu"), labels())
        menu.addAll(listOf(BROWSER_LIBRARY, BROWSER_FIND, BROWSER_NEW_TAB))
        assertEquals(setOf("Library", "Close menu", "Find in page", "New tab"), labels())
        val beforeScroll = current()
        val newTab = offer().targets.single { it.label == "New tab" }
        menu.remove(BROWSER_NEW_TAB)
        assertEquals(false, actions.perform(assistant, beforeScroll, newTab.id, ScreenInput.Press))
        assertEquals(setOf("Library", "Close menu", "Find in page"), labels())
        val library = offer().targets.single { it.label == "Library" }
        menu.clear()
        assertEquals(false, actions.perform(assistant, current(), library.id, ScreenInput.Press))
        assertEquals(setOf("Close menu"), labels())
        menu.add(BROWSER_LIBRARY)
        assertEquals(false, actions.perform(assistant, current(), library.id, ScreenInput.Press))
        assertEquals(BrowserSheet.MENU, store.uiState.value.activeSheet)
        assertEquals(id, store.uiState.value.tabs.single().id)
        assertEquals(setOf("Library", "Close menu"), labels())
        assertEquals(true, perform("Library"))
        assertEquals(BrowserSheet.BOOKMARKS, store.uiState.value.activeSheet)
        assertEquals(setOf("Bookmarks", "History", "Back to page"), labels())
        assertEquals(true, perform("History"))
        assertEquals(BrowserSheet.HISTORY, store.uiState.value.activeSheet)
        assertFalse(offer().toString().contains("Private page title"))
        assertFalse(offer().toString().contains("example.org"))
        val historyButton = offer().targets.single { it.label == "Bookmarks" }
        val confirmation = Any()
        frames.coverChanged(confirmation, true)
        assertNull(actions.offer(assistant, current()))
        frames.coverChanged(confirmation, false)
        assertFalse(actions.perform(assistant, current(), historyButton.id, ScreenInput.Press) == true)
        assertEquals(true, perform("Bookmarks"))
        assertEquals(true, perform("Back to page"))
        assertEquals(true, perform("Menu"))
        menu.add(BROWSER_FIND)
        assertEquals(true, perform("Find in page"))
        assertEquals("browser-find", offer().layer)
        assertEquals(setOf("Find in page", "Close find in page"), labels())
        assertEquals(false, perform("Find in page", ScreenInput.Fill("Code 839201")))
        assertEquals(true, perform("Find in page", ScreenInput.Fill("A local query")))
        assertEquals("A local query", store.uiState.value.findState.query)
        store.onFindMatchesUpdated(id, requireNotNull(store.uiState.value.activeTab?.lastCommand).seq, 2, 6)
        assertFalse(offer().toString().contains("local query"))
        val moves = setOf("Find in page", "Previous match", "Next match", "Close find in page")
        assertEquals(moves, labels())
        for ((label, ordinal) in listOf("Previous match" to 1, "Previous match" to 6, "Next match" to 1)) {
            val action = offer().targets.single { it.label == label }
            val operation = async(start = CoroutineStart.UNDISPATCHED) {
                actions.perform(assistant, current(), action.id, ScreenInput.Press)
            }
            val step = requireNotNull(store.uiState.value.activeTab?.lastCommand)
            assertEquals(BrowserNavAction.FindNext(label == "Next match"), step.action)
            assertEquals(setOf("Find in page", "Close find in page"), labels())
            store.onFindMatchesUpdated(id, step.seq - 1, ordinal, 6)
            current()
            assertFalse(operation.isCompleted)
            store.onFindMatchesUpdated(id, step.seq, ordinal, 6)
            assertFalse(operation.isCompleted)
            assertEquals(moves, labels())
            assertEquals(true, operation.await())
            assertEquals(ordinal, store.uiState.value.findState.activeMatchOrdinal)
        }
        assertEquals(true, perform("Close find in page"))
        assertFalse(store.uiState.value.findState.active)
        assertEquals(true, perform("Menu"))
        assertEquals(true, perform("Close menu"))
        assertEquals(BrowserSheet.NONE, store.uiState.value.activeSheet)
    }

    @Test
    fun menuControlsRefuseStaleTabsUncommittedSensitiveAndEditingSurfaces() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/guide"
        val frames = BrowserScreenFrames().apply { foregroundChanged(true) }
        fun surface() = frames.capture(store.uiState.value)?.let { store.browserScreenSurface(it, frames) }
        store.onWebPageStarted(id, url)
        assertNull(surface())
        store.onWebPageFinished(id, url, "Guide", false, false)
        assertNull(surface())
        store.onWebPageTextExtracted(id, url, "Page text")
        val old = requireNotNull(surface()).controls.single { it.label == "Menu" }
            as ai.alphacompute.nativeapp.common.screen.ScreenControl.Button
        store.setEditingOmnibox(true)
        assertEquals("browser-address", surface()?.layer)
        assertEquals(false, old.press())
        store.updateOmniboxText("Code 839201")
        assertNull(surface())
        store.setEditingOmnibox(false)
        store.setActiveSheet(BrowserSheet.TABS)
        assertEquals("browser-tabs", surface()?.layer)
        store.setTabSwitcherPrivateFilter(true)
        assertNull(surface())
        val privateId = requireNotNull(store.openNewTab(isPrivate = true))
        store.selectTab(id)
        assertFalse(requireNotNull(surface()).controls.any { it.label == "Tabs" })
        store.setActiveSheet(BrowserSheet.TABS)
        assertNull(surface())
        store.closeTab(privateId)
        store.setActiveSheet(BrowserSheet.MENU)
        store.onWebPageTextExtracted(id, url, "", sensitiveWithheld = true)
        assertNull(surface())
        store.onWebPageFinished(id, "https://example.org/checkout", "Checkout", false, false)
        assertNull(surface())
        store.openNewTab(isPrivate = true)
        assertNull(surface())
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test
    fun aTabCommandUsesOneSignedVisitAndNeverRetargetsAcrossReviews() {
        val owner = session()
        val store = createStore(sessions = MutableStateFlow(owner))
        val frames = BrowserScreenFrames().also { it.foregroundChanged(true) }
        val visit = "visit"
        fun page(url: String, title: String): String {
            val id = requireNotNull(store.openUrlInNewTab(url))
            store.onWebPageFinished(id, url, title, false, false)
            store.onWebPageTextExtracted(id, url, "Public text")
            return id
        }
        fun bind(): BrowserTabVisit? {
            val state = store.uiState.value
            val active = requireNotNull(state.activeTab)
            return BrowserTabVisit.bind(visit, owner, active.id, active.pageTextRevision.toString(), frames.capture(state))
        }
        fun BrowserTabVisit.send(
            operation: String,
            target: String? = null,
            privateTab: Boolean = false,
            commit: Boolean = false,
            currentOwner: ResidentSession = owner,
            token: String = visit,
            allowed: (BrowserTab) -> Boolean = { it.canAskAlpha },
        ) = change(store, frames.capture(store.uiState.value), currentOwner, token, operation, target, privateTab, commit, allowed)
        val first = page("https://en.example.org/wiki/Cats", "Cats")
        val second = page("https://search.test/?q=opaque", "Search title")
        val original = store.uiState.value.tabs.map { it.id }
        val fromOldAddress = requireNotNull(bind())
        assertTrue(fromOldAddress.send("browser_tab_new"))
        fromOldAddress.addressChanged(second)
        assertFalse(fromOldAddress.send("browser_tab_new", commit = true))
        for (operation in listOf("browser_tab_switch", "browser_tab_close")) {
            val target = requireNotNull(bind())
            assertTrue(target.send(operation, "Example"))
            target.addressChanged(first)
            assertFalse(target.send(operation, "Example", commit = true))
        }
        assertEquals(original, store.uiState.value.tabs.map { it.id })
        assertEquals(second, store.uiState.value.activeTabId)
        val switch = requireNotNull(bind())
        assertFalse(switch.send("browser_tab_switch", "Example", commit = true))
        assertFalse(switch.send("browser_tab_switch", "Example", currentOwner = session(2)))
        assertFalse(switch.send("browser_tab_switch", "Example", token = "other"))
        assertFalse(switch.send("browser_tab_switch", "Example", allowed = { it.id != first }))
        assertTrue(switch.send("browser_tab_switch", "the example tab"))
        assertFalse(switch.send("browser_tab_close", "the example tab", commit = true))
        assertTrue(switch.send("browser_tab_switch", "the example tab", commit = true))
        assertEquals(first, store.uiState.value.activeTabId)
        assertEquals(original, store.uiState.value.tabs.map { it.id })
        val stale = requireNotNull(bind())
        assertTrue(stale.send("browser_tab_close"))
        store.selectTab(second)
        assertFalse(stale.send("browser_tab_close", commit = true))
        store.selectTab(first)
        assertFalse(stale.send("browser_tab_close", commit = true))
        assertEquals(original, store.uiState.value.tabs.map { it.id })
        val close = requireNotNull(bind())
        assertFalse(close.send("browser_tab_close", "missing"))
        assertFalse(close.send("browser_tab_close", "opaque"))
        assertFalse(close.send("browser_tab_close", "title"))
        assertTrue(close.send("browser_tab_close", "Search"))
        assertTrue(close.send("browser_tab_close", "Search", commit = true))
        assertEquals(first, store.uiState.value.activeTabId)
        assertEquals(original - second, store.uiState.value.tabs.map { it.id })
        val other = page("https://fr.example.org/wiki/Dogs", "Dogs")
        for (query in listOf("example", "absent")) {
            val pick = requireNotNull(bind())
            assertFalse(pick.send("browser_tab_close", query))
            assertTrue(pick.send("browser_tab_switch", query))
            assertTrue(pick.send("browser_tab_switch", query, commit = true))
            assertEquals(BrowserSheet.TABS, store.uiState.value.activeSheet)
            assertEquals(other, store.uiState.value.activeTabId)
            store.setActiveSheet(BrowserSheet.NONE)
        }
        val again = requireNotNull(bind())
        assertTrue(again.send("browser_tab_switch", "Dogs"))
        assertTrue(again.send("browser_tab_switch", "Dogs", commit = true))
        assertFalse(again.send("browser_tab_switch", "Dogs", commit = true))
        val open = requireNotNull(bind())
        assertTrue(open.send("browser_tab_new"))
        assertFalse(open.send("browser_tab_new", privateTab = true, commit = true))
        assertTrue(open.send("browser_tab_new", commit = true))
        assertTrue(requireNotNull(store.uiState.value.activeTab).isBlank)
        store.selectTab(first)
        val hidden = requireNotNull(bind())
        assertTrue(hidden.send("browser_tab_new", privateTab = true))
        assertTrue(hidden.send("browser_tab_new", privateTab = true, commit = true))
        assertTrue(requireNotNull(store.uiState.value.activeTab).isPrivate)
        assertNull(bind())
        store.selectTab(first)
        assertNull(bind())
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test
    fun aReviewedLastTabCannotCloseAReplacementPage() {
        val owner = session()
        val store = createStore(sessions = MutableStateFlow(owner))
        val frames = BrowserScreenFrames().also { it.foregroundChanged(true) }
        val id = store.uiState.value.activeTabId
        fun show(page: String) {
            store.onWebPageFinished(id, page, "Example", false, false)
            store.onWebPageTextExtracted(id, page, "Public text")
        }
        fun bind(): BrowserTabVisit {
            val state = store.uiState.value
            val frame = requireNotNull(frames.capture(state))
            assertNull(BrowserTabVisit.bind("last", owner, id, "wrong", frame))
            return requireNotNull(BrowserTabVisit.bind("last", owner, id, state.activeTab!!.pageTextRevision.toString(), frame))
        }
        fun close(visit: BrowserTabVisit, commit: Boolean) = visit.change(store, frames.capture(store.uiState.value), owner,
            "last", "browser_tab_close", null, false, commit) { it.canAskAlpha }
        show("https://example.org/one")
        val old = bind()
        assertTrue(close(old, false))
        show("https://example.org/two")
        assertFalse(close(old, true))
        val fresh = bind()
        assertTrue(close(fresh, false))
        assertTrue(close(fresh, true))
        val last = store.uiState.value.tabs.single()
        assertTrue(last.id != id && last.isBlank && !last.isPrivate)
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

        store.onWebPageFinished(store.uiState.value.activeTabId, "https://alphacompute.ai", "Alpha", false, false)
        store.onWebPageTextExtracted(store.uiState.value.activeTabId, "https://alphacompute.ai", "")
        assertTrue(store.uiState.value.activeTab?.canAskAlpha == true)

        assertFalse(store.openFixtureDraft())
        assertEquals("Ask Alpha overlay is not available right now.", store.uiState.value.statusBanner)
    }

    private fun draftDispatcher(add: BrowserDraftTicket) = BrowserAskAlphaDispatcher { add }

    private suspend fun BrowserStore.openFixtureDraft(page: BrowserTab? = uiState.value.activeTab) =
        askAlphaAboutActivePage(page) { "My question\n\nEdited excerpt" }

    private fun session(epoch: Long = 1L, owner: String = "a"): ResidentSession =
        requireNotNull(ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${owner.repeat(64)}"}"""))

    @Test
    fun askAlphaRoutesThroughPlatformOverlayBridgeWithoutCallingForbiddenChatRoutes() = runTest {
        val recordedBrokerPaths = mutableListOf<String>()
        val probe = object : BinderBrokerProbe {
            override val ownerSession = MutableStateFlow<ResidentSession?>(session())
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
        val overlayCalls = mutableListOf<String>()
        val dispatcher = draftDispatcher { currentPrompt ->
            overlayCalls += requireNotNull(currentPrompt())
            assertNull(currentPrompt())
            true
        }
        val store = BrowserStore(transport = transport, askAlphaDispatcher = dispatcher)
        assertTrue(store.navigateActiveTab("https://alphacompute.ai/docs"))
        store.onWebPageFinished(store.uiState.value.activeTabId, "https://alphacompute.ai/docs", "Alpha Docs", false, false)
        store.onWebPageTextExtracted(store.uiState.value.activeTabId, "https://alphacompute.ai/docs", "")

        assertTrue(store.openFixtureDraft())
        assertEquals(1, overlayCalls.size)
        assertEquals("My question\n\nEdited excerpt", overlayCalls.single())
        assertFalse(recordedBrokerPaths.any { it.startsWith("/api/conversations") || it.startsWith("/api/chat") })
        val reviewed = store.uiState.value.activeTab
        assertNotNull(store.reviewedPage(reviewed))
        val id = store.uiState.value.activeTabId
        val current = requireNotNull(store.onWebPageStarted(id, "https://example.org"))
        store.onWebProgressChanged(id, 100)
        assertNull(store.reviewedPage(store.uiState.value.activeTab))
        store.onWebPageFinished(id, "https://example.org", "Example", true, false)
        assertFalse(store.openFixtureDraft(reviewed))
        assertNull(store.reviewedPage(reviewed))
        store.onWebNavigationError(id, "Offline")
        assertFalse(store.onWebPageFinished(current, "https://example.org", "Example", true, false, true))
        assertNull(store.reviewedPage(store.uiState.value.activeTab))
        assertFalse(store.openFixtureDraft())
        val privateId = requireNotNull(store.openUrlInNewTab("https://private.example.org", isPrivate = true))
        store.onWebPageFinished(privateId, "https://private.example.org", "Private", false, false)
        assertFalse(store.openFixtureDraft())
        assertEquals(1, overlayCalls.size)
    }

    @Test
    fun delayedBrokerNeverReceivesAnOldPageEvenIfTheSameTabOrOwnerReturns() = runTest {
        for (change in listOf("tab", "reload", "sensitive", "menu", "epoch", "owner", "disconnect", "rebind")) {
            val sessions = MutableStateFlow<ResidentSession?>(session())
            val ready = CompletableDeferred<Unit>()
            var calls = 0
            val dispatcher = draftDispatcher { read ->
                ready.await()
                calls++
                read() != null
            }
            val store = createStore(askAlphaDispatcher = dispatcher, sessions = sessions)
            val id = store.uiState.value.activeTabId
            val url = "https://example.org/story"
            store.onWebPageFinished(id, url, "Story", false, false)
            store.onWebPageTextExtracted(id, url, "Story")
            val pending = async(start = CoroutineStart.UNDISPATCHED) { store.openFixtureDraft() }
            when (change) {
                "tab" -> {
                    store.openNewTab(isPrivate = true)
                    store.selectTab(id)
                }
                "reload" -> {
                    store.onWebPageStarted(id, url)
                    store.onWebPageFinished(id, url, "Story", false, false)
                }
                "sensitive" -> store.onWebPageTextExtracted(id, url, "", false, true)
                "menu" -> store.setActiveSheet(BrowserSheet.MENU)
                "epoch" -> sessions.value = session(2)
                "owner" -> sessions.value = session(owner = "b")
                "disconnect" -> sessions.value = null
                "rebind" -> sessions.value = session()
            }
            ready.complete(Unit)
            assertFalse(change, pending.await())
            assertEquals(change, 1, calls)
            assertNull(change, store.uiState.value.statusBanner)
        }
    }

    @Test
    fun cancelledAndFailedBindsRetireThePromptAndNeverDispatchAFallback() = runTest {
        val sessions = MutableStateFlow<ResidentSession?>(null)
        val ready = CompletableDeferred<Unit>()
        var lookup: (() -> String?)? = null
        var attempts = 0
        val dispatcher = draftDispatcher { read ->
            attempts++
            lookup = read
            ready.await()
            false
        }
        val store = createStore(askAlphaDispatcher = dispatcher, sessions = sessions)
        store.onWebPageFinished(store.uiState.value.activeTabId, "https://example.org/", "Page", false, false)
        store.onWebPageTextExtracted(store.uiState.value.activeTabId, "https://example.org/", "")
        assertFalse(store.openFixtureDraft())
        assertEquals(0, attempts)
        sessions.value = session()
        val opening = async(start = CoroutineStart.UNDISPATCHED) { store.openFixtureDraft() }
        val abandoned = requireNotNull(lookup)
        opening.cancel()
        assertNull(abandoned())
        opening.join()
        ready.complete(Unit)
        assertFalse(store.openFixtureDraft())
        assertEquals(2, attempts)
        assertNull(requireNotNull(lookup)())
        assertEquals("Ask Alpha overlay is not available right now.", store.uiState.value.statusBanner)
    }

    @Test
    fun aPageDraftUsesOnlyPublicHttpsAndDoesNotRepeatAddressSecretsInItsTitle() {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        for (url in listOf("http://example.org/", "https://example.org/checkout", "https://vault.example.org/")) {
            store.onWebPageFinished(id, url, "Secret", false, false)
            assertFalse(store.uiState.value.activeTab?.canAskAlpha == true)
        }
        val url = "https://example.org/docs?token=private#secret"
        store.onWebPageFinished(id, url, url, false, false)
        store.onWebPageTextExtracted(id, url, "")
        val snapshot = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertEquals("https://example.org/docs", snapshot.browserPage?.url)
        val draft = snapshot.toBoundedSnapshotJson()
        assertFalse(draft.contains("private"))
        assertFalse(draft.contains("secret"))
    }

    @Test
    fun aDraftMustBePinnedToTheVerifiedOwnerBeforeReadingAndNoOlderBrokerCanOpenIt() = runTest {
        val owner = session()
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val loading = CompletableDeferred<BrowserDraftTicket?>()
        val dispatcher = BrowserAskAlphaDispatcher {
            assertTrue(it === owner)
            loading.await()
        }
        val store = createStore(askAlphaDispatcher = dispatcher, sessions = sessions)
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/docs"
        store.onWebPageFinished(id, url, "Story", false, false)
        store.onWebPageTextExtracted(id, url, "")
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            store.askAlphaAboutActivePage(store.uiState.value.activeTab) { error("No stale review") }
        }
        sessions.value = session(2)
        loading.complete(BrowserDraftTicket { error("No stale draft") })
        assertFalse(pending.await())
        val fallback = createStore(askAlphaDispatcher = BrowserAskAlphaDispatcher { null }, sessions = sessions)
        val other = fallback.uiState.value.activeTabId
        fallback.onWebPageFinished(other, url, "Story", false, false)
        fallback.onWebPageTextExtracted(other, url, "")
        assertFalse(fallback.askAlphaAboutActivePage(fallback.uiState.value.activeTab) { error("Missing ticket") })
    }

    @Test
    fun freshReviewTransfersOnlyTheWordsConfirmedAndRejectsAnOlderCardOrRepeatedTap() = runTest {
        val calls = mutableListOf<String>()
        val dispatcher = draftDispatcher { read -> calls.add(requireNotNull(read())) }
        val store = createStore(askAlphaDispatcher = dispatcher, sessions = MutableStateFlow(session()))
        val url = "https://example.com/docs"
        val id = store.uiState.value.activeTabId
        store.onWebPageFinished(id, url, "Unrelated title", false, false)
        store.onWebPageTextExtracted(id, url, "Earlier copy")
        var reads = 0
        val review = BrowserExcerptReview {
            reads++
            ExtractedPagePayload("Fresh text", true, false)
        }
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            store.askAlphaAboutActivePage(store.uiState.value.activeTab, review::review)
        }
        val initial = requireNotNull(review.state.value)
        assertEquals("Fresh text", initial.words?.excerpt)
        assertTrue(initial.words?.truncated == true)
        assertFalse(review.confirm(initial))
        review.edit(initial.visit, question = "My  question?", excerpt = "Edited  excerpt")
        assertFalse(review.confirm(initial))
        assertTrue(calls.isEmpty())
        val ready = requireNotNull(review.state.value)
        assertTrue(review.confirm(ready))
        assertFalse(review.confirm(ready))
        assertTrue(request.await())
        assertEquals(listOf("My  question?\n\nEdited  excerpt"), calls)
        assertEquals(2, reads)
        assertNull(review.state.value)
    }

    @Test
    fun changedSensitiveMissingAndTimedOutReadsNeverHandOverTheExcerpt() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://example.com/docs"
        store.onWebPageFinished(id, url, "Docs", false, false)
        store.onWebPageTextExtracted(id, url, "Docs")
        val page = requireNotNull(store.uiState.value.activeTab)
        for (reason in listOf("changed", "secret", "sensitive", "missing", "timeout", "cancel")) {
            var count = 0
            val review = BrowserExcerptReview {
                if (++count == 1) ExtractedPagePayload("Public", false, false) else when (reason) {
                    "changed" -> ExtractedPagePayload("Edited in the page", false, false)
                    "secret" -> ExtractedPagePayload("password: secret", false, false)
                    "sensitive" -> ExtractedPagePayload("", false, true)
                    "timeout" -> CompletableDeferred<ExtractedPagePayload?>().await()
                    else -> null
                }
            }
            val pending = async(start = CoroutineStart.UNDISPATCHED) { review.review(page) }
            val card = requireNotNull(review.state.value)
            review.edit(card.visit, question = "password: secret")
            assertFalse(review.confirm(requireNotNull(review.state.value)))
            review.edit(card.visit, question = "Question?")
            if (reason == "cancel") pending.cancel() else {
                assertTrue(review.confirm(requireNotNull(review.state.value)))
                assertNull(reason, pending.await())
            }
            pending.join()
            assertNull(review.state.value)
        }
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
        val id = store.uiState.value.activeTabId
        store.onWebPageFinished(id, "https://developer.android.com", "Android", false, false)

        store.openFindInPage()
        assertTrue(store.uiState.value.findState.active)
        store.updateFindQuery("compose")
        assertEquals("compose", store.uiState.value.findState.query)
        val seq = requireNotNull(store.uiState.value.activeTab?.lastCommand).seq
        store.onFindMatchesUpdated("retired-tab", seq, 5, 8)
        assertEquals(0, store.uiState.value.findState.numberOfMatches)
        store.onFindMatchesUpdated(id, seq, 2, 7)
        assertEquals(2, store.uiState.value.findState.activeMatchOrdinal)
        assertEquals(7, store.uiState.value.findState.numberOfMatches)
        store.closeFindInPage()
        assertFalse(store.uiState.value.findState.active)
        assertEquals("", store.uiState.value.findState.query)
    }

    @Test
    fun findAcceptsOnlyTheIssuingTabAndCurrentQueryOrStep() {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/"
        store.onWebPageFinished(id, url, "Example", false, false)
        fun ticket() = requireNotNull(store.uiState.value.activeTab?.lastCommand).seq
        fun find() = store.uiState.value.findState
        store.openFindInPage()
        store.updateFindQuery("first")
        val first = ticket()
        store.onFindMatchesUpdated(id, first, 2, 3)
        assertEquals(3, find().numberOfMatches)
        store.updateFindQuery("second")
        val second = ticket()
        assertEquals(0, find().numberOfMatches)
        assertFalse(store.uiState.value.activeTab?.lastCommand.toString().contains("second"))
        store.findNext(true)
        assertEquals(second, ticket())
        store.onFindMatchesUpdated(id, first, 1, 3)
        store.onFindMatchesUpdated("another-tab", second, 1, 3)
        store.onFindMatchesUpdated(id, second, 0, 2)
        store.onFindMatchesUpdated(id, second, 2, 1)
        store.onFindMatchesUpdated(id, second, 0, -1)
        assertTrue(find().searching)
        store.onFindMatchesUpdated(id, second, 1, 2)
        store.onFindMatchesUpdated(id, second, 1, 4)
        assertEquals(2, find().numberOfMatches)
        store.findNext(true)
        val step = ticket()
        store.onFindMatchesUpdated(id, step, 2, 4)
        assertEquals(1, find().activeMatchOrdinal)
        store.onFindMatchesUpdated(id, step, 2, 2)
        assertEquals(2, find().activeMatchOrdinal)
        store.updateFindQuery("")
        store.onFindMatchesUpdated(id, step, 1, 2)
        assertEquals(FindInPageState(active = true), find())
        store.updateFindQuery("again")
        val pending = ticket()
        store.closeFindInPage()
        store.openFindInPage()
        store.onFindMatchesUpdated(id, pending, 1, 2)
        assertEquals(FindInPageState(active = true), find())
    }

    @Test
    fun findRequiresAShownPageAndCannotSurviveNavigationOrTabChanges() {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/"
        fun begin(): Long {
            store.openFindInPage()
            store.updateFindQuery("needle")
            assertTrue(store.uiState.value.findState.searching)
            return requireNotNull(store.uiState.value.activeTab?.lastCommand).seq
        }
        store.setActiveSheet(BrowserSheet.MENU)
        store.openFindInPage()
        assertEquals(BrowserSheet.MENU, store.uiState.value.activeSheet)
        assertTrue(store.uiState.value.statusBanner.orEmpty().contains("Load a page"))
        assertFalse(store.uiState.value.findState.active)
        store.onWebPageFinished(id, url, "Example", false, false)
        val old = begin()
        val other = requireNotNull(store.openNewTab(false))
        store.onWebPageFinished(other, url, "Second", false, false)
        val next = begin()
        store.onWebPageStarted(id, url)
        store.onFindMatchesUpdated(id, old, 1, 3)
        assertTrue(store.uiState.value.findState.searching)
        store.onFindMatchesUpdated(other, next, 0, 0)
        assertFalse(store.uiState.value.findState.searching)
        store.selectTab(id)
        store.openFindInPage()
        assertFalse(store.uiState.value.findState.active)
        store.onWebPageFinished(id, url, "Example", false, false)
        val reloaded = begin()
        store.onWebPageStarted(id, url)
        store.onFindMatchesUpdated(id, reloaded, 2, 3)
        assertEquals(FindInPageState(), store.uiState.value.findState)
        store.onWebPageFinished(id, url, "Example", false, false)
        begin()
        store.onWebPageFinished(id, url + "other", "Changed", false, false)
        assertFalse(store.uiState.value.findState.active)
        begin()
        store.navigateActiveTab(url)
        store.updateFindQuery("delayed edit")
        assertEquals(FindInPageState(), store.uiState.value.findState)
        assertTrue(store.uiState.value.activeTab?.lastCommand?.action is BrowserNavAction.LoadUrl)
        store.onWebPageFinished(id, url, "Example", false, false)
        begin()
        store.onWebProgressChanged(id, 15)
        assertTrue(store.uiState.value.findState.active)
        store.onWebPageStarted(id, url)
        assertFalse(store.uiState.value.findState.active)
        store.onWebPageFinished(id, url, "Example", false, false)
        begin()
        store.onWebNavigationError(id, "Navigation failed")
        assertFalse(store.uiState.value.findState.active)
    }

    @Test
    fun closingLastTabOpensFreshBlankTabAndClosingLastPrivateTriggersClear() {
        val store = createStore()
        val firstId = store.uiState.value.activeTabId
        val secondId = requireNotNull(store.openNewTab(isPrivate = false))
        assertEquals(2, store.uiState.value.normalTabs.size)

        store.closeTab(secondId)
        assertEquals(firstId, store.uiState.value.activeTabId)
        store.closeTab(firstId)
        assertEquals(1, store.uiState.value.tabs.size)
        assertTrue(store.uiState.value.activeTab!!.isBlank)

        val privId = requireNotNull(store.openNewTab(isPrivate = true))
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
        assertFalse(withheld.toBoundedSnapshotJson().contains("example.com"))
        assertFalse(withheld.toBoundedSnapshotJson().contains("Example Domain"))
        assertTrue(page.text.startsWith("Unverified text reported by the page:"))

        val privateId = requireNotNull(store.openNewTab(isPrivate = true))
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
    fun stopRetiresTheLoadAndEveryLateCallbackBeforeWebViewCanRespond() {
        val db = InMemoryBrowserPersistence()
        val store = createStore(db)
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/page"
        fun page() = requireNotNull(store.uiState.value.activeTab)
        assertTrue(store.navigateActiveTab(url))
        val seq = requireNotNull(page().lastCommand).seq
        assertFalse(page().isSecure)
        val first = requireNotNull(store.onWebPageStarted(id, url, seq))
        assertTrue(first.matches(page()))
        assertFalse(first.toString().contains(url))
        store.onWebProgressChanged(id, 100, first)
        assertTrue(page().isLoading)
        assertFalse(page().isSecure)
        store.reloadOrStop()
        val stopped = page()
        assertFalse(first.matches(stopped))
        assertTrue(stopped.stopped)
        assertFalse(stopped.isLoading)
        assertFalse(stopped.isSecure)
        assertFalse(stopped.shareable)
        assertNull(store.onWebPageStarted(id, url, seq))
        store.onWebProgressChanged(id, 10, first)
        store.onWebTitleChanged(id, "Stale", first)
        store.onWebNavigationError(id, "Stale", first)
        assertFalse(store.onWebPageFinished(first, url, "Stale", false, false, true))
        store.onWebPageTextExtracted(id, url, "Stale")
        assertEquals(stopped, page())
        assertTrue(db.loadHistory().isEmpty())
        store.reloadOrStop()
        val retry = requireNotNull(page().lastCommand)
        assertEquals(BrowserNavAction.LoadUrl(url), retry.action)
        assertNull(store.onWebPageStarted(id, url, seq))
        val second = requireNotNull(store.onWebPageStarted(id, url, retry.seq))
        assertFalse(store.onWebPageFinished(first, url, "Stale", false, false, true))
        assertTrue(store.onWebPageFinished(second, url, "Fresh", false, false, true))
        assertFalse(store.onWebPageFinished(second, url, "Duplicate", false, false, true))
        assertTrue(page().isSecure)
        assertEquals("Fresh", db.loadHistory().single().title)
        store.onWebNavigationError(id, "Late error", second)
        assertTrue(page().isSecure)
    }

    @Test
    fun secureMarkRequiresACommittedHttpsCertificateAndDoesNotSurviveRestoreErrorOrReload() {
        val db = InMemoryBrowserPersistence()
        val store = createStore(db)
        val id = store.uiState.value.activeTabId
        val url = "https://example.org/"
        fun page() = requireNotNull(store.uiState.value.activeTab)
        val http = requireNotNull(store.onWebPageStarted(id, "http://example.org/"))
        assertTrue(store.onWebPageFinished(http, "http://example.org/", "HTTP", false, false, true))
        assertFalse(page().isSecure)
        val unverified = requireNotNull(store.onWebPageStarted(id, url))
        assertTrue(store.onWebPageFinished(unverified, url, "Unverified", false, false, false))
        store.onWebPageTextExtracted(id, url, "Unverified")
        assertFalse(page().isSecure)
        assertFalse(page().canAskAlpha)
        assertFalse(store.toggleBookmarkForActiveTab())
        val old = requireNotNull(store.onWebPageStarted(id, url))
        val newer = requireNotNull(store.onWebPageStarted(id, url))
        assertFalse(store.onWebPageFinished(old, url, "Earlier", false, false, true))
        store.onWebNavigationError(id, "Older", old)
        assertTrue(store.onWebPageFinished(newer, url, "Verified", false, false, true))
        store.onWebPageTextExtracted(id, url, "Verified")
        assertTrue(page().isSecure)
        assertTrue(page().canAskAlpha)
        val restored = requireNotNull(createStore(db).uiState.value.activeTab)
        assertTrue(restored.isLoading)
        assertFalse(restored.isSecure)
        assertTrue(store.reloadActiveTab())
        assertFalse(page().isSecure)
        assertFalse(page().shareable)
        assertTrue(page().pageText.isEmpty())
        val failed = requireNotNull(store.onWebPageStarted(id, url))
        store.onWebNavigationError(id, "Could not load", failed)
        assertFalse(store.onWebPageFinished(failed, url, "Late", false, false, true))
        assertFalse(page().isSecure)
        assertEquals("Could not load", page().errorMessage)
        assertEquals("Verified", db.loadHistory().first().title)
    }

    @Test
    fun onlyAFinishedCheckedHttpsPageInFrontPublishesItsAddressAndContents() {
        val store = createStore()
        val tab = store.uiState.value.activeTabId
        val url = "https://reader.example.org/article"
        fun denied() {
            val snapshot = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
            assertTrue(snapshot.sensitive)
            assertNull(snapshot.browserPage)
            val payload = snapshot.toBoundedSnapshotJson()
            for (word in listOf("reader", "story", "private")) assertFalse(word, payload.contains(word))
        }
        store.navigateActiveTab(url)
        store.onWebPageTextExtracted(tab, url, "private")
        denied()
        store.onWebPageFinished(tab, url, "story", false, false)
        denied()
        assertFalse(store.uiState.value.activeTab?.canAskAlpha == true)
        store.onWebPageTextExtracted(tab, url, "public")
        assertNotNull(BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true).browserPage)
        store.setActiveSheet(BrowserSheet.HISTORY)
        denied()
        store.setActiveSheet(BrowserSheet.NONE)
        store.setEditingOmnibox(true)
        denied()
        store.setEditingOmnibox(false)
        store.onWebTitleChanged(tab, "password: private")
        denied()
        store.onWebTitleChanged(tab, "story")
        store.onWebPageTextExtracted(tab, url, "x".repeat(4100) + " api_key: private")
        denied()
        store.onWebPageTextExtracted(tab, url, "ordinary")
        denied()
        store.onWebPageStarted(tab, url)
        store.onWebNavigationError(tab, "private")
        store.onWebPageTextExtracted(tab, url, "ordinary")
        denied()
        val http = "http://reader.example.org/"
        store.onWebPageStarted(tab, http)
        store.onWebPageFinished(tab, http, "story", false, false)
        store.onWebPageTextExtracted(tab, http, "private")
        denied()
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
        assertFalse(BrowserUrlEngine.isEligibleForPageTextExtraction("http://example.com/recipe"))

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
    fun onlyTheTopResumedPaneGetsAVisitWithEitherCallbackOrder() {
        val visits = mutableListOf<String>()
        val gate = BrowserTopVisit({ visits += "open" }, { visits += "close" })
        gate.resume()
        gate.foreground(false)
        assertFalse(gate.active)
        assertTrue(visits.isEmpty())
        gate.foreground(true)
        gate.foreground(true)
        gate.resume()
        assertTrue(gate.active)
        assertEquals(listOf("open"), visits)
        gate.foreground(false)
        gate.foreground(false)
        assertFalse(gate.active)
        gate.foreground(true)
        gate.pause()
        gate.pause()
        assertEquals(listOf("open", "close", "open", "close"), visits)
        gate.foreground(true)
        assertFalse(gate.active)
        gate.resume()
        assertTrue(gate.active)
        gate.pause()
        gate.resume()
        assertFalse(gate.active)
        assertEquals(6, visits.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun switchingPanesRetiresReadsAndRechecksConsentWhileTheActivityRemainsResumed() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://reader.example.org/"
        store.onWebPageFinished(id, url, "Headline", false, false)
        store.onWebPageTextExtracted(id, url, "Story")
        val owner = session()
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        var choices = 0
        var publications = 0
        var activeReview = false
        var shown: ForegroundContextSnapshot? = null
        val sharing = BrowserPageSharing(
            backgroundScope, sessions, store.uiState, readChoice = { ++choices == 1 },
            publish = { publications++; shown = it }, clear = { shown = null }, revokeReview = { activeReview = false },
        )
        val gate = BrowserTopVisit(sharing::resume, sharing::pause)
        gate.resume()
        runCurrent()
        assertEquals(0, choices)
        gate.foreground(true)
        runCurrent()
        val page = requireNotNull(shown?.browserPage)
        val result = CompletableDeferred<ExtractedPagePayload>()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            sharing.freshPage(owner.ownerScope, owner.epoch, id, page.revision, page.url) { result.await() }
        }
        activeReview = true
        gate.foreground(false)
        assertNull(shown)
        assertFalse(activeReview)
        store.onWebTitleChanged(id, "Changed behind another app")
        runCurrent()
        assertEquals(1, publications)
        gate.foreground(true)
        runCurrent()
        assertEquals(2, choices)
        assertNull(shown)
        result.complete(ExtractedPagePayload("Stale reply", false, false))
        assertNull(pending.await())
        assertEquals(1, publications)
        gate.pause()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aNewSharingChoiceClearsThePageBeforeAnyReadAndRevokesOldCallbacksOnPause() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://reader.example.org/"
        store.onWebPageFinished(id, url, "Story", false, false)
        store.onWebPageTextExtracted(id, url, "article")
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val reads = mutableListOf<CompletableDeferred<Boolean>>()
        var shown: ForegroundContextSnapshot? = null
        val sharing = BrowserPageSharing(
            backgroundScope, sessions, store.uiState,
            readChoice = { CompletableDeferred<Boolean>().also { reads += it }.await() },
            publish = { shown = it }, clear = { shown = null },
        )
        sharing.resume()
        sharing.resume()
        runCurrent()
        reads.single().complete(true)
        runCurrent()
        assertNotNull(shown?.browserPage)
        val page = requireNotNull(store.uiState.value.activeTab)
        assertTrue(sharing.permits(page))
        sharing.withholdForDraft()
        assertNull(shown)
        sharing.releaseDraft()
        assertNotNull(shown?.browserPage)
        sharing.choiceChanged()
        assertFalse(sharing.permits(page))
        assertNull(shown)
        runCurrent()
        sharing.choiceChanged()
        runCurrent()
        reads[2].complete(false)
        reads[1].complete(true)
        runCurrent()
        assertNull(shown)
        sharing.choiceChanged()
        runCurrent()
        sharing.pause()
        sharing.choiceChanged()
        reads[3].complete(true)
        runCurrent()
        assertNull(shown)
        assertEquals(4, reads.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun ownerChangeWithdrawsEveryPriorTabUntilAFreshCheckAndSameOwnerReconnectReadsConsentAgain() = runTest {
        val store = createStore()
        val first = store.uiState.value.activeTabId
        val url = "https://reader.example.org/"
        store.onWebPageFinished(first, url, "Story", false, false)
        store.onWebPageTextExtracted(first, url, "story")
        val second = requireNotNull(store.openNewTab())
        store.onWebPageFinished(second, url, "Article", false, false)
        store.onWebPageTextExtracted(second, url, "article")
        val sessions = MutableStateFlow<ResidentSession?>(session())
        var reads = 0
        var shown: ForegroundContextSnapshot? = null
        val sharing = BrowserPageSharing(
            backgroundScope, sessions, store.uiState,
            readChoice = { reads++; true },
            publish = { shown = it }, clear = { shown = null },
        )
        sharing.resume()
        runCurrent()
        assertEquals(second, shown?.browserPage?.tabId)
        val background = store.uiState.value.tabs.single { it.id == first }
        assertTrue(sharing.permitsSelection(background))
        assertFalse(sharing.permits(background))
        sessions.value = null
        runCurrent()
        assertNull(shown)
        sessions.value = session(2)
        runCurrent()
        assertEquals(second, shown?.browserPage?.tabId)
        assertEquals(2, reads)
        sessions.value = session(3, "b")
        runCurrent()
        assertNull(shown?.browserPage)
        assertFalse(sharing.permitsSelection(background))
        store.selectTab(first)
        runCurrent()
        assertNull(shown?.browserPage)
        store.onWebPageStarted(first, url)
        store.onWebPageFinished(first, url, "New story", false, false)
        store.onWebPageTextExtracted(first, url, "fresh")
        runCurrent()
        assertEquals(first, shown?.browserPage?.tabId)
        assertTrue(requireNotNull(shown?.browserPage).text.contains("fresh"))
        sharing.pause()
        assertNull(shown)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun anOldDocumentFinishingItsFieldCheckAfterAnOwnerChangeDoesNotBecomeShareable() = runTest {
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val store = createStore(sessions = sessions)
        val id = store.uiState.value.activeTabId
        val url = "https://reader.example.org/page"
        store.onWebPageStarted(id, url)
        var shown: ForegroundContextSnapshot? = null
        val sharing = BrowserPageSharing(
            backgroundScope, sessions, store.uiState, readChoice = { true },
            publish = { shown = it }, clear = { shown = null },
        )
        sharing.resume()
        runCurrent()
        sessions.value = session(2, "b")
        runCurrent()
        store.onWebPageFinished(id, url, "Old page", false, false)
        store.onWebPageTextExtracted(id, url, "Delayed result")
        runCurrent()
        val prior = requireNotNull(store.uiState.value.activeTab)
        assertTrue(prior.canAskAlpha)
        assertFalse(sharing.permitsReview(prior))
        assertNull(shown?.browserPage)
        assertFalse(requireNotNull(shown).toBoundedSnapshotJson().contains("Delayed result"))
        // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
        requireNotNull(store.openNewTab())
        val released = requireNotNull(store.releaseBackgroundPage(id))
        store.selectTab(id)
        val seq = requireNotNull(released.lastCommand).seq
        assertNotNull(store.onWebPageStarted(id, url, seq))
        val redirected = "https://reader.example.org/continued"
        val old = requireNotNull(store.onWebPageStarted(id, redirected, seq))
        assertTrue(store.onWebPageFinished(old, redirected, "Restored page", false, false, true))
        store.onWebPageTextExtracted(id, redirected, "Restored result")
        runCurrent()
        val restored = requireNotNull(store.uiState.value.activeTab)
        assertTrue(restored.canAskAlpha)
        assertFalse(sharing.permits(restored))
        assertNull(shown?.browserPage)
        store.onWebPageStarted(id, url)
        store.onWebPageFinished(id, url, "New page", false, false)
        store.onWebPageTextExtracted(id, url, "Fresh result")
        runCurrent()
        assertTrue(sharing.permits(requireNotNull(store.uiState.value.activeTab)))
        assertTrue(requireNotNull(shown?.browserPage).text.contains("Fresh result"))
        sharing.pause()
    }

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun automaticTabRestorationDoesNotGiveANewOwnerPageAccessOrAddressControls() = runTest {
        val db = InMemoryBrowserPersistence()
        val sessions = MutableStateFlow<ResidentSession?>(session())
        var shown: ForegroundContextSnapshot? = null
        fun share(store: BrowserStore) = BrowserPageSharing(
            backgroundScope, sessions, store.uiState, { true }, { shown = it }, { shown = null },
        ).also { it.resume() }
        val first = createStore(db, sessions = sessions)
        val sharing = share(first)
        val id = first.uiState.value.activeTabId
        val url = "https://reader.example.org/article"
        assertTrue(first.navigateActiveTab(url))
        first.onWebPageFinished(id, url, "Article", false, false)
        first.onWebPageTextExtracted(id, url, "First visit")
        runCurrent()
        assertEquals(id, shown?.browserPage?.tabId)
        sessions.value = session(2, "b")
        first.ownerChanged()
        runCurrent()
        assertNull(shown?.browserPage)
        sharing.pause()

        val savedByFirst = db.loadTabs()
        for (offline in listOf(false, true)) {
            db.replaceTabs(savedByFirst)
            val next = createStore(db, sessions = sessions)
            next.enter(true, first.forRecreation()) { error("Replayed the launch") }
            val restored = share(next)
            runCurrent()
            fun finish() {
                val load = requireNotNull(next.onWebPageStarted(id, url))
                if (offline) next.onWebNavigationError(id, "Offline", load)
                else {
                    assertTrue(next.onWebPageFinished(load, url, "Article", false, false, true))
                    next.onWebPageTextExtracted(id, url, "New visit")
                }
                runCurrent()
            }
            finish()
            assertNull(shown?.browserPage)
            assertFalse(restored.permitsScreen(requireNotNull(next.uiState.value.activeTab)))
            if (offline) next.retryFailedPage(next.uiState.value) else next.reloadOrStop()
            finish()
            assertTrue(restored.permitsScreen(requireNotNull(next.uiState.value.activeTab)))
            assertEquals(if (offline) null else id, shown?.browserPage?.tabId)
            restored.pause()
        }
    }

    @Test
    fun pageReadBudgetIncludesMainThreadDelayAndRejectsLateResultsAndClockRollback() = runTest {
        var now = 1_000L
        val deadline = BrowserReadDeadline { now }
        now = 2_499L
        assertEquals(1L, deadline.remaining())
        assertEquals("in time", deadline.read { "in time" })
        assertNull(deadline.read { now++; "too late" })
        assertNull(deadline.read<String> { error("Already expired") })
        now = 999L
        assertNull(deadline.read<String> { error("Clock moved backwards") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onlyAnExplicitReadWithTheSameLiveGrantAndPageReturnsText() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://reader.example.org/docs"
        store.onWebPageFinished(id, url, "Story", false, false)
        store.onWebPageTextExtracted(id, url, "")
        val owner = session()
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val sharing = BrowserPageSharing(backgroundScope, sessions, store.uiState, { true }, {}, {})
        var reads = 0
        suspend fun read(scope: String = owner.ownerScope, epoch: Long = owner.epoch, tab: String = id,
            revision: String = "1", address: String = url) = sharing.freshPage(scope, epoch, tab, revision, address) {
            reads++
            ExtractedPagePayload("Updated paragraph", false, false)
        }
        assertNull(read())
        sharing.resume()
        runCurrent()
        assertNull(read(scope = "other"))
        assertNull(read(epoch = 2))
        assertNull(read(tab = "other"))
        assertNull(read(revision = "2"))
        assertNull(read(address = url + "?secret"))
        assertEquals(0, reads)
        assertFalse(BrowserPageExtractionCodec.PAGE_FIELD_CHECK_SCRIPT.contains("createTreeWalker"))
        assertTrue(BrowserPageExtractionCodec.PAGE_TEXT_EXTRACTION_SCRIPT.contains("createTreeWalker"))
        val first = requireNotNull(read())
        assertTrue(first.contains("Unverified text"))
        assertTrue(first.contains("Updated paragraph"))
        assertEquals("", store.uiState.value.activeTab?.pageText)
        sharing.withholdForDraft()
        assertNull(read())
        sharing.releaseDraft()
        for (change in listOf("consent", "navigation", "epoch")) {
            val pending = CompletableDeferred<ExtractedPagePayload?>()
            val delayed = async(start = CoroutineStart.UNDISPATCHED) {
                sharing.freshPage(owner.ownerScope, owner.epoch, id, "1", url) { pending.await() }
            }
            assertNull(read())
            when (change) {
                "consent" -> sharing.choiceChanged()
                "navigation" -> {
                    store.setActiveSheet(BrowserSheet.HISTORY)
                    store.setActiveSheet(BrowserSheet.NONE)
                }
                "epoch" -> sessions.value = session(2)
            }
            runCurrent()
            pending.complete(ExtractedPagePayload("Stale", false, false))
            assertNull(change, delayed.await())
        }
        sharing.pause()
        assertEquals(1, reads)
    }

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    // spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coveringThePageWithdrawsItsLeaseAndUncoveringNeverRevivesAnEarlierRead() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://reader.example.org/docs"
        store.onWebPageFinished(id, url, "Story", false, false)
        store.onWebPageTextExtracted(id, url, "")
        val owner = session()
        var published: ForegroundContextSnapshot? = null
        val sharing = BrowserPageSharing(
            backgroundScope, MutableStateFlow(owner), store.uiState, { true },
            publish = { published = it }, clear = { published = null }, leaseRenewalMs = 100L,
        )
        val frames = BrowserScreenFrames(onCoverageChanged = sharing::coverageChanged).apply { foregroundChanged(true) }
        sharing.resume()
        runCurrent()
        val frame = requireNotNull(frames.capture(store.uiState.value))
        val page = requireNotNull(published?.browserPage)
        val pending = CompletableDeferred<ExtractedPagePayload>()
        val stale = async(start = CoroutineStart.UNDISPATCHED) {
            sharing.freshPage(owner.ownerScope, owner.epoch, id, page.revision, url) { pending.await() }
        }
        assertTrue(stale.isActive)
        val dialog = Any()
        val replacement = Any()
        frames.coverChanged(dialog, true)
        assertNull(published)
        assertNull(frames.capture(store.uiState.value))
        frames.coverChanged(replacement, true)
        frames.coverChanged(dialog, false)
        testScheduler.advanceTimeBy(101L)
        assertNull(published)
        assertNull(sharing.freshPage(owner.ownerScope, owner.epoch, id, page.revision, url) { error("Covered read") })
        frames.coverChanged(replacement, false)
        assertEquals(page, published?.browserPage)
        assertFalse(frames.current(frame))
        pending.complete(ExtractedPagePayload("Behind the dialog", false, false))
        assertNull(stale.await())
        assertNotNull(sharing.freshPage(owner.ownerScope, owner.epoch, id, page.revision, url) {
            ExtractedPagePayload("Visible again", false, false)
        })
        frames.coverChanged(dialog, true)
        sharing.withholdForDraft()
        frames.coverChanged(dialog, false)
        assertNull(published)
        frames.coverChanged(dialog, true)
        sharing.releaseDraft()
        store.onWebTitleChanged(id, "Updated while covered")
        runCurrent()
        assertNull(published)
        frames.coverChanged(dialog, false)
        assertNotNull(published?.browserPage)
        sharing.pause()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun revokedReadDoesNotBlockAFreshGrantOrCompleteItsRequest() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://reader.example.org/docs"
        store.onWebPageFinished(id, url, "Story", false, false)
        store.onWebPageTextExtracted(id, url, "")
        val owner = session()
        val sharing = BrowserPageSharing(backgroundScope, MutableStateFlow(owner), store.uiState, { true }, {}, {})
        sharing.resume()
        runCurrent()
        fun read(reply: CompletableDeferred<ExtractedPagePayload?>) = async(start = CoroutineStart.UNDISPATCHED) {
            sharing.freshPage(owner.ownerScope, owner.epoch, id, "1", url) { reply.await() }
        }
        val old = CompletableDeferred<ExtractedPagePayload?>()
        val stale = read(old)
        sharing.choiceChanged()
        runCurrent()
        val fresh = CompletableDeferred<ExtractedPagePayload?>()
        val next = read(fresh)
        assertTrue(next.isActive)
        old.complete(ExtractedPagePayload("old", false, false))
        assertNull(stale.await())
        assertNull(read(CompletableDeferred()).await())
        fresh.complete(ExtractedPagePayload("fresh", false, false))
        assertTrue(requireNotNull(next.await()).contains("fresh"))
        sharing.pause()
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun privateReviewNeedsTwoSeparateOwnerChoicesAndOnlyTheEditedWordsLeaveBrowser() = runTest {
        val calls = mutableListOf<String>()
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val db = InMemoryBrowserPersistence()
        val store = createStore(db, sessions = sessions, askAlphaDispatcher = draftDispatcher { take ->
            calls.add(requireNotNull(take()))
            assertNull(take())
            true
        })
        val url = "https://reader.example.org/docs"
        val id = requireNotNull(store.openUrlInNewTab(url, isPrivate = true))
        store.onWebPageFinished(id, url, "Private document title", false, false)
        val page = requireNotNull(store.uiState.value.activeTab)
        assertFalse(page.canAskAlpha)
        assertTrue(page.canReviewForChat)
        assertFalse(store.openFixtureDraft())
        val frames = BrowserScreenFrames().apply { foregroundChanged(true) }
        assertNull(frames.capture(store.uiState.value))
        var reads = 0
        val editor = BrowserExcerptReview {
            reads++
            ExtractedPagePayload("Review this " + url, false, false)
        }
        assertNull(editor.review(page))
        val request = async(start = CoroutineStart.UNDISPATCHED) { store.reviewForChat(page, editor) { true } }
        val warning = requireNotNull(editor.state.value)
        assertTrue(warning.requestPermission)
        assertNull(warning.words)
        assertEquals(0, reads)
        assertTrue(editor.confirm(warning))
        assertFalse(editor.confirm(warning))
        runCurrent()
        assertEquals(1, reads)
        val shown = requireNotNull(editor.state.value)
        assertTrue(shown.words?.privateTab == true)
        editor.edit(shown.visit, question = "What does this mean?")
        assertFalse(editor.confirm(requireNotNull(editor.state.value)))
        assertTrue(calls.isEmpty())
        editor.edit(shown.visit, excerpt = "Only this excerpt")
        assertTrue(editor.confirm(requireNotNull(editor.state.value)))
        assertTrue(request.await())
        assertEquals(2, reads)
        assertEquals(listOf("What does this mean?\n\nOnly this excerpt"), calls)
        assertNull(editor.state.value)
        assertEquals("", store.uiState.value.activeTab?.pageText)
        assertTrue(db.loadHistory().isEmpty())
        assertTrue(db.loadTabs().none { it.url == url })
        val hidden = BrowserContextBuilder.fromState(store.uiState.value, browserPageShared = true)
        assertTrue(hidden.sensitive)
        assertNull(hidden.browserPage)
        assertFalse(hidden.toBoundedSnapshotJson().contains("reader.example.org"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun privateReviewRejectsDenialCancellationAccountChangeOrRevocationWithoutHandingOff() = runTest {
        for (scenario in listOf("core", "settings", "cancel", "account", "sensitive", "revoke", "navigation")) {
            val sessions = MutableStateFlow<ResidentSession?>(session())
            val store = createStore(sessions = sessions, askAlphaDispatcher = BrowserAskAlphaDispatcher {
                if (scenario == "core") null else BrowserDraftTicket { error("No private handoff") }
            })
            val url = "https://reader.example.org/docs"
            val id = requireNotNull(store.openUrlInNewTab(url, isPrivate = true))
            store.onWebPageFinished(id, url, "Page", false, false)
            val page = requireNotNull(store.uiState.value.activeTab)
            var permission = scenario != "settings"
            var reads = 0
            val editor = BrowserExcerptReview {
                reads++
                ExtractedPagePayload("Review", false, scenario == "sensitive")
            }
            val request = async(start = CoroutineStart.UNDISPATCHED) { store.reviewForChat(page, editor) { permission } }
            if (scenario == "core" || scenario == "settings") {
                assertFalse(request.await())
                assertEquals(0, reads)
                if (scenario == "core") assertTrue(store.uiState.value.statusBanner.orEmpty().contains("Private excerpt"))
                continue
            }
            val warning = requireNotNull(editor.state.value)
            if (scenario == "cancel") {
                request.cancel()
                request.join()
                assertNull(editor.state.value)
                assertFalse(editor.confirm(warning))
                assertEquals(0, reads)
                continue
            }
            if (scenario == "account") sessions.value = session(2L, "b")
            assertTrue(editor.confirm(warning))
            runCurrent()
            if (scenario == "revoke" || scenario == "navigation") {
                val shown = requireNotNull(editor.state.value)
                editor.edit(shown.visit, question = "Why?")
                if (scenario == "revoke") permission = false else store.navigateActiveTab("https://example.org/next")
                assertTrue(editor.confirm(requireNotNull(editor.state.value)))
            }
            assertFalse(scenario, request.await())
            assertEquals(scenario, if (scenario == "account") 0 else 1, reads)
            assertNull(editor.state.value)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun privateTabNeverAnswersAutomaticPageReadsEvenWithAnApprovedOwner() = runTest {
        val sessions = MutableStateFlow<ResidentSession?>(session())
        val store = createStore(sessions = sessions)
        val url = "https://reader.example.org/docs"
        val id = requireNotNull(store.openUrlInNewTab(url, isPrivate = true))
        store.onWebPageFinished(id, url, "Page", false, false)
        val page = requireNotNull(store.uiState.value.activeTab)
        val sharing = BrowserPageSharing(
            backgroundScope, sessions, store.uiState,
            readChoice = { true }, publish = { assertTrue(it.sensitive) }, clear = {},
        )
        sharing.resume()
        runCurrent()
        assertTrue(sharing.permitsReview(page))
        assertFalse(sharing.permits(page))
        assertNull(sharing.freshPage(session().ownerScope, 1L, id, "0", url) { error("No automatic private read") })
        sessions.value = session(2L, "b")
        runCurrent()
        assertFalse(sharing.permitsReview(page))
        store.onWebPageStarted(id, url)
        store.onWebPageFinished(id, url, "Reloaded private tab", false, false)
        runCurrent()
        assertFalse(sharing.permitsReview(requireNotNull(store.uiState.value.activeTab)))
        val newId = requireNotNull(store.openUrlInNewTab(url, isPrivate = true))
        store.onWebPageFinished(newId, url, "New private tab", false, false)
        runCurrent()
        assertTrue(sharing.permitsReview(requireNotNull(store.uiState.value.activeTab)))
        sharing.pause()
    }

    @Test
    fun aFullPageIsCheckedBeforeKeepingBothEndsAndRedactingNumbers() {
        val root = "Heading 135790 " + "a".repeat(11_000)
        val end = "b".repeat(9_000) + " 246810 Final paragraph"
        val payload = requireNotNull(BrowserPageExtractionCodec.completeScan(
            """{"text":"$root$end","truncated":false}""",
        ))
        val clean = BrowserPageTextSanitizer.sanitize(payload.text)
        assertFalse(clean.sensitiveWithheld)
        assertTrue(clean.truncated)
        assertTrue(clean.text.startsWith("Heading [number]"))
        assertTrue(clean.text.endsWith("[number] Final paragraph"))
        assertTrue(clean.text.contains("\n[…]\n"))
        assertEquals(6_000, (BrowserPageTextSanitizer.UNVERIFIED_NOTICE + clean.text).length)

        val secret = BrowserPageTextSanitizer.sanitize(root + " pa\u200Bssword = hidden " + end)
        assertTrue(secret.sensitiveWithheld)
        assertEquals("", secret.text)
        val oversized = "x".repeat(BrowserPageTextSanitizer.MAX_SCAN_CHARS + 1)
        assertTrue(BrowserPageTextSanitizer.sanitize(oversized).sensitiveWithheld)
        assertNull(BrowserPageExtractionCodec.completeScan("""{"text":"$oversized","truncated":false}"""))
        assertNull(BrowserPageExtractionCodec.completeScan("""{"text":"partial","truncated":true}"""))
    }

    @Test
    fun aLongExplicitReviewPreservesBothEndsWithinTheSmallerDraftLimit() = runTest {
        val store = createStore()
        val id = store.uiState.value.activeTabId
        val url = "https://example.com/docs"
        store.onWebPageFinished(id, url, "Docs", false, false)
        store.onWebPageTextExtracted(id, url, "Docs")
        val page = requireNotNull(store.uiState.value.activeTab)
        val review = BrowserExcerptReview {
            ExtractedPagePayload("First " + "a".repeat(9_000) + " Last", false, false)
        }
        val pending = async(start = CoroutineStart.UNDISPATCHED) { review.review(page) }
        val shown = requireNotNull(review.state.value)
        val words = requireNotNull(shown.words)
        assertTrue(words.truncated)
        assertTrue(words.excerpt.startsWith("First "))
        assertTrue(words.excerpt.endsWith(" Last"))
        assertEquals(4_000, words.excerpt.length)
        review.edit(shown.visit, question = "q".repeat(1_000))
        review.edit(shown.visit, excerpt = words.excerpt + "x")
        assertTrue(review.confirm(requireNotNull(review.state.value)))
        assertEquals("q".repeat(1_000) + "\n\n" + words.excerpt, pending.await())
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
        for (bad in listOf(
            """{"text":"a","truncated":"false"}""",
            """{"text":"a","truncated":false}{"withheld":"sensitive-page"}""",
            """{"truncated":true,"nested":{"text":"hidden"}}""",
            """{"text":"a","truncated":false,"withheld":"unknown"}""",
            """{"text":"a"}""",
        )) assertNull(BrowserPageExtractionCodec.parseEvaluateJavascriptResult(bad))
    }

    @Test
    fun agentOpenBackForwardAndReloadDispatchCommandsAndRefusePrivateOrBlankTabs() {
        val owner = session(1L, "a")
        val store = createStore(sessions = MutableStateFlow(owner))
        var blankErr: String? = null
        val blankReload = VerifiedAgentOpen(
            uri = "alpha://browser/reload",
            claimId = "br-blank",
            ticket = 1,
            nonce = "n-blank",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> blankErr = err },
        )
        assertFalse(BrowserAgentOpenHandler.apply(store, blankReload, owner, ownerMatches = { it == owner }))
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
        val before = store.uiState.value.activeTab?.lastCommand
        val unavailableBack = VerifiedAgentOpen("alpha://browser/back", "id", 2, "nonce", null)
        assertFalse(BrowserAgentOpenHandler.apply(store, unavailableBack, owner, ownerMatches = { it == owner }))
        assertEquals(before, store.uiState.value.activeTab?.lastCommand)
        store.onWebPageFinished(store.uiState.value.activeTabId, "https://example.org/docs", "Docs", true, true)
        assertTrue(BrowserAgentOpenHandler.apply(store, backOpen, owner, ownerMatches = { it == owner }))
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
        assertTrue(BrowserAgentOpenHandler.apply(store, forwardOpen, owner, ownerMatches = { it == owner }))
        assertEquals(BrowserNavAction.GoForward, store.uiState.value.activeTab?.lastCommand?.action)

        val reloadOpen = VerifiedAgentOpen(
            uri = "alpha://browser/reload",
            claimId = "br-reload",
            ticket = 4,
            nonce = "n-reload",
            payload = null,
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, reloadOpen, owner, ownerMatches = { it == owner }))
        assertEquals(BrowserNavAction.Reload, store.uiState.value.activeTab?.lastCommand?.action)

        val refreshOpen = VerifiedAgentOpen(
            uri = "alpha://browser/refresh",
            claimId = "br-refresh",
            ticket = 5,
            nonce = "n-refresh",
            payload = null,
        )
        assertTrue(BrowserAgentOpenHandler.apply(store, refreshOpen, owner, ownerMatches = { it == owner }))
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
        assertFalse(BrowserAgentOpenHandler.apply(store, privateBack, owner, ownerMatches = { it == owner }))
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
    fun siteInitialsUseOnlyTheDisplayedLabelAndPreserveUnicode() {
        assertEquals("E", siteInitial(" example.org"))
        assertEquals("🦊", siteInitial("🦊 Site"))
        assertEquals("?", siteInitial("  "))
        assertEquals("?", siteInitial("\u200fhidden"))
    }

    @Test
    fun recentSitesKeepOriginsSeparateAndNeverShowInPrivateTabs() {
        val urls = listOf(
            "https://example.org/first", "https://EXAMPLE.ORG:443/duplicate", "https://www.example.org/host",
            "https://example.org:8443/port", "http://example.org/insecure", "https://name@example.org/",
        )
        val saved = urls.mapIndexed { i, url -> BookmarkEntry("$i", url, "Saved", i.toLong()) }
        val history = listOf(HistoryEntry("h", "https://example.org/second", "Second", 1))
        assertTrue(browserRecentSites(true, saved, history).isEmpty())
        assertEquals(
            listOf(
                "example.org" to urls[0],
                "www.example.org" to urls[2],
                "example.org:8443" to urls[3],
                "http://example.org" to urls[4],
            ),
            browserRecentSites(false, saved, history),
        )
        val many = (1..20).map { HistoryEntry("$it", "https://site$it.example.org/", "Page", 1) }
        assertEquals(8, browserRecentSites(false, emptyList(), many).size)
    }

    @Test
    fun cachedIconCleanupRemovesOnlyGeneratedFilesAndRecoversAfterInterruption() {
        val root = kotlin.io.path.createTempDirectory("browser-cache").toFile()
        try {
            val icons = root.resolve("browser_favicons")
            assertTrue(CachedBrowserIcons.clear(root))
            assertFalse(icons.exists())
            assertTrue(icons.mkdir())
            val good = icons.resolve("a".repeat(64) + ".png").apply { writeText("generated") }
            val pending = icons.resolve("favicon12345.tmp").apply { writeText("interrupted") }
            val unrelated = icons.resolve("other.png").apply { writeText("other") }
            assertFalse(CachedBrowserIcons.clear(root))
            assertFalse(good.exists())
            assertFalse(pending.exists())
            assertEquals("other", unrelated.readText())
            assertTrue(unrelated.delete())
            assertTrue(CachedBrowserIcons.clear(root))
            assertFalse(icons.exists())
            assertTrue(CachedBrowserIcons.clear(root))
        } finally {
            root.deleteRecursively()
        }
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sameOwnerRestoredTabRemainsShareableWhileNewOwnerAndUnassignedTabsStayWithheld() = runTest {
        val db = InMemoryBrowserPersistence()
        val sessions = MutableStateFlow<ResidentSession?>(session(1L, "a"))
        var shown: ForegroundContextSnapshot? = null
        fun share(store: BrowserStore) = BrowserPageSharing(
            backgroundScope, sessions, store.uiState, { true }, { shown = it }, { shown = null },
        ).also { it.resume() }

        val first = createStore(db, sessions = sessions)
        val firstShare = share(first)
        val tabId = first.uiState.value.activeTabId
        val url = "https://en.wikipedia.org/wiki/Main_Page"
        assertTrue(first.navigateActiveTab(url))
        first.onWebPageFinished(tabId, url, "Wikipedia", false, false)
        first.onWebPageTextExtracted(tabId, url, "Welcome to Wikipedia")
        runCurrent()
        assertEquals(tabId, shown?.browserPage?.tabId)
        assertEquals("a".repeat(64), db.loadTabs().single().ownerScope)
        firstShare.pause()

        // Same owner restarts Browser: restored tab becomes shareable & screen-controllable once loaded.
        val sameOwnerRestart = createStore(db, sessions = sessions)
        val sameShare = share(sameOwnerRestart)
        val sameLoad = requireNotNull(sameOwnerRestart.onWebPageStarted(tabId, url))
        assertTrue(sameOwnerRestart.onWebPageFinished(sameLoad, url, "Wikipedia", false, false, true))
        sameOwnerRestart.onWebPageTextExtracted(tabId, url, "Welcome back")
        runCurrent()
        val sameActive = requireNotNull(sameOwnerRestart.uiState.value.activeTab)
        assertTrue(sameShare.permits(sameActive))
        assertTrue(sameShare.permitsScreen(sameActive))
        assertEquals(tabId, shown?.browserPage?.tabId)

        // Evicted background tab (>8 tabs) owned by the same owner stays selectable via permitsTabTarget.
        val secondId = requireNotNull(sameOwnerRestart.openUrlInNewTab("https://example.org/other"))
        sameOwnerRestart.onWebPageFinished(secondId, "https://example.org/other", "Other", false, false)
        sameOwnerRestart.onWebPageTextExtracted(secondId, "https://example.org/other", "Other text")
        val released = requireNotNull(sameOwnerRestart.releaseBackgroundPage(tabId))
        assertFalse(released.canAskAlpha)
        assertTrue(sameShare.permitsTabTarget(released))
        sameShare.pause()

        // Unassigned row with null ownerScope stays fail-closed until navigated under the current owner.
        db.replaceTabs(listOf(db.loadTabs().first().copy(ownerScope = null)))
        val unassignedRestart = createStore(db, sessions = sessions)
        val unassignedShare = share(unassignedRestart)
        val unassignedLoad = requireNotNull(unassignedRestart.onWebPageStarted(tabId, url))
        assertTrue(unassignedRestart.onWebPageFinished(unassignedLoad, url, "Wikipedia", false, false, true))
        unassignedRestart.onWebPageTextExtracted(tabId, url, "Unassigned text")
        runCurrent()
        val unassignedActive = requireNotNull(unassignedRestart.uiState.value.activeTab)
        assertFalse(unassignedShare.permits(unassignedActive))
        assertFalse(unassignedShare.permitsScreen(unassignedActive))
        assertNull(shown?.browserPage)
        unassignedShare.pause()
    }

    @Test
    fun agentOpenStopAndFindDispatchCommandsAndRefuseInvalidOrPrivateState() {
        val owner = session(1L, "a")
        val store = createStore(sessions = MutableStateFlow(owner))
        val url = "https://en.wikipedia.org/wiki/Brian_Eaton"
        fun open(
            uri: String,
            caller: ResidentSession? = owner,
            matches: (ResidentSession) -> Boolean = { it == owner },
        ): Triple<Boolean, String?, String?> {
            var result = Triple(false, null as String?, null as String?)
            val verified = VerifiedAgentOpen(
                uri = uri,
                claimId = "req-${uri.hashCode()}",
                ticket = 1,
                nonce = "nonce",
                payload = null,
                replySink = AgentOpenReplySink { _, ok, json, err -> result = Triple(ok, json, err) },
            )
            BrowserAgentOpenHandler.apply(store, verified, searchOwner = caller, ownerMatches = matches)
            return result
        }

        // Blank tab refuses stop and find.
        assertFalse(open("alpha://browser/stop").first)
        assertFalse(open("alpha://browser/find?q=Eaton").first)

        // Loading tab accepts stop, refuses find until committed.
        assertTrue(store.navigateActiveTab(url))
        assertFalse(open("alpha://browser/find?q=Eaton").first)
        val stopOk = open("alpha://browser/stop")
        assertTrue(stopOk.first)
        assertTrue(stopOk.second.orEmpty().contains(""""action":"stop""""))
        assertEquals(BrowserNavAction.Stop, store.uiState.value.activeTab?.lastCommand?.action)
        // Already stopped tab refuses second stop.
        assertFalse(open("alpha://browser/stop").first)

        // Committed non-private tab accepts find and rejects blank/oversized/secret queries.
        assertTrue(store.navigateActiveTab(url))
        val tabId = store.uiState.value.activeTabId
        store.onWebPageFinished(tabId, url, "Brian Eaton", true, false)
        store.onWebPageTextExtracted(tabId, url, "Air Vice-Marshal Brian Alexander Eaton")
        val findOk = open("alpha://browser/find?q=Eaton")
        assertTrue(findOk.first)
        assertTrue(findOk.second.orEmpty().contains(""""action":"find""""))
        assertTrue(findOk.second.orEmpty().contains(""""text":"Eaton""""))
        assertTrue(store.uiState.value.findState.active)
        assertEquals("Eaton", store.uiState.value.findState.query)
        assertEquals(BrowserNavAction.FindInPage, store.uiState.value.activeTab?.lastCommand?.action)

        assertFalse(open("alpha://browser/find?q=").first)
        assertFalse(open("alpha://browser/find?q=${"a".repeat(257)}").first)
        assertFalse(open("alpha://browser/find?q=123456").first)

        // Default verified.matchesSession fails closed when VerifiedAgentOpen has no admission.
        var unverifiedErr: String? = null
        val unverifiedFind = VerifiedAgentOpen(
            uri = "alpha://browser/find?q=Eaton",
            claimId = "req-unverified",
            ticket = 2,
            nonce = "nonce",
            payload = null,
            replySink = AgentOpenReplySink { _, _, _, err -> unverifiedErr = err },
        )
        assertFalse(BrowserAgentOpenHandler.apply(store, unverifiedFind, searchOwner = owner))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, unverifiedErr)

        // Private tab always refuses stop and find.
        val privateId = requireNotNull(store.openUrlInNewTab(url, isPrivate = true))
        assertFalse(open("alpha://browser/stop").first)
        store.onWebPageFinished(privateId, url, "Brian Eaton", false, false)
        assertFalse(open("alpha://browser/find?q=Eaton").first)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun agentOpenHistoryAndFindRefuseOtherOwnerNullOwnerMismatchedSessionAndSensitiveUrls() = runTest {
        val db = InMemoryBrowserPersistence()
        val ownerA = session(1L, "a")
        val ownerB = session(2L, "b")
        val sessions = MutableStateFlow<ResidentSession?>(ownerA)
        val store = createStore(db, sessions = sessions)
        val url = "https://en.wikipedia.org/wiki/Brian_Eaton"
        val tabId = store.uiState.value.activeTabId
        assertTrue(store.navigateActiveTab(url))
        store.onWebPageFinished(tabId, url, "Brian Eaton", true, true)
        store.onWebPageTextExtracted(tabId, url, "Public text")

        // Switch to a new owner B; owner A's tab must never be laundered via reload/back/forward/stop/find.
        sessions.value = ownerB
        store.ownerChanged()
        val sharing = BrowserPageSharing(backgroundScope, sessions, store.uiState, { true }, {}, {}).also { it.resume() }
        runCurrent()
        val beforeCmd = store.uiState.value.activeTab?.lastCommand
        fun runAs(
            uri: String,
            caller: ResidentSession? = ownerB,
            matches: (ResidentSession) -> Boolean = { it == ownerB },
        ): Pair<Boolean, String?> {
            var err: String? = null
            val verified = VerifiedAgentOpen(
                uri = uri, claimId = "sec-${uri.hashCode()}", ticket = 1, nonce = "nonce", payload = null,
                replySink = AgentOpenReplySink { _, _, _, e -> err = e },
            )
            return BrowserAgentOpenHandler.apply(store, verified, searchOwner = caller, ownerMatches = matches) to err
        }
        for (uri in listOf("alpha://browser/reload", "alpha://browser/back", "alpha://browser/forward", "alpha://browser/stop", "alpha://browser/find?q=Eaton")) {
            val (ok, err) = runAs(uri)
            assertFalse(uri, ok)
            assertEquals(uri, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, err)
        }
        val stillOwnerA = requireNotNull(store.uiState.value.activeTab)
        assertEquals(ownerA.ownerScope, stillOwnerA.ownerScope)
        assertEquals(beforeCmd, stillOwnerA.lastCommand)
        assertFalse(sharing.permits(stillOwnerA))
        sharing.pause()

        // Unassigned restored tab with null ownerScope also refuses reload/back/forward/stop/find without laundering.
        db.replaceTabs(listOf(db.loadTabs().first().copy(ownerScope = null)))
        val unassignedStore = createStore(db, sessions = sessions)
        val unassignedLoad = requireNotNull(unassignedStore.onWebPageStarted(tabId, url))
        assertTrue(unassignedStore.onWebPageFinished(unassignedLoad, url, "Brian Eaton", true, true, true))
        unassignedStore.onWebPageTextExtracted(tabId, url, "Unassigned text")
        for (uri in listOf("alpha://browser/reload", "alpha://browser/back", "alpha://browser/forward", "alpha://browser/find?q=Eaton")) {
            var err: String? = null
            val verified = VerifiedAgentOpen(
                uri = uri, claimId = "unassigned-${uri.hashCode()}", ticket = 2, nonce = "nonce", payload = null,
                replySink = AgentOpenReplySink { _, _, _, e -> err = e },
            )
            assertFalse(uri, BrowserAgentOpenHandler.apply(unassignedStore, verified, searchOwner = ownerB, ownerMatches = { it == ownerB }))
            assertEquals(uri, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, err)
        }
        assertNull(unassignedStore.uiState.value.activeTab?.ownerScope)

        // Mismatched session or null owner fails closed even on a tab owned by ownerB.
        assertTrue(store.navigateActiveTab(url))
        store.onWebPageFinished(tabId, url, "Brian Eaton", true, true)
        store.onWebPageTextExtracted(tabId, url, "Owner B text")
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, runAs("alpha://browser/reload", caller = null))
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, runAs("alpha://browser/reload", caller = ownerA, matches = { true }))
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, runAs("alpha://browser/find?q=Eaton", caller = ownerB, matches = { false }))

        // Sensitive URL refuses history ops while loading (pageTextSensitive == false) and find/history after commit.
        val signinUrl = "https://accounts.google.com/signin"
        assertTrue(BrowserUrlEngine.isSensitivePageUrl(signinUrl))
        assertTrue(store.navigateActiveTab(signinUrl))
        assertFalse(requireNotNull(store.uiState.value.activeTab).pageTextSensitive)
        assertEquals(false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, runAs("alpha://browser/stop"))
        store.onWebPageFinished(tabId, signinUrl, "Sign in", true, true)
        for (uri in listOf("alpha://browser/find?q=Sign", "alpha://browser/reload", "alpha://browser/back", "alpha://browser/forward")) {
            assertEquals(uri, false to AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, runAs(uri))
        }

        // Non-HTTPS URL refuses find with FAIL_NOT_READY.
        val insecureUrl = "http://example.org/article"
        assertTrue(store.navigateActiveTab(insecureUrl))
        store.onWebPageFinished(tabId, insecureUrl, "Article", false, false)
        assertEquals(false to AlphaAgentOpenContract.FAIL_NOT_READY, runAs("alpha://browser/find?q=Article"))
    }

    @Test
    fun evictedAndBlankTabSwitchConfirmationFallsBackToDisplayedStateWhileRetainedTabRequiresSelectionDraw() = runTest {
        val owner = session(1L, "a")
        val store = createStore(sessions = MutableStateFlow(owner))
        val firstId = store.uiState.value.activeTabId
        val secondId = requireNotNull(store.openUrlInNewTab("https://example.org/second"))
        store.onWebPageFinished(secondId, "https://example.org/second", "Second", false, false)
        val stateWithSecond = store.uiState.value

        // Retained tab uses awaitSelection and does NOT fall back to awaitDisplayed when selection draw fails.
        var displayedCalls = 0
        var selectionCalls = 0
        val retained = RetainedPage(Any(), requireNotNull(stateWithSecond.activeTab).navigationGeneration)
        assertTrue(
            awaitTabChangeConfirmation(
                result = "browser_tab_switch",
                beforeActiveTabId = firstId,
                expected = stateWithSecond,
                retainedPage = { retained },
                awaitSelection = { _, _, _ -> selectionCalls++; true },
                awaitDisplayed = { displayedCalls++; true },
            ),
        )
        assertEquals(1, selectionCalls)
        assertEquals(0, displayedCalls)

        assertFalse(
            awaitTabChangeConfirmation(
                result = "browser_tab_switch",
                beforeActiveTabId = firstId,
                expected = stateWithSecond,
                retainedPage = { retained },
                awaitSelection = { _, _, _ -> selectionCalls++; false },
                awaitDisplayed = { displayedCalls++; true },
            ),
        )
        assertEquals(2, selectionCalls)
        assertEquals(0, displayedCalls)

        // Evicted (>8) or blank tab with null retainedPage falls back to awaitDisplayed.
        assertTrue(
            awaitTabChangeConfirmation(
                result = "browser_tab_switch",
                beforeActiveTabId = firstId,
                expected = stateWithSecond,
                retainedPage = { null },
                awaitSelection = { _, _, _ -> error("should not awaitSelection when unretained") },
                awaitDisplayed = { displayedCalls++; it === stateWithSecond },
            ),
        )
        assertEquals(1, displayedCalls)

        assertFalse(
            awaitTabChangeConfirmation(
                result = "browser_tab_switch",
                beforeActiveTabId = firstId,
                expected = stateWithSecond,
                retainedPage = { null },
                awaitSelection = { _, _, _ -> error("should not awaitSelection when unretained") },
                awaitDisplayed = { displayedCalls++; false },
            ),
        )
        assertEquals(2, displayedCalls)
    }

    @Test
    fun searchFormScriptAcceptsCollapsedMobileSearchAndReturnsMissingFallback() {
        val script = BrowserPageExtractionCodec.SEARCH_FORM_SCRIPT
        assertTrue(script.contains("document.hidden"))
        assertTrue(script.contains("input[type=password]"))
        assertTrue(script.contains("let collapsed = null;"))
        assertTrue(script.contains("if (shown(field)) return candidate;"))
        assertTrue(script.contains("field.closest('form[role=search]')"))
        assertTrue(script.contains("return collapsed || {missing:true};"))
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sameOriginReplaceStateDuringSiteSearchCommitsAndPermitsTabSwitch() = runTest {
        val owner = session(1L, "a")
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val store = createStore(sessions = sessions)
        val sharing = BrowserPageSharing(
            scope = backgroundScope,
            sessions = sessions,
            pages = store.uiState,
            readChoice = { true },
            publish = {},
            clear = {},
        )
        sharing.resume()
        runCurrent()

        // 1. Site search (063) opens the site in a new tab and submits the site search URL.
        assertTrue(store.searchFromAgent("felines", "https://example.org/", owner))
        val wikiId = store.uiState.value.activeTabId
        val siteSeq = requireNotNull(store.uiState.value.activeTab?.lastCommand?.seq)
        val siteLoad = requireNotNull(store.onWebPageStarted(wikiId, "https://www.example.org/", siteSeq))
        assertTrue(store.onWebPageFinished(siteLoad, "https://www.example.org/", "Example", false, false, true))
        store.onWebPageTextExtracted(wikiId, "https://www.example.org/", "", false, false)

        var confirmRedirect: (() -> Unit)? = null
        store.completeSiteSearch(
            tabId = wikiId,
            seq = siteSeq,
            form = "https://www.example.org/search-redirect",
            field = "search",
            reviewRedirect = { _, _, _, run -> confirmRedirect = run },
        )
        // Same canonical apex/www site runs directly without reviewRedirect.
        assertNull(confirmRedirect)
        val searchSeq = requireNotNull(store.uiState.value.activeTab?.lastCommand?.seq)
        assertTrue(requireNotNull(store.uiState.value.activeTab).hasUnfinishedSearch)

        // 2. Redirect lands at /wiki/Felines, then history.replaceState rewrites visible URL to /wiki/Feline before onPageFinished.
        val startedUrl = "https://en.example.org/wiki/Felines"
        val replacedUrl = "https://en.example.org/wiki/Feline"
        val redirectLoad = requireNotNull(store.onWebPageStarted(wikiId, startedUrl, searchSeq))
        val finishedUrl = resolveFinishedPageUrl(
            callbackUrl = startedUrl,
            visibleUrl = replacedUrl,
            startedUrl = startedUrl,
            pendingMainUrl = startedUrl,
        )
        assertEquals(replacedUrl, finishedUrl)
        assertTrue(store.onWebPageFinished(redirectLoad, requireNotNull(finishedUrl), "Feline - Example", true, false, true))
        store.onWebPageTextExtracted(wikiId, replacedUrl, "", false, false)

        val wikiTab = requireNotNull(store.uiState.value.tabs.firstOrNull { it.id == wikiId })
        assertEquals(replacedUrl, wikiTab.url)
        assertFalse(wikiTab.isLoading)
        assertTrue(wikiTab.committed)
        assertTrue(wikiTab.isSecure)
        assertFalse(wikiTab.hasUnfinishedSearch)
        assertTrue(wikiTab.canAskAlpha)
        assertTrue(store.uiState.value.history.any { it.url == replacedUrl })

        // 3. Open a third tab (other site) and switch back to the example tab (067).
        val otherId = requireNotNull(store.openUrlInNewTab("https://search.test/"))
        val otherSeq = requireNotNull(store.uiState.value.activeTab?.lastCommand?.seq)
        val otherLoad = requireNotNull(store.onWebPageStarted(otherId, "https://search.test/", otherSeq))
        assertTrue(store.onWebPageFinished(otherLoad, "https://search.test/", "Search", false, false, true))
        store.onWebPageTextExtracted(otherId, "https://search.test/", "", false, false)

        val frames = BrowserScreenFrames().also { it.foregroundChanged(true) }
        val activeState = store.uiState.value
        val activeTab = requireNotNull(activeState.activeTab)
        val visit = requireNotNull(
            BrowserTabVisit.bind(
                ticket = "12345678-1234-1234-1234-1234567890ab",
                owner = owner,
                tab = activeTab.id,
                revision = activeTab.pageTextRevision.toString(),
                frame = frames.capture(activeState),
            ),
        )
        val permitted: (BrowserTab) -> Boolean = { tab ->
            if (tab.id == store.uiState.value.activeTabId) sharing.permitsSelection(tab)
            else sharing.permitsTabTarget(tab)
        }
        assertTrue(
            visit.change(
                store, frames.capture(store.uiState.value), owner,
                "12345678-1234-1234-1234-1234567890ab", "browser_tab_switch", "example", false, false, permitted,
            ),
        )
        assertTrue(
            visit.change(
                store, frames.capture(store.uiState.value), owner,
                "12345678-1234-1234-1234-1234567890ab", "browser_tab_switch", "example", false, true, permitted,
            ),
        )
        assertEquals(wikiId, store.uiState.value.activeTabId)
    }

    // spec/app/browser/address.md, "Another origin, or another document, is never taken as the same load"
    @Test
    fun sameOriginAndFinishedUrlResolutionRejectCrossOriginAndNewDocumentNavigations() {
        assertTrue(BrowserUrlEngine.sameOrigin("https://en.example.org/wiki/Felines", "https://en.example.org/wiki/Feline"))
        assertTrue(BrowserUrlEngine.sameOrigin("https://en.example.org/wiki/Felines", "https://EN.EXAMPLE.ORG:443/wiki/Feline#Top"))
        assertTrue(BrowserUrlEngine.sameOrigin("http://example.org/a", "http://example.org:80/b"))
        assertFalse(BrowserUrlEngine.sameOrigin("https://www.example.org/a", "https://en.example.org/a"))
        assertFalse(BrowserUrlEngine.sameOrigin("https://en.example.org/a", "http://en.example.org/a"))
        assertFalse(BrowserUrlEngine.sameOrigin("https://en.example.org/a", "https://en.example.org:8443/a"))
        assertFalse(BrowserUrlEngine.sameOrigin("https://user@en.example.org/a", "https://en.example.org/a"))
        assertFalse(BrowserUrlEngine.sameOrigin("javascript:alert(1)", "https://en.example.org/a"))

        val started = "https://en.example.org/wiki/Felines"
        val replaced = "https://en.example.org/wiki/Feline"
        assertEquals(started, resolveFinishedPageUrl(started, started, started, started))
        assertEquals(replaced, resolveFinishedPageUrl(started, replaced, started, started))
        assertEquals(replaced, resolveFinishedPageUrl(started, replaced, started, null))
        assertEquals(
            "https://en.example.org/wiki/Feline#Zoology",
            resolveFinishedPageUrl(
                callbackUrl = "https://en.example.org/wiki/Felines#Zoology",
                visibleUrl = "https://en.example.org/wiki/Feline#Zoology",
                startedUrl = "https://en.example.org/wiki/Felines#Zoology",
                pendingMainUrl = "https://en.example.org/wiki/Felines",
            ),
        )
        // Cross-origin, scheme/port change, new same-origin document, stale callback, and unsafe URLs are all rejected.
        assertNull(resolveFinishedPageUrl(started, "https://other.example.org/wiki/Feline", started, started))
        assertNull(resolveFinishedPageUrl(started, "http://en.example.org/wiki/Feline", started, started))
        assertNull(resolveFinishedPageUrl(started, "https://en.example.org:8443/wiki/Feline", started, started))
        assertNull(resolveFinishedPageUrl(started, "https://en.example.org/wiki/Other", started, "https://en.example.org/wiki/Other"))
        assertNull(resolveFinishedPageUrl(started, replaced, "https://en.example.org/wiki/Other", "https://en.example.org/wiki/Other"))
        assertNull(resolveFinishedPageUrl(started, "https://user:pw@en.example.org/wiki/Feline", started, started))
        assertNull(resolveFinishedPageUrl(started, "javascript:alert(1)", started, started))
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun replaceStateToSensitivePathDuringLoadWithholdsTabFromSharingAndSwitching() = runTest {
        val owner = session(1L, "a")
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val store = createStore(sessions = sessions)
        val sharing = BrowserPageSharing(
            scope = backgroundScope,
            sessions = sessions,
            pages = store.uiState,
            readChoice = { true },
            publish = {},
            clear = {},
        )
        sharing.resume()
        runCurrent()

        val tabId = requireNotNull(store.openUrlInNewTab("https://en.example.org/start"))
        val seq = requireNotNull(store.uiState.value.activeTab?.lastCommand?.seq)
        val load = requireNotNull(store.onWebPageStarted(tabId, "https://en.example.org/start", seq))
        val finished = requireNotNull(
            resolveFinishedPageUrl(
                callbackUrl = "https://en.example.org/start",
                visibleUrl = "https://en.example.org/login",
                startedUrl = "https://en.example.org/start",
                pendingMainUrl = "https://en.example.org/start",
            ),
        )
        assertTrue(store.onWebPageFinished(load, finished, "Sign in", false, false, true))
        val tab = requireNotNull(store.uiState.value.tabs.firstOrNull { it.id == tabId })
        assertEquals("https://en.example.org/login", tab.url)
        assertTrue(tab.committed)
        assertFalse(tab.isLoading)
        assertTrue(tab.pageTextSensitive)
        assertFalse(tab.canAskAlpha)
        assertFalse(sharing.permitsTabTarget(tab))
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun postCommitSameDocumentAddressReplacementKeepsLoadAndEnforcesMonotonicSensitivity() = runTest {
        val owner = session(1L, "a")
        val sessions = MutableStateFlow<ResidentSession?>(owner)
        val store = createStore(sessions = sessions)
        val sharing = BrowserPageSharing(
            scope = backgroundScope,
            sessions = sessions,
            pages = store.uiState,
            readChoice = { true },
            publish = {},
            clear = {},
        )
        sharing.resume()
        runCurrent()

        val tabId = requireNotNull(store.openUrlInNewTab("https://en.example.org/wiki/Felines"))
        val seq = requireNotNull(store.uiState.value.activeTab?.lastCommand?.seq)
        val load = requireNotNull(store.onWebPageStarted(tabId, "https://en.example.org/wiki/Felines", seq))
        assertTrue(store.onWebPageFinished(load, "https://en.example.org/wiki/Felines", "Felines", true, false, true))
        store.onWebPageTextExtracted(tabId, "https://en.example.org/wiki/Felines", "", false, false)

        val generationBefore = requireNotNull(store.uiState.value.activeTab).navigationGeneration
        val historyCountBefore = store.uiState.value.history.size

        // Same-origin same-document rewrite updates URL/omnibox, keeps load generation, clears page text, and adds no duplicate history visit.
        val resolved = resolveSameDocumentAddress(
            visibleUrl = "https://en.example.org/wiki/Feline",
            baseUrl = "https://en.example.org/wiki/Felines",
            startedUrl = "https://en.example.org/wiki/Felines",
            pendingMainUrl = null,
        )
        assertEquals("https://en.example.org/wiki/Feline", resolved)
        assertTrue(store.onWebAddressReplaced(load, requireNotNull(resolved), "Feline - Example", true, false))
        assertEquals(
            "https://en.example.org/wiki/Feline#Zoology",
            resolveSameDocumentAddress(
                visibleUrl = "https://en.example.org/wiki/Feline#Zoology",
                baseUrl = "https://en.example.org/wiki/Feline",
                startedUrl = "https://en.example.org/wiki/Felines",
                pendingMainUrl = "https://en.example.org/wiki/Feline#Zoology",
            ),
        )

        val afterReplace = requireNotNull(store.uiState.value.activeTab)
        assertEquals("https://en.example.org/wiki/Feline", afterReplace.url)
        assertEquals("https://en.example.org/wiki/Feline", store.uiState.value.omniboxText)
        assertEquals(generationBefore, afterReplace.navigationGeneration)
        assertEquals(historyCountBefore, store.uiState.value.history.size)
        assertTrue(afterReplace.committed)
        assertFalse(afterReplace.isLoading)
        assertEquals(0L, afterReplace.pageTextCapturedAtMs)
        assertFalse(afterReplace.pageTextSensitive)

        // Cross-origin and no-op replacements are rejected.
        assertFalse(store.onWebAddressReplaced(load, "https://other.example.org/wiki/Feline", "Other", true, false))
        assertFalse(store.onWebAddressReplaced(load, "https://en.example.org/wiki/Feline", "Same", true, false))
        assertNull(
            resolveSameDocumentAddress(
                visibleUrl = "https://en.example.org/wiki/Cat",
                baseUrl = "https://en.example.org/wiki/Feline",
                startedUrl = "https://en.example.org/wiki/Felines",
                pendingMainUrl = "https://en.example.org/wiki/Cat",
            ),
        )

        // Post-commit rewrite to sensitive path marks pageTextSensitive monotonically (never cleared by later same-document rewrite).
        assertTrue(store.onWebAddressReplaced(load, "https://en.example.org/checkout", "Checkout", true, false))
        val sensitiveTab = requireNotNull(store.uiState.value.activeTab)
        assertTrue(sensitiveTab.pageTextSensitive)
        assertFalse(sharing.permitsTabTarget(sensitiveTab))

        assertTrue(store.onWebAddressReplaced(load, "https://en.example.org/wiki/Feline", "Feline", true, false))
        val stillSensitive = requireNotNull(store.uiState.value.activeTab)
        assertTrue(stillSensitive.pageTextSensitive)
        assertFalse(sharing.permitsTabTarget(stillSensitive))
    }

    // spec/app/browser/address.md, "A page that replaces its own address at its own origin, without loading another document, is still the same load"
    @Test
    fun acceptedFragmentDoesNotBlockLaterAddressReplacements() {
        val store = createStore()
        val pending = PendingMainAddress()
        val start = "https://example.org/a"
        val tab = requireNotNull(store.openUrlInNewTab(start))
        val load = requireNotNull(store.onWebPageStarted(tab, start))
        assertTrue(store.onWebPageFinished(load, start, "A", false, false, true))
        val history = store.uiState.value.history

        fun replace(url: String) {
            val base = requireNotNull(store.uiState.value.activeTab).url
            val accepted = pending.commitReplacement(url, base, start) { address ->
                store.onWebAddressReplaced(load, address, "Article", true, false)
            }
            assertEquals(url, accepted)
            assertEquals(url, store.uiState.value.omniboxText)
        }
        replace("https://example.org/b")
        val section = "https://example.org/b#section"
        pending.set(section)
        replace(section)
        replace("https://example.org/c")
        replace("https://example.org/d")
        assertTrue(load.matches(requireNotNull(store.uiState.value.activeTab)))
        assertEquals(history, store.uiState.value.history)
    }

    // spec/app/browser/address.md, "Another origin, or another document, is never taken as the same load"
    @Test
    fun onlyTheAcceptedRequestIsClearedEvenWhenItsUrlIsReused() {
        val pending = PendingMainAddress()
        val start = "https://example.org/a"
        val base = "https://example.org/b"
        val next = "https://example.org/c"
        val later = "https://example.org/d"
        val section = "$base#section"
        pending.set(section)
        assertEquals(section, pending.commitReplacement(section, base, start) {
            pending.set(section)
            true
        })
        assertEquals(next, pending.commitReplacement(next, section, start) { true })
        assertNull(pending.commitReplacement(later, next, start) { true })

        pending.set(start)
        assertEquals(start, pending.commitFinish(start, start, start) {
            pending.set(next)
            true
        })
        assertNull(pending.commitReplacement(next, start, start) { true })
        assertNull(pending.commitReplacement(later, next, start) { false })
        assertNull(pending.commitReplacement(next, start, start) { true })
    }

    private fun BrowserStore.bookmarksIsEmpty(state: BrowserUiState): Boolean = state.bookmarks.isEmpty()
}
