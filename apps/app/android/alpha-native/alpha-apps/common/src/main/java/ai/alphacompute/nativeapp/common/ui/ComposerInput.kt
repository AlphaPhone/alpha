package ai.alphacompute.nativeapp.common.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

val ExpandedComposerMinHeight = 240.dp

// spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
internal fun TextFieldValue.displaying(text: String): TextFieldValue =
    if (this.text == text) this else TextFieldValue(text, selection = TextRange(text.length))

class ComposerInput internal constructor(val value: TextFieldValue, val change: (TextFieldValue) -> Unit)

@Composable
fun rememberComposerInput(text: String, onChange: (String) -> Unit, visit: Any?): ComposerInput {
    var edited by remember(visit) { mutableStateOf(TextFieldValue()) }
    val visible = edited.displaying(text)
    SideEffect { edited = visible }
    return ComposerInput(visible) { next ->
        val changed = edited.text != next.text
        edited = next
        if (changed) onChange(next.text)
    }
}
