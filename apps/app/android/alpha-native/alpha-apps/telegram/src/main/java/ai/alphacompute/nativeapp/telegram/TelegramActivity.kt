package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaCoreWaitingScreen
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TelegramActivity : ScreenActionActivity<TelegramScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private var residentStore: TelegramStore? = null
    private val store get() = checkNotNull(residentStore)
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val frameCache = TelegramScreenFrameCache()
    private val filterTabs = ScreenPlacements(TelegramChatFilter.ALL) { currentScreen() }
    private val savedRows = ScreenPlacements("") { currentScreen() }
    private val messageFields = ScreenPlacements(0L) { currentScreen() }
    private var renderedState: TelegramUiState? = null
    private val mountedState = MutableStateFlow<TelegramScreenFrame?>(null)
    private var screenForeground by mutableStateOf(false)
    private var foregroundVisit = Any()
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
                mountedState.value = null
                if (activeSession != null) pendingIntent = null
                pendingImportVisit = null
                pendingProfileVisit = null
                contextPublisher.clear()
                residentStore = null
                if (session != null) {
                    val scopedClient = BinderResidentAgentClient(probe.forSession(session), "telegram")
                    residentStore = TelegramStore(TelegramApiClient(scopedClient), initiallyResumed = isActivityResumed)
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
                    AlphaCoreWaitingScreen(agentClient)
                }
                return@setContent
            }
            androidx.compose.runtime.key(session) { AccountScreen(store) }
        }
    }

    @androidx.compose.runtime.Composable
    private fun AccountScreen(store: TelegramStore) {
        AlphaCommsTheme {
            val accountScope = rememberCoroutineScope()
            val uiState = store.uiState.collectAsState().value
            val connectionState by agentClient.connectionState.collectAsState()
            val contextSnapshot = remember(uiState) { TelegramContextBuilder.fromState(uiState) }
            SideEffect {
                if (uiState.needsSecureWindow()) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else if (store === residentStore && activeSession === agentClient.ownerSession.value) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            var binderReadyForQueuedIntents by remember { mutableStateOf(false) }

            LaunchedEffect(connectionState.mode, isActivityResumed) {
                if (connectionState.mode == TransportMode.BINDER_LIVE && isActivityResumed && store === residentStore) {
                    store.setResumed(true)
                    val incoming = pendingIntent
                    val opening = incoming?.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN ||
                        incoming?.data?.scheme.equals("tg", ignoreCase = true)
                    store.refreshStatusAndData(refreshOpenChat = !opening)
                    binderReadyForQueuedIntents = true
                } else {
                    binderReadyForQueuedIntents = false
                }
            }

            LaunchedEffect(binderReadyForQueuedIntents, pendingIntentVersion, isActivityResumed, screenForeground, uiState.checkingIdentity) {
                if (binderReadyForQueuedIntents && isActivityResumed && screenForeground && store === residentStore && !uiState.checkingIdentity) {
                    pendingIntent?.let { queued ->
                        pendingIntent = null
                        handleIntent(store, queued)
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

            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot, uiState) {
                screenForeground && !uiState.checkingIdentity && store === residentStore &&
                    activeSession != null && activeSession === agentClient.ownerSession.value && uiState === store.uiState.value
            }

            if (uiState.checkingIdentity) {
                androidx.compose.material3.TextButton(
                    enabled = !uiState.loadingStatus,
                    onClick = { accountScope.launch { store.refreshStatusAndData() } },
                ) {
                    androidx.compose.material3.Text(if (uiState.loadingStatus) "Checking Telegram account…" else "Reconnect Telegram")
                }
                return@AlphaCommsTheme
            }

            BackHandler(enabled = uiState.activeChatId != null) {
                when {
                    uiState.forwardingMessage != null -> store.closeForwardSheet()
                    uiState.profileTargetChat != null -> store.closeProfile()
                    uiState.editingMessage != null -> store.cancelEdit()
                    uiState.replyingToMessage != null -> store.cancelReply()
                    else -> accountScope.launch { store.closeChat() }
                }
            }

            val accountRevision = store.accountRevision
            val visit = store.chatVisit
            fun currentVisit() = isActivityResumed && store === residentStore &&
                activeSession != null && activeSession === agentClient.ownerSession.value &&
                accountRevision == store.accountRevision && visit == store.chatVisit && !store.uiState.value.checkingIdentity
            val mediaLoader = remember(store, accountRevision, uiState.isSignedIn) {
                TelegramMediaLoader.createBitmapLoader(store.api)
            }
            androidx.compose.runtime.DisposableEffect(mediaLoader) {
                onDispose { mediaLoader.clearAll() }
            }
            val displayedProposal = uiState.pendingProposal
            TelegramScreen(
                uiState = uiState,
                chatVisit = visit,
                messageFields = messageFields,
                filterTabs = filterTabs,
                savedRows = savedRows,
                mediaLoader = mediaLoader,
                onRetryStatus = { accountScope.launch { store.refreshStatusAndData() } },
                onSelectCountry = store::selectCountry,
                onPhoneChange = store::updatePhoneInput,
                onSubmitPhone = { accountScope.launch { store.submitPhone() } },
                onCodeChange = store::updateCodeInput,
                onSubmitCode = { accountScope.launch { store.submitCode() } },
                onResendCode = { accountScope.launch { store.resendCode() } },
                onPasswordChange = store::updatePasswordInput,
                onSubmitPassword = { accountScope.launch { store.submitPassword() } },
                onStartQr = { accountScope.launch { store.startQrSignIn() } },
                onBackToPhone = { accountScope.launch { store.backToPhoneEntry() } },
                onFilterChange = { filter -> accountScope.launch { store.setFilter(filter) } },
                onSearchChange = store::updateSearchQuery,
                onSearchPlaced = { pill, visible ->
                    frameCache.list.placed(pill, visible)
                    currentScreen()
                },
                onRunSearch = { accountScope.launch(start = CoroutineStart.UNDISPATCHED) { store.runSearch() } },
                onOpenChat = { chatId -> accountScope.launch { store.openChat(chatId) } },
                onCloseChat = { accountScope.launch { store.closeChat() } },
                onComposerChange = { if (currentVisit()) store.updateComposer(it) },
                onSendMessage = {
                    accountScope.launch {
                        if (currentVisit() && store.uiState.value === uiState) store.sendMessage(userInitiatedTap = true)
                    }
                },
                onRequestAiDraft = { accountScope.launch { store.generateAiDraftReply() } },
                onPickPhoto = ::launchPhotoPicker,
                onPickFile = ::launchFilePicker,
                onClearPendingMedia = store::clearPendingMedia,
                onActionTarget = { if (currentVisit()) store.setActionTarget(it) },
                onPhotoViewerChange = store::setPhotoViewerOpen,
                onStartReply = { if (currentVisit()) store.startReply(it) },
                onCancelReply = store::cancelReply,
                onStartEdit = { if (currentVisit()) store.startEdit(it) },
                onCancelEdit = store::cancelEdit,
                onRequestDeleteMessage = { if (currentVisit()) store.requestDeleteMessage(it) },
                onDismissDeleteMessage = store::dismissDeleteMessage,
                onConfirmDeleteMessage = {
                    accountScope.launch {
                        if (currentVisit() && store.uiState.value.pendingDeleteMessage === uiState.pendingDeleteMessage) {
                            store.confirmDeleteMessage()
                        }
                    }
                },
                onReactToMessage = { messageId, emoji ->
                    accountScope.launch { if (currentVisit()) store.reactToMessage(messageId, emoji) }
                },
                onOpenForward = store::openForwardSheet,
                onCloseForward = store::closeForwardSheet,
                onForwardTo = { targetChatId, dropAuthor ->
                    accountScope.launch { store.forwardMessageTo(targetChatId, dropAuthor) }
                },
                onPinMessage = { messageId, unpin ->
                    accountScope.launch { store.pinMessage(messageId, unpin) }
                },
                onOpenProfile = { chatId -> accountScope.launch { store.openProfile(chatId) } },
                onLoadMoreProfileMembers = { accountScope.launch { store.loadMoreProfileMembers() } },
                onCloseProfile = store::closeProfile,
                onOpenEditProfile = { accountScope.launch { store.openEditProfile() } },
                onCloseEditProfile = store::closeEditProfile,
                onPickProfilePhoto = ::launchProfilePhotoPicker,
                onClearProfilePhoto = store::markClearProfilePhoto,
                onSaveEditProfile = { first, last, about ->
                    accountScope.launch { store.saveMeProfile(first, last, about) }
                },
                onToggleMute = { accountScope.launch { store.toggleMuteActiveChat() } },
                onInChatSearchToggle = store::setInChatSearchOpen,
                onInChatSearchQueryChange = store::updateInChatSearchQuery,
                onInChatSearchPlaced = { pill, visible ->
                    frameCache.chat.placed(pill, visible)
                    currentScreen()
                },
                onRunInChatSearch = { accountScope.launch(start = CoroutineStart.UNDISPATCHED) { store.runInChatSearch() } },
                onNewChatDialogChange = store::setNewChatDialogOpen,
                onChatsMenuChange = store::setChatsMenuOpen,
                onNewChatUsernameChange = store::updateNewChatUsername,
                onResolveNewChat = {
                    val ownerVisit = foregroundVisit
                    accountScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        store.resolveNewChat(uiState) { currentVisit() && screenForeground && ownerVisit === foregroundVisit }
                    }
                },
                onApproveProposal = { accountScope.launch { store.approvePendingProposal(displayedProposal) } },
                onDeclineProposal = { accountScope.launch { store.declinePendingProposal(displayedProposal) } },
                onSignOutConfirmChange = store::setSignOutConfirmOpen,
                onSignOut = { accountScope.launch { store.signOut(accountRevision) } },
                onDismissBanner = store::dismissBanner,
            )

            SideEffect {
                if (isActivityResumed && store === residentStore && activeSession != null && activeSession === agentClient.ownerSession.value) {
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
    }

    override fun onPause() {
        foregroundVisit = Any()
        isActivityResumed = false
        residentStore?.let { previous -> lifecycleScope.launch { previous.setResumed(false) } }
        renderedState = null
        currentScreen()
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

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenForeground = topResumed
        if (!topResumed) {
            foregroundVisit = Any()
            contextPublisher.clear()
        }
        currentScreen()
    }

    override fun currentScreen(): TelegramScreenFrame? {
        val state = renderedState?.takeIf {
            screenForeground && isActivityResumed && activeSession != null && activeSession === agentClient.ownerSession.value
        }
        val saved = state?.status?.user?.id?.let { "user:$it" }
            ?.takeIf { TELEGRAM_SAVED_LABEL in savedRows.visible(it) }
        val messageVisit = residentStore?.chatVisit?.takeIf { visit ->
            state?.activeChatId != null &&
                TELEGRAM_MESSAGE_FIELD_LABEL in messageFields.visible(visit) { _, bounds -> bounds.bottom <= rowViewportBottom() }
        }
        val filters = if (state == null || state.activeChatId != null) emptySet() else {
            val bottom = rowViewportBottom()
            filterTabs.visible(state.filter) { _, bounds -> bounds.bottom <= bottom }
        }
        val frame = frameCache.frame(state, saved, messageVisit, filters).also { mountedState.value = it }
            ?.takeIf { it.state === residentStore?.uiState?.value }
        screenRendered(frame)
        return frame
    }

    override fun describeScreen(state: TelegramScreenFrame): ai.alphacompute.nativeapp.common.screen.ScreenSurface? {
        val target = residentStore ?: return null
        val session = activeSession ?: return null
        val revision = target.accountRevision
        fun current() = isActivityResumed && target === residentStore && session === agentClient.ownerSession.value &&
            revision == target.accountRevision
        if (!current()) return null
        return target.telegramScreenSurface(state) { matches ->
            if (state.savedPeer != null && target.uiState.value.activeChatId == state.savedPeer) {
                return@telegramScreenSurface kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                    val drawn = mountedState.first {
                        !current() || !screenForeground || (it != null && it.state === target.uiState.value && matches(it))
                    }
                    current() && screenForeground && drawn != null && drawn === mountedState.value &&
                        drawn.state === target.uiState.value && matches(drawn)
                }
            }
            val drawn = mountedState.first {
                it == null || !current() || it.visit !== state.visit || (it.state === target.uiState.value && matches(it))
            }
            current() && drawn != null && drawn === mountedState.value && drawn.visit === state.visit &&
                drawn.state === target.uiState.value && matches(drawn)
        }
    }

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

    private suspend fun handleIntent(store: TelegramStore, intent: Intent?) {
        val visit = foregroundVisit
        val version = pendingIntentVersion
        val session = activeSession ?: return
        fun current() = isActivityResumed && screenForeground && foregroundVisit === visit &&
            pendingIntentVersion == version && store === residentStore && session === agentClient.ownerSession.value
        if (intent == null || !current() || (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, session)?.let { verified ->
            TelegramAgentOpenHandler.apply(store, verified, ::current)
            return
        }
        val parsed = TelegramIntentParser.parse(intent.action, intent.dataString) ?: return
        intent.data = null
        store.handleDeepLink(parsed, ::current)
    }
}
