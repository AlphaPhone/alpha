package ai.alphacompute.os.settings.vault

import ai.alphacompute.os.settings.SensitiveClipboard
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.autofill.AutofillManager
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class AutofillRoleStatus(
    val deviceSecure: Boolean = false,
    val biometricReady: Boolean = false,
    val autofillSupported: Boolean = false,
    val autofillSelection: String = "unknown",
    val autofillServicePackage: String = "",
    val credentialManagerSupported: Boolean = false,
    val credentialManagerStatus: String = "unavailable",
    val coreVaultAvailable: Boolean? = null,
    val coreVaultReason: String? = null,
)

data class ProtonPassProviderStatus(
    val installation: String = "unknown",
    val selection: String = "unknown",
    val support: String = "unknown",
) {
    val isVerifiedInstalled: Boolean
        get() = installation == "installed"
}

data class PasswordVaultUiState(
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val unlocked: Boolean = false,
    val hasStoredVault: Boolean = false,
    val entries: List<VaultCredentialRecord> = emptyList(),
    val revealedEntryIds: Set<String> = emptySet(),
    val searchQuery: String = "",
    val editorDraft: VaultCredentialDraft? = null,
    val autofill: AutofillRoleStatus = AutofillRoleStatus(),
    val protonPass: ProtonPassProviderStatus = ProtonPassProviderStatus(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val visibleEntries: List<VaultCredentialRecord>
        get() = if (!unlocked) emptyList() else AlphaKeystorePasswordVault.filterRecords(entries, searchQuery)

    val hubStatusPill: String
        get() = when {
            autofill.autofillSelection == "this-app" -> "Alpha active"
            protonPass.selection == "proton" && protonPass.isVerifiedInstalled -> "Proton Pass"
            autofill.autofillSelection == "other" -> "Active"
            hasStoredVault -> "Locked"
            else -> "Ready"
        }

    val hubSummaryLine: String
        get() = when {
            !autofill.deviceSecure -> "Set a screen lock to protect saved passwords & autofill"
            autofill.autofillSelection == "this-app" -> "Encrypted vault - Alpha autofill active"
            protonPass.selection == "proton" && protonPass.isVerifiedInstalled ->
                "Encrypted vault - Proton Pass autofill active"
            else -> "Encrypted password vault & autofill"
        }

    override fun toString(): String =
        "PasswordVaultUiState(loaded=$loaded, unlocked=$unlocked, entryCount=${entries.size}, revealed=${revealedEntryIds.size})"
}

interface PasswordSystemAdapter {
    fun readLocalSystemStatus(): AutofillRoleStatus
    fun readLocalProtonPassStatus(): ProtonPassProviderStatus
    fun openAutofillSettings(preferPackage: String? = null): Boolean
    fun openCredentialProviderSettings(): Boolean
    fun openSecurityLockSettings(): Boolean
    fun openProtonPassApp(): Boolean
    fun openProtonPassInstallPage(): Boolean
    fun copySecretToClipboard(label: String, secret: String): Boolean
}

class AndroidPasswordSystemAdapter(
    context: Context,
) : PasswordSystemAdapter {
    private val appContext = context.applicationContext

    override fun readLocalSystemStatus(): AutofillRoleStatus {
        val keyguard = appContext.getSystemService(KeyguardManager::class.java)
        val deviceSecure = runCatching { keyguard?.isDeviceSecure == true }.getOrDefault(false)
        val biometricReady = checkBiometricOrCredentialReady(deviceSecure)

        var autofillSupported = false
        var autofillSelection = "unknown"
        var servicePkg = ""
        runCatching {
            val autofill = appContext.getSystemService(AutofillManager::class.java)
            if (autofill != null) {
                autofillSupported = autofill.isAutofillSupported
                val hasEnabledThisApp = runCatching { autofill.hasEnabledAutofillServices() }.getOrDefault(false)
                val componentPkg = runCatching { autofill.autofillServiceComponentName?.packageName }.getOrNull()
                val secureComponent = runCatching {
                    Settings.Secure.getString(appContext.contentResolver, "autofill_service")
                }.getOrNull()
                val resolved = resolveAutofillSelection(
                    hasEnabledThisApp = hasEnabledThisApp,
                    componentPackage = componentPkg,
                    secureSettingComponent = secureComponent,
                    appPackage = appContext.packageName,
                )
                autofillSelection = resolved.first
                servicePkg = resolved.second
            }
        }

        val credSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val credStatus = readCredentialManagerStatus(credSupported)

        return AutofillRoleStatus(
            deviceSecure = deviceSecure,
            biometricReady = biometricReady,
            autofillSupported = autofillSupported,
            autofillSelection = autofillSelection,
            autofillServicePackage = servicePkg,
            credentialManagerSupported = credSupported,
            credentialManagerStatus = credStatus,
        )
    }

    override fun readLocalProtonPassStatus(): ProtonPassProviderStatus {
        var installation = "unknown"
        try {
            val appInfo = appContext.packageManager.getApplicationInfo(AlphaVaultContract.PROTON_PASS_PACKAGE, 0)
            installation = when {
                !hasTrustedProtonCertificate() -> "unrecognized-publisher"
                appInfo.enabled -> "installed"
                else -> "disabled"
            }
        } catch (_: PackageManager.NameNotFoundException) {
            installation = "absent"
        } catch (_: RuntimeException) {
            installation = "unknown"
        }

        var support = "unknown"
        var selection = "unknown"
        runCatching {
            val autofill = appContext.getSystemService(AutofillManager::class.java)
            if (autofill != null) {
                support = if (autofill.isAutofillSupported) "available" else "unavailable"
                val svcPkg = runCatching { autofill.autofillServiceComponentName?.packageName }.getOrNull()
                    ?: runCatching {
                        Settings.Secure.getString(appContext.contentResolver, "autofill_service")
                            ?.let { ComponentName.unflattenFromString(it)?.packageName }
                    }.getOrNull()
                selection = when {
                    svcPkg.isNullOrBlank() -> "none"
                    svcPkg == AlphaVaultContract.PROTON_PASS_PACKAGE -> "proton"
                    else -> "other"
                }
            }
        }

        return ProtonPassProviderStatus(
            installation = installation,
            selection = selection,
            support = support,
        )
    }

    override fun openAutofillSettings(preferPackage: String?): Boolean {
        val targetPkg = preferPackage?.takeIf { it.isNotBlank() } ?: appContext.packageName
        val request = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.parse("package:$targetPkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { appContext.startActivity(request); true }.getOrDefault(false)) {
            return true
        }
        val fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(fallback); true }.getOrDefault(false)
    }

    override fun openCredentialProviderSettings(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val intent = Intent("android.settings.CREDENTIAL_PROVIDER")
                .setData(Uri.parse("package:${appContext.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { appContext.startActivity(intent); true }.getOrDefault(false)) {
                return true
            }
            val generic = Intent("android.settings.CREDENTIAL_PROVIDER")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { appContext.startActivity(generic); true }.getOrDefault(false)) {
                return true
            }
        }
        return openSecurityLockSettings()
    }

    override fun openSecurityLockSettings(): Boolean {
        val intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(intent); true }.getOrDefault(false)
    }

    override fun openProtonPassApp(): Boolean {
        if (!hasTrustedProtonCertificate()) return false
        val launch = appContext.packageManager.getLaunchIntentForPackage(AlphaVaultContract.PROTON_PASS_PACKAGE)
            ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(launch); true }.getOrDefault(false)
    }

    override fun openProtonPassInstallPage(): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AlphaVaultContract.PROTON_PASS_DOWNLOAD_URL))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(intent); true }.getOrDefault(false)
    }

    override fun copySecretToClipboard(label: String, secret: String): Boolean =
        SensitiveClipboard.copySensitiveText(appContext, label, secret)

    private fun checkBiometricOrCredentialReady(deviceSecure: Boolean): Boolean {
        if (!deviceSecure) return false
        return runCatching {
            val manager = appContext.getSystemService(BiometricManager::class.java) ?: return@runCatching deviceSecure
            val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            } else {
                return@runCatching deviceSecure
            }
            val result = manager.canAuthenticate(authenticators)
            result == BiometricManager.BIOMETRIC_SUCCESS
        }.getOrDefault(deviceSecure)
    }

    private fun readCredentialManagerStatus(supported: Boolean): String {
        if (!supported) return "android-14-required"
        val roleStatus = runCatching {
            val roles = appContext.getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(ROLE_CREDENTIAL_MANAGER)) {
                if (roles.isRoleHeld(ROLE_CREDENTIAL_MANAGER)) "held" else "available"
            } else {
                null
            }
        }.getOrNull()
        if (roleStatus != null) return roleStatus

        val configured = runCatching {
            Settings.Secure.getString(appContext.contentResolver, "credential_service")
        }.getOrNull()
        return if (!configured.isNullOrBlank()) "configured" else "system-managed"
    }

    private fun hasTrustedProtonCertificate(): Boolean = runCatching {
        val certBytes = decodeHex(AlphaVaultContract.PROTON_PASS_CERTIFICATE_SHA256)
        appContext.packageManager.hasSigningCertificate(
            AlphaVaultContract.PROTON_PASS_PACKAGE,
            certBytes,
            PackageManager.CERT_INPUT_SHA256,
        )
    }.getOrDefault(false)

    companion object {
        private const val ROLE_CREDENTIAL_MANAGER = "android.app.role.CREDENTIAL_MANAGER"
        private const val LEGACY_CORE_PACKAGE = "ai.alphacompute.alphaphone"

        internal fun resolveAutofillSelection(
            hasEnabledThisApp: Boolean,
            componentPackage: String?,
            secureSettingComponent: String?,
            appPackage: String,
        ): Pair<String, String> {
            if (hasEnabledThisApp) {
                return "this-app" to appPackage
            }
            val parsedSecurePkg = secureSettingComponent
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.substringBefore('/')
                ?.trim()
                .orEmpty()
            val activePkg = componentPackage?.trim()?.takeIf { it.isNotEmpty() } ?: parsedSecurePkg
            return when {
                activePkg.isEmpty() -> "none" to ""
                activePkg == appPackage -> "this-app" to activePkg
                activePkg == LEGACY_CORE_PACKAGE -> "legacy-core" to activePkg
                activePkg == AlphaVaultContract.PROTON_PASS_PACKAGE -> "proton" to activePkg
                else -> "other" to activePkg
            }
        }

        internal fun decodeHex(hex: String): ByteArray {
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return out
        }
    }
}

class PasswordVaultController(
    private val bridge: SettingsPlatformBridge,
    private val vault: AlphaKeystorePasswordVault,
    private val systemAdapter: PasswordSystemAdapter,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(PasswordVaultUiState())
    val state: StateFlow<PasswordVaultUiState> = _state.asStateFlow()

    private val activeLoadingOps = AtomicInteger(0)
    private val vaultSessionEpoch = AtomicLong(0L)
    private val vaultMutex = Mutex()
    private var refreshJob: Job? = null
    private var vaultIoJob: Job? = null

    private fun beginLoading() {
        if (activeLoadingOps.incrementAndGet() > 0) {
            _state.update { it.copy(loading = true) }
        }
    }

    private fun endLoading() {
        val remaining = activeLoadingOps.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
        if (remaining == 0) {
            _state.update { it.copy(loading = false) }
        }
    }

    fun start() {
        bridge.start()
        refreshStatus()
    }

    fun close() {
        refreshJob?.cancel()
        vaultIoJob?.cancel()
        lockVault()
        scope.cancel()
    }

    fun refreshStatus() {
        if (refreshJob?.isActive == true) return
        _state.update { it.copy(errorMessage = null) }
        beginLoading()
        refreshJob = scope.launch {
            try {
                val (localStatus, localProton, hasVault) = withContext(ioDispatcher) {
                    Triple(
                        systemAdapter.readLocalSystemStatus(),
                        systemAdapter.readLocalProtonPassStatus(),
                        vault.hasVaultFile(),
                    )
                }

                val corePasswordsReply = bridge.corePluginCall("ElizaPasswords", "status", "{}")
                val coreProtonReply = bridge.corePluginCall("AlphaDevice", "passwordProviderStatus", "{}")

                val mergedAutofill = mergeCoreAutofillStatus(localStatus, corePasswordsReply.result)
                val mergedProton = mergeProtonStatus(localProton, coreProtonReply.result)

                _state.update { current ->
                    current.copy(
                        loaded = true,
                        hasStoredVault = hasVault,
                        autofill = mergedAutofill,
                        protonPass = mergedProton,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _state.update { current ->
                    current.copy(
                        errorMessage = current.errorMessage ?: "Could not refresh password vault status.",
                    )
                }
            }
        }.also { job ->
            job.invokeOnCompletion { endLoading() }
        }
    }

    fun onUnlockAuthenticated() {
        val startedEpoch = vaultSessionEpoch.get()
        vaultIoJob?.cancel()
        beginLoading()
        vaultIoJob = scope.launch {
            try {
                val (records, hasVault) = vaultMutex.withLock {
                    withContext(ioDispatcher) {
                        val loaded = vault.loadAll()
                        loaded to (loaded.isNotEmpty() || vault.hasVaultFile())
                    }
                }
                if (vaultSessionEpoch.get() != startedEpoch) return@launch
                AlphaAutofillSession.markUnlocked()
                _state.update {
                    it.copy(
                        unlocked = true,
                        hasStoredVault = hasVault,
                        entries = records,
                        revealedEntryIds = emptySet(),
                        statusMessage = "Vault unlocked.",
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (vaultSessionEpoch.get() != startedEpoch) return@launch
                _state.update {
                    it.copy(
                        unlocked = false,
                        entries = emptyList(),
                        revealedEntryIds = emptySet(),
                        errorMessage = "Could not decrypt the hardware-backed vault. Check screen lock integrity.",
                    )
                }
            }
        }.also { job ->
            job.invokeOnCompletion { endLoading() }
        }
    }

    fun onAuthenticationFailed(reason: String) {
        _state.update {
            it.copy(
                errorMessage = reason.ifBlank { "Biometric or device credential verification was not completed." },
            )
        }
    }

    fun lockVault() {
        vaultSessionEpoch.incrementAndGet()
        vaultIoJob?.cancel()
        vaultIoJob = null
        AlphaAutofillSession.lock()
        _state.update {
            it.copy(
                unlocked = false,
                entries = emptyList(),
                revealedEntryIds = emptySet(),
                editorDraft = null,
                searchQuery = "",
                statusMessage = if (it.unlocked) "Vault locked." else it.statusMessage,
            )
        }
    }

    fun onRevealAuthenticated(entryId: String) {
        val current = _state.value
        if (!current.unlocked) {
            _state.update { it.copy(errorMessage = "Unlock the vault before revealing a password.") }
            return
        }
        if (current.entries.none { it.id == entryId }) return
        _state.update {
            it.copy(
                revealedEntryIds = it.revealedEntryIds + entryId,
                errorMessage = null,
            )
        }
    }

    fun hideRevealedPassword(entryId: String) {
        _state.update {
            it.copy(revealedEntryIds = it.revealedEntryIds - entryId)
        }
    }

    fun copyPassword(entryId: String) {
        val current = _state.value
        if (!current.unlocked) {
            _state.update { it.copy(errorMessage = "Unlock the vault before copying a password.") }
            return
        }
        val entry = current.entries.firstOrNull { it.id == entryId } ?: return
        val copied = systemAdapter.copySecretToClipboard(
            label = "Alpha Password (${entry.label})",
            secret = entry.password,
        )
        _state.update {
            if (copied) {
                it.copy(
                    statusMessage = "Copied password for ${entry.label} (hidden from clipboard preview).",
                    errorMessage = null,
                )
            } else {
                it.copy(errorMessage = "Clipboard service unavailable.")
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
    }

    fun openNewEntryEditor() {
        if (!_state.value.unlocked) {
            _state.update { it.copy(errorMessage = "Unlock the vault before adding a credential.") }
            return
        }
        _state.update {
            it.copy(
                editorDraft = VaultCredentialDraft(),
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun openEditEntryEditor(entryId: String, authenticated: Boolean = false) {
        val current = _state.value
        if (!current.unlocked) {
            _state.update { it.copy(errorMessage = "Unlock the vault before editing a credential.") }
            return
        }
        if (!authenticated && entryId !in current.revealedEntryIds) {
            _state.update { it.copy(errorMessage = "Verify your identity before editing a saved password.") }
            return
        }
        val existing = current.entries.firstOrNull { it.id == entryId } ?: return
        _state.update {
            it.copy(
                revealedEntryIds = it.revealedEntryIds + entryId,
                editorDraft = VaultCredentialDraft(
                    editingId = existing.id,
                    label = existing.label,
                    username = existing.username,
                    password = existing.password,
                    website = existing.website,
                    notes = existing.notes,
                ),
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun updateEditorDraft(transform: (VaultCredentialDraft) -> VaultCredentialDraft) {
        _state.update { current ->
            val draft = current.editorDraft ?: return@update current
            current.copy(editorDraft = transform(draft))
        }
    }

    fun generatePasswordIntoDraft(length: Int = 20) {
        val generated = AlphaKeystorePasswordVault.generateStrongPassword(length)
        updateEditorDraft { it.copy(password = generated) }
    }

    fun dismissEditor() {
        _state.update { it.copy(editorDraft = null) }
    }

    fun saveEditorDraft() {
        val current = _state.value
        if (!current.unlocked) {
            _state.update { it.copy(errorMessage = "Vault is locked.") }
            return
        }
        val draft = current.editorDraft ?: return
        if (draft.label.trim().isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter a site or app name.") }
            return
        }
        if (draft.password.isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter or generate a password.") }
            return
        }
        if (vaultIoJob?.isActive == true) return
        val startedEpoch = vaultSessionEpoch.get()
        beginLoading()
        vaultIoJob = scope.launch {
            try {
                val updated = vaultMutex.withLock {
                    withContext(ioDispatcher) {
                        vault.save(draft)
                    }
                }
                if (vaultSessionEpoch.get() != startedEpoch || !_state.value.unlocked) return@launch
                _state.update {
                    it.copy(
                        entries = updated,
                        hasStoredVault = updated.isNotEmpty(),
                        editorDraft = null,
                        statusMessage = if (draft.editingId != null) {
                            "Updated ${draft.label.trim()} in encrypted vault."
                        } else {
                            "Saved ${draft.label.trim()} in encrypted vault."
                        },
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (vaultSessionEpoch.get() != startedEpoch) return@launch
                _state.update {
                    it.copy(errorMessage = err.message ?: "Could not save encrypted credential.")
                }
            }
        }.also { job ->
            job.invokeOnCompletion { endLoading() }
        }
    }

    fun deleteEntry(entryId: String) {
        val current = _state.value
        if (!current.unlocked) {
            _state.update { it.copy(errorMessage = "Vault is locked.") }
            return
        }
        if (vaultIoJob?.isActive == true) return
        val startedEpoch = vaultSessionEpoch.get()
        beginLoading()
        vaultIoJob = scope.launch {
            try {
                val updated = vaultMutex.withLock {
                    withContext(ioDispatcher) {
                        vault.delete(entryId)
                    }
                }
                if (vaultSessionEpoch.get() != startedEpoch || !_state.value.unlocked) return@launch
                _state.update {
                    it.copy(
                        entries = updated,
                        hasStoredVault = updated.isNotEmpty(),
                        revealedEntryIds = it.revealedEntryIds - entryId,
                        statusMessage = "Credential removed from encrypted vault.",
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (vaultSessionEpoch.get() != startedEpoch) return@launch
                _state.update { it.copy(errorMessage = "Could not delete credential.") }
            }
        }.also { job ->
            job.invokeOnCompletion { endLoading() }
        }
    }

    fun openAutofillSettings(preferProton: Boolean = false) {
        val pkg = if (preferProton) AlphaVaultContract.PROTON_PASS_PACKAGE else null
        if (systemAdapter.openAutofillSettings(pkg)) {
            _state.update { it.copy(statusMessage = "Opened Android Autofill service settings.", errorMessage = null) }
        } else {
            _state.update { it.copy(errorMessage = "Android Autofill settings are unavailable.") }
        }
    }

    fun openCredentialProviderSettings() {
        if (systemAdapter.openCredentialProviderSettings()) {
            _state.update { it.copy(statusMessage = "Opened Android Credential Manager settings.", errorMessage = null) }
        } else {
            _state.update { it.copy(errorMessage = "Credential Manager settings are unavailable.") }
        }
    }

    fun openSecurityLockSettings() {
        if (systemAdapter.openSecurityLockSettings()) {
            _state.update { it.copy(statusMessage = "Opened Android Security settings.", errorMessage = null) }
        } else {
            _state.update { it.copy(errorMessage = "Android Security settings are unavailable.") }
        }
    }

    fun openProtonPass() {
        if (!_state.value.protonPass.isVerifiedInstalled) {
            _state.update { it.copy(errorMessage = "Proton Pass publisher certificate is not verified.") }
            return
        }
        if (systemAdapter.openProtonPassApp()) {
            _state.update { it.copy(statusMessage = "Opened Proton Pass.", errorMessage = null) }
        } else {
            _state.update { it.copy(errorMessage = "Proton Pass could not be launched.") }
        }
    }

    fun installProtonPass() {
        if (systemAdapter.openProtonPassInstallPage()) {
            _state.update { it.copy(statusMessage = "Opened Proton Pass download page.", errorMessage = null) }
        } else {
            _state.update { it.copy(errorMessage = "No browser available to open Proton Pass download page.") }
        }
    }

    companion object {
        internal fun mergeCoreAutofillStatus(
            local: AutofillRoleStatus,
            coreResult: ai.alphacompute.os.settings.bridge.SettingsJsonValue.Obj?,
        ): AutofillRoleStatus {
            if (coreResult == null) return local
            val coreAvailable = coreResult.bool("available")
            val coreReason = coreResult.str("reason")
            val coreAutofill = coreResult.obj("autofill")
            val coreSupported = coreAutofill?.bool("supported")
            val coreSelected = coreAutofill?.str("selected")
            return local.copy(
                deviceSecure = local.deviceSecure || (coreAvailable == true),
                autofillSupported = coreSupported ?: local.autofillSupported,
                autofillSelection = if (local.autofillSelection == "unknown" && !coreSelected.isNullOrBlank()) {
                    coreSelected
                } else {
                    local.autofillSelection
                },
                coreVaultAvailable = coreAvailable,
                coreVaultReason = coreReason,
            )
        }

        internal fun mergeProtonStatus(
            local: ProtonPassProviderStatus,
            coreResult: ai.alphacompute.os.settings.bridge.SettingsJsonValue.Obj?,
        ): ProtonPassProviderStatus {
            if (coreResult == null) return local
            val installation = coreResult.str("installation")?.takeIf { it.isNotBlank() && it != "unknown" }
                ?: local.installation
            val selection = coreResult.str("selection")?.takeIf { it.isNotBlank() && it != "unknown" }
                ?: local.selection
            val support = coreResult.str("support")?.takeIf { it.isNotBlank() && it != "unknown" }
                ?: local.support
            return ProtonPassProviderStatus(
                installation = installation,
                selection = selection,
                support = support,
            )
        }
    }
}
