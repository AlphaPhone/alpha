package ai.alphacompute.os.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneControlActivityTest {
    @Test fun stateMachineGuardsReadDecideAndClearsRowsOnClose() {
        val state = PhoneControlActivityState()
        var visible = true
        val visit = state.open { visible }
        assertTrue(state.active)
        assertTrue(state.onOwnerScreen(visit))

        val readTicket = state.beginRead(visit)
        assertNotNull(readTicket)
        assertNull(state.beginRead(visit))

        val pendingRow = PhoneControlActivityState.ActionRow(
            ref = "row-1",
            title = "Create Notes folder",
            detail = "Taxes",
            outcome = "Waiting for approval",
            declinable = true,
            unsettled = false,
        )
        val unsettledRow = PhoneControlActivityState.ActionRow(
            ref = "row-2",
            title = "Change appearance",
            detail = "dark",
            outcome = "Needs confirmation",
            declinable = false,
            unsettled = true,
        )
        state.completeRead(visit, readTicket!!, true, listOf(unsettledRow, pendingRow))
        assertFalse(state.reading)
        assertFalse(state.failed)
        assertEquals(2, state.rows.size)

        // Wrong action for row is rejected
        assertNull(state.beginDecide(visit, "row-1", PhoneControlActivityState.ACTION_HAPPENED))
        assertNull(state.beginDecide(visit, "row-2", PhoneControlActivityState.ACTION_DECLINE))
        assertNull(state.beginDecide(visit, "row-missing", PhoneControlActivityState.ACTION_DECLINE))

        // Valid reconciliation updates settled count and rows
        val decideTicket = state.beginDecide(visit, "row-2", PhoneControlActivityState.ACTION_DID_NOT_HAPPEN)
        assertNotNull(decideTicket)
        assertEquals("row-2", state.decidingRef)
        assertNull(state.beginRead(visit))
        state.completeDecide(visit, decideTicket!!, true, listOf(pendingRow))
        assertNull(state.decidingRef)
        assertFalse(state.reading)
        assertFalse(state.unconfirmed)
        assertEquals(1, state.settledCount)
        assertEquals(1, state.rows.size)

        // Failed read preserves prior rows and sets failed flag
        val failedTicket = state.beginRead(visit)
        state.completeRead(visit, failedTicket!!, false, null)
        assertTrue(state.failed)
        assertEquals(1, state.rows.size)

        // Leaving owner screen blocks new decisions
        visible = false
        assertFalse(state.onOwnerScreen(visit))
        assertNull(state.beginDecide(visit, "row-1", PhoneControlActivityState.ACTION_DECLINE))

        // Close clears rows and reports whether anything settled
        assertTrue(state.close())
        assertFalse(state.active)
        assertTrue(state.rows.isEmpty())
        assertEquals(0, state.settledCount)
        assertFalse(state.close())
    }

    @Test fun parsePhoneControlActivityRowsAcceptsValidAndRejectsMalformed() {
        val valid = parsePhoneControlActivityRows(
            """[{"ref":"row-1","title":"Adjust volume","detail":"media","outcome":"Needs confirmation","declinable":false,"unsettled":true}]"""
        )
        assertNotNull(valid)
        assertEquals(1, valid!!.size)
        assertEquals("row-1", valid[0].ref)
        assertEquals("Adjust volume", valid[0].title)
        assertEquals("media", valid[0].detail)
        assertTrue(valid[0].unsettled)
        assertFalse(valid[0].declinable)

        assertNull(parsePhoneControlActivityRows(null))
        assertNull(parsePhoneControlActivityRows("not-json"))
        assertNull(parsePhoneControlActivityRows("""[{"ref":"","title":"x","outcome":"y"}]"""))
        assertNull(parsePhoneControlActivityRows("""[{"ref":"r","title":"","outcome":"y"}]"""))
    }
}
