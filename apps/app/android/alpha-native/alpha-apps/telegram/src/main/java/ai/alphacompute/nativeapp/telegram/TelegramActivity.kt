package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TelegramActivity : ScreenActionActivity<TelegramScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: TelegramStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val frameCache = TelegramScreenFrameCache()
    private var renderedState: TelegramUiState? = null
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null
    private var pendingImportVisit: Long? = null
    private var pendingProfileVisit: Long? = null
    private var pendingIntentVersion by mutableIntStateOf(0)

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            importMediaFromUri(uri, TelegramMediaKind.PHOTO)
        }
    }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            importMediaFromUri(uri, TelegramMediaKind.FILE)
        }
    }

    private val profilePhotoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            importProfilePhotoFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        val probe = AndroidBinderBrokerProbe(applicationContext)
        agentClient = BinderResidentAgentClient(probe, "telegram")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "telegram")
        lifecycleScope.launch {
            agentClient.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                renderedState = null
                if (activeSession != null) pendingIntent = null
                pendingImportVisit = null
                pendingProfileVisit = null
                contextPublisher.clear()
                if (session != null) {
                    val scopedClient = BinderResidentAgentClient(probe.forSession(session), "telegram")
                    store = TelegramStore(TelegramApiClient(scopedClient))
                }
                activeSession = session
                currentScreen()
            }
        }
        pendingIntent = intent
        if (intent != null) {
            pendingIntentVersion += 1
        }

        setContent {
            val session = activeSession
            val observed = agentClient.ownerSession.collectAsState().value
            if (session == null || session !== observed) {
                AlphaCommsTheme {
                    androidx.compose.material3.TextButton(onClick = agentClient::connect) {
                        androidx.compose.material3.Text("Waiting for Alpha. Retry")
                    }
                }
                return@setContent
            }
            androidx.compose.runtime.key(session) { AccountScreen(store) }
        }
    }

    @androidx.compose.runtime.Composable
    private fun AccountScreen(store: TelegramStore) {
        AlphaCommsTheme {
            val uiState by store.uiState.collectAsState()
            val connectionState by agentClient.connectionState.collectAsState()
            val contextSnapshot = remember(uiState) { TelegramContextBuilder.fromState(uiState) }

            var binderReadyForQueuedIntents by remember { mutableStateOf(false) }

            LaunchedEffect(connectionState.mode) {
                if (connectionState.mode == TransportMode.BINDER_LIVE) {
                    store.refreshStatusAndData()
                    binderReadyForQueuedIntents = true
                    pendingIntent?.let { queued ->
                        pendingIntent = null
                        handleIntent(queued)
                    }
                } else {
                    binderReadyForQueuedIntents = false
                }
            }

            LaunchedEffect(binderReadyForQueuedIntents, pendingIntentVersion) {
                if (binderReadyForQueuedIntents) {
                    pendingIntent?.let { queued ->
                        pendingIntent = null
                        handleIntent(queued)
                    }
                }
            }

            LaunchedEffect(
                isActivityResumed,
                connectionState.mode,
                uiState.status?.stage,
                uiState.status?.work,
            ) {
                if (!isActivityResumed || connectionState.mode != TransportMode.BINDER_LIVE) return@LaunchedEffect
                val stage = uiState.status?.stage
                val work = uiState.status?.work
                val pollMs = when {
                    stage == TelegramAuthStage.QR_PENDING -> 2_500L
                    stage == TelegramAuthStage.AUTHENTICATED -> 6_000L
                    work != null && work != "Idle" -> 2_500L
                    else -> return@LaunchedEffect
                }
                while (isActive) {
                    delay(pollMs)
                    store.refreshStatusAndData(isBackgroundPoll = true)
                }
            }

            LaunchedEffect(isActivityResumed, contextSnapshot) {
                if (isActivityResumed && store === this@TelegramActivity.store &&
                    activeSession != null && activeSession === agentClient.ownerSession.value
                ) {
                    contextPublisher.publish(contextSnapshot)
                }
            }

            BackHandler(enabled = uiState.activeChatId != null) {
                when {
                    uiState.forwardingMessage != null -> store.closeForwardSheet()
                    uiState.profileTargetChat != null -> store.closeProfile()
                    uiState.editingMessage != null -> store.cancelEdit()
                    uiState.replyingToMessage != null -> store.cancelReply()
                    else -> lifecycleScope.launch { store.closeChat() }
                }
            }

            val accountRevision = store.accountRevision
            val mediaLoader = remember(store, accountRevision, uiState.isSignedIn) {
                TelegramMediaLoader.createBitmapLoader(store.api)
            }
            androidx.compose.runtime.DisposableEffect(mediaLoader) {
                onDispose { mediaLoader.clearAll() }
            }
            val displayedProposal = uiState.pendingProposal
            TelegramScreen(
                uiState = uiState,
                mediaLoader = mediaLoader,
                onRetryStatus = { lifecycleScope.launch { store.refreshStatusAndData() } },
                onSelectCountry = store::selectCountry,
                onPhoneChange = store::updatePhoneInput,
                onSubmitPhone = { lifecycleScope.launch { store.submitPhone() } },
                onCodeChange = store::updateCodeInput,
                onSubmitCode = { lifecycleScope.launch { store.submitCode() } },
                onResendCode = { lifecycleScope.launch { store.resendCode() } },
                onPasswordChange = store::updatePasswordInput,
                onSubmitPassword = { lifecycleScope.launch { store.submitPassword() } },
                onStartQr = { lifecycleScope.launch { store.startQrSignIn() } },
                onBackToPhone = { lifecycleScope.launch { store.backToPhoneEntry() } },
                onFilterChange = { filter -> lifecycleScope.launch { store.setFilter(filter) } },
                onSearchChange = store::updateSearchQuery,
                onRunSearch = { lifecycleScope.launch { store.runSearch() } },
                onOpenChat = { chatId -> lifecycleScope.launch { store.openChat(chatId) } },
                onCloseChat = { lifecycleScope.launch { store.closeChat() } },
                onComposerChange = store::updateComposer,
                onSendMessage = { lifecycleScope.launch { store.sendMessage(userInitiatedTap = true) } },
                onRequestAiDraft = { lifecycleScope.launch { store.generateAiDraftReply() } },
                onPickPhoto = ::launchPhotoPicker,
                onPickFile = ::launchFilePicker,
                onClearPendingMedia = store::clearPendingMedia,
                onStartReply = store::startReply,
                onCancelReply = store::cancelReply,
                onStartEdit = store::startEdit,
                onCancelEdit = store::cancelEdit,
                onRequestDeleteMessage = store::requestDeleteMessage,
                onDismissDeleteMessage = store::dismissDeleteMessage,
                onConfirmDeleteMessage = { lifecycleScope.launch { store.confirmDeleteMessage() } },
                onReactToMessage = { messageId, emoji ->
                    lifecycleScope.launch { store.reactToMessage(messageId, emoji) }
                },
                onOpenForward = store::openForwardSheet,
                onCloseForward = store::closeForwardSheet,
                onForwardTo = { targetChatId, dropAuthor ->
                    lifecycleScope.launch { store.forwardMessageTo(targetChatId, dropAuthor) }
                },
                onPinMessage = { messageId, unpin ->
                    lifecycleScope.launch { store.pinMessage(messageId, unpin) }
                },
                onOpenProfile = { chatId -> lifecycleScope.launch { store.openProfile(chatId) } },
                onLoadMoreProfileMembers = { lifecycleScope.launch { store.loadMoreProfileMembers() } },
                onCloseProfile = store::closeProfile,
                onOpenEditProfile = { lifecycleScope.launch { store.openEditProfile() } },
                onCloseEditProfile = store::closeEditProfile,
                onPickProfilePhoto = ::launchProfilePhotoPicker,
                onClearProfilePhoto = store::markClearProfilePhoto,
                onSaveEditProfile = { first, last, about ->
                    lifecycleScope.launch { store.saveMeProfile(first, last, about) }
                },
                onToggleMute = { lifecycleScope.launch { store.toggleMuteActiveChat() } },
                onInChatSearchToggle = store::setInChatSearchOpen,
                onInChatSearchQueryChange = store::updateInChatSearchQuery,
                onRunInChatSearch = { lifecycleScope.launch { store.runInChatSearch() } },
                onNewChatDialogChange = store::setNewChatDialogOpen,
                onNewChatUsernameChange = store::updateNewChatUsername,
                onResolveNewChat = {
                    lifecycleScope.launch { store.resolveAndOpenUsername(store.uiState.value.newChatUsername) }
                },
                onApproveProposal = { lifecycleScope.launch { store.approvePendingProposal(displayedProposal) } },
                onDeclineProposal = { lifecycleScope.launch { store.declinePendingProposal(displayedProposal) } },
                onSignOutConfirmChange = store::setSignOutConfirmOpen,
                onSignOut = { lifecycleScope.launch { store.signOut(accountRevision) } },
                onDismissBanner = store::dismissBanner,
            )

            SideEffect {
                if (store === this@TelegramActivity.store && activeSession != null && activeSession === agentClient.ownerSession.value) {
                    renderedState = uiState
                    currentScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
        pendingIntentVersion += 1
    }

    override fun onStart() {
        super.onStart()
        agentClient.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        if (activeSession != null && activeSession === agentClient.ownerSession.value &&
            agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE
        ) {
            lifecycleScope.launch { store.refreshStatusAndData() }
        }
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
        agentClient.disconnect()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): TelegramScreenFrame? {
        val state = if (activeSession != null && activeSession === agentClient.ownerSession.value) {
            store.uiState.value.takeIf { it === renderedState }
        } else null
        return frameCache.frame(state).also(::screenRendered)
    }

    override fun describeScreen(state: TelegramScreenFrame) = store.telegramScreenSurface(state)

    private fun launchPhotoPicker() {
        pendingImportVisit = store.chatVisit
        try {
            photoPickerLauncher.launch("image/*")
        } catch (_: Exception) {
            store.reportError("Photo picker is unavailable on this device.")
        }
    }

    private fun launchFilePicker() {
        pendingImportVisit = store.chatVisit
        try {
            filePickerLauncher.launch("*/*")
        } catch (_: Exception) {
            store.reportError("File picker is unavailable on this device.")
        }
    }

    private fun launchProfilePhotoPicker() {
        if (!store.uiState.value.editProfileOpen || activeSession !== agentClient.ownerSession.value) return
        pendingProfileVisit = store.profileEditVisit
        try {
            profilePhotoPickerLauncher.launch("image/*")
        } catch (_: Exception) {
            pendingProfileVisit = null
            store.reportEditProfileError("Photo picker is unavailable on this device.")
        }
    }

    private fun importProfilePhotoFromUri(uri: Uri) {
        val session = activeSession ?: return
        val visit = pendingProfileVisit ?: return
        pendingProfileVisit = null
        fun current() = session === activeSession && session === agentClient.ownerSession.value &&
            visit == store.profileEditVisit && store.uiState.value.editProfileOpen
        if (!current()) return
        lifecycleScope.launch {
            val outcome: Pair<TelegramProfilePhotoUpload?, String?> = try {
                withContext(Dispatchers.IO) {
                    readBoundedProfilePhotoFromUri(uri)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                null to (err.message ?: "Could not read selected photo.")
            }
            if (!current()) return@launch
            val (upload, errMsg) = outcome
            if (upload != null) {
                store.stageProfilePhoto(upload)
            } else {
                store.reportEditProfileError(errMsg ?: "Could not read selected photo.")
            }
        }
    }

    private fun readBoundedProfilePhotoFromUri(uri: Uri): Pair<TelegramProfilePhotoUpload?, String?> {
        val rawName = resolveDisplayName(uri)
        val rawMime = contentResolver.getType(uri)
        val limit = TelegramMediaPolicy.MAX_MEDIA_BYTES
        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > limit) {
                    return null to "Profile photos must be 4 MB or smaller."
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: return null to "Unable to open selected photo."
        return TelegramMediaPolicy.validateProfilePhoto(bytes, rawName, rawMime)
    }

    private fun importMediaFromUri(uri: Uri, kind: TelegramMediaKind) {
        val session = activeSession ?: return
        val visit = pendingImportVisit ?: return
        pendingImportVisit = null
        if (visit != store.chatVisit || session !== agentClient.ownerSession.value) return
        lifecycleScope.launch {
            val outcome: Pair<TelegramPendingMedia?, String?> = try {
                withContext(Dispatchers.IO) {
                    readBoundedMediaFromUri(uri, kind)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                null to (err.message ?: "Could not read selected file.")
            }
            if (session !== activeSession || session !== agentClient.ownerSession.value || visit != store.chatVisit) return@launch
            val (media, errMsg) = outcome
            if (media != null) {
                store.stageMedia(media)
            } else {
                store.reportError(errMsg ?: "Could not read selected file.")
            }
        }
    }

    private fun readBoundedMediaFromUri(uri: Uri, kind: TelegramMediaKind): Pair<TelegramPendingMedia?, String?> {
        val rawName = resolveDisplayName(uri)
        val rawMime = contentResolver.getType(uri)
        val limit = TelegramMediaPolicy.MAX_MEDIA_BYTES
        val bytes = contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > limit) {
                    return null to "Attachments must be 4 MB or smaller."
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: return null to "Unable to open selected file."
        return TelegramMediaPolicy.validate(bytes, rawName, rawMime, kind)
    }

    private fun resolveDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() } else null
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            TelegramAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = TelegramIntentParser.parse(intent.action, intent.dataString) ?: return
        store.handleDeepLink(parsed)
    }
}
