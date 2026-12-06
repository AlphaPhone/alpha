package ai.alphacompute.nativeapp.notes

import java.util.UUID

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal const val NOTES_SEARCH_LABEL = "Search your notes"

internal fun notesLayoutLabel(isGridMode: Boolean) =
    if (isGridMode) "Single column view" else "Grid view"

internal sealed interface NotesScreenInput {
    data object Press : NotesScreenInput
    data class Fill(val value: String) : NotesScreenInput
}

internal class NotesScreenActions<Caller : Any>(private val store: NotesStore) {
    data class Offer(
        val revision: Long,
        val searchId: String,
        val layoutId: String,
        val layoutLabel: String,
    )

    private data class LiveOffer<Caller>(
        val caller: Caller,
        val state: NotesUiState,
        val offer: Offer,
    )

    private var revision = 0L
    private var live: LiveOffer<Caller>? = null

    fun offer(caller: Caller): Offer? {
        val state = store.uiState.value
        if (state.editingNoteId != null) {
            invalidate()
            return null
        }
        val current = live
        if (current != null && current.caller === caller && current.state === state) return current.offer
        val issued = Offer(
            revision = ++revision,
            searchId = UUID.randomUUID().toString(),
            layoutId = UUID.randomUUID().toString(),
            layoutLabel = notesLayoutLabel(state.isGridMode),
        )
        live = LiveOffer(caller, state, issued)
        return issued
    }

    fun perform(caller: Caller, actionId: String, input: NotesScreenInput): Boolean {
        val current = live ?: return false
        if (current.caller !== caller || current.state !== store.uiState.value) return false
        return when {
            actionId == current.offer.searchId && input is NotesScreenInput.Fill -> {
                if (input.value.length > 4000 ||
                    input.value.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }
                ) return false
                invalidate()
                store.updateSearch(input.value)
                store.uiState.value.searchQuery == input.value
            }
            actionId == current.offer.layoutId && input == NotesScreenInput.Press -> {
                invalidate()
                store.toggleLayoutMode()
                store.uiState.value.isGridMode != current.state.isGridMode
            }
            else -> false
        }
    }

    fun invalidate() {
        live = null
    }
}
