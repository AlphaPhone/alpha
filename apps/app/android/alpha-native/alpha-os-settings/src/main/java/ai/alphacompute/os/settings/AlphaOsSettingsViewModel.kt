package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AlphaOsClient
import ai.alphacompute.nativeipc.AlphaOsUiState
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.NavPolicyMode
import ai.alphacompute.nativeipc.NotificationSummaryMode
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.account.AccountBillingController
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.bridge.AndroidSettingsPlatformBridge
import ai.alphacompute.os.settings.updates.AndroidSystemUpdatesDeviceAdapter
import ai.alphacompute.os.settings.updates.SystemUpdatesController
import ai.alphacompute.os.settings.updates.SystemUpdatesUiState
import ai.alphacompute.os.settings.vault.AlphaKeystorePasswordVault
import ai.alphacompute.os.settings.vault.AndroidPasswordSystemAdapter
import ai.alphacompute.os.settings.vault.PasswordVaultController
import ai.alphacompute.os.settings.vault.PasswordVaultUiState
import ai.alphacompute.os.settings.vault.VaultCredentialDraft
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
    const val ACCOUNT = "account"
    const val UPDATES = "updates"
    const val PASSWORDS = "passwords"
    const val LOCAL_AI = "local-ai"
    const val PHONE_USE = "phone-use"
    const val NOTIFICATIONS = "notifications"
    const val SANDBOXED_PLAY = "sandboxed-play"
    const val THEMES = "themes"
    const val LINUX_TERMINAL = "linux-terminal"

    private val allRoutes = setOf(
        HUB,
        ACCOUNT,
        UPDATES,
        PASSWORDS,
        LOCAL_AI,
        PHONE_USE,
        NOTIFICATIONS,
        SANDBOXED_PLAY,
        THEMES,
        LINUX_TERMINAL,
    )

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
    private val appContext = application.applicationContext
    private val client = AlphaOsClient(context = appContext)
    private val platformBridge = AndroidSettingsPlatformBridge(context = appContext)
    private val accountController = AccountBillingController(bridge = platformBridge)
    private val updatesController = SystemUpdatesController(
        bridge = platformBridge,
        deviceAdapter = AndroidSystemUpdatesDeviceAdapter(appContext),
    )
    private val vaultController = PasswordVaultController(
        bridge = platformBridge,
        vault = AlphaKeystorePasswordVault.forAndroid(appContext),
        systemAdapter = AndroidPasswordSystemAdapter(appContext),
    )
    private val _linuxClipboardFeedback = MutableStateFlow<String?>(null)
    private var copySetupJob: Job? = null

    val uiState: StateFlow<AlphaOsUiState> = client.state
    val accountState: StateFlow<AccountBillingUiState> = accountController.state
    val updatesState: StateFlow<SystemUpdatesUiState> = updatesController.state
    val vaultState: StateFlow<PasswordVaultUiState> = vaultController.state
    val linuxClipboardFeedback: StateFlow<String?> = _linuxClipboardFeedback.asStateFlow()

    init {
        client.start()
        platformBridge.start()
        accountController.start()
        updatesController.start()
        vaultController.start()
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

    fun dismissMeteredDownloadPrompt() = client.dismissMeteredDownloadPrompt()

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

    fun refreshAccountBilling() = accountController.refresh()

    fun openAccountSignIn() = accountController.openSignIn()

    fun startGoogleSignIn() = accountController.startGoogleSignIn()

    fun openEmailSignInForm() = accountController.openEmailSignInForm()

    fun closeEmailSignInForm() = accountController.closeEmailSignInForm()

    fun sendEmailSignInCode(email: String) = accountController.startEmailSignIn(email)

    fun verifyEmailSignInCode(code: String) = accountController.verifyEmailCode(code)

    fun signOutAccount() = accountController.signOut()

    fun chooseBillingPlan(planKey: String) = accountController.startPlanCheckout(planKey)

    fun openBillingPortal() = accountController.openBillingPortal()

    fun openBillingInvoice(url: String) = accountController.openInvoice(url)

    fun cancelSubscription() = accountController.cancelSubscription()

    fun keepSubscription() = accountController.keepSubscription()

    fun redeemSubscriptionCode(code: String) = accountController.redeemCode(code)

    fun applyReferralCode(code: String) = accountController.applyReferralCode(code)

    fun copyReferralCode(code: String) {
        runCatching {
            val clipboard = appContext.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Alpha referral code", code))
        }
    }

    fun shareReferralCode(code: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Alpha Phone referral code")
            .putExtra(Intent.EXTRA_TEXT, "Use my Alpha Phone referral code: $code")
        val chooser = Intent.createChooser(send, "Share referral code")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(chooser) }
    }

    fun connectGoogleAccount() = accountController.connectGoogleAccount()

    fun disconnectGoogleAccount(grantId: String) = accountController.disconnectGoogleAccount(grantId)

    fun updateAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean) =
        accountController.updateAgentGoogleConsent(gmailChanges, calendarEdits)

    fun refreshSystemUpdates() = updatesController.refresh()

    fun checkForSystemUpdates() = updatesController.checkForUpdates()

    fun installAvailableUpdate() = updatesController.installAvailableUpdate()

    fun openUpdateInstallPermission() = updatesController.openInstallPermissionSettings()

    fun openAndroidSystemUpdate() = updatesController.openAndroidSystemUpdate()

    fun requestRebootConfirmation() = updatesController.requestRebootConfirmation()

    fun dismissRebootConfirmation() = updatesController.dismissRebootConfirmation()

    fun confirmReboot() = updatesController.confirmReboot()

    fun refreshPasswordVaultStatus() = vaultController.refreshStatus()

    fun onVaultUnlockAuthenticated() = vaultController.onUnlockAuthenticated()

    fun onVaultAuthFailed(reason: String) = vaultController.onAuthenticationFailed(reason)

    fun lockPasswordVault() = vaultController.lockVault()

    fun onVaultRevealAuthenticated(entryId: String) = vaultController.onRevealAuthenticated(entryId)

    fun hideRevealedVaultPassword(entryId: String) = vaultController.hideRevealedPassword(entryId)

    fun copyVaultPassword(entryId: String) = vaultController.copyPassword(entryId)

    fun updateVaultSearchQuery(query: String) = vaultController.updateSearchQuery(query)

    fun openNewVaultEntry() = vaultController.openNewEntryEditor()

    fun openEditVaultEntry(entryId: String) = vaultController.openEditEntryEditor(entryId)

    fun updateVaultDraft(transform: (VaultCredentialDraft) -> VaultCredentialDraft) =
        vaultController.updateEditorDraft(transform)

    fun generateVaultPassword() = vaultController.generatePasswordIntoDraft()

    fun saveVaultDraft() = vaultController.saveEditorDraft()

    fun dismissVaultEditor() = vaultController.dismissEditor()

    fun deleteVaultEntry(entryId: String) = vaultController.deleteEntry(entryId)

    fun openAutofillSettings(preferProton: Boolean) = vaultController.openAutofillSettings(preferProton)

    fun openCredentialProviderSettings() = vaultController.openCredentialProviderSettings()

    fun openSecurityLockSettings() = vaultController.openSecurityLockSettings()

    fun openProtonPass() = vaultController.openProtonPass()

    fun installProtonPass() = vaultController.installProtonPass()

    override fun onCleared() {
        accountController.close()
        updatesController.close()
        vaultController.close()
        platformBridge.close()
        client.close()
        super.onCleared()
    }
}
