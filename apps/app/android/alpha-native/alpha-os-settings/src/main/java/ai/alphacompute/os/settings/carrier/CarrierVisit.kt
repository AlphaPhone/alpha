package ai.alphacompute.os.settings.carrier

import ai.alphacompute.os.settings.bridge.SettingsJsonValue.Obj
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"
internal class CarrierField(val title: String, val text: String, val copyable: Boolean = false)

internal class CarrierDetails(
    val groups: Map<String, List<CarrierField>>,
    val esim: Boolean,
    val smsChoice: Boolean,
)

internal sealed interface CarrierPage {
    class Guide(val failed: Boolean = false) : CarrierPage
    class Reading : CarrierPage
    class Shown(
        val details: CarrierDetails,
        val eid: CarrierField? = null,
        val readingEid: Boolean = false,
    ) : CarrierPage
}

private const val MISSING = "Unavailable from Android"

private fun Obj?.field(title: String, identifier: Boolean = false): CarrierField {
    val value = this?.str("value")?.takeIf { it.isNotBlank() }
    val text = when (this?.str("status")) {
        "available" -> if (value != null) return CarrierField(title, value, identifier) else MISSING
        "permission-denied" -> "Access denied by Android"
        "unsupported" -> "Not supported on this phone"
        "not-read" -> "Not read"
        else -> MISSING
    }
    return CarrierField(title, text)
}

private fun Obj.details(): CarrierDetails? {
    if (str("status") != "ready") return null
    val slots = arr("slots") ?: return null
    val sims = obj("subscriptions") ?: return null
    val subscriptions = sims.arr("items")?.items ?: return null
    val device = obj("hardware") ?: return null
    val sms = bool("canChooseSms") ?: return null
    val groups = linkedMapOf<String, List<CarrierField>>()
    for (slot in slots.items) {
        if (slot !is Obj) return null
        val index = slot.int("slotIndex")?.takeIf { it in 0..7 } ?: return null
        val heading = "Slot ${index + 1}"
        if (heading in groups) return null
        groups[heading] = listOf(slot.obj("imei").field("IMEI ${index + 1}", true), slot.obj("simState").field("SIM status"))
    }
    val listed = sims.str("status") == "available"
    val count = if (listed) CarrierField("Active SIMs", subscriptions.size.toString()) else sims.field("Active SIMs")
    groups["Phone"] = listOf(count, obj("smsRole").field("SMS role"), obj("dialerRole").field("Phone role"))
    var esim = obj("eid")?.str("status") in setOf("not-read", "available")
    if (listed) for ((i, sim) in subscriptions.withIndex()) {
        if (sim !is Obj) return null
        val embedded = sim.bool("embedded") ?: return null
        esim = esim || embedded
        val slot = sim.int("slotIndex")?.takeIf { it in 0..7 }
        val data = sim.bool("defaultData")?.let { if (it) "Yes" else "No" }
        groups["Active SIM ${i + 1}"] = listOf(
            CarrierField("SIM type", if (embedded) "eSIM" else "Physical SIM"),
            CarrierField("SIM slot", slot?.let { (it + 1).toString() } ?: MISSING),
            sim.obj("carrier").field("Carrier"), sim.obj("name").field("SIM name"),
            sim.obj("iccid").field("ICCID", true), sim.obj("operator").field("Network"),
            sim.obj("operatorCode").field("MCC/MNC"), sim.obj("dataEnabled").field("Mobile data"),
            sim.obj("dataState").field("Data connection"), sim.obj("networkType").field("Data network"),
            sim.obj("roaming").field("Roaming"), CarrierField("Default data SIM", data ?: MISSING),
        )
    }
    groups["Device hardware"] = listOf(
        device.obj("manufacturer").field("Manufacturer"), device.obj("model").field("Model"),
        device.obj("device").field("Device"), device.obj("android").field("Android version"),
        device.obj("baseband").field("Baseband"),
    )
    return CarrierDetails(groups, esim, sms)
}

// spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
internal class CarrierVisit(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val unlocked: () -> Boolean,
    private val read: suspend (Boolean, () -> Boolean) -> Obj?,
    private val clipboard: (String) -> Boolean,
) {
    private val shown = MutableStateFlow<CarrierPage>(CarrierPage.Guide())
    val page = shown.asStateFlow()
    private var foreground = false
    @Volatile private var pending: Any? = null
    private var timer: Job? = null
    private var worker: Job? = null

    fun foreground(visible: Boolean) {
        foreground = visible
        if (!visible) {
            pending = null
            timer?.cancel()
            worker?.cancel()
            shown.value = CarrierPage.Guide()
        }
    }

    fun current(source: CarrierPage): Boolean {
        if (!unlocked()) foreground(false)
        return foreground && shown.value === source
    }

    fun request(source: CarrierPage, eidOnly: Boolean) {
        if (!current(source) || pending != null) return
        val reading = if (eidOnly) {
            if (source !is CarrierPage.Shown || !source.details.esim) return
            CarrierPage.Shown(source.details, source.eid, readingEid = true)
        } else CarrierPage.Reading()
        val ticket = Any()
        pending = ticket
        shown.value = reading
        val deadline = now() + 10_000L
        timer = scope.launch {
            delay(10_000L)
            if (pending === ticket) {
                worker?.cancel()
                answer(ticket, null)
            }
        }
        worker = scope.launch {
            val reply = try {
                read(eidOnly) { pending === ticket && now() < deadline }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                null
            }
            answer(ticket, reply.takeIf { now() < deadline })
        }
    }

    private fun answer(ticket: Any, reply: Obj?) {
        if (pending !== ticket) return
        pending = null
        timer?.cancel()
        if (!foreground || !unlocked()) return foreground(false)
        shown.value = when (val prior = shown.value) {
            is CarrierPage.Shown -> CarrierPage.Shown(
                prior.details,
                if (reply == null) CarrierField("EID", "Not read. Try again.") else reply.field("EID", true),
            )
            else -> reply?.details()?.let { CarrierPage.Shown(it) } ?: CarrierPage.Guide(failed = true)
        }
    }

    fun copy(source: CarrierPage.Shown, field: CarrierField): Boolean {
        if (!current(source) || !field.copyable) return false
        if (source.eid !== field && source.details.groups.values.none { field in it }) return false
        return runCatching { clipboard(field.text) }.getOrDefault(false)
    }
}
