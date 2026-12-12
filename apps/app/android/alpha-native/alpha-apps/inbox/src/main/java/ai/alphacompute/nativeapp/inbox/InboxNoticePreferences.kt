// spec/app/inbox/notices.md, "Story: Hear about new mail"
package ai.alphacompute.nativeapp.inbox

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch
import org.json.JSONObject

internal val GoogleMailAccount.supportsMailWatch: Boolean
    get() = connected && "google.gmail.triage" in capabilities

internal data class MailWatch(
    val selected: Boolean,
    val replacing: Boolean,
    val allowed: Boolean,
    val summary: String,
) {
    fun canChange(connected: Boolean) = selected || connected && allowed

    companion object {
        fun read(result: JSONObject?): MailWatch? {
            if (result == null) return null
            val allowed = result.opt("notificationsAllowed") as? Boolean ?: return null
            val replacing = result.opt("otherMailbox") as? Boolean ?: return null
            val phase = result.opt("status") as? String ?: return null
            val selected = phase != "disabled"
            if (selected && replacing) return null
            val summary = when (phase) {
                "disabled" -> if (replacing) "Another mailbox has notifications. Turning them on here will replace it."
                    else "Notifications are off for this mailbox."
                "waiting" -> "Waiting for the first mail check."
                "watching-new-mail" -> "Checking for new mail in the background."
                "catching-up" -> "Catching up on recent mail."
                "history-expired" -> "Mail history expired. Earlier notifications may be missing."
                "retrying" -> "The last check failed. Alpha will try again."
                "grant-unavailable" -> "Mail access needs to be renewed."
                "capacity-reached" -> "The mail history limit was reached."
                "unsupported" -> "This mailbox does not support background checks."
                else -> return null
            }
            val gaps = selected && (result.optBoolean("incompleteCatchup") ||
                result.optInt("deniedNotices") > 0 || result.optInt("uncertainNotices") > 0)
            val detail = if (gaps && phase != "history-expired") "$summary Some notifications may be missing." else summary
            return MailWatch(selected, replacing, allowed, detail)
        }
    }
}

@Composable
internal fun InboxNoticePreferences(
    account: GoogleMailAccount,
    connected: Boolean,
    request: suspend (String) -> JSONObject?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var watch by remember(account) { mutableStateOf<MailWatch?>(null) }
    var busy by remember(account) { mutableStateOf(true) }
    var failed by remember(account) { mutableStateOf(false) }
    suspend fun refresh() {
        watch = MailWatch.read(request("status"))
        busy = false
    }
    LaunchedEffect(account) { refresh() }
    val status = watch
    val canEnroll = connected && account.supportsMailWatch
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Mail notifications") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(account.email)
                Text("Alpha checks for new mail in one mailbox while Inbox is closed. Turning this off also removes its notifications.")
                Text(if (busy) "Checking…" else status?.summary ?: "Couldn’t verify background mail settings.")
                if (failed) Text("Couldn’t confirm the change. Check the status before trying again.")
                if (status?.allowed == false) Text("Allow notifications for Alpha Core in Android settings.")
                if (!canEnroll && status?.selected == false) Text("Reconnect with Gmail inbox access to turn on notifications.")
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, AlphaBinderContract.CORE_PACKAGE)
                        runCatching { context.startActivity(intent) }.onFailure {
                            Toast.makeText(context, "Could not open notification settings.", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) { Text("Android notification settings") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && status?.canChange(canEnroll) != false,
                onClick = {
                    if (busy) return@TextButton
                    busy = true
                    failed = false
                    scope.launch {
                        if (status != null) failed = request(if (status.selected) "withdraw" else "configure") == null
                        refresh()
                        if (status != null && watch?.selected != (!status.selected)) failed = true
                    }
                },
            ) {
                Text(when {
                    status == null -> "Retry"
                    status.selected -> "Turn off"
                    status.replacing -> "Switch mailbox"
                    else -> "Turn on"
                })
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
