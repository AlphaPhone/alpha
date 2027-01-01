package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.WithholdScreen
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun canLeaveNewChat(
    draft: NewChatDraft,
    latest: MessageDraft?,
    saved: MessageDraft?,
    ready: Boolean,
    failed: Boolean,
    conflict: Boolean,
): Boolean = ready && !failed && !conflict && latest != null && latest === saved &&
    latest.pending == null && latest.text == draft.encodeFields()

/** The form stays recoverable until the opened conversation holds this exact text on disk. */
internal class NewChatHandoff(
    private val owner: String,
    private val visit: Long,
    private val target: String,
    private val text: String,
    private val revision: String,
) {
    fun forConversation(id: DraftIdentity, currentVisit: Long): NewChatHandoff? =
        takeIf { currentVisit == visit && id.owner == owner && id.target == target && id.address.isNotBlank() }

    fun retireIfSaved(saved: MessageDraft, clear: (DraftIdentity, MessageDraft) -> Unit) {
        if (saved.revision == null || saved.pending != null || saved.text != text || text.isBlank()) return
        clear(DraftIdentity(owner, ""), MessageDraft(revision = revision))
    }
}

internal class MessageDraftEditor(
    context: Context,
    val id: DraftIdentity,
    private var handoff: NewChatHandoff? = null,
) {
    private val appContext = context.applicationContext
    private val repository = MessageDrafts.open(appContext)
    private var persisted = MessageDraft()
    @Volatile private var latest: MessageDraft? = null
    var ready by mutableStateOf(false)
    var reload by mutableIntStateOf(0)
    var conflict by mutableStateOf<MessageDraft?>(null)
    var failure by mutableStateOf<String?>(null)
    private var savedEdit by mutableStateOf<MessageDraft?>(null, referentialEqualityPolicy())
    var discarding by mutableStateOf(false)
        private set

    val canSave get() = ready && !discarding && conflict == null && failure == null

    fun mayLeave(draft: NewChatDraft): Boolean = canLeaveNewChat(
        draft, latest, savedEdit, ready && !discarding, failure != null, conflict != null,
    )

    fun handoff(draft: NewChatDraft, visit: Long): NewChatHandoff? {
        if (id.address.isNotEmpty() || !mayLeave(draft)) return null
        val revision = persisted.revision ?: return null
        val address = draft.phoneNumber.ifBlank { draft.recipient }.trim()
        if (CarrierSend.recipients(address) == null) return null
        return NewChatHandoff(id.owner, visit, DraftIdentity(id.owner, address).target, draft.message.trim(), revision)
    }

    private fun retireSource() {
        handoff?.retireIfSaved(persisted) { source, deletion ->
            try {
                repository.save(source, deletion, writePictures = false)
                handoff = null
            } catch (_: DraftConflict) {
                handoff = null
            } catch (_: SQLiteException) {
                return@retireIfSaved
            }
        }
    }

    suspend fun discardNewChat(): Boolean {
        if (!ready || discarding || conflict != null || latest?.pending != null) return false
        discarding = true
        latest = null
        savedEdit = null
        try {
            val result = MessageDrafts.writes.async {
                runCatching {
                    if (persisted.revision != null) {
                        repository.save(id, MessageDraft(revision = persisted.revision), writePictures = false)
                    }
                    persisted = MessageDraft()
                }
            }.await()
            if (result.isFailure) {
                if (result.exceptionOrNull() is DraftConflict) ready = false
                failure = "Could not discard the draft. Retry before closing."
                return false
            }
            failure = null
            return true
        } finally {
            discarding = false
        }
    }

    private fun readDraft(): MessageDraft =
        repository.read(id) { CarrierJournal.open(appContext).status(it) } ?: MessageDraft()

    suspend fun load(): MessageDraft? = MessageDrafts.writes.async {
        persisted = readDraft()
        retireSource()
        latest = persisted
        persisted
    }.await().also { savedEdit = it }

    fun edit(text: String, pictures: List<MmsPicture>) {
        if (!canSave) return
        val last = latest
        if (last?.pending != null || last?.text == text && last.pictures == pictures) return
        val next = MessageDraft(text, pictures)
        latest = next
        savedEdit = null
        MessageDrafts.writes.launch {
            if (latest !== next) return@launch
            val result = runCatching {
                val revision = repository.save(id, next.copy(revision = persisted.revision), persisted.pictures != pictures)
                persisted = next.copy(revision = revision)
                retireSource()
            }
            val saved = if (result.exceptionOrNull() is DraftConflict) runCatching { readDraft() }.getOrNull() else null
            withContext(Dispatchers.Main) {
                if (latest !== next) return@withContext
                if (saved != null) conflict = saved
                else if (result.isFailure) failure = "Draft not saved. Check storage and shorten the draft, then retry."
                else savedEdit = next
            }
        }
    }

    fun retry() {
        if (!ready) reload++
        savedEdit = null
        latest = null
        failure = null
    }

    fun choose(snapshot: MessageDraft, useSaved: Boolean) {
        persisted = snapshot
        latest = if (useSaved) snapshot else null
        savedEdit = latest
        conflict = null
        ready = true
    }

    suspend fun seal(request: CarrierSend): Boolean = MessageDrafts.writes.async {
        val draft = persisted
        if (draft.empty || draft.pending != null || draft.text.trim() != request.text || draft.pictures != request.pictures) {
            return@async false
        }
        val pending = draft.copy(pending = request.operation)
        val revision = repository.save(id, pending, writePictures = false)
        persisted = pending.copy(revision = revision)
        latest = persisted
        true
    }.await()

    suspend fun settle(operation: String, clear: Boolean) = MessageDrafts.writes.async {
        repository.settle(operation, clear)
        persisted = if (clear) MessageDraft() else persisted.copy(pending = null)
        latest = persisted
    }.await()
}

@Composable
internal fun SavedMessageDrafts(owner: String, open: (String) -> Unit) = key(owner) {
    val context = LocalContext.current
    val repository = remember { MessageDrafts.open(context) }
    var addresses by remember { mutableStateOf(emptyList<String>()) }
    var visible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(owner) {
        repository.changes.collectLatest {
            val loaded = withContext(Dispatchers.IO) { runCatching { repository.addresses(owner) } }
            addresses = loaded.getOrDefault(emptyList())
            error = loaded.isFailure
        }
    }
    if (error) Text("Could not read saved drafts.")
    if (addresses.isNotEmpty()) {
        val title = if (owner == DEVICE_DRAFTS) "Device drafts" else "Saved drafts"
        TextButton(onClick = { visible = true }) { Text("$title · ${addresses.size}") }
        if (visible) {
            WithholdScreen()
            AlertDialog(
                onDismissRequest = { visible = false },
                title = { Text(title) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        addresses.forEach { address ->
                            TextButton(onClick = { visible = false; open(address) }) { Text(address.ifEmpty { "New conversation" }) }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { visible = false }) { Text("Close") } },
            )
        }
    }
}

internal const val DEVICE_DRAFTS = "device"

@Composable
internal fun rememberNewChatEditor(
    owner: String,
    draft: NewChatDraft,
    visible: Boolean,
    change: (NewChatField, String) -> NewChatDraft?,
): MessageDraftEditor = key(owner, draft.visit) {
    val context = LocalContext.current
    val editor = remember { MessageDraftEditor(context, DraftIdentity(owner, "")) }
    val encoded = remember(draft) { draft.encodeFields() }
    val latest by rememberUpdatedState(encoded)
    var restoring by remember { mutableStateOf<String?>(null) }
    fun restore(saved: MessageDraft) {
        val snapshot = decodeNewDraft(saved.text)
        restoring = snapshot.encodeFields()
        for (field in NewChatField.entries) change(field, snapshot.value(field))
        editor.choose(saved, true)
    }
    LaunchedEffect(editor, editor.reload) {
        runCatching {
            val saved = editor.load()
            when {
                saved == null || saved.empty || saved.text == latest -> editor.ready = true
                latest.isEmpty() -> restore(saved)
                else -> editor.conflict = saved
            }
        }.onFailure { editor.failure = "Could not read the saved conversation." }
    }
    val canSave = editor.canSave
    SideEffect {
        if (restoring == encoded) restoring = null
        if (canSave && restoring == null) editor.edit(encoded, emptyList())
    }
    if (visible) editor.conflict?.let { saved ->
        WithholdScreen()
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Choose a new conversation draft") },
            text = { Text("A saved draft has a different recipient or message.") },
            confirmButton = { TextButton(onClick = { restore(saved) }) { Text("Use saved draft") } },
            dismissButton = { TextButton(onClick = { editor.choose(saved, false) }) { Text("Keep current draft") } },
        )
    }
    editor
}
