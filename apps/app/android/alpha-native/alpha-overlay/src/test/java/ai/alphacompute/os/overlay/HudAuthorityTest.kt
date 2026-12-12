package ai.alphacompute.os.overlay

import ai.alphacompute.ipc.AlphaSuitePolicy
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol as Protocol
import ai.alphacompute.os.overlay.model.HudLifecycleState
import ai.alphacompute.os.overlay.model.HudSheetTab
import ai.alphacompute.os.overlay.model.PhoneUseHudReducer as Reducer
import ai.alphacompute.os.overlay.model.PhoneUseHudState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudAuthorityTest {
    private val pause = "0123456789abcdef0123456789abcdef"

    private fun snapshot(id: String = pause) = requireNotNull(
        Protocol.parseControlStateResponse(
            """{
                "lease":{"status":"LeaseActive","leaseId":3,"packageName":"org.example.browser","maxOps":6},
                "takeover":"TakeoverAuth","takeoverId":"$id","needsReconcile":false,
                "recentReceipts":[
                    {"opId":1,"leaseId":3,"snapshotId":2,"postSnapshotId":3,"outcome":"done"},
                    {"opId":2,"leaseId":2,"snapshotId":2,"postSnapshotId":3,"outcome":"done"},
                    {"opId":3,"leaseId":3,"outcome":"done"}
                ],
                "pending":{"opId":4,"leaseId":1}
            }""",
        ),
    )

    @Test
    fun ownerConfirmationIsLimitedToTheReviewedPauseAndMatchingLease() {
        val seen = snapshot()
        val paused = Protocol.applyControlSnapshot(PhoneUseHudState.idleState(), seen)
        assertTrue(paused.canTakeOver)
        assertFalse(paused.canResume)
        assertTrue(paused.steps.single().isReadbackVerified)
        val accepted = Reducer.ownerTakeOver(paused)
        assertFalse(accepted.canResume)
        val fresh = Protocol.applyControlSnapshot(accepted, seen)
        assertTrue(fresh.canResume)
        val changed = Protocol.applyControlSnapshot(fresh, snapshot("a".repeat(32)))
        assertFalse(changed.ownerInControl)
        assertFalse(changed.canResume)
        val replacement = Protocol.applyControlSnapshot(
            fresh, seen.copy(leaseId = 4, hasStepData = false, steps = emptyList()),
        )
        assertFalse(replacement.canResume)
        assertTrue(replacement.steps.isEmpty())
        val stopped = Protocol.applyControlSnapshot(fresh, seen.copy(killed = true))
        assertEquals(HudLifecycleState.STOPPED, stopped.lifecycle)
        assertFalse(stopped.ownerInControl)
        assertNull(stopped.takeoverId)
        assertFalse(stopped.canResume)
    }

    @Test
    fun resumeIsExactAcrossTheBinderBoundaryAndMalformedStateCannotEnableIt() {
        assertNull(Protocol.parseControlStateResponse("{}"))
        assertNull(Protocol.parseControlStateResponse("""{"lease":{"status":"LeaseActive"}}"""))
        val invalid = Protocol.applyControlSnapshot(PhoneUseHudState.idleState(), snapshot("abc"))
        assertFalse(invalid.canTakeOver)
        assertTrue(invalid.canStop)
        val frame = Protocol.buildControlResumeRequest("owner", pause)
        assertTrue(AlphaSuitePolicy.defaults().isAgentUnaryRequestAllowed(
            "ai.alphacompute.os.overlay", frame.method, frame.path, frame.inlineBody, false,
        ))
    }

    @Test
    fun digestIsScopedToTheSourcePackageAndClearedOnFoldOrTabChange() {
        val entries = requireNotNull(Protocol.parseNotificationsFeedResponse(
            """{"notifications":[
                {"id":"before","title":"News","body":"Old","packageName":"org.a","appName":"Reader","createdAt":1},
                {"id":"other","title":"News","body":"Separate","packageName":"org.b","appName":"Reader","createdAt":2},
                {"id":"latest","title":"News","body":"New","packageName":"org.a","appName":"Reader","createdAt":3}
            ]}""",
        ))
        assertEquals(listOf("latest", "other"), entries.map { it.id })
        assertEquals(listOf(2, 1), entries.map { it.messageCount })
        val visible = PhoneUseHudState.idleState(HudSheetTab.NOTIFICATION_DIGEST, true)
            .copy(digestEntries = entries, digestLoaded = true)
        assertTrue(visible.digestVisible)
        for (hidden in listOf(Reducer.toggleSheetExpanded(visible), Reducer.selectTab(visible, HudSheetTab.PHONE_USE))) {
            assertFalse(hidden.digestVisible)
            assertFalse(hidden.digestLoaded)
            assertTrue(hidden.digestEntries.isEmpty())
        }
    }
}
