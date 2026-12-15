package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaControlUpgradeVisit
import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

// spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone"
internal class PhoneControlActivityState {
    data class ActionRow(
        val ref: String,
        val title: String,
        val detail: String,
        val outcome: String,
        val declinable: Boolean,
        val unsettled: Boolean,
    )

    companion object {
        const val ACTION_DECLINE = "decline"
        const val ACTION_HAPPENED = "happened"
        const val ACTION_DID_NOT_HAPPEN = "did-not-happen"
    }

    private var live: Any? = null
    private var present: (() -> Boolean)? = null
    private var readTicket = 0

    var active by mutableStateOf(false)
        private set
    var rows by mutableStateOf<List<ActionRow>>(emptyList())
        private set
    var reading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var unconfirmed by mutableStateOf(false)
        private set
    var decidingRef by mutableStateOf<String?>(null)
        private set
    var settledCount by mutableIntStateOf(0)
        private set

    fun open(present: () -> Boolean): Any {
        close()
        this.present = present
        active = true
        return Any().also { live = it }
    }

    fun current(visit: Any): Boolean = active && live === visit

    fun onOwnerScreen(visit: Any): Boolean = current(visit) && present?.invoke() == true

    fun beginRead(visit: Any): Int? {
        if (!onOwnerScreen(visit) || reading || decidingRef != null) return null
        reading = true
        unconfirmed = false
        readTicket += 1
        return readTicket
    }

    fun completeRead(visit: Any, ticket: Int, ok: Boolean, loaded: List<ActionRow>?) {
        if (!current(visit) || ticket != readTicket) return
        reading = false
        if (ok && loaded != null) {
            rows = loaded
            failed = false
        } else {
            failed = true
        }
    }

    fun beginDecide(visit: Any, ref: String, action: String): Int? {
        if (!onOwnerScreen(visit) || reading || decidingRef != null) return null
        val row = rows.firstOrNull { it.ref == ref } ?: return null
        val allowed = when (action) {
            ACTION_DECLINE -> row.declinable
            ACTION_HAPPENED, ACTION_DID_NOT_HAPPEN -> row.unsettled
            else -> false
        }
        if (!allowed) return null
        decidingRef = ref
        reading = true
        unconfirmed = false
        readTicket += 1
        return readTicket
    }

    fun completeDecide(visit: Any, ticket: Int, confirmed: Boolean, refreshed: List<ActionRow>?) {
        if (!current(visit) || ticket != readTicket) return
        decidingRef = null
        reading = false
        unconfirmed = !confirmed
        if (confirmed) settledCount += 1
        if (refreshed != null) {
            rows = refreshed
            failed = false
        } else {
            failed = true
        }
    }

    fun close(): Boolean {
        val settled = settledCount > 0
        live = null
        present = null
        active = false
        rows = emptyList()
        reading = false
        failed = false
        unconfirmed = false
        decidingRef = null
        settledCount = 0
        readTicket += 1
        return settled
    }
}

internal fun parsePhoneControlActivityRows(raw: String?): List<PhoneControlActivityState.ActionRow>? {
    if (raw == null) return null
    return try {
        val array = JSONArray(raw)
        buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: return null
                val ref = obj.optString("ref", "").trim()
                val title = obj.optString("title", "").trim()
                val outcome = obj.optString("outcome", "").trim()
                if (ref.isEmpty() || title.isEmpty() || outcome.isEmpty()) return null
                add(
                    PhoneControlActivityState.ActionRow(
                        ref = ref,
                        title = title,
                        detail = obj.optString("detail", "").trim(),
                        outcome = outcome,
                        declinable = obj.optBoolean("declinable", false),
                        unsettled = obj.optBoolean("unsettled", false),
                    )
                )
            }
        }
    } catch (_: Exception) {
        null
    }
}

private class PhoneControlActivityVisit(
    private val context: Context,
    private val state: PhoneControlActivityState,
    private val visit: Any,
    private val epoch: Long,
) : IAlphaControlUpgradeVisit.Stub() {
    override fun current(servingEpoch: Long): Boolean {
        if (servingEpoch != epoch) return false
        val coreUid = try {
            context.packageManager.getApplicationInfo(AlphaIpcContract.CORE_PACKAGE, 0).uid
        } catch (_: Exception) {
            return false
        }
        if (Binder.getCallingUserHandle() != Process.myUserHandle() || Binder.getCallingUid() != coreUid) {
            return false
        }
        val check = FutureTask { state.onOwnerScreen(visit) }
        if (!Handler(Looper.getMainLooper()).post(check)) return false
        return try {
            check.get(1, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        } finally {
            check.cancel(false)
        }
    }

    override fun claim(notes: Boolean, systemControls: Boolean): Boolean = false
}

private suspend fun callControlActivity(
    context: Context,
    method: String,
    callback: PhoneControlActivityVisit,
    ref: String? = null,
    action: String? = null,
): Bundle? = withContext(Dispatchers.IO) {
    try {
        val provider = context.packageManager.resolveContentProvider(AlphaIpcContract.PREFERENCES_AUTHORITY, 0)
        if (provider?.packageName != AlphaIpcContract.CORE_PACKAGE || !AlphaIpcContract.hasSameSignatureAsCore(context) ||
            !AlphaIpcContract.isInteractiveAndUnlocked(context)
        ) return@withContext null
        val args = Bundle().apply {
            putBinder("visit", callback)
            if (ref != null) putString("ref", ref)
            if (action != null) putString("action", action)
        }
        context.contentResolver.call(AlphaIpcContract.PREFERENCES_URI_STRING.toUri(), method, null, args)
    } catch (_: RuntimeException) {
        null
    }
}

@Composable
internal fun PhoneControlActivityDialog(
    activity: PhoneControlActivityState,
    epoch: Long,
    current: () -> Boolean,
    onSettledClosed: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val present by rememberUpdatedState(current)
    val notifySettled by rememberUpdatedState(onSettledClosed)
    val scope = rememberCoroutineScope()

    LifecycleResumeEffect(activity) {
        onPauseOrDispose {
            val wasActive = activity.active
            activity.close()
            if (wasActive) notifySettled()
        }
    }

    if (!activity.active) return

    var visitToken by remember(activity) { mutableStateOf<Any?>(null) }
    var visitBinder by remember(activity) { mutableStateOf<PhoneControlActivityVisit?>(null) }

    fun dismiss() {
        visitToken = null
        visitBinder = null
        activity.close()
        notifySettled()
    }

    fun triggerRefresh(visit: Any, binder: PhoneControlActivityVisit) {
        val ticket = activity.beginRead(visit) ?: return
        scope.launch {
            val reply = withTimeoutOrNull(10_000L) {
                callControlActivity(context, AlphaIpcContract.CONTROL_ACTIVITY_READ, binder)
            }
            val ok = reply?.getBoolean(AlphaIpcContract.PREF_RESULT_OK) == true
            val rows = if (ok) parsePhoneControlActivityRows(reply?.getString(AlphaIpcContract.PREF_RESULT_PROPOSALS)) else null
            activity.completeRead(visit, ticket, ok && rows != null, rows)
        }
    }

    fun triggerDecision(visit: Any, binder: PhoneControlActivityVisit, ref: String, action: String) {
        val ticket = activity.beginDecide(visit, ref, action) ?: return
        scope.launch {
            val reply = withTimeoutOrNull(15_000L) {
                callControlActivity(context, AlphaIpcContract.CONTROL_ACTIVITY_DECIDE, binder, ref, action)
            }
            val confirmed = reply?.getBoolean(AlphaIpcContract.PREF_RESULT_OK) == true
            val refreshed = parsePhoneControlActivityRows(reply?.getString(AlphaIpcContract.PREF_RESULT_PROPOSALS))
            activity.completeDecide(visit, ticket, confirmed, refreshed)
        }
    }

    LaunchedEffect(activity.active, epoch) {
        if (!activity.active) return@LaunchedEffect
        val token = activity.open { present() }
        val binder = PhoneControlActivityVisit(context, activity, token, epoch)
        visitToken = token
        visitBinder = binder
        if (epoch > 0L) {
            triggerRefresh(token, binder)
        }
    }

    DisposableEffect(activity) {
        onDispose {
            visitToken = null
            visitBinder = null
        }
    }

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = ::dismiss,
        title = { Text("Phone actions") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (epoch <= 0L) {
                    Text(
                        "Actions load when Alpha is ready.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (activity.unconfirmed) {
                        Text(
                            "Alpha could not confirm the action decision.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (activity.failed) {
                        Text(
                            if (activity.rows.isNotEmpty()) {
                                "The actions could not be read. Showing the last read."
                            } else {
                                "The actions could not be read."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (activity.reading && activity.rows.isEmpty()) {
                        Text(
                            "Loading phone actions…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (activity.rows.isEmpty() && !activity.failed) {
                        Text(
                            "No phone actions.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        activity.rows.forEachIndexed { index, row ->
                            if (index > 0) HorizontalDivider()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(row.title, style = MaterialTheme.typography.titleSmall)
                                val subtitle = listOf(row.outcome, row.detail)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (row.declinable) {
                                    Spacer(Modifier.height(2.dp))
                                    OutlinedButton(
                                        enabled = !activity.reading && activity.decidingRef == null,
                                        onClick = {
                                            val t = visitToken ?: return@OutlinedButton
                                            val b = visitBinder ?: return@OutlinedButton
                                            triggerDecision(t, b, row.ref, PhoneControlActivityState.ACTION_DECLINE)
                                        },
                                    ) { Text("Decline") }
                                } else if (row.unsettled) {
                                    Spacer(Modifier.height(2.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            enabled = !activity.reading && activity.decidingRef == null,
                                            onClick = {
                                                val t = visitToken ?: return@OutlinedButton
                                                val b = visitBinder ?: return@OutlinedButton
                                                triggerDecision(t, b, row.ref, PhoneControlActivityState.ACTION_HAPPENED)
                                            },
                                        ) { Text("Happened") }
                                        OutlinedButton(
                                            enabled = !activity.reading && activity.decidingRef == null,
                                            onClick = {
                                                val t = visitToken ?: return@OutlinedButton
                                                val b = visitBinder ?: return@OutlinedButton
                                                triggerDecision(t, b, row.ref, PhoneControlActivityState.ACTION_DID_NOT_HAPPEN)
                                            },
                                        ) { Text("Didn’t happen") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (epoch > 0L) {
                TextButton(
                    enabled = !activity.reading && activity.decidingRef == null,
                    onClick = {
                        val t = visitToken ?: return@TextButton
                        val b = visitBinder ?: return@TextButton
                        triggerRefresh(t, b)
                    },
                ) { Text("Refresh") }
            }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text("Close") } },
    )
}
