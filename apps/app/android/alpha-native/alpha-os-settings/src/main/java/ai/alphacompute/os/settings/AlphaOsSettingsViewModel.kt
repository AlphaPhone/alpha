package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AlphaOsClient
import ai.alphacompute.nativeipc.AlphaOsUiState
import ai.alphacompute.nativeipc.LocalAiMeteredPrompt
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.NavPolicyMode
import ai.alphacompute.nativeipc.NotificationSummaryMode
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Navigation routes inside the Alpha OS native Settings app. */
object AlphaSettingsRoute {
    const val HUB = "hub"
    const val LOCAL_AI = "local-ai"
    const val PHONE_USE = "phone-use"
    const val NOTIFICATIONS = "notifications"
    const val SANDBOXED_PLAY = "sandboxed-play"
    const val THEMES = "themes"
    const val LINUX_TERMINAL = "linux-terminal"

    private val allRoutes = setOf(HUB, LOCAL_AI, PHONE_USE, NOTIFICATIONS, SANDBOXED_PLAY, THEMES, LINUX_TERMINAL)

    fun normalize(raw: String?): String {
        val candidate = raw?.trim()?.lowercase()
        return if (candidate != null && candidate in allRoutes) candidate else HUB
    }
}

/** Builds sensitive ClipData entries so Android hides token-bearing snippets from clipboard overlays. */
object SensitiveClipboard {
    const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

    fun sensitiveExtraKey(sdkInt: Int = Build.VERSION.SDK_INT): String =
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            ClipDescription.EXTRA_IS_SENSITIVE
        } else {
            EXTRA_IS_SENSITIVE_COMPAT
        }

    fun copySensitiveText(context: Context, label: String, secretText: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(label, secretText)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(sensitiveExtraKey(), true)
        }
        clipboard.setPrimaryClip(clip)
        return true
    }
}

/** Shared ViewModel coordinating [AlphaOsClient] across all native OS Settings screens. */
class AlphaOsSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val client = AlphaOsClient(context = application.applicationContext)
    private val _linuxClipboardFeedback = MutableStateFlow<String?>(null)
    private var copySetupJob: Job? = null

    val uiState: StateFlow<AlphaOsUiState> = client.state
    val linuxClipboardFeedback: StateFlow<String?> = _linuxClipboardFeedback.asStateFlow()

    init {
        client.start()
    }

    fun setExecutionMode(mode: PhoneUseExecutionMode) = client.setExecutionMode(mode)

    fun setAccessibilityEnabled(enabled: Boolean) = client.setAccessibilityEnabled(enabled)

    fun previewProfile(profileId: String, onlyWhenClosed: Boolean) = client.previewProfile(profileId, onlyWhenClosed)

    fun dismissProfilePreview(visit: Long) = client.dismissProfilePreview(visit)

    fun applyProfile(profileId: String) = client.applyProfile(profileId)

    fun simulateManualProfileEdit() = client.applyManualProfileEdit()

    fun restoreActiveProfile() = client.restoreActiveProfile()

    fun setShadeSummariesEnabled(enabled: Boolean) = client.setShadeSummariesEnabled(enabled)

    fun setSmartBundlesEnabled(enabled: Boolean) = client.setSmartBundlesEnabled(enabled)

    fun setNotificationSummaryMode(mode: NotificationSummaryMode) = client.setNotificationSummaryMode(mode)

    fun setAppNotificationSummarize(packageName: String, enabled: Boolean) =
        client.setAppNotificationSummarize(packageName, enabled)

    fun startSandboxedPlayInstall() = client.startSandboxedPlayInstall()

    fun uninstallSandboxedPlay() = client.uninstallSandboxedPlay()

    fun selectThemeMode(mode: AlphaThemeMode, localOnly: Boolean = false) = client.selectThemeMode(mode, localOnly)

    fun selectNavPolicyMode(mode: NavPolicyMode) = client.selectNavPolicyMode(mode)

    fun refreshLocalAiStatus() = client.refreshLocalAiStatus()

    fun setLocalAiMode(mode: LocalAiMode, modelId: String? = null) = client.setLocalAiMode(mode, modelId)

    fun downloadLocalAiModel(modelId: String, allowMetered: Boolean = false) =
        client.downloadLocalAiModel(modelId, allowMetered)

    fun dismissMeteredDownloadPrompt(prompt: LocalAiMeteredPrompt) = client.dismissMeteredDownloadPrompt(prompt)

    fun cancelLocalAiDownload(modelId: String) = client.cancelLocalAiDownload(modelId)

    fun activateLocalAiModel(modelId: String) = client.activateLocalAiModel(modelId)

    fun deleteLocalAiModel(modelId: String) = client.deleteLocalAiModel(modelId)

    fun unloadLocalAiModels() = client.unloadLocalAiModels()

    fun adoptPreStagedLocalAiModels() = client.adoptPreStagedLocalAiModels()

    fun refreshAvfTerminal() = client.refreshAvfTerminal()

    fun launchLinuxTerminal() = client.launchLinuxTerminal()

    fun refreshLinuxBridgeStatus() = client.refreshLinuxBridgeStatus()

    fun setLinuxBridgeEnabled(enabled: Boolean) {
        _linuxClipboardFeedback.value = null
        if (enabled) client.startLinuxBridge() else client.stopLinuxBridge()
    }

    fun rotateLinuxBridgeToken() {
        _linuxClipboardFeedback.value = null
        client.rotateLinuxBridgeToken()
    }

    fun copyLinuxBridgeSetupCommand() {
        if (copySetupJob?.isActive == true) return
        copySetupJob = viewModelScope.launch {
            val result = client.prepareLinuxBridgeSetupCommand()
            val command = result.command
            if (!result.ok || command.isNullOrBlank()) {
                _linuxClipboardFeedback.value = result.errorMessage ?: "Unable to prepare Debian setup command."
                return@launch
            }
            val copied = runCatching {
                SensitiveClipboard.copySensitiveText(
                    context = getApplication(),
                    label = "Alpha Linux CLI setup",
                    secretText = command,
                )
            }.getOrDefault(false)
            _linuxClipboardFeedback.value = if (copied) {
                "Copied Debian setup command (sensitive clipboard hidden). Paste in Linux Terminal."
            } else {
                "Clipboard service unavailable."
            }
        }
    }

    override fun onCleared() {
        client.close()
        super.onCleared()
    }
}
