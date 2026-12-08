package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AssistantActivity : ScreenActionActivity<AssistantNavigationFrame>() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var database: AlphaAssistantDatabase
    private lateinit var voiceBridge: AndroidSpeechVoiceBridge
    private lateinit var store: AssistantStore
    private val navigation = AssistantScreenNavigation(
        { store.uiState.value },
        { store.updateComposer(it) },
        { state, value -> store.updateVoiceTranscript(state.voiceVisit, value, state) },
        ::canStartScreenThread,
        { state -> if (canStartScreenThread()) store.startNewThread(state) else null },
        ::screenRendered,
    )
    private var screenshotDecodeJob: Job? = null
    private var isActivityResumed by mutableStateOf(false)

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        openVoiceCaptureSheet()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "assistant")
        database = AlphaAssistantDatabase(applicationContext)
        voiceBridge = AndroidSpeechVoiceBridge(applicationContext)
        store = AssistantStore(
            transport = transport,
            persistence = SqliteAssistantPersistence(database),
            voiceBridge = voiceBridge,
        )
        if (savedInstanceState == null) {
            AssistantOnboardingGate.launchWelcomeIfUnconfigured(
                context = this,
                intent = intent,
                hasExistingThreads = store.uiState.value.threads.isNotEmpty(),
            )
        }
        handleIncomingIntent(intent)

        setContent {
            AlphaAppTheme {
                val uiState by store.uiState.collectAsState()
                val connectionState by transport.connectionState.collectAsState()
                val contextSnapshot = remember(uiState) { AssistantContextBuilder.fromState(uiState) }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                LaunchedEffect(connectionState.mode) {
                    if (connectionState.mode == TransportMode.BINDER_LIVE) {
                        transport.refreshRuntimeStatus()
                    }
                }

                AssistantScreen(
                    uiState = uiState,
                    connectionState = connectionState,
                    navigation = navigation,
                    onSelectThread = store::selectThread,
                    onNewThread = store::startNewThread,
                    onComposerChange = store::updateComposer,
                    onSendPrompt = { lifecycleScope.launch { store.submitPrompt() } },
                    onOpenVoice = { handleVoiceFabTap() },
                    onCloseVoice = store::closeVoiceSheet,
                    onVoiceTranscriptChange = { visit, text -> store.updateVoiceTranscript(visit, text) },
                    onSubmitVoiceTranscript = { visit, text ->
                        lifecycleScope.launch { store.submitVoiceTranscript(visit, text) }
                    },
                    onRuntimeSheetOpenChange = { open ->
                        store.setRuntimeSheetOpen(open)
                        if (open) {
                            lifecycleScope.launch { transport.refreshRuntimeStatus() }
                        }
                    },
                    onRemoveScreenshot = store::removeScreenshot,
                    onRetryLastPrompt = { lifecycleScope.launch { store.retryLastPrompt() } },
                )
            }
        }
    }

    override fun currentScreen() = navigation.current()

    override fun describeScreen(state: AssistantNavigationFrame) = navigation.describe(state)

    private fun canStartScreenThread() = screenshotDecodeJob?.isActive != true

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        screenshotDecodeJob?.cancel()
        screenshotDecodeJob = null
        val shouldHandoffVoice = shouldHandoffVoiceOnStop(
            isVoiceSheetOpen = store.uiState.value.isVoiceSheetOpen,
            isFinishing = isFinishing,
            isChangingConfigurations = isChangingConfigurations,
        )
        store.closeVoiceSheet()
        if (shouldHandoffVoice) {
            runCatching {
                startForegroundService(buildVoiceHandoffIntent("native-assistant"))
            }
        }
        contextPublisher.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        store.release()
        database.close()
        super.onDestroy()
    }

    private fun handleVoiceFabTap() {
        if (!voiceBridge.hasMicPermission() && voiceBridge.isRecognizerAvailable()) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            openVoiceCaptureSheet()
        }
    }

    private fun openVoiceCaptureSheet() {
        store.openVoiceSheet { visit, finalSpoken ->
            lifecycleScope.launch { store.submitVoiceTranscript(visit, finalSpoken) }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            AssistantAgentOpenHandler.apply(store, verified)
            return
        }
        val explicitPrompt = intent.getStringExtra(EXTRA_PROMPT)
            ?: intent.getStringExtra(EXTRA_LEGACY_INITIAL_QUERY)
        val streamUris = extractStreamUris(intent)
        val sourcePackage = intent.getStringExtra(AssistantScreenshotCodec.EXTRA_SCREENSHOT_SOURCE_PACKAGE)
            ?: intent.getStringExtra(AssistantScreenshotCodec.EXTRA_LEGACY_SOURCE_PACKAGE)
        val sharePayload = AssistantShareIntentParser.extractSharePayload(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            streamUris = streamUris,
            explicitPrompt = explicitPrompt,
            sourcePackage = sourcePackage,
        )
        if (sharePayload != null && (sharePayload.isScreenshotAction || sharePayload.imageUris.isNotEmpty())) {
            if (!sharePayload.blockedSelfCapture && sharePayload.imageUris.isNotEmpty()) {
                if (sharePayload.draftText.isNotEmpty()) {
                    store.applySharedDraft(sharePayload.draftText)
                }
                decodeAndAttachScreenshots(
                    rawUris = sharePayload.imageUris,
                    suggestedDisplayName = sharePayload.suggestedDisplayName,
                )
            } else if (sharePayload.draftText.isNotEmpty()) {
                store.applySharedDraft(sharePayload.draftText)
            }
            return
        }
        val draft = AssistantShareIntentParser.extractDraft(
            action = intent.action,
            mimeType = intent.type,
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            streamUris = streamUris,
            explicitPrompt = explicitPrompt,
        )
        if (!draft.isNullOrBlank()) {
            store.applySharedDraft(draft)
            return
        }
        val startVoice = intent.getBooleanExtra(EXTRA_START_VOICE, false)
            || intent.getBooleanExtra(EXTRA_LEGACY_START_VOICE, false)
        if (startVoice) {
            handleVoiceFabTap()
        }
    }

    private fun decodeAndAttachScreenshots(
        rawUris: List<String>,
        suggestedDisplayName: String? = null,
    ) {
        if (rawUris.isEmpty()) return
        screenshotDecodeJob?.cancel()
        val parsedUris = rawUris
            .take(AssistantScreenshotCodec.MAX_ATTACHMENTS)
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
        if (parsedUris.isEmpty()) return
        screenshotDecodeJob = lifecycleScope.launch {
            val decoded = withContext(Dispatchers.IO) {
                parsedUris.mapIndexedNotNull { index, uri ->
                    AssistantScreenshotCodec.decodeFromContentUri(
                        context = applicationContext,
                        uri = uri,
                        fallbackIndex = index + 1,
                        suggestedDisplayName = suggestedDisplayName,
                    )
                }
            }
            if (decoded.isNotEmpty()) {
                store.attachScreenshots(decoded)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractStreamUris(intent: Intent): List<String> {
        val collected = LinkedHashSet<String>()
        when (intent.action) {
            Intent.ACTION_SEND, AssistantScreenshotCodec.ACTION_ADD_SCREENSHOT_TO_CHAT -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (uri != null) collected += uri.toString()
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                uris?.forEach { collected += it.toString() }
            }
        }
        val clip = intent.clipData
        if (clip != null) {
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index)?.uri?.let { collected += it.toString() }
            }
        }
        val dataUri = intent.data
        if (dataUri != null && "content".equals(dataUri.scheme, ignoreCase = true)) {
            collected += dataUri.toString()
        }
        return collected.toList()
    }

    companion object {
        const val EXTRA_PROMPT: String = "prompt"
        const val EXTRA_LEGACY_INITIAL_QUERY: String = "alpha.overlay.initialQuery"
        const val EXTRA_START_VOICE: String = "start_voice"
        const val EXTRA_LEGACY_START_VOICE: String = "alpha.overlay.startVoice"
        const val ACTION_HANDOFF_VOICE: String = "ai.alphacompute.alphaphone.action.HANDOFF_VOICE"
        const val EXTRA_HANDOFF_SOURCE: String = "handoff_source"
        const val CORE_PACKAGE: String = "ai.alphacompute.alphaphone"
        const val CORE_OVERLAY_SERVICE: String = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService"

        internal fun shouldHandoffVoiceOnStop(
            isVoiceSheetOpen: Boolean,
            isFinishing: Boolean,
            isChangingConfigurations: Boolean,
        ): Boolean = isVoiceSheetOpen && !isFinishing && !isChangingConfigurations

        internal fun buildVoiceHandoffIntent(source: String): Intent =
            Intent(ACTION_HANDOFF_VOICE)
                .setClassName(CORE_PACKAGE, CORE_OVERLAY_SERVICE)
                .putExtra(EXTRA_HANDOFF_SOURCE, source)
    }
}
