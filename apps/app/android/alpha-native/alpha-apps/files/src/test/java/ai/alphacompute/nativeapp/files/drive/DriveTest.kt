package ai.alphacompute.nativeapp.files.drive

import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.children
import androidx.lifecycle.lifecycleScope
import java.security.MessageDigest
import java.time.Duration
import java.time.ZonedDateTime
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper

@OptIn(ExperimentalCoroutinesApi::class)
class DriveTest {
    private val google = "/api/v1/eliza/google"
    private val files = "$google/drive/files"
    private val account = DriveAccount("grant", "subject", "owner@example.test", true)
    private val other = DriveAccount("second", "other", "other@example.test", false)

    private fun grant(user: DriveAccount = account) = JSONObject()
        .put("connected", true).put("configured", true).put("side", "owner").put("provider", "google")
        .put("connectionId", user.grant)
        .put("identity", JSONObject().put("email", user.email).put("id", user.subject))
        .put("grantedCapabilities", JSONArray().apply {
            put("google.drive.read")
            if (user.writable) put("google.drive.write")
        })

    private fun entry(id: String = "file_1") = JSONObject()
        .put("id", id).put("mimeType", "text/plain").put("name", "notes.txt")
        .put("size", "5").put("version", "1").put("starred", false).put("trashed", false)
        .put("capabilities", JSONObject().put("canTrash", true).put("canRename", true).put("canDownload", true))

    private fun page(file: JSONObject = entry()) = JSONObject().put("files", JSONArray().put(file))

    internal inner class Cloud : DriveTransport {
        var roster = JSONArray().put(grant())
        var current = grant()
        var item = entry()
        var listing = page()
        var special: suspend (BrokerRequestFrame, JSONObject) -> Any? = { _, _ -> null }
        val sent = mutableListOf<BrokerRequestFrame>()
        val writes get() = sent.filter { it.method != "GET" }
        val api = DriveApi(this)

        override suspend fun send(frame: BrokerRequestFrame, query: String, byteLimit: Int): BrokerResponseFrame {
            sent += frame
            val params = JSONObject(query)
            val data = special(frame, params) ?: when (frame.path) {
                "$google/accounts" -> roster
                "$google/status" -> current
                files -> listing
                "$files/file_1" -> JSONObject().put("file", item)
                else -> error("Unexpected route")
            }
            return if (data is BrokerResponseFrame) data else BrokerResponseFrame(frame.callId, 200, data.toString())
        }
    }

    private fun TestScope.connect(cloud: Cloud, current: () -> Boolean = { true }): DriveStore {
        val store = DriveStore(backgroundScope, cloud.api, current, StandardTestDispatcher(testScheduler))
        store.connect()
        runCurrent()
        return store
    }

    @Test fun driveContextIsAlwaysSensitiveWithNoFileOrAccountInformation() {
        assertTrue(driveContext.sensitive)
        assertEquals("Drive", driveContext.view)
        assertEquals("/", driveContext.route)
        assertEquals("""{"source":"native","screen":"protected"}""", driveContext.toBoundedSnapshotJson())
    }

    @Test fun protectedDriveLeaseCannotDisplaceAnotherPaneOrResumeForARetiredOwner() {
        var ownerCurrent = true
        var published = 0
        var visible = false
        val reports = mutableListOf<Long>()
        val releases = mutableListOf<Boolean>()
        val lease = DriveContextLease(publish = {
            reports.add(it)
            published++
            visible = true
        }, clear = {
            releases.add(it)
            visible = false
        })
        lease.bind { ownerCurrent }
        assertFalse(visible)
        lease.setTopResumed(true, 7L)
        lease.setTopResumed(true, 8L)
        assertTrue(visible)
        assertEquals(1, published)
        lease.setTopResumed(false)
        assertFalse(visible)
        lease.renew()
        assertEquals(1, published)
        lease.setTopResumed(true, 9L)
        assertEquals(2, published)
        assertEquals(listOf(7L, 9L), reports)
        ownerCurrent = false
        lease.renew()
        assertFalse(visible)
        lease.setTopResumed(false)
        lease.setTopResumed(true, 10L)
        assertEquals(2, published)
        lease.bind(null)
        ownerCurrent = true
        lease.renew()
        assertFalse(visible)
        assertFalse(releases.last())
        lease.bind { ownerCurrent }
        assertEquals(listOf(7L, 9L, 10L), reports)
        lease.bind(null)
        assertFalse(releases.last())
        lease.setTopResumed(false)
        assertTrue(releases.last())
        assertFalse(visible)
    }

    @Test fun onlyTheExactPrivateDriveHandoffIsEligible() {
        val uri = "alpha://drive/"
        val payload = """{"view":"Drive"}"""
        val nonce = UUID.randomUUID().toString()
        assertTrue(validDriveOpen(uri, payload, nonce))
        for (bad in listOf("alpha://files/drive", uri + "delete", uri + "?id=x", uri + "#x", "alpha://user@drive/")) {
            assertFalse(validDriveOpen(bad, payload, nonce))
        }
        assertFalse(validDriveOpen(uri, """{"view":"Drive","id":"file_1"}""", nonce))
        assertFalse(validDriveOpen(uri, payload, ""))
        assertFalse(validDriveOpen(uri, payload, null))
    }

    // spec/app/drive/index.md, "Story: Browse my Google Drive"
    @Test fun requiresVerifiedGoogleAccountAndRealReadCapability() = runTest {
        val cloud = Cloud()
        cloud.roster.put(grant(other)).put(grant().put("connected", false))
            .put(grant().put("grantedCapabilities", JSONArray().put("google.drive.write")))
        assertEquals(DriveInventory(listOf(account, other), emptyList()), cloud.api.accounts())
        cloud.roster = JSONArray().put(grant()).put(grant())
        assertTrue(runCatching { cloud.api.accounts() }.isFailure)
        cloud.roster = JSONArray().put(grant().put("identity", JSONObject().put("email", account.email)))
        assertTrue(runCatching { cloud.api.accounts() }.isFailure)
        cloud.roster = JSONArray().put(grant().put("side", "agent"))
        assertTrue(runCatching { cloud.api.accounts() }.isFailure)
        cloud.current = grant(account.copy(subject = "changed"))
        assertTrue(runCatching { cloud.api.verify(account) }.exceptionOrNull() is DriveFailure)
    }

    @Test fun entryDistinguishesMissingCoreFromMissingReadAccessAndKeepsUnconfirmedChangesVisible() {
        assertEquals(DriveAccessPrompt("Connecting to Alpha…", true), driveAccessPrompt(null, true))
        assertEquals(DriveAccessPrompt("Sign in to Alpha", false), driveAccessPrompt(null, true, signInRequired = true))
        assertEquals("Connect Google", driveAccessPrompt(DriveState(), false, signInRequired = true)?.action)
        val noSession = requireNotNull(driveAccessPrompt(null, false))
        assertEquals("Account settings", noSession.action)
        assertFalse(noSession.loading)
        assertFalse(noSession.retryOnly)
        assertEquals("Try again", driveAccessPrompt(DriveState(recovery = DriveRecovery.RETRY), false)?.action)
        assertEquals(DriveAccessPrompt("Checking Drive access…", true), driveAccessPrompt(DriveState(busy = true), false))
        val failure = "Change unconfirmed. Refresh and check Drive before trying again."
        assertEquals(DriveAccessPrompt(failure, false), driveAccessPrompt(DriveState(message = failure), false))
        assertNull(driveAccessPrompt(DriveState(accounts = listOf(account, other)), false))
        assertNull(driveAccessPrompt(DriveState(account = other, busy = true), false))
    }

    @Test fun entryRequiresExplicitReadAccessAndRecoversWithAReadOnlyAccount() = runTest {
        val cloud = Cloud()
        cloud.roster = JSONArray()
            .put(grant().put("grantedCapabilities", JSONArray().put("google.drive.write")))
            .put(grant(other).put("configured", false))
        val store = connect(cloud)
        assertEquals(
            DriveAccessPrompt(account.email, false, "Allow Drive access"),
            driveAccessPrompt(store.state.value, false),
        )
        assertEquals(listOf("$google/accounts"), cloud.sent.map { it.path })
        cloud.roster = JSONArray().put(grant(other))
        cloud.current = grant(other)
        store.connect()
        assertTrue(requireNotNull(driveAccessPrompt(store.state.value, false)).loading)
        runCurrent()
        assertEquals(other, store.state.value.account)
        assertNull(driveAccessPrompt(store.state.value, false))
        assertFalse(store.state.value.canSelect)
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun incompleteMailIdentityCannotHideAValidDriveOrLabelItselfAsAuthorized() = runTest {
        val cloud = Cloud()
        val gmail = grant().put("grantedCapabilities", JSONArray().put("google.gmail.triage"))
        gmail.getJSONObject("identity").put("email", "")
        cloud.roster = JSONArray().put(gmail).put(grant(other))
        assertEquals(DriveInventory(listOf(other), emptyList()), cloud.api.accounts())
        cloud.roster = JSONArray().put(gmail)
        assertEquals(DriveInventory(emptyList(), listOf(null)), cloud.api.accounts())
        val store = connect(cloud)
        assertEquals(DriveAccessPrompt("Google account connected.", false, "Allow Drive access"),
            driveAccessPrompt(store.state.value, false))
        assertNull(store.state.value.account)
        assertTrue(store.state.value.accounts.isEmpty() && store.state.value.items.isEmpty())
        val second = grant(other).put("grantedCapabilities", JSONArray().put("google.gmail.triage"))
        cloud.roster.put(second)
        for ((firstEmail, secondEmail) in listOf("" to other.email, "" to "", other.email to other.email)) {
            gmail.getJSONObject("identity").put("email", firstEmail)
            second.getJSONObject("identity").put("email", secondEmail)
            advanceTimeBy(30_001)
            runCurrent()
            assertEquals(DriveAccessPrompt("Choose a linked Google account in Settings.", false, "Allow Drive access"),
                driveAccessPrompt(store.state.value, false))
            assertNull(store.state.value.account)
        }
        store.close()
        gmail.getJSONObject("identity").remove("email")
        cloud.roster = JSONArray().put(gmail)
        gmail.put("grantedCapabilities", JSONArray().put("google.drive.read"))
        assertTrue(runCatching { cloud.api.accounts() }.isFailure)
        assertTrue(cloud.sent.all { it.path == "$google/accounts" })
    }

    @Test fun gmailOnlyShowsTheLinkedAccountWithoutReadingFilesUntilDriveReturns() = runTest {
        val cloud = Cloud()
        val gmail = grant(other).put("grantedCapabilities", JSONArray().put("google.gmail.triage"))
        cloud.roster = JSONArray().put(gmail)
        val store = connect(cloud)
        val before = store.state.value
        assertEquals(DriveAccessPrompt(other.email, false, "Allow Drive access"), driveAccessPrompt(before, false))
        assertNull(before.account)
        assertTrue(before.accounts.isEmpty() && before.items.isEmpty())
        assertEquals(listOf("$google/accounts"), cloud.sent.map { it.path })
        cloud.roster = JSONArray().put(grant(other))
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(other, store.state.value.account)
        assertTrue(store.state.value.linkedEmails.isEmpty())
        assertFalse(store.state.value.canSelect)
        assertEquals(1, cloud.sent.count { it.path == files })
        assertTrue(cloud.writes.isEmpty())
        store.close()
        assertEquals(DriveState(), store.state.value)
    }

    @Test fun noGoogleAccountAndSeveralLinkedAccountsNeedDifferentActions() = runTest {
        val cloud = Cloud()
        cloud.roster = JSONArray()
        val store = connect(cloud)
        assertEquals("Connect Google", driveAccessPrompt(store.state.value, false)?.action)
        for (user in listOf(account, other)) {
            cloud.roster.put(grant(user).put("grantedCapabilities", JSONArray().put("google.gmail.triage")))
        }
        advanceTimeBy(30_001)
        runCurrent()
        val prompt = requireNotNull(driveAccessPrompt(store.state.value, false))
        assertEquals("Allow Drive access", prompt.action)
        assertFalse(prompt.text.contains('@'))
        assertTrue(cloud.sent.none { it.path == files })
        store.close()
    }

    @Test fun temporaryFailureClearsVisibleContentAndRetriesWithoutSignIn() = runTest {
        val cloud = Cloud()
        val store = connect(cloud)
        assertTrue(store.state.value.items.isNotEmpty())
        cloud.special = { frame, _ -> if (frame.path == "$google/accounts") throw DriveFailure(503) else null }
        advanceTimeBy(30_001)
        runCurrent()
        val offline = store.state.value
        assertTrue(offline.items.isEmpty() && offline.accounts.isEmpty() && offline.linkedEmails.isEmpty())
        assertEquals(DriveAccessPrompt("Couldn’t reach Drive.", false, "Try again", true), driveAccessPrompt(offline, false))
        cloud.special = { _, _ -> null }
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(account, store.state.value.account)
        assertEquals("file_1", store.state.value.items.single().id)
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun aTemporaryFirstPageFailureNeverAsksTheOwnerToLinkGoogleAgain() = runTest {
        val cloud = Cloud()
        cloud.special = { frame, _ -> if (frame.path == files) throw DriveFailure(503) else null }
        val store = connect(cloud)
        val prompt = requireNotNull(driveAccessPrompt(store.state.value, false))
        assertTrue(prompt.retryOnly)
        assertEquals("Try again", prompt.action)
        cloud.special = { _, _ -> null }
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals("file_1", store.state.value.items.single().id)
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun aReadGrantArrivingAfterResumeLoadsOnceAndKeepsTheOwnersNextView() = runTest {
        val cloud = Cloud()
        cloud.roster = JSONArray()
        val store = connect(cloud)
        assertEquals(DriveState(), store.state.value)
        cloud.roster.put(grant(other))
        cloud.current = grant(other)
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(other, store.state.value.account)
        assertFalse(store.state.value.canSelect)
        assertEquals("file_1", store.state.value.items.single().id)
        store.open(store.state.value, store.state.value.items.single())
        runCurrent()
        val details = store.state.value
        assertEquals("file_1", details.selected?.id)
        advanceTimeBy(30_001)
        runCurrent()
        assertTrue(store.state.value === details)
        cloud.special = { frame, _ ->
            if (frame.path == "$google/accounts") BrokerResponseFrame(frame.callId, 0, "", "mail-lease-upgrade-required") else null
        }
        advanceTimeBy(30_001)
        runCurrent()
        val refused = store.state.value
        assertNull(refused.account)
        assertNull(refused.selected)
        assertTrue(refused.items.isEmpty() && refused.accounts.isEmpty())
        val prompt = requireNotNull(driveAccessPrompt(refused, false))
        assertEquals(DriveRecovery.VERIFY_MAIL, refused.recovery)
        assertFalse(prompt.retryOnly)
        val readCount = cloud.sent.size
        advanceTimeBy(30_001)
        runCurrent()
        assertEquals(readCount, cloud.sent.size)
        assertEquals(1, cloud.sent.count { it.path == files })
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun temporaryAccountLookupFailureDoesNotStrandTheAccessPanel() = runTest {
        for (initial in listOf(true, false)) {
            val cloud = Cloud()
            cloud.roster = JSONArray()
            var attempts = 0
            val failedAttempt = if (initial) 1 else 2
            val api = DriveApi { frame, query, limit ->
                if (frame.path != "$google/accounts" || ++attempts != failedAttempt) cloud.send(frame, query, limit)
                else if (initial) BrokerResponseFrame(frame.callId, 0, "", "network")
                else BrokerResponseFrame(frame.callId, 503, "")
            }
            val store = DriveStore(backgroundScope, api, { true }, StandardTestDispatcher(testScheduler))
            store.connect()
            runCurrent()
            if (!initial) advanceTimeBy(30_001)
            runCurrent()
            assertTrue(store.state.value.message != null)
            assertTrue(store.state.value.accounts.isEmpty())
            assertTrue(cloud.sent.none { it.path == files })
            cloud.roster.put(grant(other))
            advanceTimeBy(30_001)
            runCurrent()
            assertEquals(failedAttempt + 1, attempts)
            assertEquals(other, store.state.value.account)
            assertEquals("file_1", store.state.value.items.single().id)
            assertFalse(store.state.value.canSelect)
            assertEquals(1, cloud.sent.count { it.path == files })
            assertTrue(cloud.writes.isEmpty())
            store.close()
        }
    }

    @Test fun anExplicitGrantRefusalStopsPollingEvenAfterATemporaryFailure() = runTest {
        val cloud = Cloud()
        var attempts = 0
        cloud.special = { frame, _ ->
            if (frame.path == "$google/accounts") throw DriveFailure(if (++attempts == 1) 503 else 403)
            null
        }
        val store = connect(cloud)
        advanceTimeBy(30_001)
        runCurrent()
        val refused = store.state.value
        cloud.special = { _, _ -> null }
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(2, cloud.sent.size)
        assertTrue(store.state.value === refused)
        assertTrue(refused.accounts.isEmpty())
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun lateDriveAccessRequiresAChoiceAndNeverLoadsForARetiredOwner() = runTest {
        for (retire in listOf(false, true)) {
            val cloud = Cloud()
            cloud.roster = JSONArray()
            var current = true
            val store = connect(cloud) { current }
            cloud.special = { frame, _ ->
                if (frame.path == "$google/accounts") {
                    current = !retire
                    JSONArray().put(grant(other)).apply { if (!retire) put(grant()) }
                } else null
            }
            advanceTimeBy(30_001)
            runCurrent()
            assertEquals(if (retire) emptyList() else listOf(other, account), store.state.value.accounts)
            assertNull(store.state.value.account)
            assertEquals(listOf("$google/accounts", "$google/accounts"), cloud.sent.map { it.path })
            store.close()
        }
    }

    @Test fun routesUseOwnerGrantAndSubjectWithoutRawQueries() = runTest {
        val cloud = Cloud()
        val phrase = "O'Brien & q=trashed"
        cloud.special = { call, query ->
            assertEquals(files, call.path)
            assertEquals("owner", query.getString("side"))
            assertEquals(account.grant, query.getString("grantId"))
            assertEquals(account.subject, query.getString("expectedAccountId"))
            assertEquals(phrase, query.getString("fullTextContains"))
            assertFalse(query.has("q"))
            assertFalse(query.has("orderBy"))
            assertNull(call.bodyJson)
            page()
        }
        assertEquals("file_1", cloud.api.list(account, DriveLocation(DriveSection.SEARCH, search = phrase), null).items.single().id)
        val shared = DriveEntry("shared", "Team", FOLDER, drive = "shared")
        val nested = DriveLocation(DriveSection.DRIVES, folders = listOf(shared))
        assertEquals("shared", nested.query(null)["parentId"])
        assertEquals("drive", nested.query(null)["corpora"])
        assertEquals("shared", nested.query(null)["driveId"])
        assertEquals("root", DriveLocation(DriveSection.FILES).query(null)["parentId"])
        assertEquals("true", DriveLocation(DriveSection.TRASH).query(null)["trashed"])
        assertEquals("true", DriveLocation(DriveSection.STARRED).query(null)["starred"])
        assertFalse(nested.query(null).containsKey("fullTextContains"))
    }

    // spec/app/drive/index.md, "Story: Browse my Google Drive"
    @Test fun refusesInvalidIdsMalformedListsAndRepeatedPages() = runTest {
        val cloud = Cloud()
        for (bad in listOf(page(entry("../x")), page(entry("a?b")), page(entry().put("trashed", "false")),
            page().put("nextPageToken", "same"), page().put("nextPageToken", "x".repeat(4097)))) {
            cloud.listing = bad
            assertTrue(runCatching { cloud.api.list(account, DriveLocation(), "same") }.isFailure)
        }
        cloud.listing = page().put("nextPageToken", "a").put("incompleteSearch", true)
        val store = connect(cloud)
        assertTrue(store.state.value.incomplete)
        cloud.listing = page(entry("second")).put("nextPageToken", "b")
        store.more(store.state.value)
        runCurrent()
        assertEquals(2, store.state.value.items.size)
        cloud.listing = page(entry("third")).put("nextPageToken", "a")
        store.more(store.state.value)
        runCurrent()
        assertEquals(2, store.state.value.items.size)
        assertTrue(store.state.value.incomplete)
        assertTrue(store.state.value.message != null)
        store.close()
    }

    @Test fun ownerSwitchAndLateNonCancellableReadCannotRestoreEarlierAccount() = runTest {
        val cloud = Cloud()
        cloud.roster.put(grant(other))
        val gate = CompletableDeferred<Unit>()
        cloud.special = { frame, query ->
            when {
                frame.path.endsWith("/status") -> if (query.getString("grantId") == other.grant) grant(other) else grant()
                frame.path != files -> null
                query.getString("grantId") == other.grant -> page(entry("second"))
                else -> {
                    withContext(NonCancellable) { gate.await() }
                    page(entry("old"))
                }
            }
        }
        val store = connect(cloud)
        assertNull(store.state.value.account)
        store.choose(store.state.value, account)
        runCurrent()
        val stale = store.state.value
        store.choose(stale, other)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(other, store.state.value.account)
        assertEquals("second", store.state.value.items.single().id)
        store.choose(stale, account)
        assertEquals(other, store.state.value.account)
        store.close()
        assertEquals(DriveState(), store.state.value)
    }

    // spec/app/drive/index.md, "Shared Google account or connectivity changes update readiness, flag narrowed write consent, refresh on recovery, and cut off disallowed work"
    @Test fun relinkingTheSameGoogleIdentityRetiresRowsAndNeverReleasesEarlierTrash() = runTest {
        val original = grant().put("linkedAt", "2026-01-01T00:00:00.000Z")
        val relinked = grant().put("linkedAt", "2026-01-01T00:00:00.001Z")
        for (pendingTrash in listOf(true, false)) {
            val cloud = Cloud()
            cloud.roster = JSONArray().put(original)
            cloud.current = original
            val store = connect(cloud)
            store.open(store.state.value, store.state.value.items.single())
            runCurrent()
            store.review(store.state.value, DriveAction.TRASH)
            val shown = store.state.value
            assertTrue(shown.review != null)
            if (pendingTrash) store.confirm(shown, "")
            cloud.current = relinked
            cloud.roster = JSONArray().put(relinked)
            advanceTimeBy(if (pendingTrash) 5_001L else 30_001L)
            store.confirm(shown, "")
            runCurrent()
            assertTrue(store.state.value.accounts.isEmpty())
            assertNull(store.state.value.account)
            assertTrue(store.state.value.items.isEmpty())
            assertNull(store.state.value.review)
            assertTrue(cloud.writes.isEmpty())
            store.close()
        }
    }

    @Test fun navigatingCannotReplaceAnUnfinishedGoogleAccountCheck() = runTest {
        val cloud = Cloud()
        cloud.roster.put(grant(other))
        val gate = CompletableDeferred<Unit>()
        cloud.special = { frame, _ ->
            if (frame.path == "$google/status") {
                gate.await()
                grant().put("linkedAt", "malformed")
            } else null
        }
        val store = connect(cloud)
        store.choose(store.state.value, account)
        runCurrent()
        val checking = store.state.value
        assertTrue(checking.busy)
        assertNull(checking.account)
        store.navigate(checking, DriveLocation(DriveSection.FILES))
        gate.complete(Unit)
        runCurrent()
        assertFalse(store.state.value.busy)
        assertNull(store.state.value.account)
        assertTrue(store.state.value.accounts.isEmpty())
        assertTrue(cloud.sent.none { it.path == files })
        store.close()
    }

    @Test fun identicalRefreshStillDeliversTheLiveActionSnapshotToASlowCollector() = runTest {
        val store = connect(Cloud())
        val gate = CompletableDeferred<Unit>()
        val rendered = mutableListOf<DriveState>()
        backgroundScope.launch {
            store.state.collect {
                rendered.add(it)
                if (rendered.size == 1) gate.await()
            }
        }
        runCurrent()
        val old = rendered.single()
        store.navigate(old, old.location)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(rendered.last() === store.state.value)
        store.select(old, old.items.single())
        assertTrue(store.state.value.selection.isEmpty())
        val current = rendered.last()
        store.select(current, current.items.single())
        assertEquals(setOf("file_1"), store.state.value.selection)
        store.close()
        assertFalse(store.active())
    }

    @Test fun revocationOrNarrowingClearsVisibleFilesAndDisarmsAnOpenReview() = runTest {
        val cloud = Cloud()
        val store = connect(cloud)
        store.open(store.state.value, store.state.value.items.single())
        runCurrent()
        store.review(store.state.value, DriveAction.RENAME)
        val stale = store.state.value
        assertTrue(stale.review != null)
        cloud.roster = JSONArray().put(grant(account.copy(writable = false)))
        advanceTimeBy(30_001)
        store.confirm(stale, "later")
        runCurrent()
        assertNull(store.state.value.account)
        assertTrue(store.state.value.items.isEmpty())
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun trashWaitsForUndoAndNeedsFreshOwnerAndExplicitReview() = runTest {
        val cloud = Cloud()
        var current = true
        val store = connect(cloud) { current }
        store.open(store.state.value, store.state.value.items.single())
        runCurrent()
        store.review(store.state.value, DriveAction.TRASH)
        val review = store.state.value
        store.confirm(review, "")
        advanceTimeBy(4_999)
        assertTrue(store.state.value.undo)
        assertTrue(cloud.writes.isEmpty())
        store.back(store.state.value)
        store.confirm(review, "")
        advanceTimeBy(10)
        assertTrue(cloud.writes.isEmpty())
        store.review(store.state.value, DriveAction.TRASH)
        store.confirm(store.state.value, "")
        current = false
        advanceTimeBy(5_001)
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun confirmedTrashCommitsOnceAndOnlyWithAnExactReceipt() = runTest {
        val cloud = Cloud()
        val store = connect(cloud)
        store.open(store.state.value, store.state.value.items.single())
        runCurrent()
        store.review(store.state.value, DriveAction.TRASH)
        val review = store.state.value
        store.confirm(review, "")
        store.confirm(review, "")
        cloud.special = { frame, _ ->
            if (frame.method == "PATCH") {
                assertEquals("$files/file_1", frame.path)
                val body = JSONObject(requireNotNull(frame.bodyJson))
                assertEquals(4, body.length())
                assertEquals(account.subject, body.getString("expectedAccountId"))
                assertEquals(account.grant, body.getString("grantId"))
                assertTrue(body.getBoolean("trashed"))
                JSONObject().put("file", entry().put("trashed", true))
            } else null
        }
        advanceTimeBy(5_001)
        assertEquals(1, cloud.writes.size)
        assertTrue(store.state.value.message.orEmpty().contains("saved"))
        store.close()
    }

    @Test fun staleMetadataReadOnlyGrantOrInvalidNameNeverIssuesAWrite() = runTest {
        val cloud = Cloud()
        val target = cloud.api.list(account, DriveLocation(), null).items.single()
        for (review in listOf(
            DriveReview(DriveAction.RENAME, account, target, "bad\nname"),
            DriveReview(DriveAction.RENAME, account, target, target.name),
            DriveReview(DriveAction.RENAME, other, target, "different"),
            DriveReview(DriveAction.CREATE, account, target, "folder"),
            DriveReview(DriveAction.RESTORE, account, target),
        )) assertTrue(runCatching { cloud.api.commit(review) }.isFailure)
        cloud.item = entry().put("version", "2")
        val edit = DriveReview(DriveAction.RENAME, account, target, "renamed")
        assertTrue(runCatching { cloud.api.commit(edit) }.isFailure)
        assertTrue(cloud.writes.isEmpty())
    }

    @Test fun ambiguousWriteClearsStaleResultsAndCannotRetryImplicitly() = runTest {
        val cloud = Cloud()
        val store = connect(cloud)
        store.open(store.state.value, store.state.value.items.single())
        runCurrent()
        store.review(store.state.value, DriveAction.STAR)
        val snapshot = store.state.value
        store.confirm(snapshot, "")
        runCurrent()
        assertTrue(store.state.value.message.orEmpty().contains("unconfirmed"))
        assertNull(store.state.value.account)
        store.confirm(snapshot, "")
        runCurrent()
        assertEquals(1, cloud.writes.size)
        store.close()
    }

    @Test fun newFolderRequiresActualRootPermissionAndMatchingParent() = runTest {
        val cloud = Cloud()
        val root = entry("actual_root").put("name", "My Drive").put("mimeType", FOLDER)
            .put("capabilities", JSONObject().put("canAddChildren", true))
        var parent = "wrong"
        cloud.special = { frame, _ ->
            when (frame.path) {
                "$files/root", "$files/actual_root" -> JSONObject().put("file", root)
                files -> {
                    assertEquals("POST", frame.method)
                    assertEquals("actual_root", JSONObject(requireNotNull(frame.bodyJson)).getJSONArray("parents").getString(0))
                    JSONObject().put("file", entry("new").put("name", "Folder").put("mimeType", FOLDER)
                        .put("parents", JSONArray().put(parent)))
                }
                else -> null
            }
        }
        val review = DriveReview(DriveAction.CREATE, account, cloud.api.destination(account, null), "Folder")
        assertTrue(runCatching { cloud.api.commit(review) }.isFailure)
        parent = "actual_root"
        assertEquals("new", cloud.api.commit(review).id)
        root.put("name", "Drive").put("driveId", "actual_root")
        val drive = DriveEntry("actual_root", "Marketing", FOLDER, drive = "actual_root")
        assertEquals("new", cloud.api.commit(DriveReview(DriveAction.CREATE, account, cloud.api.destination(account, drive), "Folder")).id)
        assertTrue(runCatching { cloud.api.destination(account, drive.copy(drive = "other")) }.isFailure)
    }

    // spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely"
    @Test fun fileDetailsUseHumanReadableTypesAndDatesWithoutGuessingFromNames() {
        val file = DriveEntry("id1", "cover.pdf", "text/plain", modified = "2026-12-12T20:15:00Z")
        assertEquals("Plain text", file.fileType())
        assertEquals("Google Docs", file.copy(mime = "application/vnd.google-apps.document").fileType())
        assertEquals("Folder", file.copy(mime = "application/vnd.google-apps.folder").fileType())
        assertEquals("File", file.copy(mime = "application/octet-stream").fileType())
        assertEquals(ai.alphacompute.nativeapp.files.FilesOrganizer.formatDateTime(1797106500000L), file.modifiedLabel())
        assertNull(file.copy(modified = "yesterday").modifiedLabel())
        assertNull(file.copy(modified = null).modifiedLabel())
    }

    @Test fun previewsCheckFileIdentityDigestAndEveryRangeBound() = runTest {
        val cloud = Cloud()
        val target = cloud.api.list(account, DriveLocation(), null).items.single()
        val bytes = "hello".toByteArray()
        val binary = JSONObject().put("fileId", target.id).put("mimeType", target.mime)
            .put("size", 5).put("totalBytes", 5).put("rangeStart", 0).put("rangeEnd", 4).put("partial", false)
            .put("dataBase64", Base64.getEncoder().encodeToString(bytes))
            .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        var response = binary
        cloud.special = { _, _ -> response }
        assertEquals("hello", cloud.api.preview(account, target).bytes.decodeToString())
        for ((key, invalid) in listOf("fileId" to "other", "sha256" to "wrong", "size" to 3,
            "totalBytes" to 9, "rangeStart" to 1, "rangeEnd" to 5, "partial" to true, "mimeType" to "image/png")) {
            response = JSONObject(binary.toString()).put(key, invalid)
            assertTrue(runCatching { cloud.api.preview(account, target) }.isFailure)
        }
        assertNull(target.copy(size = 3L shl 20).format())
        assertNull(target.copy(capabilities = emptySet()).format())
        assertNull(target.copy(mime = "application/octet-stream").format())
        val document = target.copy(mime = "application/vnd.google-apps.document")
        response = JSONObject(binary.toString()).put("mimeType", "application/pdf").put("sourceMimeType", document.mime)
        assertEquals(DrivePreviewKind.PDF, cloud.api.preview(account, document).kind)
    }

    // spec/app/drive/index.md, "Only the newest listing ticket's answer updates the view"
    @Test fun unchangedRefreshRebindsVisibleActionsAndRejectsRetiredOnes() = runTest {
        val cloud = Cloud()
        val store = connect(cloud)
        val before = store.state.value
        store.navigate(before, before.location)
        runCurrent()
        val shown = store.state.value
        assertEquals(before.items, shown.items)
        assertFalse(before == shown)
        val search = DriveLocation(DriveSection.SEARCH, search = "notes")
        store.navigate(before, search)
        assertTrue(store.state.value === shown)
        store.navigate(shown, search)
        runCurrent()
        assertEquals(search, store.state.value.location)
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    // spec/app/drive/index.md, "Only the newest listing ticket's answer updates the view"
    @Test fun replacingAnIdenticalPendingNavigationPublishesOnlyTheLatestPage() = runTest {
        val cloud = Cloud()
        val store = connect(cloud)
        val destination = DriveLocation(DriveSection.STARRED)
        store.navigate(store.state.value, destination)
        store.navigate(store.state.value, destination)
        runCurrent()
        assertFalse(store.state.value.busy)
        assertEquals("file_1", store.state.value.items.single().id)
        store.close()
    }

    @Test fun binderReauthenticationWithoutHttpStatusImmediatelyClearsPrivateRows() = runTest {
        for (code in listOf("sign-in-required", "mail-lease-upgrade-required", "reauth-required", "cancelled", null)) {
            val cloud = Cloud()
            val guarded = DriveApi { frame, query, limit ->
                if (frame.path != "$files/file_1") cloud.send(frame, query, limit)
                else if (code == null) BrokerResponseFrame(frame.callId, 403, "")
                else BrokerResponseFrame(frame.callId, 0, "", code)
            }
            val store = DriveStore(backgroundScope, guarded, { true }, StandardTestDispatcher(testScheduler))
            store.connect()
            runCurrent()
            store.open(store.state.value, store.state.value.items.single())
            runCurrent()
            assertNull(store.state.value.account)
            assertTrue(store.state.value.items.isEmpty())
            assertTrue(store.state.value.accounts.isEmpty())
            val revoked = store.state.value
            val prompt = requireNotNull(driveAccessPrompt(revoked, false))
            assertEquals(if (code == "mail-lease-upgrade-required") DriveRecovery.VERIFY_MAIL else DriveRecovery.ACCOUNT, revoked.recovery)
            assertFalse(prompt.retryOnly)
            assertTrue(cloud.writes.isEmpty())
            advanceTimeBy(30_001)
            runCurrent()
            assertTrue(store.state.value === revoked)
            store.close()
        }
    }

    @Test fun losingOneGrantWhileThePickerIsOpenClearsOldAddresses() = runTest {
        val cloud = Cloud()
        cloud.roster.put(grant(other))
        val store = connect(cloud)
        val picker = store.state.value
        assertEquals(2, picker.accounts.size)
        cloud.roster = JSONArray().put(grant())
        advanceTimeBy(30_001)
        assertTrue(store.state.value.accounts.isEmpty())
        store.choose(picker, other)
        runCurrent()
        assertNull(store.state.value.account)
        store.close()
    }

    @Test fun searchUsesStableEncodedFieldsAndLocalMediaMatchingWithoutWildcardQueries() = runTest {
        val now = ZonedDateTime.parse("2026-12-11T11:15:00-05:00[America/New_York]")
        val filters = DriveFilters(DriveType.PDF, "owner@example.test", DrivePeriod.LAST_YEAR)
        val location = DriveLocation(DriveSection.SEARCH, filters = filters, startedAt = now)
        val query = location.query(null)
        assertEquals("application/pdf", query["mimeType"])
        assertEquals(filters.owner, query["ownerEmail"])
        assertEquals("2025-01-01T04:59:59.999Z", query["modifiedAfter"])
        assertEquals("2026-01-01T05:00:00Z", query["modifiedBefore"])
        assertEquals(query, location.query("page") - "pageToken")
        assertFalse(query.containsKey("fullTextContains"))
        assertFalse(filters.copy(owner = "not an email").valid)
        val cloud = Cloud()
        cloud.special = { _, sent ->
            assertFalse(sent.has("mimeType"))
            assertEquals("true", sent.getString("excludeFolders"))
            JSONObject().put("files", JSONArray().put(entry()).put(entry("photo").put("mimeType", "image/png")))
                .put("nextPageToken", "two")
        }
        val results = cloud.api.list(account, location.copy(filters = filters.copy(type = DriveType.IMAGE)), null)
        assertEquals("photo", results.items.single().id)
        assertEquals("two", results.next)
    }

    @Test fun batchMetadataChangeForAnySelectionRefusesWholeReviewBeforeWrite() = runTest {
        val cloud = Cloud()
        cloud.listing = JSONObject().put("files", JSONArray().put(entry()).put(entry("second")))
        cloud.special = { call, _ ->
            if (call.path == "$files/second") JSONObject().put("file", entry("second").put("name", "renamed")) else null
        }
        val store = connect(cloud)
        store.state.value.items.forEach { store.select(store.state.value, it) }
        store.reviewSelection(store.state.value, DriveAction.STAR)
        runCurrent()
        assertNull(store.state.value.review)
        assertTrue(store.state.value.message.orEmpty().contains("changed"))
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }

    @Test fun batchStopsOnAmbiguityAndCountsOnlyConfirmedChanges() = runTest {
        val cloud = Cloud()
        val rows = JSONArray().put(entry()).put(entry("second")).put(entry("third"))
        cloud.listing = JSONObject().put("files", rows)
        cloud.special = { call, _ ->
            if (call.path.startsWith("$files/")) {
                val id = call.path.substringAfterLast('/')
                val changed = call.method == "PATCH" && id == "file_1"
                JSONObject().put("file", entry(id).put("starred", changed))
            } else null
        }
        val store = connect(cloud)
        store.state.value.items.forEach { store.select(store.state.value, it) }
        store.reviewSelection(store.state.value, DriveAction.STAR)
        runCurrent()
        val review = store.state.value
        assertEquals(3, review.review?.targets?.size)
        assertTrue(cloud.writes.isEmpty())
        store.confirm(review, "")
        runCurrent()
        assertEquals(2, cloud.writes.size)
        assertTrue(store.state.value.message.orEmpty().startsWith("1 of 3"))
        assertTrue(store.state.value.items.isEmpty())
        store.close()
    }

    @Test fun batchSelectionIsBoundedAndTrashUndoCancelsEveryItem() = runTest {
        val cloud = Cloud()
        val rows = JSONArray()
        repeat(MAX_SELECTION + 1) { rows.put(entry("item_$it")) }
        cloud.listing = JSONObject().put("files", rows)
        cloud.special = { call, _ ->
            if (call.path.startsWith("$files/")) {
                JSONObject().put("file", entry(call.path.substringAfterLast('/')))
            } else null
        }
        val store = connect(cloud)
        store.state.value.items.forEach { store.select(store.state.value, it) }
        assertEquals(MAX_SELECTION, store.state.value.selection.size)
        store.reviewSelection(store.state.value, DriveAction.TRASH)
        runCurrent()
        val review = store.state.value
        assertEquals(MAX_SELECTION, review.review?.targets?.size)
        store.confirm(review, "")
        advanceTimeBy(4_999)
        store.back(store.state.value)
        advanceTimeBy(10)
        assertEquals(MAX_SELECTION, store.state.value.selection.size)
        assertTrue(cloud.writes.isEmpty())
        store.close()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class DriveSearchFieldTest {
    private fun View.composeRoot(): ViewRootForTest? = this as? ViewRootForTest
        ?: (this as? ViewGroup)?.children?.firstNotNullOfOrNull { it.composeRoot() }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    // spec/app/drive/index.md, "Search supports a query plus the three official filters (Type, People, Modified) and debounces reads through a typing pause"
    @Test
    fun aSearchSentInATypingPauseKeepsWhatWasTyped() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val store = DriveStore(controller.get().lifecycleScope, DriveTest().Cloud().api, { true }, Dispatchers.Main)
            store.connect()
            controller.get().setContent { DriveScreen(store, false, {}, {}, false) }
            fun <T : Any> await(read: () -> T?): T {
                repeat(400) {
                    Snapshot.sendApplyNotifications()
                    ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                    read()?.let { return it }
                    Thread.sleep(10)
                }
                error("Drive did not settle")
            }
            fun field() = await {
                controller.get().window.decorView.composeRoot()?.also { it.measureAndLayoutForTest() }
                    ?.semanticsOwner?.rootSemanticsNode?.walk()?.firstOrNull { SemanticsActions.SetText in it.config }?.config
            }
            fun type(text: String) {
                val typed = field()[SemanticsProperties.EditableText].text + text
                assertTrue(field()[SemanticsActions.SetText].action!!.invoke(AnnotatedString(typed)))
            }
            fun searched(text: String) = await { store.state.value.takeIf { it.location.search == text && !it.busy } }
            type("annual ")
            searched("annual")
            type("report")
            searched("annual report")
            store.navigate(store.state.value, DriveLocation(DriveSection.STARRED))
            await { Unit.takeIf { field()[SemanticsProperties.EditableText].text.isEmpty() } }
            store.close()
        }
    }
}
