package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.ui.MaterialPillSearchBar
import ai.alphacompute.nativeapp.common.ui.computeMonogramInitials
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.LocationOn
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
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val AlphaCobalt = Color(0xFF0000FF)
private val AlphaAccentInk = Color(0xFF8A93FF)
private val AlphaObsidianCard = Color(0xFF0B0B0B)
private val AlphaObsidianRaised = Color(0xFF141414)
private val AlphaHairline = Color(0xFF262626)

@Composable
internal fun ContactsScreen(
    uiState: ContactsUiState,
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
    onRequestPermissions: () -> Unit,
    onDismissStatusBanner: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusBanner) {
        val message = uiState.statusBanner ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onDismissStatusBanner()
    }

    val draft = uiState.draft
    val selected = uiState.selectedContact
    val pendingDelete = uiState.pendingDeleteContact
    val pendingDisambiguation = uiState.pendingDisambiguation

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            draft != null -> ContactEditorScreen(
                draft = draft,
                onFieldChange = { field, value -> onDraftFieldChange(draft.visit, field, value) },
                onPhoneKindChange = { onDraftPhoneKindChange(draft.visit, it) },
                onEmailKindChange = { onDraftEmailKindChange(draft.visit, it) },
                onToggleFavorite = { onDraftToggleFavorite(draft.visit) },
                onClose = { onCloseDraft(draft.visit) },
                onSave = { onSaveDraft(draft.visit) },
            )
            selected != null -> ContactDetailScreen(
                contact = selected,
                snackbarHostState = snackbarHostState,
                onBack = onCloseDetail,
                onToggleFavorite = { onToggleFavorite(selected.id) },
                onEdit = { onEditContact(selected.id) },
                onRequestDelete = { onRequestDelete(selected.id) },
                onCallNumber = onCallNumber,
                onMessageNumber = onMessageNumber,
                onEmailAddress = onEmailAddress,
                onShareContact = { onShareContact(selected) },
                onAskAlpha = {
                    onAskAlpha("Help me with contact ${selected.displayName}")
                },
            )
            else -> ContactsDirectoryScreen(
                uiState = uiState,
                snackbarHostState = snackbarHostState,
                onFilterChange = onFilterChange,
                onSearchChange = onSearchChange,
                onSelectContact = onSelectContact,
                onToggleFavorite = onToggleFavorite,
                onCallNumber = onCallNumber,
                onMessageNumber = onMessageNumber,
                onNewContact = onNewContact,
                onAskAlpha = { onAskAlpha("Look up a contact in Alpha Contacts") },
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
    }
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
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = AlphaObsidianCard,
            border = BorderStroke(1.dp, AlphaHairline),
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
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(AlphaHairline),
                )
                Spacer(modifier = Modifier.height(18.dp))
                AlphaInkMonogram(
                    name = contact.displayName,
                    size = 56.dp,
                    highlighted = false,
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Delete contact?",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Remove ${contact.displayName} from your device contacts? This cannot be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, AlphaHairline),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Text(CANCEL_DRAFT_LABEL, color = MaterialTheme.colorScheme.onSurface)
                    }
                    Button(
                        onClick = onConfirm,
                        shape = RoundedCornerShape(14.dp),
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
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = AlphaObsidianCard,
            border = BorderStroke(1.dp, AlphaHairline),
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
                        .background(AlphaHairline),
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
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = disambiguation.choices,
                        key = { "${it.contact.id}|${it.phone?.number.orEmpty()}" },
                    ) { choice ->
                        Surface(
                            onClick = { onSelect(choice.contact.id) },
                            shape = RoundedCornerShape(16.dp),
                            color = AlphaObsidianRaised,
                            border = BorderStroke(1.dp, AlphaHairline),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AlphaInkMonogram(
                                    name = choice.contact.displayName,
                                    size = 42.dp,
                                    highlighted = choice.contact.isFavorite,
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
                                    val detail = choice.phone?.let { "${it.number} | ${it.label}" }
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
                                    tint = AlphaAccentInk,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, AlphaHairline),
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

internal val CONTACTS_ASK_ALPHA_DOCK_CLEARANCE = 84.dp

@Composable
private fun ContactsDirectoryScreen(
    uiState: ContactsUiState,
    snackbarHostState: SnackbarHostState,
    onFilterChange: (ContactsFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onSelectContact: (ContactRecord) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String) -> Unit,
    onNewContact: () -> Unit,
    onAskAlpha: () -> Unit,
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
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = CONTACTS_ASK_ALPHA_DOCK_CLEARANCE),
            )
        },
        floatingActionButton = {
            if (!uiState.isPickerMode) {
                FloatingActionButton(
                    onClick = onNewContact,
                    containerColor = AlphaCobalt,
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(bottom = CONTACTS_ASK_ALPHA_DOCK_CLEARANCE),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = NEW_CONTACT_LABEL,
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uiState.isPickerMode) "Pick contact" else "Contacts",
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Light),
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = when {
                            uiState.dataSource == ContactsDataSource.PERMISSION_REQUIRED -> "Contacts access required"
                            uiState.contacts.size == 1 -> "1 person"
                            else -> "${uiState.contacts.size} people"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    onClick = onAskAlpha,
                    shape = CircleShape,
                    color = AlphaObsidianRaised,
                    border = BorderStroke(1.dp, AlphaHairline),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesome,
                            contentDescription = "Ask Alpha",
                            tint = AlphaAccentInk,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Ask Alpha",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }

            MaterialPillSearchBar(
                query = uiState.searchQuery,
                onQueryChange = onSearchChange,
                placeholder = CONTACTS_SEARCH_LABEL,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .border(1.dp, AlphaHairline, CircleShape),
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ContactsFilterPill(
                    label = ContactsFilter.ALL.label,
                    count = uiState.contacts.size,
                    selected = uiState.filter == ContactsFilter.ALL,
                    onClick = { onFilterChange(ContactsFilter.ALL) },
                    modifier = Modifier.weight(1f),
                )
                ContactsFilterPill(
                    label = ContactsFilter.FAVORITES.label,
                    count = uiState.favoriteContacts.size,
                    selected = uiState.filter == ContactsFilter.FAVORITES,
                    onClick = { onFilterChange(ContactsFilter.FAVORITES) },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            when {
                uiState.dataSource == ContactsDataSource.PERMISSION_REQUIRED && uiState.contacts.isEmpty() -> {
                    ContactsPermissionCard(
                        onGrantClick = onRequestPermissions,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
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
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = if (letters.size > 1) 34.dp else 16.dp,
                                bottom = 168.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            if (showFavoritesStrip) {
                                item(key = "favorites-strip") {
                                    FavoritesQuickStrip(
                                        favorites = uiState.favoriteContacts,
                                        onSelectContact = onSelectContact,
                                    )
                                }
                            }
                            for ((letter, sectionContacts) in grouped) {
                                item(key = "header-$letter") {
                                    Text(
                                        text = letter.toString(),
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 0.8.sp,
                                        ),
                                        color = AlphaAccentInk,
                                        modifier = Modifier.padding(
                                            start = 6.dp,
                                            top = 12.dp,
                                            bottom = 6.dp,
                                        ),
                                    )
                                }
                                items(sectionContacts, key = { it.id }) { contact ->
                                    ContactDirectoryRow(
                                        contact = contact,
                                        isPickerMode = uiState.isPickerMode,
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
                                    .padding(end = 4.dp, top = 8.dp, bottom = 84.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactsFilterPill(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) AlphaCobalt else AlphaObsidianCard
    val fg = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val borderColor = if (selected) AlphaCobalt else AlphaHairline
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.height(42.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = fg,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FavoritesQuickStrip(
    favorites: List<ContactRecord>,
    onSelectContact: (ContactRecord) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(
            text = "FAVORITES",
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(favorites, key = { "fav-${it.id}" }) { contact ->
                Surface(
                    onClick = { onSelectContact(contact) },
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.width(86.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AlphaInkMonogram(
                            name = contact.displayName,
                            size = 44.dp,
                            highlighted = true,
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
        }
    }
}

@Composable
private fun ContactDirectoryRow(
    contact: ContactRecord,
    isPickerMode: Boolean,
    onClick: () -> Unit,
    onCall: () -> Unit,
    onMessage: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(1.dp, AlphaHairline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AlphaInkMonogram(
                name = contact.displayName,
                size = 44.dp,
                highlighted = contact.isFavorite,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = contact.displayName,
                        style = MaterialTheme.typography.titleMedium,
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
                            tint = AlphaAccentInk,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = contact.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!isPickerMode && contact.primaryPhone != null) {
                IconButton(
                    onClick = onCall,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Call,
                        contentDescription = "Call ${contact.displayName}",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onMessage,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Message,
                        contentDescription = "Message ${contact.displayName}",
                        tint = AlphaAccentInk,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else if (!isPickerMode) {
                IconButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier.size(38.dp),
                ) {
                    Icon(
                        imageVector = if (contact.isFavorite) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                        contentDescription = "Toggle favorite",
                        tint = if (contact.isFavorite) AlphaAccentInk else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AlphabetIndexRail(
    letters: List<Char>,
    onSelectLetter: (Char) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AlphaObsidianRaised.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, AlphaHairline),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            for (letter in letters) {
                Box(
                    modifier = Modifier
                        .size(width = 20.dp, height = 18.dp)
                        .clip(CircleShape)
                        .clickable { onSelectLetter(letter) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = letter.toString(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AlphaAccentInk,
                    )
                }
            }
        }
    }
}

@Composable
private fun AlphaInkMonogram(
    name: String,
    size: Dp,
    highlighted: Boolean = false,
) {
    val initials = computeMonogramInitials(name)
    val bg = if (highlighted) Color(0xFF141736) else AlphaObsidianRaised
    val border = if (highlighted) AlphaAccentInk.copy(alpha = 0.65f) else AlphaHairline
    val fg = if (highlighted) AlphaAccentInk else Color.White
    val fontSize = when {
        size >= 76.dp -> 28.sp
        size >= 56.dp -> 20.sp
        else -> 15.sp
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = fg,
            fontSize = fontSize,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun ContactsPermissionCard(
    onGrantClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = AlphaObsidianCard,
        border = BorderStroke(1.dp, AlphaHairline),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Allow Contacts Access",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Alpha Contacts reads and edits your real Android contacts directly on device so you can call, message, and organize people.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onGrantClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaCobalt,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Grant permission")
            }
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
    Box(
        modifier = Modifier.fillMaxSize().padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = AlphaObsidianCard,
            border = BorderStroke(1.dp, AlphaHairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = when {
                        isSearching -> "No matching contacts"
                        isFavoritesFilter -> "No favorite contacts yet"
                        else -> "No contacts yet"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = when {
                        isSearching -> "Try a different name, number, email, or company."
                        isFavoritesFilter -> "Star a contact to pin them here for 1-tap calling and messaging."
                        else -> "Create your first contact to store phone numbers, emails, and notes on device."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                if (isSearching) {
                    OutlinedButton(
                        onClick = onClearSearch,
                        border = BorderStroke(1.dp, AlphaHairline),
                    ) {
                        Text("Clear search", color = MaterialTheme.colorScheme.onSurface)
                    }
                } else if (!isPickerMode) {
                    Button(
                        onClick = onCreateNew,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AlphaCobalt,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(14.dp),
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
    }
}

@Composable
private fun ContactDetailScreen(
    contact: ContactRecord,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String) -> Unit,
    onEmailAddress: (String) -> Unit,
    onShareContact: () -> Unit,
    onAskAlpha: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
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
                        tint = if (contact.isFavorite) AlphaAccentInk else MaterialTheme.colorScheme.onBackground,
                    )
                }
                IconButton(onClick = onEdit) {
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
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AlphaInkMonogram(
                    name = contact.displayName,
                    size = 86.dp,
                    highlighted = contact.isFavorite,
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = contact.displayName,
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Light),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (contact.jobTitle.isNotBlank() || contact.company.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = listOf(contact.jobTitle, contact.company)
                            .filter { it.isNotBlank() }
                            .joinToString(" | "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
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

            Spacer(modifier = Modifier.height(12.dp))

            if (contact.phones.isNotEmpty()) {
                DetailSectionCard(title = "PHONE") {
                    contact.phones.forEachIndexed { idx, phone ->
                        if (idx > 0) {
                            HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onCallNumber(phone.number) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Call,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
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
                            IconButton(onClick = { onMessageNumber(phone.number) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Message,
                                    contentDescription = "Send SMS to ${phone.number}",
                                    tint = AlphaAccentInk,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (contact.emails.isNotEmpty()) {
                DetailSectionCard(title = "EMAIL") {
                    contact.emails.forEachIndexed { idx, email ->
                        if (idx > 0) {
                            HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onEmailAddress(email.address) }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Email,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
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
                Spacer(modifier = Modifier.height(12.dp))
            }

            if (contact.company.isNotBlank() || contact.jobTitle.isNotBlank() || contact.address.isNotBlank() || contact.notes.isNotBlank()) {
                DetailSectionCard(title = "DETAILS") {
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
                        if (renderedRows > 0) HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        DetailInfoRow(
                            icon = Icons.Outlined.LocationOn,
                            label = "Address",
                            value = contact.address,
                        )
                        renderedRows++
                    }
                    if (contact.notes.isNotBlank()) {
                        if (renderedRows > 0) HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                        DetailInfoRow(
                            icon = Icons.AutoMirrored.Outlined.Notes,
                            label = "Notes",
                            value = contact.notes,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            Surface(
                onClick = onAskAlpha,
                shape = RoundedCornerShape(16.dp),
                color = AlphaObsidianCard,
                border = BorderStroke(1.dp, AlphaHairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = AlphaAccentInk,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ask Alpha about ${contact.displayName}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Draft a message, check upcoming meetings, or summarize threads",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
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
) {
    val bg = when {
        !enabled -> AlphaObsidianCard
        primary -> AlphaCobalt
        else -> AlphaObsidianRaised
    }
    val border = when {
        !enabled -> AlphaHairline.copy(alpha = 0.5f)
        primary -> AlphaCobalt
        else -> AlphaHairline
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        primary -> Color.White
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier = modifier.height(68.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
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
private fun DetailSectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.1.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
        )
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = AlphaObsidianCard,
            border = BorderStroke(1.dp, AlphaHairline),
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
    onFieldChange: (ContactDraftField, String) -> Unit,
    onPhoneKindChange: (PhoneKind) -> Unit,
    onEmailKindChange: (EmailKind) -> Unit,
    onToggleFavorite: () -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AlphaAccentInk,
        unfocusedBorderColor = AlphaHairline,
        focusedContainerColor = AlphaObsidianCard,
        unfocusedContainerColor = AlphaObsidianCard,
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        focusedLabelColor = AlphaAccentInk,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        cursorColor = AlphaAccentInk,
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) {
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
                        containerColor = AlphaCobalt,
                        contentColor = Color.White,
                        disabledContainerColor = AlphaObsidianRaised,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                    shape = RoundedCornerShape(14.dp),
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

            HorizontalDivider(color = AlphaHairline, thickness = 1.dp)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                draft.errorMessage?.let { error ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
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
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = draft.phoneNumber,
                    onValueChange = { onFieldChange(ContactDraftField.PHONE, it) },
                    label = { Text(ContactDraftField.PHONE.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in PhoneKind.entries) {
                        val active = draft.phoneKind == kind
                        Surface(
                            onClick = { onPhoneKindChange(kind) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) AlphaCobalt else AlphaObsidianCard,
                            border = BorderStroke(1.dp, if (active) AlphaCobalt else AlphaHairline),
                        ) {
                            Text(
                                text = kind.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = draft.secondaryPhoneNumber,
                    onValueChange = { onFieldChange(ContactDraftField.SECONDARY_PHONE, it) },
                    label = { Text("Second phone (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = draft.email,
                    onValueChange = { onFieldChange(ContactDraftField.EMAIL, it) },
                    label = { Text(ContactDraftField.EMAIL.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in EmailKind.entries) {
                        val active = draft.emailKind == kind
                        Surface(
                            onClick = { onEmailKindChange(kind) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) AlphaCobalt else AlphaObsidianCard,
                            border = BorderStroke(1.dp, if (active) AlphaCobalt else AlphaHairline),
                        ) {
                            Text(
                                text = kind.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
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
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = draft.jobTitle,
                    onValueChange = { onFieldChange(ContactDraftField.JOB_TITLE, it) },
                    label = { Text(ContactDraftField.JOB_TITLE.label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = draft.address,
                    onValueChange = { onFieldChange(ContactDraftField.ADDRESS, it) },
                    label = { Text(ContactDraftField.ADDRESS.label) },
                    singleLine = true,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = draft.notes,
                    onValueChange = { onFieldChange(ContactDraftField.NOTES, it) },
                    label = { Text(ContactDraftField.NOTES.label) },
                    minLines = 3,
                    maxLines = 5,
                    colors = fieldColors,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaObsidianCard,
                    border = BorderStroke(1.dp, AlphaHairline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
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
                            onCheckedChange = { onToggleFavorite() },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = AlphaCobalt,
                                checkedThumbColor = Color.White,
                                uncheckedTrackColor = AlphaObsidianRaised,
                                uncheckedBorderColor = AlphaHairline,
                            ),
                        )
                    }
                }
            }
        }
    }
}
