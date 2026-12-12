package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.LocalContactPhotoLoader
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

class ContactsActivity : ScreenActionActivity<ContactsUiState>() {
    private lateinit var systemProvider: AndroidContactsSystemProvider
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: ContactsStore
    private var isActivityResumed by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        contactPhotoLoader.clearAll()
        store.refreshFromSystemProvider()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        systemProvider = AndroidContactsSystemProvider(applicationContext)
        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "contacts")
        store = ContactsStore(systemProvider = systemProvider)
        store.refreshFromSystemProvider()
        handleIntent(intent)

        setContent {
            val activeTheme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = activeTheme) {
                CompositionLocalProvider(LocalContactPhotoLoader provides contactPhotoLoader) {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { ContactsContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(
                    enabled = uiState.pendingDeleteContactId != null ||
                        uiState.pendingDisambiguation != null ||
                        uiState.draft != null ||
                        uiState.selectedContactId != null ||
                        uiState.searchQuery.isNotEmpty(),
                ) {
                    when {
                        uiState.pendingDeleteContactId != null -> store.cancelDeleteContact()
                        uiState.pendingDisambiguation != null -> store.dismissDisambiguation()
                        uiState.draft != null -> store.closeDraft()
                        uiState.selectedContactId != null -> store.closeDetail()
                        uiState.searchQuery.isNotEmpty() -> store.updateSearch("")
                    }
                }

                ContactsScreen(
                    uiState = uiState,
                    onFilterChange = store::selectFilter,
                    onSearchChange = store::updateSearch,
                    onSelectContact = { contact ->
                        if (uiState.isPickerMode) {
                            returnPickedContact(contact)
                        } else {
                            store.openContact(contact.id)
                        }
                    },
                    onCloseDetail = store::closeDetail,
                    onToggleFavorite = store::toggleFavorite,
                    onNewContact = { store.openNewContactDraft() },
                    onEditContact = { store.openEditContactDraft(it) },
                    onDraftFieldChange = store::updateDraftField,
                    onDraftPhoneKindChange = store::updateDraftPhoneKind,
                    onDraftEmailKindChange = store::updateDraftEmailKind,
                    onDraftToggleFavorite = store::toggleDraftFavorite,
                    onCloseDraft = { store.closeDraft(it) },
                    onSaveDraft = {
                        store.saveDraft(it)
                        contactPhotoLoader.clearAll()
                    },
                    onRequestDelete = { store.requestDeleteContact(it) },
                    onCancelDelete = store::cancelDeleteContact,
                    onConfirmDelete = {
                        store.confirmDeleteContact(it)
                        contactPhotoLoader.clearAll()
                    },
                    onSelectDisambiguation = { store.selectDisambiguatedContact(it) },
                    onDismissDisambiguation = store::dismissDisambiguation,
                    onCallNumber = { number -> ContactsActionLauncher.dialNumber(this, number) },
                    onMessageNumber = { number -> ContactsActionLauncher.messageNumber(this, number) },
                    onEmailAddress = { email -> ContactsActionLauncher.sendEmail(this, email) },
                    onShareContact = { contact -> ContactsActionLauncher.shareContact(this, contact) },
                    onAskAlpha = { prompt -> AlphaCrossAppIntents.launchAskAlpha(this, initialPrompt = prompt) },
                    onRequestPermissions = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_CONTACTS,
                                Manifest.permission.WRITE_CONTACTS,
                            ),
                        )
                    },
                    onDismissStatusBanner = store::clearStatusBanner,
                )

                SideEffect {
                    screenRendered(currentScreen())
                }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        store.refreshFromSystemProvider()
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        contactPhotoLoader.clearMisses()
        store.refreshFromSystemProvider()
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contactPhotoLoader.clearAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): ContactsUiState = store.uiState.value

    override fun describeScreen(state: ContactsUiState) = store.contactsScreenSurface(state)

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            ContactsAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = ContactsIntentParser.parse(
            action = intent.action,
            dataUri = intent.dataString,
            nameExtra = intent.getStringExtra(ContactsContract.Intents.Insert.NAME),
            phoneExtra = intent.getStringExtra(ContactsContract.Intents.Insert.PHONE),
            emailExtra = intent.getStringExtra(ContactsContract.Intents.Insert.EMAIL),
            companyExtra = intent.getStringExtra(ContactsContract.Intents.Insert.COMPANY),
            notesExtra = intent.getStringExtra(ContactsContract.Intents.Insert.NOTES),
        ) ?: return

        when (parsed.mode) {
            ParsedContactsIntent.Mode.PICK_CONTACT -> {
                store.setPickerMode(true)
            }
            ParsedContactsIntent.Mode.INSERT_CONTACT -> {
                store.setPickerMode(false)
                store.openNewContactDraft(
                    prefillName = parsed.prefillName,
                    prefillPhone = parsed.prefillPhone,
                    prefillEmail = parsed.prefillEmail,
                    prefillCompany = parsed.prefillCompany,
                    prefillNotes = parsed.prefillNotes,
                )
            }
            ParsedContactsIntent.Mode.VIEW_CONTACT -> {
                store.setPickerMode(false)
                parsed.contactId?.let { store.openContact(it) }
            }
        }
    }

    private fun returnPickedContact(contact: ContactRecord) {
        val uri = systemProvider.contactContentUri(contact.id)
        val result = Intent().apply {
            if (uri != null) data = uri
            putExtra(ContactsContract.Intents.Insert.NAME, contact.displayName)
            contact.primaryPhone?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            contact.primaryEmail?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }
}
