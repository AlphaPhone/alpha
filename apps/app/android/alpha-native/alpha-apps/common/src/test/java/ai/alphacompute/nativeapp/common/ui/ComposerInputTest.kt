package ai.alphacompute.nativeapp.common.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ComposerInputTest {
    @Test
    fun aRestoredDraftContinuesAtTheEndButLocalInputKeepsItsSelectionAndComposition() {
        val editing = TextFieldValue("draft", TextRange(1, 3), TextRange(1, 4))
        assertSame(editing, editing.displaying("draft"))
        val disconnected = editing.displaying("")
        assertEquals(TextFieldValue(), disconnected)
        val returned = disconnected.displaying("draft 🦊")
        assertEquals(TextRange(returned.text.length), returned.selection)
        assertNull(returned.composition)
    }
}
