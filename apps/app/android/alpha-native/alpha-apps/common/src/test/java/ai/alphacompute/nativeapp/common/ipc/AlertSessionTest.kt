package ai.alphacompute.nativeapp.common.ipc

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertSessionTest {
    @Test
    fun onlySystemRescheduleActionsApplyAcrossTheAlertStore() {
        assertTrue(rescheduleAlerts(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(rescheduleAlerts(Intent.ACTION_TIME_CHANGED))
        assertTrue(rescheduleAlerts(Intent.ACTION_TIMEZONE_CHANGED))
        assertTrue(rescheduleAlerts(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(!rescheduleAlerts(Intent.ACTION_VIEW))
        assertTrue(!rescheduleAlerts("alarm:fire"))
    }

    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test
    fun offlineCustodyIsDistinctFromServingSession() {
        val stopped = """{"state":"stopped","alertOwnerScope":"$a"}"""
        val serving = """{"state":"running","ownerScope":"$a","alertOwnerScope":"$a","epoch":3}"""
        val resident = ResidentSession.read(serving)!!
        assertNull(ResidentSession.read(stopped))
        assertEquals(a, AlertSession.read(stopped, null)?.ownerScope)
        assertNull(AlertSession.read(stopped, null)?.resident)
        assertSame(resident, AlertSession.read(serving, resident)?.resident)
        assertNull(AlertSession.read("""{"alertOwnerScope":"$b"}""", resident))
        assertNull(AlertSession.read("""{"ownerScope":"$a"}""", resident))
        assertNull(AlertSession.read("""{"alertOwnerScope":"../invalid"}""", null))
        assertNull(AlertSession.read(null, null))
    }

    @Test
    fun sourceMenuKeepsDeviceAndVerifiedAccountSeparateAndHidesStaleChoices() {
        val owner = requireNotNull(AlertSession.read("""{"alertOwnerScope":"$a"}""", null))
        val other = requireNotNull(AlertSession.read("""{"alertOwnerScope":"$b"}""", null))
        assertTrue(alertSourceOptions(null, null).isEmpty())
        assertTrue(alertSourceOptions(owner, null).isEmpty())
        assertTrue(alertSourceOptions(owner, other).isEmpty())
        for (selected in listOf(null, owner)) {
            val choices = alertSourceOptions(selected, owner)
            assertEquals(listOf("This device", "Alpha"), choices.map { it.first })
            assertNull(choices.first().second)
            assertSame(owner, choices.last().second)
        }
    }

    @Test
    fun sameAlarmIdNeverReusesDeviceOrOtherOwnerStorage() {
        val ids = listOf(null, a, b).map { AlertAddress(it, "alarm:/x #1") }
        assertEquals(3, ids.map { it.wireId }.distinct().size)
        assertEquals(ids, ids.map { AlertAddress.parse(it.wireId) })
        assertEquals("alarm:/x #1", ids.first().wireId)
        assertNull(AlertAddress.parse("alpha-alert:$a:"))
        assertNull(AlertAddress.parse("alpha-alert:bad:id"))
        assertEquals("device.db", alertDatabaseName("device.db", null))
        assertEquals(3, ids.map { alertDatabaseName("device.db", it.ownerScope) }.distinct().size)
        assertTrue(runCatching { alertDatabaseName("device.db", "../") }.isFailure)
    }
}
