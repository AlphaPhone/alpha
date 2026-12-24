package ai.alphacompute.os.settings

import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeipc.AlphaOsClient
import ai.alphacompute.nativeipc.AlphaOsUiState
import ai.alphacompute.nativeipc.AndroidSettingsPreferenceStore
import ai.alphacompute.nativeipc.LinuxCliSetupResult
import ai.alphacompute.nativeipc.LocalAiMeteredPrompt
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.nativeipc.NavPolicyMode
import ai.alphacompute.nativeipc.PhoneUseExecutionMode
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.account.AccountBillingController
import ai.alphacompute.os.settings.account.CheckoutReservations
import ai.alphacompute.os.settings.account.SignInAccountInfo
import ai.alphacompute.os.settings.account.AccountBillingUiState
import ai.alphacompute.os.settings.account.PlanSwitchReview
import ai.alphacompute.os.settings.account.GoogleDriveAccess
import ai.alphacompute.os.settings.bridge.AndroidSettingsPlatformBridge
import ai.alphacompute.os.settings.byok.AlphaByokKeyStore
import ai.alphacompute.os.settings.byok.ProviderKeysController
import ai.alphacompute.os.settings.byok.ProviderKeysUiState
import ai.alphacompute.os.settings.device.LocalPiiStartup
import ai.alphacompute.os.settings.device.LocalPiiVisit
import ai.alphacompute.os.settings.device.localPiiPreference
import ai.alphacompute.os.settings.notifications.BridgeCrossAppNotificationsAdapter
import ai.alphacompute.os.settings.notifications.CrossAppNotificationsController
import ai.alphacompute.os.settings.oobe.AlphaOobeContract
import ai.alphacompute.os.settings.oobe.AndroidOobePreferences
import ai.alphacompute.os.settings.oobe.AndroidOobeSystemAdapter
import ai.alphacompute.os.settings.oobe.OobeAiOption
import ai.alphacompute.os.settings.oobe.OobeController
import ai.alphacompute.os.settings.oobe.OobeNavigationMode
import ai.alphacompute.os.settings.oobe.OobeStep
import ai.alphacompute.os.settings.oobe.OobeUiState
import ai.alphacompute.os.settings.updates.AndroidSystemUpdatesDeviceAdapter
import ai.alphacompute.os.settings.updates.SystemUpdatesController
import ai.alphacompute.os.settings.updates.SystemUpdatesUiState
import ai.alphacompute.os.settings.vault.AlphaKeystorePasswordVault
import ai.alphacompute.os.settings.vault.AndroidPasswordSystemAdapter
import ai.alphacompute.os.settings.vault.PasswordVaultController
import ai.alphacompute.os.settings.vault.PasswordVaultUiState
import ai.alphacompute.os.settings.vault.VaultCredentialDraft
import ai.alphacompute.os.settings.vault.VaultRow
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    const val PROVIDER_KEYS = "provider-keys"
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
        PROVIDER_KEYS,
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

object SensitiveClipboard {
    const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

    internal fun setupCopyFeedback(copied: Boolean): String =
        if (copied) "Copied Debian setup command. Paste in Linux Terminal."
        else "Could not copy the Debian setup command."

    internal suspend fun copySetup(
        current: () -> Boolean,
        prepare: suspend () -> LinuxCliSetupResult,
        write: (String) -> Boolean,
    ): String? {
        if (!current()) return null
        val result = try {
            prepare()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        if (!current()) return null
        val command = result?.command
        if (result?.ok != true || command.isNullOrBlank()) return "Unable to prepare Debian setup command."
        return setupCopyFeedback(runCatching { write(command) }.getOrDefault(false))
    }

    fun copySensitiveText(context: Context, label: String, secretText: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(label, secretText)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(EXTRA_IS_SENSITIVE_COMPAT, true)
        }
        clipboard.setPrimaryClip(clip)
        return true
    }
}

/** Shared ViewModel coordinating [AlphaOsClient] across all native OS Settings screens. */
class AlphaOsSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val settingsPrefs = AndroidSettingsPreferenceStore(appContext)
    private val client = AlphaOsClient(context = appContext)
    private val platformBridge = AndroidSettingsPlatformBridge(context = appContext)
    private val accountController: AccountBillingController = AccountBillingController(
        bridge = platformBridge,
        reservations = CheckoutReservations.forSettings(appContext),
        onSignOutCompleted = {
            if (!providerKeysController.state.value.coreBridgeSynced && client.state.value.localAi.installedCount == 0) {
                oobePreferences.setDeviceConfiguredFlag(false)
            }
        },
    )
    private val updatesController = SystemUpdatesController(
        bridge = platformBridge,
        deviceAdapter = AndroidSystemUpdatesDeviceAdapter(appContext),
    )
    private val vaultController = PasswordVaultController(
        bridge = platformBridge,
        vault = AlphaKeystorePasswordVault.forAndroid(appContext),
        systemAdapter = AndroidPasswordSystemAdapter(appContext),
    )
    private val oobePreferences = AndroidOobePreferences(appContext)
    private val oobeSystemAdapter = AndroidOobeSystemAdapter(appContext)
    private val oobeController = OobeController(
        preferences = oobePreferences,
        systemAdapter = oobeSystemAdapter,
        onAbandonSignIn = accountController::closeEmailSignInForm,
    )
    private val providerKeysController = ProviderKeysController(
        keyStore = AlphaByokKeyStore.forAndroid(appContext),
        bridge = platformBridge,
        onSelectLocalAiMode = { client.refreshLocalAiStatus() },
    )
    internal val crossAppNotificationsController = CrossAppNotificationsController(
        adapter = BridgeCrossAppNotificationsAdapter(appContext, platformBridge),
    )
    private val _seeScreenEnabled = MutableStateFlow(
        AlphaThemeProvider.resolvePersistedSeeScreenEnabled(settingsPrefs),
    )
    private val choicesStore = ProviderChoicesDocumentStore(appContext)
    private val _askBeforeActingEnabled = MutableStateFlow(true)
    private val _linuxClipboardFeedback = MutableStateFlow<String?>(null)
    private var copySetupJob: Job? = null

    val uiState: StateFlow<AlphaOsUiState> = client.state
    private val localPiiStartup = LocalPiiStartup()
    internal val residentSession = platformBridge.residentSession
    val accountState: StateFlow<AccountBillingUiState> = accountController.state
    val updatesState: StateFlow<SystemUpdatesUiState> = updatesController.state
    val vaultState: StateFlow<PasswordVaultUiState> = vaultController.state
    val providerKeysState: StateFlow<ProviderKeysUiState> = providerKeysController.state
    val oobeState: StateFlow<OobeUiState> = oobeController.state
    val seeScreenEnabled: StateFlow<Boolean> = _seeScreenEnabled.asStateFlow()
    val askBeforeActingEnabled: StateFlow<Boolean> = _askBeforeActingEnabled.asStateFlow()
    val linuxClipboardFeedback: StateFlow<String?> = _linuxClipboardFeedback.asStateFlow()

    init {
        client.start()
        platformBridge.start()
        accountController.start()
        updatesController.start()
        vaultController.start()
        oobeController.start(
            initialTheme = if (oobePreferences.isOobeCompleted()) {
                client.state.value.themes.activeThemeMode
            } else {
                AlphaThemeProvider.resolvePersistedThemeMode(settingsPrefs, fallback = AlphaThemeMode.InkDark)
            },
        )
        providerKeysController.start(initialMode = client.state.value.localAi.mode)

        viewModelScope.launch(Dispatchers.IO) {
            _askBeforeActingEnabled.value = AlphaAskFirstChoice.resolve(choicesStore)
        }

        viewModelScope.launch {
            accountController.state.collect { account ->
                if (account.isSignedIn) {
                    oobeController.syncAccountSignedIn(true)
                }
            }
        }
        viewModelScope.launch {
            client.state.collect { osState ->
                if (osState.localAi.loaded && !osState.localAi.busy) {
                    osState.localAi.mode?.let { mode ->
                        providerKeysController.syncExternalMode(mode)
                    }
                    if (osState.localAi.installedCount > 0) {
                        oobeController.syncDeviceConfigured(true)
                    }
                }
            }
        }
    }

    fun setExecutionMode(mode: PhoneUseExecutionMode) = client.setExecutionMode(mode)

    fun setAccessibilityEnabled(enabled: Boolean) = client.setAccessibilityEnabled(enabled)

    internal fun localPiiVisit(scope: CoroutineScope, owner: ResidentSession?, current: () -> Boolean) =
        LocalPiiVisit(
            scope, owner,
            current = { owner === residentSession.value && current() && AlphaCrossAppIntents.isUnlocked(appContext) },
            startup = localPiiStartup,
            preference = { token, choice -> localPiiPreference(appContext, token, choice) },
            request = { session, method, path, body -> platformBridge.agentRequest(session, method, path, body) },
        )

    fun setSeeScreenEnabled(enabled: Boolean) {
        _seeScreenEnabled.value = AlphaThemeProvider.persistSeeScreenEnabled(
            prefs = settingsPrefs,
            enabled = enabled,
            onChanged = { AlphaThemeProvider.notifySettingsChanged(appContext) },
        )
    }

    fun setAskBeforeActingEnabled(enabled: Boolean) {
        _askBeforeActingEnabled.value = enabled
        viewModelScope.launch(Dispatchers.IO) {
            _askBeforeActingEnabled.value = AlphaAskFirstChoice.persist(choicesStore, enabled)
        }
    }

    fun previewProfile(profileId: String, onlyWhenClosed: Boolean) = client.previewProfile(profileId, onlyWhenClosed)

    fun dismissProfilePreview(visit: Long) = client.dismissProfilePreview(visit)

    fun applyProfile(profileId: String) = client.applyProfile(profileId)

    fun restoreActiveProfile() = client.restoreActiveProfile()

    fun refreshNotificationApps() = client.refreshNotificationApps()

    fun setShadeSummariesEnabled(enabled: Boolean) {
        client.setShadeSummariesEnabled(enabled)
        notifyDigestPolicyChanged()
    }

    fun setSmartBundlesEnabled(enabled: Boolean) =
        client.setSmartBundlesEnabled(enabled).also { if (it) notifyDigestPolicyChanged() }

    fun setAppNotificationSummarize(packageName: String, enabled: Boolean) {
        client.setAppNotificationSummarize(packageName, enabled)
        notifyDigestPolicyChanged()
    }

    private fun notifyDigestPolicyChanged() {
        runCatching { appContext.contentResolver.notifyChange(NotificationDigestPolicy.uri, null, 0) }
    }

    fun refreshSandboxedPlay() = client.refreshSandboxedPlay()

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

    internal fun retireLinuxSetupCopy() {
        copySetupJob?.cancel()
        copySetupJob = null
        _linuxClipboardFeedback.value = null
    }

    fun setLinuxBridgeEnabled(enabled: Boolean) {
        retireLinuxSetupCopy()
        if (enabled) client.startLinuxBridge() else client.stopLinuxBridge()
    }

    fun rotateLinuxBridgeToken() {
        retireLinuxSetupCopy()
        client.rotateLinuxBridgeToken()
    }

    internal fun copyLinuxBridgeSetupCommand(current: () -> Boolean) {
        if (copySetupJob?.isActive == true || !current()) return
        _linuxClipboardFeedback.value = null
        copySetupJob = viewModelScope.launch {
            val feedback = SensitiveClipboard.copySetup(
                current = { current() && AlphaCrossAppIntents.isUnlocked(appContext) },
                prepare = client::prepareLinuxBridgeSetupCommand,
            ) { command ->
                val label = UUID.randomUUID().toString()
                SensitiveClipboard.copySensitiveText(appContext, label, command) &&
                    label == appContext.getSystemService(ClipboardManager::class.java)?.primaryClipDescription?.label?.toString()
            }
            if (current()) _linuxClipboardFeedback.value = feedback
        }
    }

    fun refreshAccountBilling() = accountController.refresh(force = true)

    fun onSettingsResumed() {
        client.refreshAppearance()
        client.refreshProfile()
        _seeScreenEnabled.value = AlphaThemeProvider.resolvePersistedSeeScreenEnabled(settingsPrefs)
        viewModelScope.launch(Dispatchers.IO) {
            _askBeforeActingEnabled.value = AlphaAskFirstChoice.resolve(choicesStore)
        }
        accountController.onActivityResumed()
    }

    fun startResidentAgent(reviewed: AccountBillingUiState, current: () -> Boolean) =
        accountController.startResidentAgent(reviewed, unlocked(current))

    fun reviewRecords(reviewed: AccountBillingUiState, current: () -> Boolean, open: (String) -> Unit) =
        accountController.reviewRecords(reviewed, unlocked(current), open)

    fun reconnectResidentAgent() = accountController.reconnectResidentAgent()

    fun upgradeGoogleMailLease(reviewed: SignInAccountInfo, current: () -> Boolean) =
        accountController.upgradeGoogleMailLease(reviewed, unlocked(current))

    fun openAccountSignIn() = accountController.openSignIn()

    fun startGoogleSignIn() = accountController.startGoogleSignIn()

    fun startWelcomeGoogleSignIn() {
        if (!oobePreferences.isOobeCompleted()) {
            startGoogleSignIn()
            return
        }
        accountController.startGoogleSignIn {
            if (oobeState.value.step == OobeStep.SIGN_IN) showWelcome(resume = true)
        }
    }

    fun openEmailSignInForm() = accountController.openEmailSignInForm()

    fun closeEmailSignInForm() = accountController.closeEmailSignInForm()

    fun sendEmailSignInCode(email: String) = accountController.startEmailSignIn(email)

    fun retrySmsCode() = accountController.retrySmsCode()

    fun verifyEmailSignInCode(code: String) = accountController.verifyEmailCode(code)

    fun signOutAccount(reviewed: SignInAccountInfo) = accountController.signOut(reviewed)

    fun chooseBillingPlan(planKey: String, reviewed: AccountBillingUiState) = accountController.chooseBillingPlan(planKey, reviewed)

    fun checkPayment(reviewed: AccountBillingUiState) = accountController.checkPayment(reviewed)

    fun decidePlanSwitch(review: PlanSwitchReview, confirm: Boolean) = accountController.decidePlanSwitch(review, confirm)

    fun enterBilling() = accountController.enterBilling()

    fun leaveBilling() = accountController.leaveBilling()

    fun openBillingPortal(reviewed: AccountBillingUiState) = accountController.openBillingPortal(reviewed)

    fun openBillingInvoice(url: String, reviewed: AccountBillingUiState) = accountController.openInvoice(url, reviewed)

    fun cancelSubscription(reviewed: AccountBillingUiState) = accountController.cancelSubscription(reviewed)

    fun keepSubscription(reviewed: AccountBillingUiState) = accountController.keepSubscription(reviewed)

    private fun unlocked(current: () -> Boolean) = { current() && AlphaCrossAppIntents.isUnlocked(appContext) }

    fun redeemSubscriptionCode(code: String, reviewed: AccountBillingUiState, current: () -> Boolean) =
        accountController.redeemCode(code, reviewed, unlocked(current))

    fun applyReferralCode(code: String, reviewed: AccountBillingUiState, current: () -> Boolean) =
        accountController.applyReferralCode(code, reviewed, unlocked(current))

    fun copyReferralCode(reviewed: AccountBillingUiState, current: () -> Boolean) =
        accountController.useReferral(reviewed, unlocked(current)) { code ->
            val clipboard = appContext.getSystemService(ClipboardManager::class.java) ?: return@useReferral false
            val label = UUID.randomUUID().toString()
            clipboard.setPrimaryClip(ClipData.newPlainText(label, code))
            clipboard.primaryClipDescription?.label?.toString() == label
        }

    fun shareReferralCode(reviewed: AccountBillingUiState, current: () -> Boolean) =
        accountController.useReferral(reviewed, unlocked(current)) { code ->
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Alpha Phone referral code")
                .putExtra(Intent.EXTRA_TEXT, "Use my Alpha Phone referral code: $code")
            val chooser = Intent.createChooser(send, "Share referral code")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(chooser)
            true
        }

    fun connectGoogleAccount(drive: GoogleDriveAccess?, reviewed: SignInAccountInfo, current: () -> Boolean) =
        accountController.connectGoogleAccount(drive, reviewed, unlocked(current))

    fun disconnectGoogleAccount(grantId: String, reviewed: AccountBillingUiState, current: () -> Boolean) =
        accountController.disconnectGoogleAccount(grantId, reviewed, unlocked(current))

    fun updateAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean, reviewed: SignInAccountInfo) =
        accountController.updateAgentGoogleConsent(gmailChanges, calendarEdits, driveChanges, reviewed)

    fun refreshSystemUpdates(): Deferred<SystemUpdatesUiState?>? = updatesController.refresh()

    suspend fun observeSystemUpdates(checkOnEntry: () -> Boolean) = updatesController.observeWhileVisible(checkOnEntry)

    fun continueCoreUpdate(id: String, launch: (String) -> Unit) = updatesController.continueInAndroid(id, launch)

    fun coreConfirmationReturned(opened: Boolean) = updatesController.confirmationReturned(opened)

    fun checkForSystemUpdates() = updatesController.checkForUpdates()

    fun installAvailableUpdate() = updatesController.installAvailableUpdate()

    fun openUpdateInstallPermission() = updatesController.openInstallPermissionSettings()

    fun openAndroidSystemUpdate(shown: SystemUpdatesUiState, current: () -> Boolean) =
        updatesController.openAndroidSystemUpdate(shown, current)

    fun requestRebootConfirmation() = updatesController.requestRebootConfirmation()

    fun dismissRebootConfirmation() = updatesController.dismissRebootConfirmation()

    fun confirmReboot() = updatesController.confirmReboot()

    fun refreshPasswordVaultStatus() = vaultController.refreshStatus()

    fun onVaultUnlockAuthenticated(current: () -> Boolean) {
        val owner = residentSession.value
        val signedIn = accountState.value.signIn.signedIn
        val credentialId = accountState.value.signIn.credentialId
        vaultController.onUnlockAuthenticated(
            session = {
                val live = accountState.value.signIn
                owner === residentSession.value && live.signedIn == signedIn && live.credentialId == credentialId
            },
            current = current,
        )
    }

    fun vaultVisible(visit: Long): Boolean = vaultController.visible(visit)

    fun onVaultAuthFailed(reason: String) = vaultController.onAuthenticationFailed(reason)

    fun lockPasswordVault() = vaultController.lockVault()

    fun onVaultRevealAuthenticated(row: VaultRow) = vaultController.onRevealAuthenticated(row)

    fun hideRevealedVaultPassword(entryId: String) = vaultController.hideRevealedPassword(entryId)

    fun copyVaultPassword(entryId: String, revision: Int, visit: Long) =
        vaultController.copyPassword(entryId, revision, visit)

    fun updateVaultSearchQuery(query: String) = vaultController.updateSearchQuery(query)

    fun openNewVaultEntry() = vaultController.openNewEntryEditor()

    fun openEditVaultEntry(row: VaultRow, authenticated: Boolean) = vaultController.openEditEntryEditor(row, authenticated)

    fun updateVaultDraft(transform: (VaultCredentialDraft) -> VaultCredentialDraft) =
        vaultController.updateEditorDraft(transform)

    fun generateVaultPassword() = vaultController.generatePasswordIntoDraft()

    fun saveVaultDraft(visit: Long) = vaultController.saveEditorDraft(visit)

    fun dismissVaultEditor() = vaultController.dismissEditor()

    fun deleteVaultEntry(row: VaultRow) = vaultController.deleteEntry(row)

    fun openAutofillSettings(preferProton: Boolean) = vaultController.openAutofillSettings(preferProton)

    fun openCredentialProviderSettings() = vaultController.openCredentialProviderSettings()

    fun openSecurityLockSettings() = vaultController.openSecurityLockSettings()

    fun openProtonPass() = vaultController.openProtonPass()

    fun installProtonPass() = vaultController.installProtonPass()

    fun selectAiEngine(mode: LocalAiMode) = providerKeysController.selectAiEngine(mode)

    fun retireProviderInput() = providerKeysController.retireInput()

    fun selectByokLlmProvider(providerId: String) = providerKeysController.selectLlmProvider(providerId)

    fun updateByokLlmBaseUrl(url: String) = providerKeysController.updateLlmBaseUrl(url)

    fun updateByokLlmModel(model: String) = providerKeysController.updateLlmModel(model)

    fun updateByokLlmApiKey(key: String) = providerKeysController.updateLlmApiKeyInput(key)

    fun testByokLlmConnection() = providerKeysController.testLlmConnection()

    fun saveByokLlmKey() = providerKeysController.saveLlmKey(verifyBeforeSave = true)

    fun removeByokLlmKey() = providerKeysController.removeLlmKey()

    fun selectByokVoiceProvider(providerId: String) = providerKeysController.selectVoiceProvider(providerId)

    fun updateByokVoiceModelId(modelId: String) = providerKeysController.updateVoiceModelId(modelId)

    fun updateByokVoiceVoiceId(voiceId: String) = providerKeysController.updateVoiceVoiceId(voiceId)

    fun updateByokVoiceApiKey(key: String) = providerKeysController.updateVoiceApiKeyInput(key)

    fun testByokVoiceConnection() = providerKeysController.testVoiceConnection()

    fun saveByokVoiceKey() = providerKeysController.saveVoiceKey(verifyBeforeSave = true)

    fun removeByokVoiceKey() = providerKeysController.removeVoiceKey()

    fun resetOobeToWelcomePreview() = oobeController.resetToWelcomePreview()

    fun setOobeProvisionMode(enabled: Boolean) = oobeController.setProvisionMode(enabled)

    fun beginOobeSetup() = oobeController.beginSetup()

    fun skipOobeScreenLock() = oobeController.skipScreenLock()

    fun nextOobeStep() = oobeController.nextStep()

    fun previousOobeStep() = oobeController.previousStep()

    fun goToOobeStep(step: OobeStep) = oobeController.goToStep(step)

    fun skipOobeSignIn() {
        if (accountController.state.value.canSkipSignIn) oobeController.skipSignIn()
    }

    fun selectOobeAiOption(option: OobeAiOption) = oobeController.selectAiOption(option)

    fun selectOobeTheme(mode: AlphaThemeMode) {
        oobeController.selectTheme(mode)
        client.selectThemeMode(mode)
    }

    fun selectOobeNavigationMode(mode: OobeNavigationMode) = oobeController.selectNavigationMode(mode)

    fun refreshOobePermissions() {
        oobeController.refreshPermissions()
        viewModelScope.launch {
            val rawFacts = runCatching { platformBridge.diagnosticsFactsJson() }.getOrNull()
            if (!rawFacts.isNullOrBlank()) {
                oobeController.applyCorePermissionFacts(
                    OobeController.parseCorePermissionFacts(rawFacts),
                )
            }
        }
    }

    fun openOobeMicPermissionSettings(): Boolean = oobeController.openMicPermissionSettings()

    fun openAndroidSettings(): Boolean = oobeSystemAdapter.openAndroidSettings()

    fun refreshOobeDeviceBasics() = oobeController.refreshDeviceBasics()

    fun observeOobeConnectivity(): () -> Unit = oobeController.observeConnectivity()

    fun refreshOobeSecurityStatus() = oobeController.refreshSecurityStatus()

    fun openOobeLanguageSettings() = oobeController.openLanguageSettings()

    fun openOobeDateTimeSettings() = oobeController.openDateTimeSettings()

    fun openOobeWifiSettings() = oobeController.openWifiSettings()

    fun openOobeAccessibilitySettings() = oobeController.openAccessibilitySettings()

    fun openOobeSimSettings() = oobeController.openSimSettings()

    fun openOobeScreenLockSetup() = oobeController.openScreenLockSetup()

    fun openOobeBiometricEnroll() = oobeController.openBiometricEnroll()

    fun openOobeOverlaySettings() = oobeController.openOverlayPermissionSettings()

    fun buildOobeProvisionResultExtras(): Pair<String, String> = oobeController.buildProvisionResultExtras()

    fun completeOobeAndGoHome(): Boolean {
        client.selectThemeMode(oobeController.state.value.selectedTheme)
        return oobeController.completeOnboarding(launchHome = true)
    }

    fun completeOobeForProvision(): Boolean {
        client.selectThemeMode(oobeController.state.value.selectedTheme)
        return oobeController.completeOnboarding(launchHome = false)
    }

    fun markAlreadyConfiguredAndSuppressFirstBoot() {
        oobePreferences.setDeviceConfiguredFlag(true)
        oobePreferences.setUpgradePromptedV1(true)
        oobePreferences.setOobeCompleted(completed = true, completedAtMs = System.currentTimeMillis())
        oobeSystemAdapter.disableFirstBootReceiver()
    }

    fun openWelcomeSetup() = showWelcome(resume = false)

    private fun showWelcome(resume: Boolean) {
        val intent = Intent(AlphaOobeContract.ACTION_WELCOME_SETUP)
            .setClass(appContext, AlphaWelcomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (resume) {
            intent.putExtra(AlphaOobeContract.EXTRA_RESUME_RETURN, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        runCatching { appContext.startActivity(intent) }
    }

    override fun onCleared() {
        providerKeysController.close()
        crossAppNotificationsController.close()
        accountController.close()
        updatesController.close()
        vaultController.close()
        platformBridge.close()
        client.close()
        super.onCleared()
    }
}
