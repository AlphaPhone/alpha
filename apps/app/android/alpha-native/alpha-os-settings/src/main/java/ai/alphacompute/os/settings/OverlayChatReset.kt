package ai.alphacompute.os.settings

import ai.alphacompute.ipc.AlphaIpcContract
import android.content.ContentResolver
import android.os.Bundle
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class OverlayChatReset {
    private var attempt by mutableStateOf<Any?>(null)
    var ticket by mutableStateOf<String?>(null)
        private set
    val active get() = attempt != null

    fun begin(confirm: String?): Any? {
        if (confirm != ticket || (active && confirm == null)) return null
        ticket = null
        return Any().also { attempt = it }
    }

    fun cancel() {
        attempt = null
        ticket = null
    }

    fun complete(visit: Any, confirming: Boolean, ok: Boolean, token: String?, reason: String?): String? {
        if (attempt !== visit) return null
        if (!confirming && ok && !token.isNullOrBlank()) {
            ticket = token
            return null
        }
        cancel()
        return when {
            confirming && ok -> "New chat ready"
            reason == "busy" -> "Finish your current chat or draft first."
            reason == "stale" -> "The chat changed. Try again."
            reason == "storage" -> "Couldn’t save the change. Try again."
            else -> "Open Ask Alpha and try again."
        }
    }
}

private suspend fun requestReset(resolver: ContentResolver, ticket: String?): Bundle? = withContext(Dispatchers.IO) {
    val method = if (ticket == null) "prepareOverlayChatReset" else "confirmOverlayChatReset"
    val args = ticket?.let { Bundle().apply { putString("token", it) } }
    try {
        resolver.call(AlphaIpcContract.PREFERENCES_URI_STRING.toUri(), method, null, args)
    } catch (_: RuntimeException) {
        null
    }
}

@Composable
internal fun rememberClearChat(reset: OverlayChatReset, current: () -> Boolean): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val present by rememberUpdatedState(current)
    LifecycleResumeEffect(reset) { onPauseOrDispose { reset.cancel() } }
    fun runReset(ticket: String?) {
        if (!present()) return
        val visit = reset.begin(ticket) ?: return
        scope.launch {
            val reply = requestReset(context.contentResolver, ticket)
            if (!present()) {
                reset.cancel()
                return@launch
            }
            reset.complete(
                visit, ticket != null, reply?.getBoolean(AlphaIpcContract.PREF_RESULT_OK) == true,
                reply?.getString("token"), reply?.getString("reason"),
            )?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
    }
    reset.ticket?.let { ticket ->
        AlertDialog(
            onDismissRequest = reset::cancel,
            title = { Text("Clear chat?") },
            text = { Text("The Ask Alpha bubble will start a new chat. You can still find this one in History.") },
            confirmButton = { TextButton(onClick = { runReset(ticket) }) { Text("Clear chat") } },
            dismissButton = { TextButton(onClick = reset::cancel) { Text("Cancel") } },
        )
    }
    return { runReset(null) }
}
