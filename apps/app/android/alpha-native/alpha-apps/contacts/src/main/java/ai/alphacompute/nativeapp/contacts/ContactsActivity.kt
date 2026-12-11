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
import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.provider.ContactsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ContactsTask(application: Application) : AndroidViewModel(application) {
    val systemProvider = AndroidContactsSystemProvider(application)
    val store = ContactsStore(systemProvider = systemProvider)
    val providerDispatcher = Dispatchers.IO.limitedParallelism(1)
    var writing by mutableStateOf(false)
    var opened = false
}

class ContactsActivity : ScreenActionActivity<ContactsUiState>() {
    private val task by viewModels<ContactsTask>()
    private val systemProvider get() = task.systemProvider
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private val store get() = task.store
    private var isActivityResumed by mutableStateOf(false)
    private val writing get() = task.writing
    private var pendingIntent: Intent? = null
    private val refreshes = Channel<Unit>(Channel.CONFLATED)
    private var refreshJob: Job? = null
    private var observing = false
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (isActivityResumed) {
                contactPhotoLoader.clearAll()
                refreshes.trySend(Unit)
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        contactPhotoLoader.clearAll()
        requestRefresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "contacts")
        store.discardRevokedRows()
        if (!task.opened) pendingIntent = intent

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
                            uiState.selectedContactId != null,
                    ) {
                        when {
                            uiState.pendingDeleteContactId != null -> store.cancelDeleteContact()
                            uiState.pendingDisambiguation != null -> store.dismissDisambiguation()
                            uiState.draft != null -> store.closeDraft()
                            uiState.selectedContactId != null -> store.closeDetail()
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
                        onToggleFavorite = { id ->
                            lifecycleScope.launch { performWrite(uiState) { store.toggleFavorite(id) } }
                        },
                        onNewContact = { store.openNewContactDraft() },
                        onEditContact = { store.openEditContactDraft(it) },
                        onDraftFieldChange = store::updateDraftField,
                        onDraftPhoneKindChange = store::updateDraftPhoneKind,
                        onDraftEmailKindChange = store::updateDraftEmailKind,
                        onDraftToggleFavorite = store::toggleDraftFavorite,
                        onCloseDraft = { store.closeDraft(it) },
                        onSaveDraft = { visit ->
                            lifecycleScope.launch { performWrite(uiState) { store.saveDraft(visit) != null } }
                        },
                        onRequestDelete = { store.requestDeleteContact(it) },
                        onCancelDelete = store::cancelDeleteContact,
                        onConfirmDelete = { id ->
                            lifecycleScope.launch { performWrite(uiState) { store.confirmDeleteContact(id) } }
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

                    if (writing) Dialog(onDismissRequest = {}) { CircularProgressIndicator() }
                    SideEffect { screenRendered(uiState.takeUnless { writing }) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
        requestRefresh()
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        contactPhotoLoader.clearAll()
        requestRefresh()
        refreshJob = lifecycleScope.launch {
            for (request in refreshes) {
                withContext(task.providerDispatcher) { store.refreshFromSystemProvider() }
                if (writing) continue
                val launch = pendingIntent ?: continue
                pendingIntent = null
                task.opened = true
                handleIntent(launch)
            }
        }
    }

    private fun requestRefresh() {
        if (!store.discardRevokedRows() && isActivityResumed && !observing) {
            observing = runCatching {
                contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
            }.isSuccess
        }
        refreshes.trySend(Unit)
    }

    private suspend fun performWrite(state: ContactsUiState, action: () -> Boolean): Boolean {
        if (!isActivityResumed || writing || pendingIntent != null) return false
        task.writing = true
        return try {
            withContext(task.providerDispatcher) { store.uiState.value === state && action() }
        } finally {
            task.writing = false
            contactPhotoLoader.clearAll()
            requestRefresh()
        }
    }

    override fun onPause() {
        isActivityResumed = false
        refreshJob?.cancel()
        refreshJob = null
        if (observing) contentResolver.unregisterContentObserver(observer)
        observing = false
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

    override fun currentScreen(): ContactsUiState? = store.uiState.value.takeUnless { writing || pendingIntent != null }

    override fun describeScreen(state: ContactsUiState) = store.contactsScreenSurface(state) { id ->
        performWrite(state) { store.toggleFavorite(id) }
    }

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

        if (!store.acceptsExternalNavigation()) return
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
        if (!isActivityResumed || pendingIntent != null || store.discardRevokedRows()) return
        val state = store.uiState.value
        if (!state.isPickerMode || contact !in state.contacts) return
        val uri = systemProvider.contactContentUri(contact) ?: return
        val result = Intent().apply {
            data = uri
            clipData = ClipData.newRawUri("Contact", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(ContactsContract.Intents.Insert.NAME, contact.displayName)
            contact.primaryPhone?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            contact.primaryEmail?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }
}
