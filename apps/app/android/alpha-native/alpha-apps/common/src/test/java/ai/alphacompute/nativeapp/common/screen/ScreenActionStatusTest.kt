package ai.alphacompute.nativeapp.common.screen

import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenActionStatusTest {
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun rowsMustClearTheWholeDockTheKeyboardAndTheListViewport() {
        val list = Rect(10f, 40f, 350f, 960f)
        val card = Rect(10f, 800f, 350f, 873f)
        val gesture = rowViewportBottomPx(height = 1000, nav = 0, keyboardBottom = 1000, density = 1f)
        val buttons = rowViewportBottomPx(height = 1000, nav = 48, keyboardBottom = 1000, density = 1f)
        assertEquals(896f, gesture, 0f)
        assertEquals(872f, buttons, 0f)
        assertTrue(list.containsScreenRow(card, gesture))
        assertFalse(list.containsScreenRow(card, buttons))
        assertTrue(list.containsScreenRow(card.copy(bottom = 872f), buttons))
        assertFalse(list.containsScreenRow(card.copy(left = 9f), gesture))
        assertFalse(list.copy(bottom = 872f).containsScreenRow(card, gesture))
        assertFalse(list.containsScreenRow(card, rowViewportBottomPx(1000, 48, 800, 1f)))
        assertEquals(868f, rowViewportBottomPx(1000, 0, 1000, 1.25f), 0f)
        assertEquals(150, dockInsetPx(0, 1f, ScreenDock.STOWED_ABOVE_BAR))
        assertEquals(188, dockInsetPx(0, 1.25f, ScreenDock.STOWED_ABOVE_BAR))
        val city = Rect(28f, 1760f, 1052f, 2020f)
        val picker = Rect(0f, 1200f, 1080f, 2400f)
        val dockTop = rowViewportBottomPx(2400, 63, 2400, 2.625f, ScreenDock.WIDE_ABOVE_BAR)
        assertFalse(picker.containsScreenRow(city, dockTop))
        val visible = city.translate(0f, -100f)
        assertTrue(picker.containsScreenRow(visible, dockTop))
        assertFalse(picker.containsScreenRow(visible, rowViewportBottomPx(2400, 63, 1600, 2.625f, ScreenDock.WIDE_ABOVE_BAR)))
        val contact = Rect(28f, 948f, 512f, 1026f)
        val editor = Rect(0f, 225f, 540f, 1167f)
        val pillTop = 1200f - dockInsetPx(33, 1.375f, ScreenDock.STOWED_ABOVE_BAR)
        assertEquals(993f, pillTop, 0f)
        assertFalse(editor.containsScreenRow(contact, pillTop))
        assertTrue(editor.containsScreenRow(contact.translate(0f, -40f), pillTop))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun sameCallerReturningBeforeConfirmationCannotConfirmThePreviousVisit() = runTest {
        val screen = TopResumedContext()
        val caller = Any()
        val frame = Any()
        screen.setTopResumed(true)
        suspend fun press(leave: Boolean): String {
            val actions = ScreenActions<Any, Any> {
                ScreenSurface("notes", "list", listOf(ScreenControl.Button("Open") {
                    if (leave) screen.setTopResumed(false)
                    delay(1)
                    screen.setTopResumed(true)
                    true
                }))
            }
            val handle = requireNotNull(actions.offer(caller, frame)).targets.single().id
            return resolveDirectActionStatus(
                canExecute = true,
                stillAuthorized = screen.authorizationForVisit { true },
                execute = { actions.perform(caller, frame, handle, ScreenInput.Press) },
            )
        }
        assertEquals("applied", press(leave = false))
        assertEquals("unconfirmed", press(leave = true))
        assertEquals("applied", press(leave = false))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun securingOrCoveringTheSameFrameRetiresControlsAndInFlightConfirmations() = runTest {
        val caller = Any()
        val frame = Any()
        var presses = 0
        val actions = ScreenActions<Any, Any> {
            ScreenSurface("notes", "list", listOf(ScreenControl.Button("Open") {
                presses++
                true
            }))
        }
        var secure = false
        val screen = TopResumedContext({ secure }) { actions.invalidate() }
        screen.setTopResumed(true)
        val offered = requireNotNull(actions.offer(caller, frame)).targets.single().id
        val canConfirm = screen.authorizationForVisit { true }
        screen.windowChanged()
        assertTrue(canConfirm())
        secure = true
        screen.windowChanged()
        assertFalse(screen.authorizationForVisit { true }.invoke())
        secure = false
        screen.windowChanged()
        assertFalse(canConfirm())
        assertEquals(false, actions.perform(caller, frame, offered, ScreenInput.Press))
        assertEquals(0, presses)
        val fresh = requireNotNull(actions.offer(caller, frame)).targets.single().id
        assertTrue(screen.authorizationForVisit { true }.invoke())
        assertEquals(true, actions.perform(caller, frame, fresh, ScreenInput.Press))
        assertEquals(1, presses)

        val foreground = requireNotNull(screen.visit).foreground
        val beforeReview = requireNotNull(actions.offer(caller, frame)).targets.single().id
        val pending = screen.authorizationForVisit { true }
        val dismissFirst = screen.withhold()
        val dismissSecond = screen.withhold()
        assertFalse(screen.actionsAllowed)
        dismissFirst()
        dismissFirst()
        assertFalse(screen.authorizationForVisit { true }.invoke())
        dismissSecond()
        assertTrue(screen.actionsAllowed)
        assertTrue(foreground === screen.visit?.foreground)
        assertFalse(pending())
        assertEquals(false, actions.perform(caller, frame, beforeReview, ScreenInput.Press))
        assertEquals(1, presses)
        val afterReview = requireNotNull(actions.offer(caller, frame)).targets.single().id
        assertEquals(true, actions.perform(caller, frame, afterReview, ScreenInput.Press))
        assertEquals(2, presses)

        val dismiss = screen.withhold()
        screen.setTopResumed(false)
        screen.setTopResumed(true)
        assertFalse(screen.actionsAllowed)
        secure = true
        screen.windowChanged()
        dismiss()
        assertFalse(screen.actionsAllowed)
        secure = false
        screen.windowChanged()
        assertTrue(screen.actionsAllowed)
    }

    @Test
    fun returnsAppliedRefusedAndUnconfirmedDeterministically() = runTest {
        assertEquals(
            "applied",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) { true },
        )
        assertEquals(
            "refused",
            resolveDirectActionStatus(canExecute = false, stillAuthorized = { true }) { true },
        )
        assertEquals(
            "refused",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) { false },
        )
        assertEquals(
            "unconfirmed",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { false }) { true },
        )
        assertEquals(
            "unconfirmed",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) { null },
        )
        assertEquals(
            "unconfirmed",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }, timeoutMs = 10L) {
                delay(100L)
                true
            },
        )
    }

    @Test
    fun catchesUnexpectedActionFailuresWithoutCrashingAndPropagatesCancellation() = runTest {
        assertEquals(
            "refused",
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) {
                throw IllegalStateException("screen boom")
            },
        )
        var cancelled = false
        try {
            resolveDirectActionStatus(canExecute = true, stillAuthorized = { true }) {
                throw CancellationException("caller cancelled")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }
}
