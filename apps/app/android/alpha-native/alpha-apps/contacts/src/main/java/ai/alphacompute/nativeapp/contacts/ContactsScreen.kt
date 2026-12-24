package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.screen.MountedSearchPill
import ai.alphacompute.nativeapp.common.screen.showsItem
import ai.alphacompute.nativeapp.common.ui.rememberAppBarOwnerInsets
import ai.alphacompute.nativeapp.common.ui.rememberOwnerIme
import ai.alphacompute.nativeapp.common.ui.AlphaBrandBlue
import ai.alphacompute.nativeapp.common.ui.AlphaEditorialTitle
import ai.alphacompute.nativeapp.common.ui.AlphaSegmentedFilterRail
import ai.alphacompute.nativeapp.common.ui.ContactPhotoAvatar
import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ContactsScreen(
    uiState: ContactsUiState,
    placements: ContactsPlacements,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onScreenRendered: (Boolean) -> Unit,
    onFilterChange: (ContactsFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectContact: (ContactRecord) -> Unit,
    onCloseDetail: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onNewContact: () -> Unit,
    onEditContact: (String) -> Unit,
    onDraftFieldChange: (Long, ContactDraftField, String) -> Unit,
    onDraftPhoneKindChange: (Long, PhoneKind) -> Unit,
    onDraftEmailKindChange: (Long, EmailKind) -> Unit,
    onDraftToggleFavorite: (Long) -> Unit,
    onCloseDraft: (Long) -> Unit,
    onSaveDraft: (Long) -> Unit,
    onRequestDelete: (String) -> Unit,
    onCancelDelete: () -> Unit,
    onConfirmDelete: (String) -> Unit,
    onSelectDisambiguation: (String) -> Unit,
    onDismissDisambiguation: () -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String) -> Unit,
    onEmailAddress: (String) -> Unit,
    onShareContact: (ContactRecord) -> Unit,
    onAskAlpha: (String) -> Unit,
    accessAsked: Boolean,
    onRequestPermissions: () -> Unit,
    onDismissStatusBanner: () -> Unit,
) {
    val activeToast = uiState.statusBanner?.trim()?.takeIf { it.isNotEmpty() }
    val toastVisibility = remember { MutableTransitionState(false) }
    toastVisibility.targetState = activeToast != null
    val screenClear = toastVisibility.isIdle && !toastVisibility.currentState && !toastVisibility.targetState
    SideEffect { onScreenRendered(screenClear) }
    var renderedToast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(activeToast) {
        if (activeToast != null) {
            renderedToast = activeToast
            delay(2_800L)
            onDismissStatusBanner()
        }
    }

    val draft = uiState.draft
    val selected = uiState.selectedContact
    val pendingDelete = uiState.pendingDeleteContact
    val pendingDisambiguation = uiState.pendingDisambiguation

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            draft != null -> ContactEditorScreen(
                draft = draft,
                placements = placements,
                onFieldChange = { field, value -> onDraftFieldChange(draft.visit, field, value) },
                onPhoneKindChange = { onDraftPhoneKindChange(draft.visit, it) },
                onEmailKindChange = { onDraftEmailKindChange(draft.visit, it) },
                onToggleFavorite = { onDraftToggleFavorite(draft.visit) },
                onClose = { onCloseDraft(draft.visit) },
                onSave = { onSaveDraft(draft.visit) },
            )
            selected != null -> ContactDetailScreen(
                contact = selected,
                placements = placements,
                onBack = onCloseDetail,
                onToggleFavorite = { onToggleFavorite(selected.id) },
                onEdit = { onEditContact(selected.id) },
                onRequestDelete = { onRequestDelete(selected.id) },
                onCallNumber = onCallNumber,
                onMessageNumber = onMessageNumber,
                onEmailAddress = onEmailAddress,
                onShareContact = { onShareContact(selected) },
            )
            else -> ContactsDirectoryScreen(
                uiState = uiState,
                placements = placements,
                onSearchPillPlaced = onSearchPillPlaced,
                onFilterChange = onFilterChange,
                onSearchChange = onSearchChange,
                onSelectContact = onSelectContact,
                onToggleFavorite = onToggleFavorite,
                onCallNumber = onCallNumber,
                onMessageNumber = onMessageNumber,
                onNewContact = onNewContact,
                accessAsked = accessAsked,
                onRequestPermissions = onRequestPermissions,
            )
        }

        if (pendingDisambiguation != null) {
            AlphaContactDisambiguationSheet(
                disambiguation = pendingDisambiguation,
                onSelect = onSelectDisambiguation,
                onDismiss = onDismissDisambiguation,
            )
        }

        if (pendingDelete != null) {
            AlphaDeleteContactSheet(
                contact = pendingDelete,
                onConfirm = { onConfirmDelete(pendingDelete.id) },
                onDismiss = onCancelDelete,
            )
        }

        val darkTheme = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme()
        AnimatedVisibility(
            visibleState = toastVisibility,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 20.dp, end = 20.dp),
        ) {
            val toastText = activeToast ?: renderedToast.orEmpty()
            if (toastText.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (darkTheme) Color.White else Color.Black,
                    contentColor = if (darkTheme) Color.Black else Color.White,
                    shadowElevation = 8.dp,
                    modifier = Modifier.clickable(onClick = onDismissStatusBanner),
                ) {
                    Text(
                        text = toastText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Modifier.trackContactPlacement(
    placements: ContactsPlacements,
    placement: ContactsPlacement,
    current: () -> Boolean = { true },
): Modifier {
    val mount = remember(placements, placement) { Any() }
    val check = rememberUpdatedState(current)
    DisposableEffect(placements, placement, mount) {
        onDispose { placements.report(placement, mount, null) }
    }
    return onGloballyPositioned { placements.report(placement, mount, it) { check.value() } }
}

@Composable
private fun AlphaDeleteContactSheet(
    contact: ContactRecord,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                Spacer(modifier = Modifier.height(18.dp))
                ContactPhotoAvatar(
                    name = contact.displayName,
                    size = 56.dp,
                    contactId = contact.numericContactId,
                    photoUri = contact.photoUri,
                    photoThumbnailUri = contact.photoThumbnailUri,
                    phoneNumber = contact.primaryPhone,
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Delete contact?",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Remove ${contact.displayName} from your contacts? This cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text(CANCEL_DRAFT_LABEL, color = MaterialTheme.colorScheme.onSurface)
                    }
                    Button(
                        onClick = onConfirm,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text("Delete")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun AlphaContactDisambiguationSheet(
    disambiguation: PendingContactDisambiguation,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Choose contact",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${disambiguation.choices.size} contacts match \"${disambiguation.query}\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(14.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    items(
                        items = disambiguation.choices,
                        key = { "${it.contact.id}|${it.phone?.number.orEmpty()}" },
                    ) { choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(choice.contact.id) }
                                .padding(horizontal = 4.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ContactPhotoAvatar(
                                name = choice.contact.displayName,
                                size = 42.dp,
                                contactId = choice.contact.numericContactId,
                                photoUri = choice.contact.photoUri,
                                photoThumbnailUri = choice.contact.photoThumbnailUri,
                                phoneNumber = choice.phone?.number ?: choice.contact.primaryPhone,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = choice.contact.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val detail = choice.phone?.let { "${it.number} \u00B7 ${it.label}" }
                                    ?: choice.contact.subtitle
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onDismiss,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(CANCEL_DRAFT_LABEL, color = MaterialTheme.colorScheme.onSurface)
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

internal val CONTACTS_ASK_ALPHA_DOCK_CLEARANCE = 96.dp

private val DIRECTORY_TARGET = 48.dp
private val DIRECTORY_INSET = 16.dp
private val DIRECTORY_PHOTO = 44.dp
private val DIRECTORY_PHOTO_GAP = 8.dp

// spec/app/contacts/index.md, "Story: Browse my contacts"
private fun directoryShowsPhotos(rowWidth: Dp, picker: Boolean): Boolean {
    val actions = if (picker) 0.dp else DIRECTORY_TARGET * 2
    return rowWidth - actions >= DIRECTORY_INSET + DIRECTORY_PHOTO + DIRECTORY_PHOTO_GAP + 96.dp
}

@Composable
internal fun ContactsDirectoryScreen(
    uiState: ContactsUiState,
    placements: ContactsPlacements,
    onSearchPillPlaced: (MountedSearchPill, Boolean) -> Unit,
    onFilterChange: (ContactsFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectContact: (ContactRecord) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String) -> Unit,
    onNewContact: () -> Unit,
    accessAsked: Boolean,
    onRequestPermissions: () -> Unit,
) {
    val filtered = remember(uiState.contacts, uiState.filter, uiState.searchQuery) {
        ContactsOrganizer.filterContacts(uiState.contacts, uiState.filter, uiState.searchQuery)
    }
    val grouped = remember(filtered) { ContactsOrganizer.groupAlphabetically(filtered) }
    val letters = remember(grouped) { ContactsOrganizer.availableIndexLetters(grouped) }
    val showFavoritesStrip = uiState.filter == ContactsFilter.ALL &&
        uiState.searchQuery.isBlank() &&
        uiState.favoriteContacts.isNotEmpty()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val letterItemPositions = remember(grouped, showFavoritesStrip) {
        val map = HashMap<Char, Int>()
        var cursor = if (showFavoritesStrip) 1 else 0
        for ((letter, sectionItems) in grouped) {
            map[letter] = cursor
            cursor += 1 + sectionItems.size
        }
        map
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .windowInsetsPadding(rememberOwnerIme(placements))
                .trackContactPlacement(placements, ContactsPlacement.Viewport(ContactsRegion.DIRECTORY)),
        ) {
            val showSearchRow = uiState.dataSource != ContactsDataSource.PERMISSION_REQUIRED || uiState.contacts.isNotEmpty()
            if (uiState.isPickerMode || !showSearchRow) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AlphaEditorialTitle(
                        text = if (uiState.isPickerMode) "Pick contact" else "Contacts",
                        modifier = Modifier.weight(1f),
                    )
                    if (!uiState.isPickerMode) {
                        IconButton(
                            onClick = onNewContact,
                            modifier = Modifier.trackContactPlacement(placements, ContactsPlacement.Button.NEW),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = NEW_CONTACT_LABEL,
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }

            if (showSearchRow) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp,
                            end = if (uiState.isPickerMode) 16.dp else 8.dp,
                            top = if (uiState.isPickerMode) 2.dp else 8.dp,
                            bottom = 4.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    MaterialPillSearchBar(
                        query = uiState.searchQuery,
                        onQueryChange = onSearchChange,
                        placeholder = CONTACTS_SEARCH_LABEL,
                        modifier = Modifier.weight(1f),
                        onPlaced = onSearchPillPlaced,
                    )
                    if (!uiState.isPickerMode) {
                        IconButton(
                            onClick = onNewContact,
                            modifier = Modifier.trackContactPlacement(placements, ContactsPlacement.Button.NEW),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = NEW_CONTACT_LABEL,
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }

                if (uiState.favoriteContacts.isNotEmpty() || uiState.filter == ContactsFilter.FAVORITES) {
                    Spacer(modifier = Modifier.height(8.dp))
                    AlphaSegmentedFilterRail(
                        items = ContactsFilter.entries,
                        selected = uiState.filter,
                        labelOf = { it.label },
                        badgeOf = { f ->
                            if (f == ContactsFilter.FAVORITES) uiState.favoriteContacts.size else uiState.contacts.size
                        },
                        onSelect = onFilterChange,
                        modifier = Modifier.padding(horizontal = 16.dp)
                            .trackContactPlacement(placements, ContactsPlacement.Button.FILTERS),
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
            }

            when {
                uiState.dataSource == ContactsDataSource.PERMISSION_REQUIRED && uiState.contacts.isEmpty() -> {
                    ContactsPermissionEmptyState(
                        placements = placements,
                        asked = accessAsked,
                        onGrantClick = onRequestPermissions,
                    )
                }
                filtered.isEmpty() -> {
                    ContactsEmptyState(
                        isSearching = uiState.searchQuery.isNotBlank(),
                        isFavoritesFilter = uiState.filter == ContactsFilter.FAVORITES,
                        isPickerMode = uiState.isPickerMode,
                        onCreateNew = onNewContact,
                        onClearSearch = { onSearchChange("") },
                    )
                }
                else -> {
                    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val indexWidth = if (letters.size > 1) DIRECTORY_TARGET else 0.dp
                        val showPhotos = directoryShowsPhotos(maxWidth - indexWidth, uiState.isPickerMode)
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 0.dp,
                                end = indexWidth,
                                bottom = 112.dp,
                            ),
                            modifier = Modifier.fillMaxSize()
                                .trackContactPlacement(placements, ContactsPlacement.Viewport(ContactsRegion.ROWS)),
                        ) {
                            if (showFavoritesStrip) {
                                item(key = "favorites-strip") {
                                    FavoritesQuickStrip(
                                        favorites = uiState.favoriteContacts,
                                        onSelectContact = onSelectContact,
                                    )
                                }
                            }
                            var rowCount = 0
                            for ((letter, sectionContacts) in grouped) {
                                val firstPosition = rowCount + 1
                                val firstItem = letterItemPositions.getValue(letter) + 1
                                rowCount += sectionContacts.size
                                item(key = "header-$letter") {
                                    Text(
                                        text = letter.toString(),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 1.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(
                                            start = 20.dp,
                                            top = 14.dp,
                                            bottom = 4.dp,
                                        ),
                                    )
                                }
                                itemsIndexed(sectionContacts, key = { _, contact -> contact.id }) { index, contact ->
                                    ContactDirectoryRow(
                                        contact = contact,
                                        modifier = Modifier.trackContactPlacement(
                                            placements, ContactsPlacement.Row(contact.id, firstPosition + index),
                                        ) { listState.showsItem(contact.id, firstItem + index) },
                                        isPickerMode = uiState.isPickerMode,
                                        showPhoto = showPhotos,
                                        onClick = { onSelectContact(contact) },
                                        onCall = { contact.primaryPhone?.let(onCallNumber) },
                                        onMessage = { contact.primaryPhone?.let(onMessageNumber) },
                                        onToggleFavorite = { onToggleFavorite(contact.id) },
                                    )
                                }
                            }
                        }

                        if (letters.size > 1) {
                            AlphabetIndexRail(
                                letters = letters,
                                onSelectLetter = { letter ->
                                    val idx = letterItemPositions[letter] ?: return@AlphabetIndexRail
                                    scope.launch { listState.animateScrollToItem(idx) }
                                },
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(top = 8.dp, bottom = CONTACTS_ASK_ALPHA_DOCK_CLEARANCE),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesQuickStrip(
    favorites: List<ContactRecord>,
    onSelectContact: (ContactRecord) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp)) {
        Text(
            text = "FAVORITES",
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, bottom = 10.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(favorites, key = { "fav-${it.id}" }) { contact ->
                Column(
                    modifier = Modifier
                        .width(64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectContact(contact) }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ContactPhotoAvatar(
                        name = contact.displayName,
                        size = 48.dp,
                        contactId = contact.numericContactId,
                        photoUri = contact.photoUri,
                        photoThumbnailUri = contact.photoThumbnailUri,
                        phoneNumber = contact.primaryPhone,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = contact.displayName.substringBefore(' '),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 20.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
    }
}

@Composable
private fun ContactDirectoryRow(
    contact: ContactRecord,
    modifier: Modifier,
    isPickerMode: Boolean,
    showPhoto: Boolean,
    onClick: () -> Unit,
    onCall: () -> Unit,
    onMessage: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = modifier
                .weight(1f)
                .clickable(onClickLabel = if (isPickerMode) "Pick contact" else "Open contact", onClick = onClick)
                .heightIn(min = 64.dp)
                .padding(start = DIRECTORY_INSET, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showPhoto) {
                ContactPhotoAvatar(
                    name = contact.displayName,
                    size = DIRECTORY_PHOTO,
                    contactId = contact.numericContactId,
                    photoUri = contact.photoUri,
                    photoThumbnailUri = contact.photoThumbnailUri,
                    phoneNumber = contact.primaryPhone,
                )
                Spacer(modifier = Modifier.width(DIRECTORY_PHOTO_GAP))
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = contact.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (contact.isFavorite) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = "Favorite",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                if (contact.subtitle.isNotBlank()) {
                    Text(
                        text = contact.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (!isPickerMode && contact.primaryPhone != null) {
            DirectoryAction(Icons.Outlined.Call, "Call ${contact.displayName}", onCall)
            DirectoryAction(Icons.AutoMirrored.Outlined.Message, "Message ${contact.displayName}", onMessage)
        } else if (!isPickerMode) {
            DirectoryAction(
                if (contact.isFavorite) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                if (contact.isFavorite) "Remove ${contact.displayName} from favorites" else "Add ${contact.displayName} to favorites",
                onToggleFavorite,
            )
        }
    }
    val textStart = if (showPhoto) DIRECTORY_INSET + DIRECTORY_PHOTO + DIRECTORY_PHOTO_GAP else DIRECTORY_INSET
    HorizontalDivider(
        modifier = Modifier.padding(start = textStart, end = 20.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

@Composable
private fun DirectoryAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(DIRECTORY_TARGET)) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun AlphabetIndexRail(
    letters: List<Char>,
    onSelectLetter: (Char) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.width(DIRECTORY_TARGET).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (letter in letters) {
            Box(
                modifier = Modifier
                    .size(DIRECTORY_TARGET)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = "Jump to $letter") { onSelectLetter(letter) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = letter.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ContactsPermissionEmptyState(
    placements: ContactsPlacements,
    asked: Boolean,
    onGrantClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp)
            .padding(bottom = CONTACTS_ASK_ALPHA_DOCK_CLEARANCE),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.People,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        var titleFits by remember { mutableStateOf(false) }
        Text(
            text = CONTACTS_PERMISSION_HEADING,
            onTextLayout = { titleFits = !it.hasVisualOverflow },
            modifier = if (titleFits) Modifier.trackContactPlacement(placements, ContactsPlacement.PermissionHeading) else Modifier,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Allow access to view and edit your phone contacts.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(22.dp))
        Button(
            onClick = onGrantClick,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = AlphaBrandBlue,
                contentColor = Color.White,
            ),
            contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
        ) {
            Text(if (asked) "Open Settings" else "Allow")
        }
    }
}

@Composable
private fun ContactsEmptyState(
    isSearching: Boolean,
    isFavoritesFilter: Boolean,
    isPickerMode: Boolean,
    onCreateNew: () -> Unit,
    onClearSearch: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp)
            .padding(bottom = CONTACTS_ASK_ALPHA_DOCK_CLEARANCE),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.People,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = when {
                isSearching -> "No matching contacts"
                isFavoritesFilter -> "No favorites yet"
                else -> "No contacts yet"
            },
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = when {
                isSearching -> "Try a different name, number, or email."
                isFavoritesFilter -> "Star a contact to pin them here."
                else -> "Add someone to store their number, email, and notes."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        if (isSearching) {
            OutlinedButton(
                onClick = onClearSearch,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text("Clear search", color = MaterialTheme.colorScheme.onSurface)
            }
        } else if (!isPickerMode) {
            Button(
                onClick = onCreateNew,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaBrandBlue,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.PersonAdd,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(NEW_CONTACT_LABEL)
            }
        }
    }
}

@Composable
private fun ContactDetailScreen(
    contact: ContactRecord,
    placements: ContactsPlacements,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String) -> Unit,
    onEmailAddress: (String) -> Unit,
    onShareContact: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .trackContactPlacement(placements, ContactsPlacement.Viewport(ContactsRegion.DETAIL))
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.trackContactPlacement(placements, ContactsPlacement.Button.BACK),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = CLOSE_CONTACT_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (contact.isFavorite) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (contact.isFavorite) "Remove favorite" else "Add favorite",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.trackContactPlacement(placements, ContactsPlacement.Button.EDIT),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = EDIT_CONTACT_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                IconButton(onClick = onRequestDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete contact",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ContactPhotoAvatar(
                    name = contact.displayName,
                    size = 84.dp,
                    contactId = contact.numericContactId,
                    photoUri = contact.photoUri,
                    photoThumbnailUri = contact.photoThumbnailUri,
                    phoneNumber = contact.primaryPhone,
                    preferHighRes = true,
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = contact.displayName,
                    fontFamily = FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 24.sp,
                    lineHeight = 30.sp,
                    letterSpacing = (-0.25).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                if (contact.jobTitle.isNotBlank() || contact.company.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = listOf(contact.jobTitle, contact.company)
                            .filter { it.isNotBlank() }
                            .joinToString(" \u00B7 "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DetailQuickActionTile(
                    icon = Icons.Outlined.Call,
                    label = "Call",
                    enabled = contact.primaryPhone != null,
                    primary = true,
                    onClick = { contact.primaryPhone?.let(onCallNumber) },
                    modifier = Modifier.weight(1f),
                )
                DetailQuickActionTile(
                    icon = Icons.AutoMirrored.Outlined.Message,
                    label = "Message",
                    iconDescription = contact.singlePhone?.let { "Send SMS to $it" },
                    enabled = contact.primaryPhone != null,
                    primary = false,
                    onClick = { contact.primaryPhone?.let(onMessageNumber) },
                    modifier = Modifier.weight(1f),
                )
                DetailQuickActionTile(
                    icon = Icons.Outlined.Email,
                    label = "Email",
                    enabled = contact.primaryEmail != null,
                    primary = false,
                    onClick = { contact.primaryEmail?.let(onEmailAddress) },
                    modifier = Modifier.weight(1f),
                )
                DetailQuickActionTile(
                    icon = Icons.Outlined.Share,
                    label = "Share",
                    enabled = true,
                    primary = false,
                    onClick = onShareContact,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (contact.phones.isNotEmpty()) {
                DetailSectionGroup(title = "PHONE") {
                    contact.phones.forEachIndexed { idx, phone ->
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClickLabel = "Call") { onCallNumber(phone.number) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (contact.singlePhone == null) {
                                Icon(
                                    imageVector = Icons.Outlined.Call,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = phone.number,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = phone.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (contact.singlePhone == null) {
                                IconButton(onClick = { onMessageNumber(phone.number) }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.Message,
                                        contentDescription = "Send SMS to ${phone.number}",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            if (contact.emails.isNotEmpty()) {
                DetailSectionGroup(title = "EMAIL") {
                    contact.emails.forEachIndexed { idx, email ->
                        if (idx > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClickLabel = "Email") { onEmailAddress(email.address) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (contact.singleEmail == null) {
                                Icon(
                                    imageVector = Icons.Outlined.Email,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = email.address,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = email.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            if (contact.company.isNotBlank() || contact.jobTitle.isNotBlank() || contact.address.isNotBlank() || contact.notes.isNotBlank()) {
                DetailSectionGroup(title = "DETAILS") {
                    var renderedRows = 0
                    if (contact.company.isNotBlank() || contact.jobTitle.isNotBlank()) {
                        DetailInfoRow(
                            icon = Icons.Outlined.Business,
                            label = "Organization",
                            value = listOf(contact.jobTitle, contact.company)
                                .filter { it.isNotBlank() }
                                .joinToString(" at "),
                        )
                        renderedRows++
                    }
                    if (contact.address.isNotBlank()) {
                        if (renderedRows > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            )
                        }
                        DetailInfoRow(
                            icon = Icons.Outlined.LocationOn,
                            label = "Address",
                            value = contact.address,
                        )
                        renderedRows++
                    }
                    if (contact.notes.isNotBlank()) {
                        if (renderedRows > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            )
                        }
                        DetailInfoRow(
                            icon = Icons.AutoMirrored.Outlined.Notes,
                            label = "Notes",
                            value = contact.notes,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(112.dp))
        }
    }
}

@Composable
private fun DetailQuickActionTile(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconDescription: String? = null,
) {
    val bg = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLow
        primary -> AlphaBrandBlue
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        primary -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = bg,
        modifier = modifier.heightIn(min = 64.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = iconDescription,
                tint = contentColor,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun DetailSectionGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun DetailInfoRow(
    icon: ImageVector,
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp).padding(top = 2.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun ContactEditorScreen(
    draft: ContactDraft,
    placements: ContactsPlacements,
    onFieldChange: (ContactDraftField, String) -> Unit,
    onPhoneKindChange: (PhoneKind) -> Unit,
    onEmailKindChange: (EmailKind) -> Unit,
    onToggleFavorite: () -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = MaterialTheme.colorScheme.onSurface,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        focusedLabelColor = MaterialTheme.colorScheme.onSurface,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        cursorColor = MaterialTheme.colorScheme.onSurface,
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .windowInsetsPadding(rememberAppBarOwnerInsets(draft.visit)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .trackContactPlacement(placements, ContactsPlacement.Viewport(ContactsRegion.DRAFT_HEADER)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.trackContactPlacement(placements, ContactsPlacement.Button.CANCEL),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = CANCEL_DRAFT_LABEL,
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (draft.isEditing) "Edit contact" else "New contact",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onSave,
                    enabled = draft.canSave,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaBrandBlue,
                        contentColor = Color.White,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    shape = CircleShape,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save")
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .trackContactPlacement(placements, ContactsPlacement.Viewport(ContactsRegion.DRAFT_FIELDS))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                draft.errorMessage?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                OutlinedTextField(
                    value = draft.displayName,
                    onValueChange = { onFieldChange(ContactDraftField.NAME, it) },
                    label = { Text(ContactDraftField.NAME.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.NAME)),
                )

                OutlinedTextField(
                    value = draft.phoneNumber,
                    onValueChange = { onFieldChange(ContactDraftField.PHONE, it) },
                    label = { Text(ContactDraftField.PHONE.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.PHONE)),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in PhoneKind.entries) {
                        val active = draft.phoneKind == kind
                        val target = ContactsPlacement.PhoneType(kind)
                        Surface(
                            onClick = { onPhoneKindChange(kind) },
                            modifier = if (draft.isEditing) Modifier else Modifier
                                .trackContactPlacement(placements, target)
                                .semantics {
                                    contentDescription = target.label
                                    selected = active
                                },
                            shape = CircleShape,
                            color = if (active) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = kind.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = draft.secondaryPhoneNumber,
                    onValueChange = { onFieldChange(ContactDraftField.SECONDARY_PHONE, it) },
                    label = { Text(ContactDraftField.SECONDARY_PHONE.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.SECONDARY_PHONE)),
                )

                OutlinedTextField(
                    value = draft.email,
                    onValueChange = { onFieldChange(ContactDraftField.EMAIL, it) },
                    label = { Text(ContactDraftField.EMAIL.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.EMAIL)),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in EmailKind.entries) {
                        val active = draft.emailKind == kind
                        val target = ContactsPlacement.EmailType(kind)
                        Surface(
                            onClick = { onEmailKindChange(kind) },
                            modifier = if (draft.isEditing) Modifier else Modifier
                                .trackContactPlacement(placements, target)
                                .semantics {
                                    contentDescription = target.label
                                    selected = active
                                },
                            shape = CircleShape,
                            color = if (active) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = kind.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = draft.company,
                    onValueChange = { onFieldChange(ContactDraftField.COMPANY, it) },
                    label = { Text(ContactDraftField.COMPANY.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.COMPANY)),
                )

                OutlinedTextField(
                    value = draft.jobTitle,
                    onValueChange = { onFieldChange(ContactDraftField.JOB_TITLE, it) },
                    label = { Text(ContactDraftField.JOB_TITLE.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.JOB_TITLE)),
                )

                OutlinedTextField(
                    value = draft.address,
                    onValueChange = { onFieldChange(ContactDraftField.ADDRESS, it) },
                    label = { Text(ContactDraftField.ADDRESS.label) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.ADDRESS)),
                )

                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { onFieldChange(ContactDraftField.NOTES, it) },
                    label = { Text(ContactDraftField.NOTES.label) },
                    minLines = 3,
                    maxLines = 5,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                        .trackContactPlacement(placements, ContactsPlacement.Field(ContactDraftField.NOTES)),
                )

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(value = draft.isFavorite, role = Role.Switch, onValueChange = { onToggleFavorite() })
                            .heightIn(min = DIRECTORY_TARGET)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Favorite",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Pin to the top Favorites bar",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = draft.isFavorite,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = AlphaBrandBlue,
                                checkedThumbColor = Color.White,
                                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                uncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            ),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}
