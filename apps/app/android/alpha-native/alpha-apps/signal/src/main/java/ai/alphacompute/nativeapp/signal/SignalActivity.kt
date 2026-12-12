package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.AlphaCommsTheme
import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.ResidentAgentClient
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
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
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SignalActivity : ScreenActionActivity<SignalScreenFrame>() {
    private lateinit var agentClient: ResidentAgentClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var contactPhotoLoader: AlphaContactPhotoLoader
    private lateinit var store: SignalStore
    private val mounts = SignalScreenMounts(::publishScreen)
    private val frameCache = SignalScreenFrameCache(mounts)
    private var screenForeground = false
    private var renderedState: SignalUiState? = null
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null
    private var pendingIntentVersion by mutableIntStateOf(0)

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            importAttachmentFromUri(uri, fallbackContentType = "image/jpeg")
        }
    }

    private val fallbackImagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importAttachmentFromUri(uri, fallbackContentType = "image/jpeg")
        }
    }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importAttachmentFromUri(uri, fallbackContentType = "application/pdf")
        }
    }

    private val saveAttachmentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val pending = store.consumePendingExport()
        if (uri != null && pending != null) {
            exportAttachmentToUri(uri, pending.attachment.displayName, pending.bytes)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentClient = BinderResidentAgentClient.create(applicationContext, "signal")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "signal")
        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        store = SignalStore(SignalApiClient(agentClient))
        pendingIntent = intent
        if (intent != null) {
            pendingIntentVersion += 1
        }

        setContent {
            AlphaCommsTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by agentClient.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { SignalContextBuilder.fromState(uiState) }

                LaunchedEffect(contextSnapshot.sensitive) {
                    if (contextSnapshot.sensitive) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }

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

                LaunchedEffect(isActivityResumed, connectionState.mode, uiState.isLinkingFlow, uiState.isLinked) {
                    if (!isActivityResumed || connectionState.mode != TransportMode.BINDER_LIVE) return@LaunchedEffect
                    val intervalMs = when {
                        uiState.isLinkingFlow -> 2_000L
                        uiState.isLinked -> 5_000L
                        else -> return@LaunchedEffect
                    }
                    while (isActive) {
                        delay(intervalMs)
                        store.refreshStatusAndData(isBackgroundPoll = true)
                    }
                }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.activeChatId != null) {
                    when {
                        uiState.editingMessage != null -> store.cancelEdit()
                        uiState.replyingToMessage != null -> store.cancelReply()
                        else -> lifecycleScope.launch { store.closeChat() }
                    }
                }

                SignalScreen(
                    mounts = mounts,
                    uiState = uiState,
                    contactPhotoLoader = contactPhotoLoader,
                    onRetryStatus = { lifecycleScope.launch { store.refreshStatusAndData() } },
                    onSyncFromPhone = { lifecycleScope.launch { store.syncFromPhone() } },
                    onSelectOnboardingChoice = store::selectOnboardingChoice,
                    onDeviceNameChange = store::updateDeviceName,
                    onStartLink = { lifecycleScope.launch { store.startDeviceLinking() } },
                    onCancelLink = store::cancelDeviceLinking,
                    onConfirmLink = { lifecycleScope.launch { store.confirmDeviceLink() } },
                    onPollLinkStatus = { lifecycleScope.launch { store.pollLinkStatus() } },
                    onRegisterPhoneChange = store::updateRegisterPhone,
                    onStartRegistration = { transport -> lifecycleScope.launch { store.startRegistration(transport) } },
                    onRegisterCaptchaChange = store::updateRegisterCaptcha,
                    onSubmitCaptcha = { lifecycleScope.launch { store.submitRegistrationCaptcha() } },
                    onRegisterCodeChange = store::updateRegisterCode,
                    onVerifyCode = { lifecycleScope.launch { store.verifyRegistrationCode() } },
                    onRegisterDisplayNameChange = store::updateRegisterDisplayName,
                    onRegisterPinChange = store::updateRegisterPin,
                    onRegisterRegLockChange = store::updateRegisterRegLock,
                    onSaveProfilePin = { lifecycleScope.launch { store.saveRegistrationProfilePin() } },
                    onMigrateMethodChange = store::updateMigrateMethod,
                    onMigratePhoneChange = store::updateMigratePhone,
                    onStartMigration = { method -> lifecycleScope.launch { store.startMigration(method) } },
                    onMigratePinChange = store::updateMigratePin,
                    onVerifyMigrationPin = { lifecycleScope.launch { store.verifyMigrationPin() } },
                    onConfirmTransferSas = { matched -> lifecycleScope.launch { store.confirmTransferSas(matched) } },
                    onMigratePassphraseChange = store::updateMigratePassphrase,
                    onMigrateBackupPayloadChange = store::updateMigrateBackupPayload,
                    onImportBackup = { lifecycleScope.launch { store.importEncryptedBackup() } },
                    onFilterChange = { filter -> lifecycleScope.launch { store.setFilter(filter) } },
                    onSearchChange = store::updateSearchQuery,
                    onRunSearch = { edit -> lifecycleScope.launch { store.runSearch(edit) } },
                    onOpenChat = { chatId, title -> lifecycleScope.launch { store.openChat(chatId, fallbackTitle = title) } },
                    onCloseChat = { lifecycleScope.launch { store.closeChat() } },
                    onCreateChat = { recipient, title -> lifecycleScope.launch { store.createNewChat(recipient, title) } },
                    onCreateGroup = { title, members -> lifecycleScope.launch { store.createGroup(title, members) } },
                    onTogglePin = { chat -> lifecycleScope.launch { store.togglePinChat(chat) } },
                    onToggleMute = { chat -> lifecycleScope.launch { store.toggleMuteChat(chat) } },
                    onToggleArchive = { chat -> lifecycleScope.launch { store.toggleArchiveChat(chat) } },
                    onRespondRequest = { chatId, decision -> lifecycleScope.launch { store.respondToRequest(chatId, decision) } },
                    onSetDisappearing = { chatId, seconds -> lifecycleScope.launch { store.setDisappearingTimer(chatId, seconds) } },
                    onLeaveGroup = { groupId -> lifecycleScope.launch { store.leaveGroup(groupId) } },
                    onComposerChange = store::updateComposer,
                    onSendMessage = { lifecycleScope.launch { store.sendMessage(userInitiatedTap = true) } },
                    onOverlayChange = store::setOverlay,
                    onActionTarget = store::setActionTarget,
                    onPhotoViewerChange = store::setPhotoViewerOpen,
                    onStartReply = store::startReply,
                    onCancelReply = store::cancelReply,
                    onStartEdit = store::startEdit,
                    onCancelEdit = store::cancelEdit,
                    onRequestDeleteMessage = store::requestDeleteMessage,
                    onDismissDeleteMessage = store::dismissDeleteMessage,
                    onConfirmDeleteMessage = { forEveryone ->
                        lifecycleScope.launch { store.confirmDeleteMessage(forEveryone) }
                    },
                    onReactToMessage = { messageId, emoji ->
                        lifecycleScope.launch { store.reactToMessage(messageId, emoji) }
                    },
                    onRequestAiDraft = { lifecycleScope.launch { store.generateAiDraftReply() } },
                    onPickPhoto = ::launchPhotoPicker,
                    onPickFile = ::launchFilePicker,
                    onRemovePendingAttachment = store::removePendingAttachment,
                    onLoadAttachment = { id -> lifecycleScope.launch { store.loadAttachment(id) } },
                    onSaveAttachment = ::launchSaveAttachment,
                    onInChatSearchToggle = store::setInChatSearchOpen,
                    onInChatSearchQueryChange = store::updateInChatSearchQuery,
                    onRunInChatSearch = { edit -> lifecycleScope.launch { store.runInChatSearch(edit) } },
                    onOpenSafetyNumber = { chatId -> lifecycleScope.launch { store.openSafetyNumber(chatId) } },
                    onVerifySafetyNumber = { chatId -> lifecycleScope.launch { store.verifySafetyNumber(chatId) } },
                    onCloseSafetyNumber = store::closeSafetyNumber,
                    onOpenSettings = { open -> lifecycleScope.launch { store.setSettingsOpen(open) } },
                    onUnlinkCompanionDevice = { deviceId -> lifecycleScope.launch { store.unlinkCompanionDevice(deviceId) } },
                    onUpdatePolicy = { policy -> lifecycleScope.launch { store.updatePolicy(policy) } },
                    onApproveProposal = { lifecycleScope.launch { store.approvePendingProposal() } },
                    onDeclineProposal = { lifecycleScope.launch { store.declinePendingProposal() } },
                    onUnlinkConfirmChange = store::setUnlinkConfirmOpen,
                    onConfirmUnlink = { lifecycleScope.launch { store.unlinkDevice() } },
                    onDismissBanner = store::dismissBanner,
                )

                SideEffect {
                    renderedState = uiState
                    publishScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        screenRendered(frameCache.rendered(null))
        setIntent(intent)
        if (agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE) {
            lifecycleScope.launch {
                handleIntent(intent)
                publishScreen()
            }
        } else {
            pendingIntent = intent
            pendingIntentVersion += 1
        }
    }

    override fun onStart() {
        super.onStart()
        agentClient.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        contactPhotoLoader.clearMisses()
        if (agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE) {
            lifecycleScope.launch { store.refreshStatusAndData() }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        publishScreen()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        agentClient.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contactPhotoLoader.clearAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        screenForeground = topResumed
        publishScreen()
    }

    private fun publishScreen() {
        screenRendered(mountedFrame())
    }

    private fun mountedFrame() = frameCache.rendered(renderedState?.takeIf { screenForeground && isActivityResumed })

    override fun currentScreen() = mountedFrame()?.takeIf { it.state === store.uiState.value }

    override fun describeScreen(state: SignalScreenFrame) = store.signalScreenSurface(state, frameCache)

    private fun launchPhotoPicker() {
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
            store.reportError("Photo picker is unavailable on this device.")
        }
    }

    private fun launchFilePicker() {
        val launched = runCatching {
            filePickerLauncher.launch(SUPPORTED_PICKER_MIMES)
            true
        }.getOrDefault(false)
        if (!launched) {
            store.reportError("File picker is unavailable on this device.")
        }
    }

    private fun launchSaveAttachment(attachment: SignalAttachment, bytes: ByteArray) {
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

    private fun importAttachmentFromUri(uri: Uri, fallbackContentType: String) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                readBoundedAttachmentFromUri(uri, fallbackContentType)
            }
            loaded.onSuccess { pending ->
                store.addPendingAttachment(pending)
            }.onFailure { err ->
                store.reportError(err.message ?: "Could not read selected file.")
            }
        }
    }

    private fun exportAttachmentToUri(uri: Uri, name: String, bytes: ByteArray) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("Unable to open destination file.")
                }
            }
            saved.onSuccess {
                store.reportStatusMessage("Saved $name.")
            }.onFailure { err ->
                store.reportError(err.message ?: "Failed to save $name.")
            }
        }
    }

    private fun readBoundedAttachmentFromUri(uri: Uri, fallbackContentType: String): Result<PendingSignalAttachment> =
        runCatching {
            val rawName = resolveDisplayName(uri)
            val resolvedMime = contentResolver.getType(uri)?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            val inferred = inferMimeFromFileName(rawName)
            val rawMime = when {
                resolvedMime != null && resolvedMime in SUPPORTED_UPLOAD_MIMES -> resolvedMime
                inferred != null && inferred in SUPPORTED_UPLOAD_MIMES -> inferred
                fallbackContentType in SUPPORTED_UPLOAD_MIMES && resolvedMime == null -> fallbackContentType
                else -> error("Unsupported file type. Supported formats: JPEG, PNG, WebP, GIF, MP4, AAC, OGG, PDF, and plain text.")
            }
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
                fileName = fileName.take(180),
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

    private fun inferMimeFromFileName(fileName: String?): String? {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "txt", "md", "csv", "log", "json" -> "text/plain"
            "mp4" -> "video/mp4"
            "ogg", "opus" -> "audio/ogg"
            "aac", "m4a" -> "audio/aac"
            else -> null
        }
    }

    private suspend fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            SignalAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = SignalIntentParser.parse(intent.action, intent.dataString) ?: return
        store.handleDeepLink(parsed)
    }

    companion object {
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
    }
}
