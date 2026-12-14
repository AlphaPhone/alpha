// spec/app/assistant/chats.md, "Story: Reuse words from a message"
package ai.alphacompute.nativeapp.common.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay

private class CopyAttempt(val accepted: Boolean)

@Composable
fun MessageCopyAction(
    text: String,
    write: (String) -> Boolean,
    dismiss: () -> Unit,
    button: @Composable (label: String, modifier: Modifier, copy: () -> Unit) -> Unit,
) {
    if (text.isBlank()) return
    var attempt by remember(text) { mutableStateOf<CopyAttempt?>(null) }
    val shown = attempt
    if (shown != null) {
        LaunchedEffect(shown) {
            delay(1_200L)
            if (attempt === shown) {
                attempt = null
                if (shown.accepted) dismiss()
            }
        }
    }
    val label = when (shown?.accepted) {
        true -> "Copied"
        false -> "Couldn’t copy"
        null -> "Copy"
    }
    button(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        if (attempt?.accepted != true) attempt = CopyAttempt(write(text))
    }
}
