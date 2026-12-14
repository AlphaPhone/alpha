package ai.alphacompute.nativeapp.common.ipc

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private val alertScopePattern = Regex("[0-9a-f]{64}")
private const val ALERT_NAMESPACE = "alpha-alert:"

/** Read-only alarm custody may outlive the running agent. Only a live session authorizes requests. */
data class AlertSession private constructor(val ownerScope: String, val resident: ResidentSession?) {
    companion object {
        internal fun read(status: String?, resident: ResidentSession?): AlertSession? {
            val owner = status?.let { runCatching { JSONObject(it).opt("alertOwnerScope") as? String }.getOrNull() }
                ?: return null
            if (!alertScopePattern.matches(owner) || (resident != null && resident.ownerScope != owner)) return null
            return AlertSession(owner, resident)
        }
    }
}

fun canNavigateAlerts(from: AlertSession?, to: AlertSession?, current: AlertSession?): Boolean =
    current != null && ((from == null && to == current) || (from == current && to == null))

data class AlertAddress(val ownerScope: String?, val itemId: String) {
    val wireId: String get() = if (ownerScope == null) itemId else "$ALERT_NAMESPACE$ownerScope:$itemId"

    companion object {
        fun parse(wireId: String?): AlertAddress? {
            if (wireId.isNullOrBlank()) return null
            if (!wireId.startsWith(ALERT_NAMESPACE)) return AlertAddress(null, wireId)
            val scoped = wireId.removePrefix(ALERT_NAMESPACE)
            val owner = scoped.substringBefore(':')
            val id = scoped.substringAfter(':', "")
            return if (alertScopePattern.matches(owner) && id.isNotBlank()) AlertAddress(owner, id) else null
        }
    }
}

fun alertDatabaseName(deviceName: String, ownerScope: String?): String {
    if (ownerScope == null) return deviceName
    require(alertScopePattern.matches(ownerScope))
    return "${ownerScope}_$deviceName"
}

internal fun rescheduleAlerts(action: String): Boolean =
    action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_TIME_CHANGED ||
        action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_MY_PACKAGE_REPLACED ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)

private val alertIo = Dispatchers.IO.limitedParallelism(1)

/** Device alerts are independent of Core. Account alerts must match a fresh signed broker response. */
fun BroadcastReceiver.dispatchAlert(
    context: Context,
    wireId: String?,
    action: String,
    deliver: (ownerScope: String?, itemId: String?) -> Unit,
) = dispatchAlertWithAgent(context, wireId, action) { owner, id, _ -> deliver(owner, id) }

fun BroadcastReceiver.dispatchAlertWithAgent(
    context: Context,
    wireId: String?,
    action: String,
    deliver: suspend (ownerScope: String?, itemId: String?, agent: BinderBrokerProbe?) -> Unit,
) {
    val rescheduleAll = rescheduleAlerts(action)
    val address = if (rescheduleAll) null else AlertAddress.parse(wireId) ?: return
    val app = context.applicationContext
    val pending = goAsync()
    CoroutineScope(alertIo).launch {
        try {
            if (address?.ownerScope == null) {
                deliver(null, address?.itemId, null)
                if (!rescheduleAll) return@launch
            }
            val probe = AndroidBinderBrokerProbe(app)
            try {
                if (!probe.tryBind({}, {})) return@launch
                val active = withTimeoutOrNull(3_000L) { probe.alertSession.first { it != null } } ?: return@launch
                if ((rescheduleAll || address?.ownerScope == active.ownerScope) &&
                    probe.isConnected && probe.alertSession.value === active
                ) {
                    deliver(active.ownerScope, address?.itemId, active.resident?.let(probe::forSession))
                }
            } finally {
                probe.unbind()
            }
        } finally {
            pending.finish()
        }
    }
}

suspend fun AndroidBinderBrokerProbe.openScopedAlert(
    intent: Intent,
    address: AlertAddress?,
    openStorage: (AlertSession) -> Unit,
    agentRoute: (VerifiedAgentOpen) -> Unit,
    openItem: (String) -> Unit,
) {
    val agentOpen = intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN
    try {
        val source = withTimeoutOrNull(5_000L) {
            alertSession.first { it != null && (!agentOpen || it.resident != null) }
        } ?: return
        if (source != alertSession.value) return
        if (agentOpen) {
            val verified = AlphaNativeAgentOpenActivity.consumeHandoff(intent, source.resident) ?: return
            openStorage(source)
            if (source == alertSession.value) agentRoute(verified)
            else verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
        } else if (address?.ownerScope == source.ownerScope) {
            openStorage(source)
            if (source == alertSession.value) openItem(address.itemId)
        }
    } finally {
        if (agentOpen) AlphaNativeAgentOpenActivity.consumeHandoff(intent, null)
    }
}

object DeviceAlertProbe : BinderBrokerProbe {
    override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit) = false
    override fun unbind() = Unit
}
