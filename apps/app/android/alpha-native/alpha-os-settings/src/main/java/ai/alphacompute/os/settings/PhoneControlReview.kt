package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaControlUpgradeVisit
import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PhoneControlReview {
    data class Offer(val token: String, val notes: Boolean, val system: Boolean)
    data class ConfirmOutcome(val verified: Boolean, val error: String? = null)

    companion object {
        const val ERROR_DEVICE_BUSY = "device_busy"
        const val ERROR_REGISTRATION_CHANGED = "registration_changed"
    }

    private var live: Any? = null
    private var present: (() -> Boolean)? = null
    private var claimed = false
    var offer by mutableStateOf<Offer?>(null)
        private set
    var active by mutableStateOf(false)
        private set
    var confirming by mutableStateOf(false)
        private set
    var busyNotice by mutableStateOf(false)
        private set

    fun start(present: () -> Boolean): Any {
        clearVisit()
        this.present = present
        return Any().also { live = it }
    }

    fun current(visit: Any) = live === visit

    fun onOwnerScreen(visit: Any) = current(visit) && present?.invoke() == true

    fun show(visit: Any, offer: Offer) {
        if (current(visit) && this.offer == null && offer.token.isNotBlank() && (offer.notes || offer.system)) {
            this.offer = offer
        }
    }

    fun open(expected: Offer) {
        if (offer === expected && !active && !busyNotice) active = true
    }

    fun confirm(expected: Offer): Any? {
        if (offer !== expected || !active || confirming) return null
        confirming = true
        return live
    }

    fun claim(visit: Any, notes: Boolean, system: Boolean): Boolean {
        val expected = offer ?: return false
        if (!current(visit) || !confirming || claimed || expected.notes != notes || expected.system != system) return false
        claimed = true
        return true
    }

    fun finish(visit: Any, verified: Boolean): Boolean? = finish(visit, verified, null)

    fun finish(visit: Any, verified: Boolean, error: String?): Boolean? {
        if (!current(visit) || !confirming) return null
        val onScreen = onOwnerScreen(visit)
        val success = if (onScreen) claimed && verified else null
        val showBusy = onScreen && claimed && !verified && error == ERROR_DEVICE_BUSY
        cancel()
        if (showBusy) busyNotice = true
        return success
    }

    fun dismissBusyNotice() {
        busyNotice = false
    }

    fun cancel() {
        clearVisit()
        busyNotice = false
    }

    private fun clearVisit() {
        live = null
        present = null
        claimed = false
        offer = null
        active = false
        confirming = false
    }
}

private class PhoneControlVisit(
    private val context: Context,
    private val review: PhoneControlReview,
    private val visit: Any,
    private val epoch: Long,
) : IAlphaControlUpgradeVisit.Stub() {
    private fun onOwnerScreen(action: () -> Boolean): Boolean {
        if (Binder.getCallingUserHandle() != Process.myUserHandle() ||
            Binder.getCallingUid() != context.packageManager.getApplicationInfo(AlphaIpcContract.CORE_PACKAGE, 0).uid
        ) return false
        val check = FutureTask { review.onOwnerScreen(visit) && action() }
        if (!Handler(Looper.getMainLooper()).post(check)) return false
        return try {
            check.get(1, TimeUnit.SECONDS)
        } catch (_: Exception) {
            false
        } finally {
            check.cancel(false)
        }
    }

    override fun current(servingEpoch: Long) = servingEpoch == epoch && onOwnerScreen { true }
    override fun claim(notes: Boolean, systemControls: Boolean) = onOwnerScreen { review.claim(visit, notes, systemControls) }
}

private suspend fun requestControls(context: Context, callback: PhoneControlVisit, token: String? = null): Bundle? =
    withContext(Dispatchers.IO) {
        try {
            val provider = context.packageManager.resolveContentProvider(AlphaIpcContract.PREFERENCES_AUTHORITY, 0)
            if (provider?.packageName != AlphaIpcContract.CORE_PACKAGE || !AlphaIpcContract.hasSameSignatureAsCore(context) ||
                !AlphaIpcContract.isInteractiveAndUnlocked(context)
            ) return@withContext null
            val args = Bundle().apply {
                putBinder("visit", callback)
                if (token != null) putString("token", token)
            }
            val method = if (token == null) AlphaIpcContract.CONTROL_UPGRADE_READ else AlphaIpcContract.CONTROL_UPGRADE_CONFIRM
            context.contentResolver.call(AlphaIpcContract.PREFERENCES_URI_STRING.toUri(), method, null, args)
        } catch (_: RuntimeException) {
            null
        }
    }

@Composable
internal fun PhoneControlDialog(
    review: PhoneControlReview,
    epoch: Long,
    recheckNonce: Int = 0,
    onOpenActivity: () -> Unit = {},
    onDismissBusyNotice: () -> Unit = {},
    current: () -> Boolean,
) {
    val context = LocalContext.current.applicationContext
    val present by rememberUpdatedState(current)
    val openActivity by rememberUpdatedState(onOpenActivity)
    val dismissBusy by rememberUpdatedState(onDismissBusyNotice)
    val scope = rememberCoroutineScope()
    var callback by remember(review, recheckNonce) { mutableStateOf<PhoneControlVisit?>(null) }
    LifecycleResumeEffect(review, recheckNonce) {
        val visit = review.start { present() }
        val job = scope.launch {
            if (!review.onOwnerScreen(visit)) return@launch
            val auth = PhoneControlVisit(context, review, visit, epoch)
            val reply = requestControls(context, auth) ?: return@launch
            val token = reply.getString("token") ?: return@launch
            if (!review.onOwnerScreen(visit)) return@launch
            callback = auth
            review.show(visit, PhoneControlReview.Offer(token, reply.getBoolean("notes"), reply.getBoolean("system")))
            delay(60_000)
            if (review.current(visit) && !review.confirming) review.cancel()
        }
        onPauseOrDispose {
            job.cancel()
            callback = null
            review.cancel()
        }
    }
    if (review.busyNotice) {
        AlertDialog(
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            onDismissRequest = {
                review.dismissBusyNotice()
                dismissBusy()
            },
            title = { Text("Pending phone action needs review") },
            text = {
                Text(
                    "Alpha can’t restore phone controls while a previous phone action is still waiting for confirmation. " +
                        "Review and settle it in Phone actions, then try again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    review.dismissBusyNotice()
                    openActivity()
                }) { Text("Review actions") }
            },
            dismissButton = {
                TextButton(onClick = {
                    review.dismissBusyNotice()
                    dismissBusy()
                }) { Text("Cancel") }
            },
        )
        return
    }
    val expected = review.offer ?: return
    val auth = callback ?: return
    if (!review.active || review.confirming) return
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = review::cancel,
        title = { Text("Restore phone controls?") },
        text = {
            val additions = buildList {
                if (expected.notes) add("create Notes folders")
                if (expected.system) add("adjust appearance, text size and volume")
            }
            Text("Let Alpha " + additions.joinToString(" and ") + " when you ask in a private chat or by voice. Your approval settings stay the same.")
        },
        confirmButton = {
            TextButton(onClick = {
                if (!present()) return@TextButton
                val visit = review.confirm(expected) ?: return@TextButton
                scope.launch {
                    val reply = requestControls(context, auth, expected.token)
                    val verified = reply?.getBoolean(AlphaIpcContract.PREF_RESULT_OK) == true
                    val error = reply?.getString(AlphaIpcContract.CONTROL_UPGRADE_ERROR)
                    val success = review.finish(visit, verified, error) ?: return@launch
                    if (!success && error == PhoneControlReview.ERROR_DEVICE_BUSY) return@launch
                    val message = when {
                        success -> "Controls restored. Ask Alpha again."
                        error == PhoneControlReview.ERROR_REGISTRATION_CHANGED ->
                            "Phone registration changed. Reopen Phone use to try again."
                        else -> "Couldn’t verify this change. Reopen Phone use to check."
                    }
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            }) { Text("Restore") }
        },
        dismissButton = { TextButton(onClick = review::cancel) { Text("Cancel") } },
    )
}
