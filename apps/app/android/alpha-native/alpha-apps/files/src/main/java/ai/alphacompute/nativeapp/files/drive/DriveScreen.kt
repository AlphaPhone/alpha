package ai.alphacompute.nativeapp.files.drive

import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.rememberAppBarOwnerInsets
import ai.alphacompute.nativeapp.files.FilesOrganizer
import ai.alphacompute.nativeapp.files.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.text.format.Formatter
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

// spec/app/drive/index.md, "Story: Browse my Google Drive"
internal data class DriveAccessPrompt(
    val text: String,
    val loading: Boolean,
    val action: String = "Account settings",
    val retryOnly: Boolean = false,
)

internal fun driveAccessPrompt(state: DriveState?, connecting: Boolean, signInRequired: Boolean = false): DriveAccessPrompt? = when {
    state == null && signInRequired -> DriveAccessPrompt("Sign in to Alpha", false)
    state == null && connecting -> DriveAccessPrompt("Connecting to Alpha…", true)
    state == null -> DriveAccessPrompt("Alpha isn’t ready", false, "Account settings")
    state.account != null -> null
    state.busy -> DriveAccessPrompt("Checking Drive access…", true)
    state.accounts.isNotEmpty() -> null
    state.recovery == DriveRecovery.RETRY -> DriveAccessPrompt("Couldn’t reach Drive.", false, "Try again", retryOnly = true)
    state.recovery == DriveRecovery.VERIFY_MAIL && state.message != null -> DriveAccessPrompt(state.message, false, "Verify in Settings")
    state.message != null -> DriveAccessPrompt(state.message, false)
    state.linkedEmails.isNotEmpty() -> DriveAccessPrompt(
        if (state.linkedEmails.size == 1) state.linkedEmails.single() ?: "Google account connected."
        else "Choose a linked Google account in Settings.",
        false, "Allow Drive access",
    )
    else -> DriveAccessPrompt("Connect a Google account to see your files.", false, "Connect Google")
}

@Composable
private fun DriveAccessPanel(prompt: DriveAccessPrompt, retry: () -> Unit, settings: () -> Unit) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(rememberAppBarOwnerInsets(Unit))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            AlphaEditorialTitle("Drive", Modifier.weight(1f))
            if (!prompt.loading && !prompt.retryOnly) {
                IconButton(onClick = retry) { Icon(Icons.Rounded.Refresh, contentDescription = "Refresh") }
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            if (prompt.loading) {
                CircularProgressIndicator(Modifier.size(28.dp))
            } else {
                Icon(
                    painterResource(R.drawable.ic_drive_foreground),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(84.dp),
                )
            }
            Text(
                prompt.text,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            if (!prompt.loading) {
                Button(onClick = if (prompt.retryOnly) retry else settings, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(prompt.action)
                }
            }
        }
    }
}

@Composable
internal fun DriveScreen(
    store: DriveStore?, connecting: Boolean, retry: () -> Unit, settings: () -> Unit, signInRequired: Boolean,
) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val shown = store?.state?.collectAsState()?.value
            if (store != null && shown != null) {
                BackHandler(shown.canGoBack || shown.writing) { store.back(shown) }
            }
            val prompt = driveAccessPrompt(shown, connecting, signInRequired)
            if (prompt != null) {
                DriveAccessPanel(prompt, { if (store == null) retry() else store.connect() }, settings)
                return@Column
            }
            if (store == null || shown == null) return@Column
            val account = shown.account
            if (account == null) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Drive", style = MaterialTheme.typography.headlineMedium)
                    Text(shown.message ?: "Choose a Google account")
                    shown.accounts.forEach { item ->
                        Button(onClick = { store.choose(shown, item) }) { Text(item.email) }
                    }
                    TextButton(onClick = store::connect) { Text("Refresh") }
                    TextButton(onClick = settings) { Text("Account settings") }
                }
                return@Column
            }
            key(account) {
                DriveHeader(shown, store, settings)
                if (shown.undo) {
                    Button(onClick = { store.back(shown) }) { Text("Undo move to trash") }
                    Text("Moving to trash in 5 seconds…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                } else if (shown.selection.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        Text("${shown.selection.size} selected")
                        TextButton(onClick = { store.back(shown) }) { Text("Clear") }
                        DriveAction.entries.forEach { action ->
                            val count = shown.targets(action).size
                            if (count > 0) TextButton(
                                onClick = { store.reviewSelection(shown, action) }, enabled = !shown.busy,
                            ) { Text("${action.label} ($count)") }
                        }
                    }
                }
                if (shown.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                shown.message?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                }
                val item = shown.selected
                val preview = shown.preview
                when {
                    preview != null -> DriveViewer(preview)
                    item != null -> DriveDetails(shown, item, store)
                    else -> DriveBrowser(shown, store)
                }
                shown.review?.let { review ->
                    DriveConfirmation(review, { store.back(shown) }) { store.confirm(shown, it) }
                }
            }
        }
    }
}

@Composable
private fun DriveHeader(state: DriveState, store: DriveStore, settings: () -> Unit) {
    val account = state.account ?: return
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (state.canGoBack) {
            IconButton(onClick = { store.back(state) }, enabled = !state.writing) {
                Icon(Icons.Rounded.ChevronLeft, "Back")
            }
        }
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(enabled = !state.writing && !state.undo) { menu = true },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(if (state.preview != null) state.selected?.name ?: "Drive" else "Drive", style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(account.email, modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (account.writable) "  ▾" else " · Read only  ▾",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                state.accounts.forEach { item ->
                    DropdownMenuItem(text = { Text(item.email) }, onClick = {
                        menu = false
                        store.choose(state, item)
                    })
                }
                DropdownMenuItem(text = { Text("Account settings") }, onClick = {
                    menu = false
                    settings()
                })
            }
        }
        if (state.canCreate) {
            IconButton(onClick = { store.review(state, DriveAction.CREATE) }, enabled = !state.busy) {
                Icon(Icons.Rounded.Add, "New folder")
            }
        }
        IconButton(onClick = { store.navigate(state, state.location) }, enabled = !state.busy && !state.undo) {
            Icon(Icons.Rounded.Refresh, "Refresh files")
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DriveBrowser(state: DriveState, store: DriveStore) {
    val location = state.location
    val focus = LocalFocusManager.current
    var search by remember { mutableStateOf(location.search) }
    LaunchedEffect(location.section, location.search) { if (search.trim() != location.search) search = location.search }
    var editing by remember(location) { mutableStateOf(false) }
    var filtersOpen by remember(location) { mutableStateOf(false) }
    var grid by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(state)
    val scroll = rememberLazyGridState()
    fun submit(filters: DriveFilters, explicit: Boolean) {
        val target = current
        if (target.location != location || target.review != null || target.undo || target.selection.isNotEmpty()) return
        if (explicit) focus.clearFocus()
        editing = false
        if (search.isNotBlank() || filters.active) {
            store.navigate(target, DriveLocation(
                DriveSection.SEARCH, search = search.trim(), filters = filters, startedAt = ZonedDateTime.now(),
            ))
        } else if (location.searching) store.navigate(target, DriveLocation())
    }
    LaunchedEffect(editing, search, filtersOpen) {
        if (!editing || filtersOpen) return@LaunchedEffect
        delay(400)
        submit(location.filters, false)
    }
    if (filtersOpen) {
        DriveFilterDialog(location.filters, onCancel = { filtersOpen = false }) {
            filtersOpen = false
            submit(it, true)
        }
    }
    LaunchedEffect(location) { scroll.scrollToItem(0) }
    LazyVerticalGrid(
        state = scroll,
        columns = if (grid) GridCells.Adaptive(148.dp) else GridCells.Fixed(1),
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search, onValueChange = { if (it.length <= 512 && it.none(Char::isISOControl)) {
                        search = it
                        editing = true
                    } },
                    label = { Text("Search Drive") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit(location.filters, true) }),
                    trailingIcon = {
                        IconButton(onClick = { submit(location.filters, true) }, enabled = search.isNotBlank() || location.filters.active) { Icon(Icons.Rounded.Search, "Search") }
                    },
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = location.filters.active,
                        onClick = { filtersOpen = true },
                        label = { Text(if (location.filters.active) "Filters on" else "Filters") },
                    )
                    DriveSection.entries.filter { it != DriveSection.SEARCH }.forEach { section ->
                        FilterChip(
                            selected = section == location.section,
                            onClick = { store.navigate(state, DriveLocation(section)) },
                            label = { Text(section.title) },
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(location.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!location.drives && (location.search.isEmpty() || location.folder != null)) {
                        Box {
                            TextButton(onClick = { sortMenu = true }) {
                                Text(location.sort?.let { it.title + if (location.descending) " ↓" else " ↑" } ?: "Sort")
                            }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                DriveSort.entries.forEach { sort ->
                                    DropdownMenuItem(text = { Text(sort.title) }, onClick = {
                                        sortMenu = false
                                        val desc = if (location.sort == sort) !location.descending else sort != DriveSort.NAME
                                        store.navigate(state, location.copy(sort = sort, descending = desc))
                                    })
                                }
                            }
                        }
                    }
                    IconButton(onClick = { grid = !grid }) {
                        if (grid) Icon(Icons.AutoMirrored.Rounded.ViewList, "List view")
                        else Icon(Icons.Rounded.GridView, "Grid view")
                    }
                }
                if (location.folders.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { store.navigate(state, location.copy(folders = emptyList())) }) {
                            Text(location.section.title)
                        }
                        location.folders.dropLast(1).forEachIndexed { index, folder ->
                            TextButton(onClick = { store.navigate(state, location.copy(folders = location.folders.take(index + 1))) }) {
                                Text("› " + folder.name)
                            }
                        }
                    }
                }
                state.quota?.let { quota ->
                    val limit = quota.limit?.let { " of " + displaySize(it) }.orEmpty()
                    Text(displaySize(quota.used) + limit + " used")
                }
                if (location.searching && location.filters.type.local) {
                    Text("Filtering ${location.filters.type.title.lowercase()} on each page. Load more to check later results.")
                }
                if (state.incomplete) Text("Drive returned incomplete results. Refine your search.")
                if (!state.busy && state.message == null && state.items.isEmpty() && state.next == null && !state.incomplete) {
                    Text(if (location.section == DriveSection.SEARCH) "No matches" else "No items")
                }
            }
        }
        items(state.items, key = { it.id }) { item ->
            val chosen = item.id in state.selection
            Surface(
                color = if (chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.semantics { selected = chosen }.combinedClickable(
                    enabled = !state.busy && !state.undo,
                    onLongClickLabel = "Select item",
                    onLongClick = if (state.canSelect) ({ store.select(state, item) }) else null,
                    onClick = {
                        if (state.selection.isEmpty()) store.open(state, item) else store.select(state, item)
                    },
                ),
            ) {
                Row(Modifier.heightIn(min = 64.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!grid) {
                        Icon(if (item.folder) Icons.Outlined.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile,
                            contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                    Column(Modifier.weight(1f).padding(8.dp)) {
                        Text((if (item.starred) "★ " else "") + item.name, maxLines = if (grid) 3 else 2,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        Text(if (item.folder) item.fileType() else item.size?.let { displaySize(it) } ?: item.fileType(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (state.selection.isNotEmpty()) {
                        Text(if (chosen) "✓" else "○", Modifier.padding(end = 12.dp))
                    } else if (item.folder && !item.trashed && !location.drives) {
                        IconButton(onClick = { store.open(state, item, details = true) }, enabled = !state.busy) {
                            Icon(Icons.Rounded.Info, "Details for " + item.name)
                        }
                    }
                }
            }
        }
        if (state.next != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { store.more(state) }, enabled = !state.busy) { Text("Load more") }
            }
        }
    }
}

@Composable
private fun displaySize(bytes: Long) = Formatter.formatShortFileSize(LocalContext.current, bytes)

internal fun DriveEntry.fileType(): String = when {
    folder -> "Folder"
    mime == "application/vnd.google-apps.document" -> "Google Docs"
    mime == "application/vnd.google-apps.spreadsheet" -> "Google Sheets"
    mime == "application/vnd.google-apps.presentation" -> "Google Slides"
    mime == "application/vnd.google-apps.drawing" -> "Google Drawings"
    mime == "application/pdf" -> "PDF"
    mime == "text/plain" -> "Plain text"
    mime == "text/csv" -> "CSV"
    mime == "text/html" || mime == "application/xhtml+xml" -> "HTML"
    mime == "application/json" -> "JSON"
    mime.startsWith("image/") -> "Image"
    mime.startsWith("audio/") -> "Audio"
    mime.startsWith("video/") -> "Video"
    mime.startsWith("text/") -> "Text"
    else -> "File"
}

internal fun DriveEntry.modifiedLabel(): String? {
    val raw = modified ?: return null
    val time = runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() ?: return null
    return time.takeIf { it > 0 }?.let(FilesOrganizer::formatDateTime)
}

@Composable
private fun DriveDetails(state: DriveState, item: DriveEntry, store: DriveStore) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(item.name, style = MaterialTheme.typography.titleLarge)
        val size = if (item.folder) null else item.size?.let { displaySize(it) }
        Text(listOfNotNull(item.fileType(), size).joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        item.owner?.let { Text("Owner · $it") }
        item.modifiedLabel()?.let { Text("Modified · $it") }
        if (item.trashed) Text("In trash")
        if (!state.undo) {
            if (item.format() != null) {
                Button(onClick = { store.preview(state) }, enabled = !state.busy) { Text("Preview") }
            } else if (!item.folder && !item.trashed) Text("Preview unavailable for this file or permission.")
            if (state.account?.writable == true) {
                DriveAction.entries.filter { it != DriveAction.CREATE && item.can(it) }.forEach { action ->
                    TextButton(onClick = { store.review(state, action) }, enabled = !state.busy) { Text(action.label) }
                }
            }
        }
        item.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun DriveConfirmation(review: DriveReview, cancel: () -> Unit, confirm: (String) -> Unit) {
    var name by remember(review) { mutableStateOf(review.name) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(review.action.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(review.account.email)
                review.targets.forEach { item -> Text(item.name) }
                if (review.action == DriveAction.CREATE || review.action == DriveAction.RENAME) {
                    OutlinedTextField(value = name, onValueChange = { if (it.length <= 255) name = it },
                        label = { Text("Name") }, singleLine = true)
                }
                if (review.action == DriveAction.TRASH) Text("You’ll have 5 seconds to undo.")
            }
        },
        confirmButton = {
            Button(onClick = { confirm(name) }, enabled = review.copy(name = name).valid) { Text(review.action.label) }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}

@Composable
private fun DriveFilterDialog(initial: DriveFilters, onCancel: () -> Unit, apply: (DriveFilters) -> Unit) {
    var filters by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Search filters") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Type")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DriveType.entries.forEach { type ->
                        FilterChip(filters.type == type, { filters = filters.copy(type = type) }, { Text(type.title) })
                    }
                }
                OutlinedTextField(
                    value = filters.owner,
                    onValueChange = { if (it.length <= 254) filters = filters.copy(owner = it) },
                    label = { Text("Owner email") }, singleLine = true, isError = !filters.valid,
                )
                Text("Modified")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DrivePeriod.entries.forEach { period ->
                        FilterChip(filters.period == period, { filters = filters.copy(period = period) }, { Text(period.title) })
                    }
                }
                TextButton(onClick = { filters = DriveFilters() }) { Text("Clear filters") }
            }
        },
        confirmButton = { Button(onClick = { apply(filters) }, enabled = filters.valid) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
