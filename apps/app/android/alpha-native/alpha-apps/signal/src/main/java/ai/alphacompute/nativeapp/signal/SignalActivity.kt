package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.AndroidChatVoiceMedia
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import ai.alphacompute.nativeapp.common.ui.AlphaCoreWaitingScreen
import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.PowerManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SUPPORTED_UPLOAD_MIMES = setOf(
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/gif",
    "audio/aac",
    "audio/ogg",
    "video/mp4",
    "application/pdf",
    "text/plain",
)
private val SUPPORTED_PICKER_MIMES = SUPPORTED_UPLOAD_MIMES.toTypedArray()

internal fun signalUploadMime(supplied: String?, fileName: String?, fallback: String): String? {
    val mime = supplied?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (mime in SUPPORTED_UPLOAD_MIMES) return mime
    if (mime.startsWith("audio/")) return null
    return when (fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "pdf" -> "application/pdf"
        "txt", "md", "csv", "log", "json" -> "text/plain"
        "mp4" -> "video/mp4"
        "ogg", "opus" -> "audio/ogg"
        "aac" -> "audio/aac"
        "" -> fallback.takeIf { mime.isEmpty() && it in SUPPORTED_UPLOAD_MIMES }
        else -> null
    }
}

internal class SignalSessions(scope: CoroutineScope, private val probe: BinderBrokerProbe) {
    class Binding(val session: ResidentSession, val store: SignalStore, val jobs: CoroutineScope)
    val client = BinderResidentAgentClient(probe, "signal")
    private val active = MutableStateFlow<Binding?>(null)
    val binding = active.asStateFlow()
    var pendingIntent: Intent? = null
    var pendingIntentVersion by mutableIntStateOf(0)
    var pendingImportVisit: Long? = null
    private var resumed = false

    init {
        scope.launch {
            client.ownerSession.collect { session ->
                val previous = active.value
                if (previous?.session === session) return@collect
                previous?.jobs?.cancel()
                if (previous != null) pendingIntent = null
                pendingImportVisit = null
                previous?.store?.consumePendingExport()
                active.value = session?.let {
                    val scoped = BinderResidentAgentClient(probe.forSession(it), "signal")
                    Binding(
                        it,
                        SignalStore(
                            SignalApiClient(scoped),
                            initiallyResumed = resumed,
                            linkedDeviceOnly = it.signalLoopback,
                        ),
                        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])),
                    )
                }
            }
        }
    }

    fun isCurrent(store: SignalStore): Boolean {
        val current = active.value ?: return false
        return current.store === store && current.session === client.ownerSession.value
    }

    fun ownsScreen(store: SignalStore, screen: SignalUiState): Boolean =
        resumed && isCurrent(store) && store.uiState.value === screen && !screen.checkingIdentity

    fun submit(store: SignalStore, action: suspend SignalStore.() -> Unit) {
        val current = active.value ?: return
        if (!isCurrent(store)) return
        current.jobs.launch { if (isCurrent(store)) store.action() }
    }

    fun setResumed(value: Boolean) {
        resumed = value
        val store = active.value?.store ?: return
        submit(store) { this.setResumed(value) }
    }
}

internal class SignalTask(application: Application) : AndroidViewModel(application) {
    val sessions = SignalSessions(viewModelScope, AndroidBinderBrokerProbe(application))

    private val contentResolver = application.contentResolver

    fun importAttachmentFromUri(uri: Uri, fallbackContentType: String) {
        val visit = sessions.pendingImportVisit ?: return
        sessions.pendingImportVisit = null
        val store = sessions.binding.value?.store ?: return
        if (uri.scheme != "content" || visit != store.chatVisit) return
        sessions.submit(store) {
            val loaded = withContext(Dispatchers.IO) {
                readBoundedAttachmentFromUri(uri, fallbackContentType)
            }
            if (!sessions.isCurrent(store) || visit != chatVisit) return@submit
            loaded.onSuccess { addPendingAttachment(it) }
                .onFailure { reportError("Could not read the selected attachment. Choose a file up to 4 MiB.") }
        }
    }

    fun exportAttachmentToUri(uri: Uri, export: PendingSignalExport) {
        val store = sessions.binding.value?.store ?: return
        val (attachment, bytes, visit) = export
        fun current() = sessions.isCurrent(store) && visit == store.chatVisit &&
            store.uiState.value.containsAttachment(attachment, bytes)
        if (uri.scheme != "content" || !current()) return
        sessions.submit(store) {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    check(current())
                    contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        check(current())
                        out.write(bytes)
                        out.flush()
                    } ?: error("Unable to open destination file.")
                }
            }
            if (!current()) return@submit
            saved.onSuccess { reportStatusMessage("Saved ${attachment.displayName}.") }
                .onFailure { reportError("Failed to save the selected attachment.") }
        }
    }

    private fun readBoundedAttachmentFromUri(uri: Uri, fallbackContentType: String): Result<PendingSignalAttachment> =
        runCatching {
            val rawName = resolveDisplayName(uri)
            val rawMime = signalUploadMime(contentResolver.getType(uri), rawName, fallbackContentType)
                ?: error("Unsupported file type. Supported formats: JPEG, PNG, WebP, GIF, MP4, AAC, OGG, PDF, and plain text.")
            val fileName = rawName ?: if (rawMime.startsWith("image/", ignoreCase = true)) {
                "photo.jpg"
            } else {
                "attachment"
            }
            val limit = SignalStore.MAX_MESSAGE_ATTACHMENT_BYTES
            val bytes = contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8_192)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > limit) {
                        error("Selected file exceeds the 4 MiB limit.")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: error("Unable to open selected file.")
            if (bytes.isEmpty()) error("Selected file is empty.")

            var width = 0
            var height = 0
            if (rawMime.startsWith("image/", ignoreCase = true)) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    width = bounds.outWidth
                    height = bounds.outHeight
                }
            }
            PendingSignalAttachment(
                localId = "local-${UUID.randomUUID()}",
                contentType = rawMime,
                fileName = fileName.take(128),
                bytes = bytes,
                width = width,
                height = height,
            )
        }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() } else null
            } else {
                null
            }
        }
    }.getOrNull()

    override fun onCleared() {
        sessions.client.disconnect()
    }
}

class SignalActivity : ScreenActionActivity<SignalScreenFrame>() {
    private val task by viewModels<SignalTask>()
    private val sessions get() = task.sessions
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var store: SignalStore
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val mounts = SignalScreenMounts(::publishScreen)
    private val frameCache = SignalScreenFrameCache(mounts)
    private var screenForeground by mutableStateOf(false)
    private var renderedState: SignalUiState? = null
    private var isActivityResumed by mutableStateOf(false)
    private val voiceMedia by lazy { AndroidChatVoiceMedia(application) }
    private var currentVoice: SignalVoiceReview? = null
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val message = if (granted) "Tap Voice to start recording." else "Allow microphone access in Settings to record a voice message."
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun mayRecord(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false &&
            getSystemService(PowerManager::class.java)?.isInteractive == true &&
            getSystemService(AudioManager::class.java)?.isMicrophoneMute == false

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            task.importAttachmentFromUri(uri, fallbackContentType = "image/jpeg")
        } else sessions.pendingImportVisit = null
    }

    private val fallbackImagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            task.importAttachmentFromUri(uri, fallbackContentType = "image/jpeg")
        } else sessions.pendingImportVisit = null
    }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            task.importAttachmentFromUri(uri, fallbackContentType = "application/octet-stream")
        } else sessions.pendingImportVisit = null
    }

    private val saveAttachmentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val export = sessions.binding.value?.store?.consumePendingExport()
        if (uri != null && export != null) task.exportAttachmentToUri(uri, export)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentClient = sessions.client
        contextPublisher = AlphaContextPublisher.create(applicationContext, "signal")
        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        lifecycleScope.launch {
            sessions.binding.collect { binding ->
                currentVoice?.cancel()
                renderedState = null
                contactPhotoLoader.clearAll()
                contextPublisher.clear()
                if (binding != null) store = binding.store
                activeSession = binding?.session
                publishScreen()
            }
        }
        if (savedInstanceState == null) intent?.let(::acceptIntent)

        setContent {
            val session = activeSession
            val observed = agentClient.ownerSession.collectAsState().value
            if (session == null || session !== observed) {
                AlphaCommsTheme {
                    AlphaCoreWaitingScreen(onRetry = agentClient::connect)
                }
                return@setContent
            }
            androidx.compose.runtime.key(session) { AccountScreen(store) }
        }
    }

    @androidx.compose.runtime.Composable
    private fun AccountScreen(store: SignalStore) {
        AlphaCommsTheme {
            val uiState = store.uiState.collectAsState().value
            val connectionState by agentClient.connectionState.collectAsState()
            val renderedProposal = uiState.pendingProposal
            val displayedNumber = uiState.safetyNumberSheet
            val displayedCode = uiState.status?.transferSasCode
            val displayedTicket = uiState.status?.transferTicket
            val contextSnapshot = remember(uiState) { SignalContextBuilder.fromState(uiState) }
            SideEffect {
                if (contextSnapshot.sensitive || uiState.checkingIdentity) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            var binderReadyForQueuedIntents by remember { mutableStateOf(false) }

            LaunchedEffect(connectionState.mode, isActivityResumed) {
                binderReadyForQueuedIntents = false
                if (isActivityResumed && connectionState.mode == TransportMode.BINDER_LIVE) {
                    store.refreshStatusAndData()
                    binderReadyForQueuedIntents = isActivityResumed && sessions.isCurrent(store)
                }
            }

            LaunchedEffect(binderReadyForQueuedIntents, sessions.pendingIntentVersion, uiState.checkingIdentity) {
                if (binderReadyForQueuedIntents && isActivityResumed && sessions.isCurrent(store) && !uiState.checkingIdentity) {
                    sessions.pendingIntent?.let { queued ->
                        sessions.pendingIntent = null
                        handleIntent(queued)
                        publishScreen()
                    }
                }
            }

            LaunchedEffect(isActivityResumed, connectionState.mode, uiState.pollIntervalMs) {
                if (!isActivityResumed || connectionState.mode != TransportMode.BINDER_LIVE) return@LaunchedEffect
                val intervalMs = uiState.pollIntervalMs ?: return@LaunchedEffect
                while (isActive) {
                    delay(intervalMs)
                    store.refreshStatusAndData(isBackgroundPoll = true)
                }
            }

            if (uiState.checkingIdentity) {
                SideEffect { contextPublisher.clear() }
                androidx.compose.material3.TextButton(
                    enabled = !uiState.loadingStatus,
                    onClick = { sessions.submit(store) { refreshStatusAndData() } },
                ) {
                    androidx.compose.material3.Text(if (uiState.loadingStatus) "Checking Signal account…" else "Reconnect Signal")
                }
                return@AlphaCommsTheme
            }

            val visit = store.chatVisit
            fun sameVisit() = isActivityResumed && sessions.isCurrent(store) && visit == store.chatVisit
            fun submit(action: suspend SignalStore.() -> Unit) {
                if (sameVisit()) sessions.submit(store) { if (chatVisit == visit) action() }
            }

            val voice = remember(store, visit) {
                SignalVoiceReview(
                    lifecycleScope,
                    voiceMedia,
                    allowed = { sameVisit() && store.uiState.value.canRecordVoice && mayRecord() },
                    stageAttachment = store::addPendingAttachment,
                    report = store::reportError,
                )
            }
            val reviewingVoice = voice.stage != null
            DisposableEffect(voice) {
                currentVoice = voice
                onDispose {
                    voice.cancel()
                    if (currentVoice === voice) currentVoice = null
                }
            }
            PublishScreenContext(contextPublisher, isActivityResumed, contextSnapshot.takeUnless { reviewingVoice }, uiState) {
                screenForeground && voice.stage == null && sessions.ownsScreen(store, uiState)
            }

            if (reviewingVoice) SignalVoiceDialog(voice)

            BackHandler(enabled = !uiState.isLinked && uiState.onboardingChoice != SignalOnboardingChoice.HUB) {
                submit { cancelOnboarding() }
            }

            BackHandler(enabled = uiState.activeChatId != null) {
                when {
                    uiState.editingMessage != null -> store.cancelEdit()
                    uiState.replyingToMessage != null -> store.cancelReply()
                    else -> submit { closeChat() }
                }
            }

            androidx.compose.runtime.key(visit) {
                SignalScreen(
                    mounts = mounts,
                    uiState = uiState,
                    contactPhotoLoader = contactPhotoLoader,
                    onRetryStatus = { submit { refreshStatusAndData() } },
                    onSyncFromPhone = { submit { syncFromPhone() } },
                    onMarkListedRead = {
                        if (sessions.ownsScreen(store, uiState)) submit { markListedRead(uiState) }
                    },
                    onSelectOnboardingChoice = store::selectOnboardingChoice,
                    onDeviceNameChange = store::updateDeviceName,
                    onStartLink = { submit { startDeviceLinking() } },
                    onCancelLink = { submit { cancelOnboarding() } },
                    onConfirmLink = { submit { confirmDeviceLink() } },
                    onPollLinkStatus = { submit { pollLinkStatus() } },
                    onRegisterPhoneChange = store::updateRegisterPhone,
                    onStartRegistration = { transport -> submit { startRegistration(transport) } },
                    onRegisterCaptchaChange = store::updateRegisterCaptcha,
                    onSubmitCaptcha = { submit { submitRegistrationCaptcha() } },
                    onRegisterCodeChange = store::updateRegisterCode,
                    onVerifyCode = { submit { verifyRegistrationCode() } },
                    onRegisterDisplayNameChange = store::updateRegisterDisplayName,
                    onRegisterPinChange = store::updateRegisterPin,
                    onRegisterRegLockChange = store::updateRegisterRegLock,
                    onSaveProfilePin = { submit { saveRegistrationProfilePin() } },
                    onMigrateMethodChange = store::updateMigrateMethod,
                    onMigratePhoneChange = store::updateMigratePhone,
                    onStartMigration = { method -> submit { startMigration(method) } },
                    onMigratePinChange = store::updateMigratePin,
                    onVerifyMigrationPin = { submit { verifyMigrationPin() } },
                    onConfirmTransferSas = { matched -> submit { confirmTransferSas(matched, displayedCode, displayedTicket) } },
                    onMigratePassphraseChange = store::updateMigratePassphrase,
                    onMigrateBackupPayloadChange = store::updateMigrateBackupPayload,
                    onImportBackup = { submit { importEncryptedBackup() } },
                    onFilterChange = { filter -> submit { setFilter(filter) } },
                    onSearchChange = { query ->
                        if (sameVisit()) {
                            store.updateSearchQuery(query)
                            if (query.isBlank()) submit { runSearch() }
                        }
                    },
                    onRunSearch = { edit -> submit { runSearch(edit) } },
                    onOpenChat = { chatId, title -> submit { openChat(chatId, fallbackTitle = title) } },
                    onCloseChat = { submit { closeChat() } },
                    onCreateChat = { recipient, title -> submit { createNewChat(recipient, title) } },
                    onCreateGroup = { title, members -> submit { createGroup(title, members) } },
                    onTogglePin = { chat -> submit { togglePinChat(chat) } },
                    onToggleMute = { chat -> submit { toggleMuteChat(chat) } },
                    onToggleArchive = { chat -> submit { toggleArchiveChat(chat) } },
                    onRespondRequest = { chatId, decision -> submit { respondToRequest(chatId, decision) } },
                    onSetDisappearing = { chatId, seconds -> submit { setDisappearingTimer(chatId, seconds) } },
                    onLeaveGroup = { groupId -> submit { leaveGroup(groupId) } },
                    onComposerChange = { if (sameVisit()) store.updateComposer(it) },
                    onSendMessage = {
                        if (store.uiState.value === uiState) submit { sendMessage(userInitiatedTap = true) }
                    },
                    onRequestAiDraft = { submit { generateAiDraftReply() } },
                    onOverlayChange = { if (sameVisit()) store.setOverlay(it) },
                    onActionTarget = { if (sameVisit()) store.setActionTarget(it) },
                    onPhotoViewerChange = {
                        if (sessions.isCurrent(store) && visit == store.chatVisit) store.setPhotoViewerOpen(it)
                    },
                    onStartReply = { if (sameVisit()) store.startReply(it) },
                    onCancelReply = { if (sameVisit()) store.cancelReply() },
                    onStartEdit = { if (sameVisit()) store.startEdit(it) },
                    onCancelEdit = { if (sameVisit()) store.cancelEdit() },
                    onRequestDeleteMessage = { if (sameVisit()) store.requestDeleteMessage(it) },
                    onDismissDeleteMessage = { if (sameVisit()) store.dismissDeleteMessage() },
                    onConfirmDeleteMessage = { forEveryone ->
                        if (store.uiState.value.pendingDeleteMessage === uiState.pendingDeleteMessage) {
                            submit { confirmDeleteMessage(forEveryone) }
                        }
                    },
                    onReactToMessage = { messageId, emoji ->
                        submit { reactToMessage(messageId, emoji) }
                    },
                    onPickPhoto = { if (sameVisit()) launchPhotoPicker() },
                    onPickFile = { if (sameVisit()) launchFilePicker() },
                    onRecordVoice = {
                        if (sameVisit() && currentVoice === voice && store.uiState.value.canRecordVoice) {
                            when {
                                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                                    microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                                !mayRecord() -> store.reportError("Microphone unavailable. Check microphone access.")
                                else -> voice.start()
                            }
                        }
                    },
                    onRemovePendingAttachment = { if (sameVisit()) store.removePendingAttachment(it) },
                    onLoadAttachment = { id -> submit { loadAttachment(id) } },
                    onSaveAttachment = { attachment, bytes ->
                        if (sameVisit()) launchSaveAttachment(attachment, bytes)
                    },
                    onInChatSearchToggle = store::setInChatSearchOpen,
                    onInChatSearchQueryChange = store::updateInChatSearchQuery,
                    onRunInChatSearch = { edit -> submit { runInChatSearch(edit) } },
                    onOpenSafetyNumber = { chatId -> submit { openSafetyNumber(chatId) } },
                    onVerifySafetyNumber = { chatId -> submit { verifySafetyNumber(chatId, displayedNumber) } },
                    onCloseSafetyNumber = store::closeSafetyNumber,
                    onOpenSettings = { open -> submit { setSettingsOpen(open) } },
                    onUnlinkCompanionDevice = { deviceId ->
                        if (store.uiState.value.linkedDevices === uiState.linkedDevices) {
                            submit { unlinkCompanionDevice(deviceId) }
                        }
                    },
                    onUpdatePolicy = { policy ->
                        if (store.uiState.value.agentPolicy === uiState.agentPolicy) submit { updatePolicy(policy) }
                    },
                    onEditProposal = { submit { editProposal(renderedProposal) } },
                    onApproveProposal = { submit { decideProposal(renderedProposal, approve = true) } },
                    onDeclineProposal = { submit { decideProposal(renderedProposal, approve = false) } },
                    onUnlinkConfirmChange = { if (sameVisit()) store.setUnlinkConfirmOpen(it) },
                    onConfirmUnlink = {
                        if (uiState.unlinkConfirmOpen && store.uiState.value.unlinkConfirmOpen) {
                            submit { unlinkDevice() }
                        }
                    },
                    onDismissBanner = store::dismissBanner,
                )
            }

            SideEffect {
                if (sessions.isCurrent(store)) {
                    renderedState = uiState.takeUnless { reviewingVoice }
                    publishScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenRendered(frameCache.rendered(null))
        currentVoice?.cancel()
        acceptIntent(intent)
    }

    private fun acceptIntent(incoming: Intent) {
        setIntent(Intent(Intent.ACTION_MAIN))
        sessions.pendingIntent = null
        if (SignalIntentParser.isPairingLink(incoming.action, incoming.dataString)) {
            android.widget.Toast.makeText(
                this,
                "To link a device, scan this code in Signal on your primary phone.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        sessions.pendingIntent = incoming
        sessions.pendingIntentVersion += 1
    }

    override fun onStart() {
        super.onStart()
        agentClient.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        contactPhotoLoader.clearAll()
        isActivityResumed = true
        sessions.setResumed(true)
    }

    override fun onPause() {
        isActivityResumed = false
        renderedState = null
        publishScreen()
        currentVoice?.cancel()
        sessions.setResumed(false)
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        currentVoice?.cancel()
        contactPhotoLoader.clearAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenForeground = topResumed
        if (!topResumed) contextPublisher.clear()
        publishScreen()
    }

    private fun publishScreen() {
        screenRendered(currentScreen())
    }

    override fun currentScreen(): SignalScreenFrame? {
        val rendered = renderedState?.takeIf {
            screenForeground && isActivityResumed && currentVoice?.stage == null && activeSession != null &&
                activeSession === agentClient.ownerSession.value && sessions.isCurrent(store) && !it.checkingIdentity
        }
        return frameCache.rendered(rendered)?.takeIf { it.state === store.uiState.value }
    }

    override fun describeScreen(state: SignalScreenFrame) = store.signalScreenSurface(state, frameCache)

    private fun launchPhotoPicker() {
        if (sessions.pendingImportVisit != null || store.hasPendingExport) return
        sessions.pendingImportVisit = store.chatVisit
        val launched = runCatching {
            if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            } else {
                fallbackImagePickerLauncher.launch(arrayOf("image/jpeg", "image/png", "image/webp", "image/gif"))
            }
            true
        }.getOrDefault(false)
        if (!launched) {
            sessions.pendingImportVisit = null
            store.reportError("Photo picker is unavailable on this device.")
        }
    }

    private fun launchFilePicker() {
        if (sessions.pendingImportVisit != null || store.hasPendingExport) return
        sessions.pendingImportVisit = store.chatVisit
        val launched = runCatching {
            filePickerLauncher.launch(SUPPORTED_PICKER_MIMES)
            true
        }.getOrDefault(false)
        if (!launched) {
            sessions.pendingImportVisit = null
            store.reportError("File picker is unavailable on this device.")
        }
    }

    private fun launchSaveAttachment(attachment: SignalAttachment, bytes: ByteArray) {
        if (store.hasPendingExport || sessions.pendingImportVisit != null || !store.uiState.value.containsAttachment(attachment, bytes)) return
        store.stagePendingExport(attachment, bytes)
        val launched = runCatching {
            saveAttachmentLauncher.launch(attachment.displayName)
            true
        }.getOrDefault(false)
        if (!launched) {
            store.consumePendingExport()
            store.reportError("Document saver is unavailable on this device.")
        }
    }

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            SignalAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = SignalIntentParser.parse(intent.action, intent.dataString) ?: return
        store.handleDeepLink(parsed)
    }
}
