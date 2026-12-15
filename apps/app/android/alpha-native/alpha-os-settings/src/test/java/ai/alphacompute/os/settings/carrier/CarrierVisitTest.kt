package ai.alphacompute.os.settings.carrier

import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue.Obj
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"
@OptIn(ExperimentalCoroutinesApi::class)
class CarrierVisitTest {
    private val sample = """
        {"status":"ready","canChooseSms":true,"hardware":{},"eid":{"status":"not-read"},
         "slots":[{"slotIndex":0,"imei":{"status":"available","value":"sample-slot"}},
                  {"slotIndex":1,"imei":{"status":"permission-denied","value":"discarded"}}],
         "subscriptions":{"status":"available","items":[{"embedded":false,"slotIndex":0,
           "iccid":{"status":"available","value":"sample-card"},
           "operatorCode":{"status":"available","value":"network-code"}}]}}
    """.trimIndent()

    @Test fun onlyReturnedIdentifiersFromTheDisplayedReadCanBeCopiedAndEidRequiresItsOwnTap() = runTest {
        val calls = mutableListOf<Boolean>()
        val copied = mutableListOf<String>()
        var unlocked = true
        val visit = CarrierVisit(this, { testScheduler.currentTime }, { unlocked }, { eid, current ->
            assertTrue(current())
            calls += eid
            when {
                !eid -> SettingsJson.parseObject(sample)
                calls.size == 2 -> null
                else -> SettingsJson.parseObject("""{"status":"available","value":"sample-eid"}""")
            }
        }, copied::add)
        visit.foreground(true)
        val start = visit.page.value
        visit.request(start, true)
        runCurrent()
        assertTrue(calls.isEmpty())
        visit.request(start, false)
        visit.request(start, false)
        runCurrent()
        val loaded = visit.page.value as CarrierPage.Shown
        assertEquals(listOf(false), calls)
        assertTrue(loaded.details.smsChoice)
        assertNull(loaded.eid)
        val rows = loaded.details.groups.values.flatten().associateBy { it.title }
        val imei = rows.getValue("IMEI 1")
        val denied = rows.getValue("IMEI 2")
        assertEquals("Access denied by Android", denied.text)
        assertFalse(visit.copy(loaded, denied))
        assertFalse(visit.copy(loaded, rows.getValue("MCC/MNC")))
        assertFalse(visit.copy(loaded, CarrierField(imei.title, imei.text, true)))
        assertTrue(visit.copy(loaded, imei))
        assertTrue(visit.copy(loaded, rows.getValue("ICCID")))
        visit.request(loaded, true)
        runCurrent()
        val retry = visit.page.value as CarrierPage.Shown
        assertFalse(visit.copy(retry, requireNotNull(retry.eid)))
        visit.request(retry, true)
        runCurrent()
        val result = visit.page.value as CarrierPage.Shown
        assertTrue(visit.copy(result, requireNotNull(result.eid)))
        assertFalse(visit.copy(loaded, imei))
        assertEquals(listOf("sample-slot", "sample-card", "sample-eid"), copied)
        assertEquals(listOf(false, true, true), calls)
        unlocked = false
        assertFalse(visit.copy(result, imei))
        assertTrue(visit.page.value is CarrierPage.Guide)
    }

    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    @Test fun aReturnToTheSameScreenAndATimeoutBothRetireTheExactRead() = runTest {
        val pending = mutableListOf<Pair<() -> Boolean, CompletableDeferred<Obj?>>>()
        val visit = CarrierVisit(this, { testScheduler.currentTime }, { true }, { _, current ->
            val reply = CompletableDeferred<Obj?>()
            pending.add(current to reply)
            withContext(NonCancellable) { reply.await() }
        }, { false })
        visit.foreground(true)
        visit.request(visit.page.value, false)
        runCurrent()
        assertTrue(pending.first().first())
        visit.foreground(false)
        visit.foreground(true)
        assertFalse(pending.first().first())
        visit.request(visit.page.value, false)
        runCurrent()
        pending.first().second.complete(SettingsJson.parseObject(sample))
        runCurrent()
        assertTrue(visit.page.value is CarrierPage.Reading)
        advanceTimeBy(10_000L)
        runCurrent()
        assertFalse(pending.last().first())
        val failed = visit.page.value as CarrierPage.Guide
        assertTrue(failed.failed)
        pending.last().second.complete(SettingsJson.parseObject(sample))
        runCurrent()
        assertSame(failed, visit.page.value)
        visit.request(failed, false)
        runCurrent()
        pending.last().second.complete(SettingsJson.parseObject(sample))
        runCurrent()
        val loaded = visit.page.value as CarrierPage.Shown
        visit.request(loaded, false)
        assertTrue(visit.page.value is CarrierPage.Reading)
        runCurrent()
        pending.last().second.complete(null)
        runCurrent()
        assertTrue((visit.page.value as CarrierPage.Guide).failed)
    }

    @Test fun noEmbeddedSimOrRoleMeansNoEidOrSmsChoice() = runTest {
        var calls = 0
        val physical = sample.replace("not-read", "unsupported").replace("true", "false")
        val visit = CarrierVisit(this, { testScheduler.currentTime }, { true }, { _, _ ->
            calls++
            SettingsJson.parseObject(physical)
        }, { false })
        visit.foreground(true)
        visit.request(visit.page.value, false)
        runCurrent()
        val loaded = visit.page.value as CarrierPage.Shown
        assertFalse(loaded.details.esim)
        assertFalse(loaded.details.smsChoice)
        visit.request(loaded, true)
        runCurrent()
        assertEquals(1, calls)
        assertSame(loaded, visit.page.value)
    }
}
