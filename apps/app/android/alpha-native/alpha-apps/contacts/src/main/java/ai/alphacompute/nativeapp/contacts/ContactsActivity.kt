package ai.alphacompute.nativeapp.contacts

import ai.alphacompute.ipc.ForegroundAppBar
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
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
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Dialog
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ContactsTask(application: Application) : AndroidViewModel(application) {
    val systemProvider = AndroidContactsSystemProvider(application)
    val store = ContactsStore(systemProvider = systemProvider)
    val providerDispatcher = Dispatchers.IO.limitedParallelism(1)
    var writing by mutableStateOf(false)
    var opened = false
    var returnToCaller = false
    var awaitingAccess: Intent? = null
}

class ContactsActivity : ScreenActionActivity<ContactsScreenFrame>() {
    private val task by viewModels<ContactsTask>()
    private val systemProvider get() = task.systemProvider
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var contextPublisher: AlphaContextPublisher
    private val store get() = task.store
    private var isActivityResumed by mutableStateOf(false)
    private var accessAsked by mutableStateOf(false)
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
    private var topResumed = false
    private var displayedState: ContactsUiState? = null
    private val foregroundAppBar by lazy(LazyThreadSafetyMode.NONE) { ForegroundAppBar(this) }
    private val searchPills = SearchPillFrames<ContactsUiState> { it.searchQuery }
    private val placements = ContactsPlacements { currentScreen() }
    private val mounted = MutableStateFlow<ContactsScreenFrame?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        contactPhotoLoader.clearAll()
        requestRefresh()
    }

    // spec/app/contacts/index.md, "After asking, the control opens Android's Settings"
    private fun requestAccess() {
        if (accessAsked) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        accessAsked = true
        getPreferences(MODE_PRIVATE).edit { putBoolean(ACCESS_ASKED, true) }
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.WRITE_CONTACTS,
            ),
        )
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

                    PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot)

                    BackHandler(
                        enabled = uiState.pendingDeleteContactId != null ||
                            uiState.pendingDisambiguation != null ||
                            uiState.draft != null ||
                            uiState.selectedContactId != null ||
                            uiState.searchQuery.isNotEmpty(),
                    ) {
                        if (writing) return@BackHandler
                        when {
                            uiState.pendingDeleteContactId != null -> store.cancelDeleteContact()
                            uiState.pendingDisambiguation != null -> store.dismissDisambiguation()
                            uiState.draft != null -> {
                                val hadDetail = uiState.selectedContactId != null
                                if (store.closeDraft() && task.returnToCaller && !hadDetail) finish()
                            }
                            uiState.selectedContactId != null -> {
                                store.closeDetail()
                                if (task.returnToCaller) finish()
                            }
                            uiState.searchQuery.isNotEmpty() -> store.updateSearch("")
                        }
                    }

                    ContactsScreen(
                        uiState = uiState,
                        placements = placements,
                        onSearchPillPlaced = { pill, visible ->
                            searchPills.placed(pill, visible)
                            currentScreen()
                        },
                        onScreenRendered = { clear ->
                            displayedState = uiState.takeIf { clear }
                            currentScreen()
                        },
                        onFilterChange = store::selectFilter,
                        onSearchChange = store::updateSearch,
                        onSelectContact = { contact ->
                            if (uiState.isPickerMode) {
                                returnPickedContact(contact)
                            } else {
                                store.openContact(contact.id)
                            }
                        },
                        onCloseDetail = {
                            if (!writing) {
                                store.closeDetail()
                                if (task.returnToCaller) finish()
                            }
                        },
                        onToggleFavorite = { id ->
                            lifecycleScope.launch { performWrite(uiState) { store.toggleFavorite(id) } }
                        },
                        onNewContact = { store.openNewContactDraft() },
                        onEditContact = { store.openEditContactDraft(it) },
                        onDraftFieldChange = store::updateDraftField,
                        onDraftPhoneKindChange = store::updateDraftPhoneKind,
                        onDraftEmailKindChange = store::updateDraftEmailKind,
                        onDraftToggleFavorite = store::toggleDraftFavorite,
                        onCloseDraft = { visit ->
                            if (!writing && store.closeDraft(visit) && task.returnToCaller && uiState.selectedContactId == null) {
                                finish()
                            }
                        },
                        onSaveDraft = { visit ->
                            lifecycleScope.launch {
                                if (performWrite(uiState) { store.saveDraft(visit) != null } && task.returnToCaller) {
                                    finish()
                                }
                            }
                        },
                        onRequestDelete = { store.requestDeleteContact(it) },
                        onCancelDelete = store::cancelDeleteContact,
                        onConfirmDelete = { id ->
                            lifecycleScope.launch {
                                if (performWrite(uiState) { store.confirmDeleteContact(id) } && task.returnToCaller) {
                                    finish()
                                }
                            }
                        },
                        onSelectDisambiguation = { store.selectDisambiguatedContact(it) },
                        onDismissDisambiguation = store::dismissDisambiguation,
                        onCallNumber = { number ->
                            if (!ContactsActionLauncher.dialNumber(this, number)) store.showStatusBanner(UNOPENED_NUMBER)
                        },
                        onMessageNumber = { number ->
                            if (!ContactsActionLauncher.messageNumber(this, number)) store.showStatusBanner(UNOPENED_NUMBER)
                        },
                        onEmailAddress = { email ->
                            if (!ContactsActionLauncher.sendEmail(this, email)) {
                                store.showStatusBanner("Couldn’t open an email app for this address.")
                            }
                        },
                        onShareContact = { contact -> ContactsActionLauncher.shareContact(this, contact) },
                        onAskAlpha = { prompt -> AlphaCrossAppIntents.launchAskAlpha(this, initialPrompt = prompt) },
                        accessAsked = accessAsked,
                        onRequestPermissions = ::requestAccess,
                        onDismissStatusBanner = store::clearStatusBanner,
                    )

                    if (writing) Dialog(onDismissRequest = {}) { CircularProgressIndicator() }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
        currentScreen()
        requestRefresh()
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        accessAsked = getPreferences(MODE_PRIVATE).getBoolean(ACCESS_ASKED, false) ||
            shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS)
        isActivityResumed = true
        contactPhotoLoader.clearAll()
        requestRefresh()
        refreshJob = lifecycleScope.launch {
            for (request in refreshes) {
                withContext(task.providerDispatcher) { store.refreshFromSystemProvider() }
                if (writing) continue
                val launch = pendingIntent
                    ?: task.awaitingAccess?.takeIf { store.uiState.value.permissions.readContacts }
                    ?: continue
                pendingIntent = null
                task.awaitingAccess = null
                task.opened = true
                handleIntent(launch)
                currentScreen()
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
        currentScreen()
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
        currentScreen()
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

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        this.topResumed = topResumed
        foregroundAppBar.setTopResumed(topResumed)
        searchPills.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): ContactsScreenFrame? {
        val plainLaunch = intent?.data == null && (intent?.action == null || intent?.action == Intent.ACTION_MAIN)
        val state = displayedState?.takeIf {
            topResumed && isActivityResumed && !writing && pendingIntent == null && it === store.uiState.value &&
                (it.canOfferControls() || (plainLaunch && it.showsPermissionNotice()))
        }
        val search = searchPills.capture(state?.takeIf { it.canOfferControls() && it.draft == null && it.selectedContactId == null })
        val frame = state?.let {
            val targets = placements.visibleTargets(rowViewportBottom())
            mounted.value?.takeIf { prior -> prior.state === state && prior.search === search && prior.targets == targets }
                ?: ContactsScreenFrame(state, search, targets)
        }
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: ContactsScreenFrame) =
        store.contactsScreenSurface(state, ::confirmMountedScreen)

    private suspend fun confirmMountedScreen(
        expected: ContactsUiState,
        matches: (ContactsScreenFrame) -> Boolean,
    ): Boolean? {
        fun confirmed(live: ContactsUiState, rendered: ContactsScreenFrame?): Boolean? =
            if (live !== expected) false
            else true.takeIf { rendered != null && rendered.state === expected && matches(rendered) }

        val result = combine(store.uiState, mounted, ::confirmed).first { it != null }
        return true.takeIf { result == true && confirmed(store.uiState.value, currentScreen()) == true }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            task.returnToCaller = false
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
        )
        if (parsed == null) {
            task.returnToCaller = false
            return
        }

        if (!store.acceptsExternalNavigation()) return
        val opensSavedContact = parsed.mode == ParsedContactsIntent.Mode.VIEW_CONTACT ||
            parsed.mode == ParsedContactsIntent.Mode.SHOW_OR_CREATE_CONTACT
        if (opensSavedContact && !store.uiState.value.permissions.readContacts) {
            task.returnToCaller = false
            task.awaitingAccess = intent
            return
        }
        val shouldReturn = intent.getBooleanExtra(ContactsIntentParser.EXTRA_FINISH_ON_SAVE_COMPLETED, false)
        when (parsed.mode) {
            ParsedContactsIntent.Mode.PICK_CONTACT -> {
                task.returnToCaller = false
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
                task.returnToCaller = shouldReturn
            }
            ParsedContactsIntent.Mode.VIEW_CONTACT -> {
                store.setPickerMode(false)
                val opened = parsed.contactId?.let { store.openContact(it) } == true
                task.returnToCaller = shouldReturn && opened
            }
            ParsedContactsIntent.Mode.SHOW_OR_CREATE_CONTACT -> {
                store.setPickerMode(false)
                val matchedId = store.findContactIdByPhone(parsed.prefillPhone)
                val opened = if (matchedId != null) {
                    store.openContact(matchedId)
                } else {
                    store.openNewContactDraft(
                        prefillName = parsed.prefillName,
                        prefillPhone = parsed.prefillPhone,
                        prefillEmail = parsed.prefillEmail,
                        prefillCompany = parsed.prefillCompany,
                        prefillNotes = parsed.prefillNotes,
                    )
                    true
                }
                task.returnToCaller = shouldReturn && opened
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

    private companion object {
        const val ACCESS_ASKED = "asked_contacts"
        const val UNOPENED_NUMBER = "Couldn’t open this number. Check it and try again."
    }
}
