package ai.alphacompute.nativeapp.signal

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
import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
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
    private var activeSession by mutableStateOf<ResidentSession?>(null)
    private val frameCache = SignalScreenFrameCache()
    private var renderedState: SignalUiState? = null
    private var isActivityResumed by mutableStateOf(false)
    private var pendingIntent: Intent? = null
    private var pendingIntentVersion by mutableIntStateOf(0)
    private data class PendingExport(val visit: Long, val attachment: SignalAttachment, val bytes: ByteArray)
    private var pendingImportVisit: Long? = null
    private var pendingExport: PendingExport? = null

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            importAttachmentFromUri(uri, fallbackContentType = "image/jpeg")
        } else pendingImportVisit = null
    }

    private val fallbackImagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importAttachmentFromUri(uri, fallbackContentType = "image/jpeg")
        } else pendingImportVisit = null
    }

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            importAttachmentFromUri(uri, fallbackContentType = "application/octet-stream")
        } else pendingImportVisit = null
    }

    private val saveAttachmentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val export = pendingExport
        pendingExport = null
        if (uri != null && export != null) exportAttachmentToUri(uri, export)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        val probe = AndroidBinderBrokerProbe(applicationContext)
        agentClient = BinderResidentAgentClient(probe, "signal")
        contextPublisher = AlphaContextPublisher.create(applicationContext, "signal")
        contactPhotoLoader = AlphaContactPhotoLoader(applicationContext)
        lifecycleScope.launch {
            agentClient.ownerSession.collect { session ->
                if (activeSession === session) return@collect
                if (activeSession != null) pendingIntent = null
                renderedState = null
                contactPhotoLoader.clearAll()
                contextPublisher.clear()
                pendingImportVisit = null
                pendingExport = null
                if (session != null) {
                    val scopedClient = BinderResidentAgentClient(probe.forSession(session), "signal")
                    store = SignalStore(SignalApiClient(scopedClient), initiallyResumed = isActivityResumed)
                }
                activeSession = session
                currentScreen()
            }
        }
        intent?.let(::acceptIntent)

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
    private fun AccountScreen(store: SignalStore) {
        AlphaCommsTheme {
            val uiState by store.uiState.collectAsState()
            val connectionState by agentClient.connectionState.collectAsState()
            val renderedProposal = uiState.pendingProposal
            val contextSnapshot = remember(uiState) { SignalContextBuilder.fromState(uiState) }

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

            val visit = store.chatVisit
            fun sameVisit() = activeSession != null && activeSession === agentClient.ownerSession.value &&
                store === this@SignalActivity.store && visit == store.chatVisit
            androidx.compose.runtime.key(visit) {
                SignalScreen(
                    uiState = uiState,
                    contactPhotoLoader = contactPhotoLoader,
                    onRetryStatus = { lifecycleScope.launch { store.refreshStatusAndData() } },
                    onDeviceNameChange = store::updateDeviceName,
                    onStartLink = { lifecycleScope.launch { store.startDeviceLinking() } },
                    onCancelLink = store::cancelDeviceLinking,
                    onConfirmLink = { lifecycleScope.launch { store.confirmDeviceLinking() } },
                    onPollLinkStatus = { lifecycleScope.launch { store.pollLinkStatus() } },
                    onFilterChange = { filter -> lifecycleScope.launch { store.setFilter(filter) } },
                    onSearchChange = store::updateSearchQuery,
                    onRunSearch = { lifecycleScope.launch { store.runSearch() } },
                    onOpenChat = { chatId -> lifecycleScope.launch { store.openChat(chatId) } },
                    onCloseChat = { lifecycleScope.launch { store.closeChat() } },
                    onComposerChange = store::updateComposer,
                    onSendMessage = { lifecycleScope.launch { store.sendMessage(userInitiatedTap = true) } },
                    onRequestAiDraft = { lifecycleScope.launch { store.generateAiDraftReply() } },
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
                    onPickPhoto = { if (sameVisit()) launchPhotoPicker() },
                    onPickFile = { if (sameVisit()) launchFilePicker() },
                    onRemovePendingAttachment = store::removePendingAttachment,
                    onLoadAttachment = { id -> lifecycleScope.launch { store.loadAttachment(id) } },
                    onSaveAttachment = { attachment, bytes ->
                        if (sameVisit()) launchSaveAttachment(attachment, bytes)
                    },
                    onInChatSearchToggle = store::setInChatSearchOpen,
                    onInChatSearchQueryChange = store::updateInChatSearchQuery,
                    onRunInChatSearch = { lifecycleScope.launch { store.runInChatSearch() } },
                    onApproveProposal = { lifecycleScope.launch { store.decideProposal(renderedProposal, approve = true) } },
                    onDeclineProposal = { lifecycleScope.launch { store.decideProposal(renderedProposal, approve = false) } },
                    onUnlinkConfirmChange = store::setUnlinkConfirmOpen,
                    onConfirmUnlink = { lifecycleScope.launch { store.unlinkDevice(wipe = true) } },
                    onDismissBanner = store::dismissBanner,
                )
            }

            SideEffect {
                renderedState = uiState
                currentScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptIntent(intent)
    }

    private fun acceptIntent(incoming: Intent) {
        setIntent(Intent(Intent.ACTION_MAIN))
        pendingIntent = null
        if (SignalIntentParser.isPairingLink(incoming.action, incoming.dataString)) {
            android.widget.Toast.makeText(
                this,
                "To link a device, scan this code in Signal on your primary phone.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        pendingIntent = incoming
        pendingIntentVersion += 1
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
        val session = activeSession ?: return
        val visibleStore = store
        lifecycleScope.launch {
            visibleStore.setResumed(true)
            if (isActivityResumed && session === agentClient.ownerSession.value &&
                agentClient.connectionState.value.mode == TransportMode.BINDER_LIVE
            ) {
                visibleStore.refreshStatusAndData()
            }
        }
    }

    override fun onPause() {
        isActivityResumed = false
        if (activeSession != null) {
            val visibleStore = store
            lifecycleScope.launch { visibleStore.setResumed(false) }
        }
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        agentClient.disconnect()
        contactPhotoLoader.clearAll()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): SignalScreenFrame? {
        val state = if (activeSession != null && activeSession === agentClient.ownerSession.value) {
            store.uiState.value.takeIf { it === renderedState }
        } else null
        return frameCache.frame(state).also(::screenRendered)
    }

    override fun describeScreen(state: SignalScreenFrame) = store.signalScreenSurface(state)

    private fun launchPhotoPicker() {
        if (pendingImportVisit != null || pendingExport != null) return
        pendingImportVisit = store.chatVisit
        val launched = runCatching {
            if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            } else {
                fallbackImagePickerLauncher.launch(arrayOf("image/*"))
            }
            true
        }.getOrDefault(false)
        if (!launched) {
            pendingImportVisit = null
            store.reportError("Photo picker is unavailable on this device.")
        }
    }

    private fun launchFilePicker() {
        if (pendingImportVisit != null || pendingExport != null) return
        pendingImportVisit = store.chatVisit
        val launched = runCatching {
            filePickerLauncher.launch(arrayOf("*/*"))
            true
        }.getOrDefault(false)
        if (!launched) {
            pendingImportVisit = null
            store.reportError("File picker is unavailable on this device.")
        }
    }

    private fun launchSaveAttachment(attachment: SignalAttachment, bytes: ByteArray) {
        if (pendingExport != null || pendingImportVisit != null || !store.uiState.value.containsAttachment(attachment, bytes)) return
        pendingExport = PendingExport(store.chatVisit, attachment, bytes)
        val launched = runCatching {
            saveAttachmentLauncher.launch(attachment.displayName)
            true
        }.getOrDefault(false)
        if (!launched) {
            pendingExport = null
            store.reportError("Document saver is unavailable on this device.")
        }
    }

    private fun importAttachmentFromUri(uri: Uri, fallbackContentType: String) {
        val session = activeSession ?: return
        val visit = pendingImportVisit ?: return
        pendingImportVisit = null
        if (session !== agentClient.ownerSession.value || visit != store.chatVisit) return
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                readBoundedAttachmentFromUri(uri, fallbackContentType)
            }
            if (activeSession !== session || session !== agentClient.ownerSession.value || visit != store.chatVisit) return@launch
            loaded.onSuccess { pending ->
                store.addPendingAttachment(pending)
            }.onFailure { err ->
                store.reportError(err.message ?: "Could not read selected file.")
            }
        }
    }

    private fun exportAttachmentToUri(uri: Uri, export: PendingExport) {
        val session = activeSession ?: return
        val (visit, attachment, bytes) = export
        val name = attachment.displayName
        if (uri.scheme != "content" || session !== agentClient.ownerSession.value || visit != store.chatVisit ||
            !store.uiState.value.containsAttachment(attachment, bytes)
        ) return
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    check(session === agentClient.ownerSession.value)
                    contentResolver.openOutputStream(uri, "wt")?.use { out ->
                        check(session === agentClient.ownerSession.value)
                        out.write(bytes)
                        out.flush()
                    } ?: error("Unable to open destination file.")
                }
            }
            if (activeSession !== session || session !== agentClient.ownerSession.value || visit != store.chatVisit) return@launch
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
            val resolvedMime = contentResolver.getType(uri)?.trim()?.takeIf { it.isNotEmpty() }
            val mime = when {
                resolvedMime != null && !resolvedMime.equals("application/octet-stream", ignoreCase = true) -> resolvedMime
                else -> inferMimeFromFileName(rawName) ?: resolvedMime ?: fallbackContentType
            }
            val fileName = rawName ?: if (mime.startsWith("image/", ignoreCase = true)) {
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
                        error("Selected file exceeds the 4 MiB Signal message limit.")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: error("Unable to open selected file.")
            if (bytes.isEmpty()) error("Selected file is empty.")

            var width = 0
            var height = 0
            if (mime.startsWith("image/", ignoreCase = true)) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    width = bounds.outWidth
                    height = bounds.outHeight
                }
            }
            PendingSignalAttachment(
                localId = "local-${UUID.randomUUID()}",
                contentType = mime,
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
        AlphaNativeAgentOpenActivity.consumeHandoff(intent, activeSession)?.let { verified ->
            SignalAgentOpenHandler.apply(store, verified)
            return
        }
        val parsed = SignalIntentParser.parse(intent.action, intent.dataString) ?: return
        store.handleDeepLink(parsed)
    }
}
