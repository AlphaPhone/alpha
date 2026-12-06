package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AlphaOsClient
import ai.alphacompute.nativeipc.AlphaOsUiState
import ai.alphacompute.nativeipc.NavPolicyMode
import ai.alphacompute.nativeipc.NotificationSummaryMode
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.StateFlow

/** Navigation routes inside the Alpha OS native Settings app. */
object AlphaSettingsRoute {
    const val HUB = "hub"
    const val PHONE_USE = "phone-use"
    const val NOTIFICATIONS = "notifications"
    const val SANDBOXED_PLAY = "sandboxed-play"
    const val THEMES = "themes"

    private val allRoutes = setOf(HUB, PHONE_USE, NOTIFICATIONS, SANDBOXED_PLAY, THEMES)

    fun normalize(raw: String?): String {
        val candidate = raw?.trim()?.lowercase()
        return if (candidate != null && candidate in allRoutes) candidate else HUB
    }
}

/** Shared ViewModel coordinating [AlphaOsClient] across all 5 native OS Settings screens. */
class AlphaOsSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val client = AlphaOsClient(context = application.applicationContext)

    val uiState: StateFlow<AlphaOsUiState> = client.state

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

    override fun onCleared() {
        client.close()
        super.onCleared()
    }
}
