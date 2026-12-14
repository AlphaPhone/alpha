package ai.alphacompute.os.settings.updates

import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val UPDATE_READ_FAILED = "Cannot read the current Alpha Core update. Reconnect to check its progress."

// spec/app/settings/android.md, "Home and General offer to enable system updates only on a phone with a qualified updater"
private fun CorePluginReply.offersAndroidUpdater(): Boolean {
    val facts = result ?: return false
    return ok && !disconnected && facts.bool("systemUpdaterAvailable") == true &&
        (facts.get("fieldUpdaterEligible") == null || facts.bool("fieldUpdaterEligible") == false)
}

data class LocalDeviceBuildInfo(
    val settingsVersionName: String,
    val settingsVersionCode: Long,
    val androidRelease: String,
    val sdkInt: Int,
    val securityPatch: String,
    val buildDisplay: String,
    val deviceModel: String,
)

data class CoreDiagnosticsInfo(
    val appVersion: String = "",
    val versionCode: Long = 0L,
    val variant: String = "",
    val buildType: String = "",
    val androidRelease: String = "",
    val sdkInt: Int = 0,
    val securityPatch: String = "",
    val upstreamPin: String = "",
    val systemUpdaterAvailable: Boolean = false,
    val bootCount: Int? = null,
) {
    val channelLabel: String
        get() = when {
            variant.isNotBlank() && buildType.isNotBlank() ->
                "Alpha NEXT ${variant.replaceFirstChar { it.uppercase() }} (${buildType})"
            buildType.isNotBlank() ->
                "Alpha NEXT ($buildType)"
            else ->
                "Alpha NEXT"
        }
}

data class HeadlessUpdateState(
    val pending: Boolean = false,
    val idle: Boolean = true,
    val phase: String = "",
    val activationId: String = "",
    val automatic: Boolean = false,
    val canContinue: Boolean = false,
    val outcome: String = "",
    val installFailure: InstallFailure? = null,
) {
    val confirmationId: String?
        get() = activationId.takeIf { pending && phase == "paused" && canContinue && it.isNotBlank() }
}

data class InstallFailure(val status: String, val versionCode: Long, val sha256: String)

data class UpdateChannelOffer(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val variant: String,
    val signerSha256: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val manifestSha256: String,
) {
    val shortDigest: String
        get() = sha256.take(16)

    val formattedSize: String
        get() = formatUpdateBytes(sizeBytes)
}

enum class UpdateCheckStatus {
    NEVER_CHECKED,
    CHECKING,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    WITHDRAWN,
    NO_OFFER_FOR_VARIANT,
    FAILED,
}

interface SystemUpdatesDeviceAdapter {
    fun readLocalBuildInfo(): LocalDeviceBuildInfo
    fun openRestartSettings(): Boolean
}

class AndroidSystemUpdatesDeviceAdapter(
    context: Context,
) : SystemUpdatesDeviceAdapter {
    private val appContext = context.applicationContext

    override fun readLocalBuildInfo(): LocalDeviceBuildInfo {
        val pkgInfo = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }.getOrNull()
        val versionCode = pkgInfo?.longVersionCode ?: 0L
        return LocalDeviceBuildInfo(
            settingsVersionName = pkgInfo?.versionName ?: "1.0.0",
            settingsVersionCode = versionCode,
            androidRelease = Build.VERSION.RELEASE ?: "",
            sdkInt = Build.VERSION.SDK_INT,
            securityPatch = Build.VERSION.SECURITY_PATCH ?: "",
            buildDisplay = Build.DISPLAY ?: "",
            deviceModel = Build.MODEL ?: "",
        )
    }

    override fun openRestartSettings(): Boolean = runCatching {
        val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val target = appContext.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_SYSTEM_ONLY)
            ?.activityInfo ?: return@runCatching false
        appContext.startActivity(intent.setClassName(target.packageName, target.name))
        true
    }.getOrDefault(false)
}

data class SystemUpdatesUiState(
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val brokerConnected: Boolean = false,
    val localBuild: LocalDeviceBuildInfo = LocalDeviceBuildInfo(
        settingsVersionName = "1.0.0",
        settingsVersionCode = 0L,
        androidRelease = "",
        sdkInt = 0,
        securityPatch = "",
        buildDisplay = "",
        deviceModel = "",
    ),
    val coreDiagnostics: CoreDiagnosticsInfo = CoreDiagnosticsInfo(),
    val coordinatorState: HeadlessUpdateState = HeadlessUpdateState(),
    val checkStatus: UpdateCheckStatus = UpdateCheckStatus.NEVER_CHECKED,
    val availableOffer: UpdateChannelOffer? = null,
    val lastCheckedAtMs: Long? = null,
    val installing: Boolean = false,
    val confirmingActivation: String? = null,
    val installPermissionRequired: Boolean = false,
    val rebootDialogVisible: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val refreshRevision: Long = 0,
) {
    val busy: Boolean
        get() = loading || checkStatus == UpdateCheckStatus.CHECKING || installing || coordinatorState.pending

    val canCheckCore: Boolean
        get() = brokerConnected && !busy

    val showAndroidUpdater: Boolean
        get() = loaded && brokerConnected && coreDiagnostics.systemUpdaterAvailable

    val installedCoreVersionCode: Long
        get() = coreDiagnostics.versionCode

    val effectiveVersionLabel: String
        get() = when {
            coreDiagnostics.appVersion.isNotBlank() && coreDiagnostics.versionCode > 0L ->
                "${coreDiagnostics.appVersion} (${coreDiagnostics.versionCode})"
            coreDiagnostics.appVersion.isNotBlank() ->
                coreDiagnostics.appVersion
            coreDiagnostics.versionCode > 0L ->
                "Build ${coreDiagnostics.versionCode}"
            else -> "Version unavailable"
        }

    val confirmationId: String?
        get() = coordinatorState.confirmationId.takeIf { brokerConnected && !loading && confirmingActivation == null }

    val rebootRecommended: Boolean
        get() = brokerConnected && coordinatorState.outcome.equals("reboot-required", ignoreCase = true)

    val installationSummary: String?
        get() = when {
            !brokerConnected -> null
            coordinatorState.pending -> "Update in progress (${coordinatorState.phase.ifBlank { "preparing" }})"
            coordinatorState.outcome == "installed" -> "Installed"
            coordinatorState.outcome == "canceled" -> "Canceled"
            else -> null
        }

    val hubStatusPill: String
        get() = when {
            coordinatorState.pending -> "Updating"
            checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE -> "Update ready"
            rebootRecommended -> "Restart"
            checkStatus == UpdateCheckStatus.UP_TO_DATE -> "Up to date"
            else -> "Check"
        }

    val hubSummaryLine: String
        get() = when {
            availableOffer != null ->
                "Version ${availableOffer.versionName.ifBlank { availableOffer.versionCode.toString() }} ready (${availableOffer.formattedSize})"
            coordinatorState.pending ->
                "Update ${coordinatorState.phase.ifBlank { "in progress" }}"
            coreDiagnostics.appVersion.isNotBlank() ->
                "Alpha Core ${coreDiagnostics.appVersion} - Android ${localBuild.androidRelease.ifBlank { coreDiagnostics.androidRelease }}"
            else ->
                "Alpha Core and Android system updates"
        }
}

object UpdateManifestParser {
    private val HEX_64 = Regex("^[0-9a-f]{64}$")

    fun parseCoreOffer(row: SettingsJsonValue.Obj, manifestSha256: String?): UpdateChannelOffer? {
        if (manifestSha256 == null || !HEX_64.matches(manifestSha256)) return null
        if (row.str("schema") != "alpha-update/v1") return null
        val versionCode = row.long("versionCode") ?: return null
        val sizeBytes = row.long("sizeBytes") ?: return null
        if (versionCode <= 0L || sizeBytes <= 0L) return null
        val variant = row.str("variant")?.trim().orEmpty()
        val signer = row.str("signerSha256")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val sha256 = row.str("sha256")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val apkUrl = row.str("apkUrl")?.trim().orEmpty()
        if (variant != "core" || !HEX_64.matches(signer) || !HEX_64.matches(sha256)) return null
        if (!isSafeHttpsUrl(apkUrl)) return null
        val rawName = row.str("versionName")?.trim().orEmpty()
        val safeName = if (rawName.length in 1..64 && rawName.none { it.code <= 0x1F || it.code == 0x7F }) {
            rawName
        } else {
            ""
        }
        val rawNotes = row.str("notes")?.trim().orEmpty()
        val safeNotes = if (rawNotes.length <= 500) rawNotes else rawNotes.take(500)
        return UpdateChannelOffer(
            versionCode = versionCode,
            versionName = safeName,
            notes = safeNotes,
            variant = variant,
            signerSha256 = signer,
            apkUrl = apkUrl,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            manifestSha256 = manifestSha256,
        )
    }

    fun isSafeHttpsUrl(rawUrl: String): Boolean {
        val parsed = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        return "https".equals(parsed.scheme, ignoreCase = true) &&
            !parsed.host.isNullOrBlank() &&
            parsed.userInfo.isNullOrBlank()
    }
}

class SystemUpdatesController(
    private val bridge: SettingsPlatformBridge,
    private val deviceAdapter: SystemUpdatesDeviceAdapter,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(
        SystemUpdatesUiState(localBuild = deviceAdapter.readLocalBuildInfo()),
    )
    val state: StateFlow<SystemUpdatesUiState> = _state.asStateFlow()

    private var refreshJob: Job? = null
    private var actionJob: Job? = null

    fun start() {
        bridge.start()
        refresh()
    }

    fun close() {
        refreshJob?.cancel()
        actionJob?.cancel()
        scope.cancel()
    }

    // spec/app/update/index.md, "After a check from Settings, the status row says what it found"
    private suspend fun callUpdate(method: String, args: String = "{}"): CorePluginReply? =
        try {
            bridge.corePluginCall("AlphaDevice", method, args)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private suspend fun readCoordinator(): HeadlessUpdateState? {
        val reply = callUpdate("updateState") ?: return null
        return reply.result?.takeIf { reply.ok && !reply.disconnected && it.bool("pending") != null }?.let { parseHeadlessUpdateState(it) }
    }

    suspend fun observeWhileVisible(checkOnEntry: () -> Boolean = { false }) {
        val alreadyRunning = actionJob?.isActive == true
        actionJob?.join()
        refresh()
        refreshJob?.join()
        if (checkOnEntry() && !alreadyRunning) checkForUpdates()
        state.map { it.coordinatorState.pending || it.installing }.distinctUntilChanged().collectLatest { active ->
            if (active) while (true) {
                delay(1_000)
                if (actionJob?.isActive == true || refreshJob?.isActive == true) continue
                val previous = state.value
                val coord = readCoordinator()
                if (actionJob?.isActive == true || refreshJob?.isActive == true || state.value !== previous) continue
                _state.update { current ->
                    if (coord != null) current.observed(coord) else current.readFailed()
                }
            }
        }
    }

    fun continueInAndroid(id: String, launch: (String) -> Unit) {
        if (state.value.confirmationId != id) return
        _state.update { it.copy(confirmingActivation = id, errorMessage = null, statusMessage = null) }
        try {
            launch(id)
        } catch (_: android.content.ActivityNotFoundException) {
            _state.update { it.copy(confirmingActivation = null, errorMessage = "This Alpha Core build cannot open Android update confirmation.") }
        } catch (_: SecurityException) {
            _state.update { it.copy(confirmingActivation = null, errorMessage = "Android refused to open this update confirmation.") }
        }
    }

    fun confirmationReturned(opened: Boolean) {
        _state.update { current ->
            if (current.confirmingActivation == null) current else current.copy(
                confirmingActivation = null,
                statusMessage = if (opened) "Android opened the update confirmation." else "The update confirmation was unavailable.",
            )
        }
    }

    private fun SystemUpdatesUiState.observed(coord: HeadlessUpdateState): SystemUpdatesUiState {
        val current = copy(
            coordinatorState = coord,
            brokerConnected = true,
            installing = false,
            errorMessage = errorMessage.takeUnless { it == UPDATE_READ_FAILED },
            statusMessage = if (installing && coord.pending) "Alpha Core is preparing the update." else statusMessage,
        )
        val failure = coord.installFailure
        if (!coord.pending && (coordinatorState.pending || installing) && failure == null) {
            return if (coord.outcome == "installed") current.withoutResult(UpdateCheckStatus.NEVER_CHECKED)
                .copy(statusMessage = "Alpha Core reports the update was installed.")
            else current.copy(statusMessage = "Alpha Core reports no active installation.")
        }
        if (failure == null || coord.pending || (availableOffer == null && checkStatus != UpdateCheckStatus.NEVER_CHECKED) ||
            availableOffer?.let { it.versionCode != failure.versionCode || it.sha256 != failure.sha256 } == true) {
            return current
        }
        val target = "Alpha Core build ${failure.versionCode}"
        return when (failure.status) {
            "permission-required" -> current.copy(installPermissionRequired = true, statusMessage = "Android requires install permission for $target.", errorMessage = null)
            "offer-withdrawn", "offer-unavailable", "offer-response-changed" -> current.copy(availableOffer = null, checkStatus = UpdateCheckStatus.WITHDRAWN,
                statusMessage = "The offer for $target changed. Check for updates again.", errorMessage = null)
            else -> current.copy(statusMessage = null, errorMessage = "Installation of $target failed.")
        }
    }

    private fun SystemUpdatesUiState.withoutResult(status: UpdateCheckStatus) = copy(
        checkStatus = status,
        availableOffer = null,
        statusMessage = null,
        lastCheckedAtMs = null,
        installPermissionRequired = false,
    )

    private fun SystemUpdatesUiState.readFailed(): SystemUpdatesUiState {
        val offline = copy(loading = false, brokerConnected = false, errorMessage = UPDATE_READ_FAILED)
        if (installing || coordinatorState.pending) return offline
        return offline.withoutResult(UpdateCheckStatus.FAILED)
    }

    fun refresh(): Deferred<SystemUpdatesUiState?>? {
        if (!scope.isActive || refreshJob?.isCompleted == false || actionJob?.isActive == true) return null
        _state.update { it.copy(loading = true, errorMessage = null) }
        return scope.async { readStatus() }.also { request ->
            refreshJob = request
            request.invokeOnCompletion {
                _state.update { current ->
                    if (refreshJob !== request || !current.loading) current
                    else current.readFailed()
                }
            }
        }
    }

    private suspend fun readStatus(): SystemUpdatesUiState? =
        try {
            val localBuild = deviceAdapter.readLocalBuildInfo()
            val diagRaw = bridge.diagnosticsFactsJson()
            val diagPlugin = bridge.corePluginCall("AlphaDevice", "diagnosticsFacts", "{}")
            val settingsFacts = bridge.corePluginCall("AlphaDevice", "settingsFacts", "{}")
            val coordState = readCoordinator()

            val diagObj = diagPlugin.result?.takeIf { diagPlugin.ok && !diagPlugin.disconnected }
                ?: SettingsJson.parseObject(diagRaw)
            val factsObj = settingsFacts.result?.takeIf { settingsFacts.ok && !settingsFacts.disconnected }

            val diagnostics = CoreDiagnosticsInfo(
                appVersion = diagObj?.str("appVersion").orEmpty(),
                versionCode = diagObj?.long("versionCode") ?: 0L,
                variant = diagObj?.str("variant").orEmpty(),
                buildType = diagObj?.str("buildType").orEmpty(),
                androidRelease = diagObj?.str("androidRelease") ?: factsObj?.str("androidRelease").orEmpty(),
                sdkInt = diagObj?.int("sdkInt") ?: localBuild.sdkInt,
                securityPatch = diagObj?.str("securityPatch").orEmpty(),
                upstreamPin = diagObj?.str("upstreamPin").orEmpty(),
                systemUpdaterAvailable = settingsFacts.offersAndroidUpdater(),
                bootCount = factsObj?.int("bootCount"),
            )

            _state.updateAndGet { current ->
                val sameBuild = current.installedCoreVersionCode == diagnostics.versionCode
                val base = if (sameBuild) current else current.withoutResult(UpdateCheckStatus.NEVER_CHECKED)
                val refreshed = base.copy(
                    loaded = true,
                    loading = false,
                    refreshRevision = current.refreshRevision + 1,
                    brokerConnected = coordState != null,
                    localBuild = localBuild,
                    coreDiagnostics = diagnostics,
                )
                if (coordState == null) refreshed.readFailed() else refreshed.observed(coordState)
            }.takeIf { it.brokerConnected }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    fun checkForUpdates() {
        if (actionJob?.isActive == true || !state.value.canCheckCore) return
        _state.update {
            it.copy(
                checkStatus = UpdateCheckStatus.CHECKING,
                errorMessage = null,
                statusMessage = null,
            )
        }
        actionJob = scope.launch {
            val checkReply = callUpdate("checkForUpdate")
            val updatedCoord = readCoordinator()
            val now = clockMs()

            if (checkReply?.ok != true || checkReply.disconnected || updatedCoord == null) {
                _state.update { current ->
                    current.copy(
                        brokerConnected = updatedCoord != null && checkReply?.disconnected != true,
                        coordinatorState = updatedCoord ?: current.coordinatorState,
                        checkStatus = UpdateCheckStatus.FAILED,
                        availableOffer = null,
                        lastCheckedAtMs = now,
                        errorMessage = when {
                            checkReply?.disconnected == true -> "Alpha Core is disconnected. Start Alpha Core to check for updates."
                            updatedCoord == null -> UPDATE_READ_FAILED
                            else -> checkReply?.errorMessage ?: "Could not reach the Alpha update channel."
                        },
                    )
                }
                return@launch
            }

            val selectedOffer = checkReply.result?.obj("selectedOffer")
            val manifestSha256 = checkReply.result?.str("manifestSha256")
            if (selectedOffer == null) {
                val incompatible = checkReply.result?.str("status") == "no-compatible-offer" ||
                    checkReply.result?.str("manifest") != null
                _state.update { current ->
                    current.copy(
                        brokerConnected = true,
                        coordinatorState = updatedCoord,
                        checkStatus = if (incompatible) UpdateCheckStatus.NO_OFFER_FOR_VARIANT else UpdateCheckStatus.WITHDRAWN,
                        availableOffer = null,
                        lastCheckedAtMs = now,
                        statusMessage = if (incompatible) "No compatible Alpha Core update is available on this channel."
                            else "The channel has withdrawn its update offer.",
                    )
                }
                return@launch
            }

            val offer = UpdateManifestParser.parseCoreOffer(selectedOffer, manifestSha256)
            val installedCode = state.value.installedCoreVersionCode
            if (offer == null || installedCode <= 0L) {
                _state.update { current ->
                    current.copy(
                        brokerConnected = true,
                        coordinatorState = updatedCoord,
                        checkStatus = UpdateCheckStatus.FAILED,
                        availableOffer = null,
                        lastCheckedAtMs = now,
                        errorMessage = if (offer == null) "Update manifest failed schema or HTTPS/SHA-256 verification."
                            else "Could not read the installed Alpha Core build. Refresh and try again.",
                    )
                }
                return@launch
            }

            if (offer.versionCode <= installedCode) {
                _state.update { current ->
                    current.copy(
                        brokerConnected = true,
                        coordinatorState = updatedCoord,
                        checkStatus = UpdateCheckStatus.UP_TO_DATE,
                        availableOffer = null,
                        lastCheckedAtMs = now,
                        statusMessage = "Alpha Core is up to date (build $installedCode).",
                    )
                }
            } else {
                _state.update { current ->
                    current.copy(
                        brokerConnected = true,
                        coordinatorState = updatedCoord,
                        checkStatus = UpdateCheckStatus.UPDATE_AVAILABLE,
                        availableOffer = offer,
                        lastCheckedAtMs = now,
                        statusMessage = "Update ${offer.versionName.ifBlank { offer.versionCode.toString() }} is available.",
                    )
                }
            }
        }
    }

    fun installAvailableUpdate() {
        val offer = _state.value.availableOffer ?: return
        if (actionJob?.isActive == true || !state.value.canCheckCore) return
        _state.update { it.copy(installing = true, errorMessage = null, statusMessage = null) }
        actionJob = scope.launch {
            val payload = SettingsJson.obj(
                "apkUrl" to SettingsJson.quote(offer.apkUrl),
                "sha256" to SettingsJson.quote(offer.sha256),
                "sizeBytes" to offer.sizeBytes.toString(),
                "versionCode" to offer.versionCode.toString(),
                "manifestSha256" to offer.manifestSha256.takeIf { it.isNotBlank() }?.let { SettingsJson.quote(it) },
                "automatic" to "false",
            )
            val reply = callUpdate("installUpdate", payload)
            val readback = readCoordinator()
            val status = reply?.takeIf { it.ok }?.result?.str("status")
            val refusal = reply?.takeIf {
                !it.ok && (it.disconnected || it.errorCode in setOf("INVALID", "UNAUTHORIZED", "UNIMPLEMENTED", "UNAVAILABLE"))
            }
            _state.update { current ->
                val settled = current.copy(installing = false, coordinatorState = readback ?: current.coordinatorState)
                when {
                    refusal != null && (refusal.disconnected || readback == null) -> settled.readFailed()
                    refusal != null -> settled.copy(errorMessage = refusal.errorMessage ?: "Update install request failed.")
                    status == "permission-required" -> settled.copy(installPermissionRequired = true,
                        statusMessage = "Grant install permission for Alpha Core to stage OTA updates.")
                    status in setOf("offer-withdrawn", "offer-unavailable", "offer-response-changed") -> settled.copy(
                        availableOffer = null, checkStatus = UpdateCheckStatus.WITHDRAWN,
                        statusMessage = "This update offer changed on the channel. Check for updates again.")
                    status == "unsupported" -> settled.copy(errorMessage = "This Alpha Core build does not support installing this update.")
                    status == "failed" -> settled.copy(errorMessage = "Update install request failed.")
                    else -> {
                        val accepted = status == "started" || status == "in-progress"
                        val attempt = if (accepted) current.copy(installPermissionRequired = false) else current
                        if (readback != null) attempt.observed(readback) else attempt.copy(
                            brokerConnected = false,
                            statusMessage = if (accepted) "Alpha Core accepted the request. Its current installation state is unavailable."
                                else "Waiting for Alpha Core to confirm whether installation started.",
                        )
                    }
                }
            }
        }
    }

    fun openInstallPermissionSettings() {
        if (actionJob?.isActive == true) return
        actionJob = scope.launch {
            val reply = callUpdate("openUpdatePermissionSettings")
            val status = reply?.result?.str("status").orEmpty()
            if (reply == null || reply.disconnected) {
                _state.update { it.readFailed() }
            } else if (reply.ok && status == "opened") {
                _state.update {
                    it.copy(
                        installPermissionRequired = false,
                        statusMessage = "Opened Android install-source permission settings for Alpha Core.",
                        errorMessage = null,
                    )
                }
            } else if (status == "unsupported") {
                _state.update {
                    it.copy(statusMessage = "Automatic silent self-updates require Android 12 or newer.")
                }
            } else {
                _state.update {
                    it.copy(errorMessage = reply.errorMessage ?: "Could not open install permission settings.")
                }
            }
        }
    }

    // spec/app/settings/android.md, "Story: Change what only Android can change"
    fun openAndroidSystemUpdate(shown: SystemUpdatesUiState, current: () -> Boolean) {
        if (actionJob?.isActive == true || !shown.showAndroidUpdater || shown.busy ||
            shown.rebootDialogVisible || shown.confirmingActivation != null || state.value !== shown || !current()
        ) return
        val owner = bridge.residentSession.value
        actionJob = scope.launch {
            fun stillHere() = isActive && state.value === shown && bridge.residentSession.value === owner && current()
            if (!stillHere()) return@launch
            val reply = try {
                val facts = if (bridge.isPlatformConnected) bridge.corePluginCall("AlphaDevice", "settingsFacts") else null
                if (!stillHere()) return@launch
                if (facts == null || facts.disconnected || !bridge.isPlatformConnected) {
                    _state.update { it.readFailed() }
                    return@launch
                }
                if (!facts.offersAndroidUpdater()) null else bridge.corePluginCall(
                    "AlphaDevice", "openSettings", SettingsJson.obj("page" to SettingsJson.quote("system-update")),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!isActive || bridge.residentSession.value !== owner) return@launch
            val connected = bridge.isPlatformConnected && reply?.disconnected != true
            val result = reply?.result?.takeIf { connected && reply.ok }
            val opened = result?.str("status") == "opened" && result.str("page") == "system-update" && result.bool("specific") == true
            _state.update {
                if (it !== shown) it
                else if (opened) it.copy(statusMessage = "Opened Android System Update.", errorMessage = null)
                else (if (connected) it else it.readFailed()).copy(
                    coreDiagnostics = it.coreDiagnostics.copy(systemUpdaterAvailable = false),
                    statusMessage = null,
                    errorMessage = "Couldn’t open Android System Update.",
                )
            }
        }
    }

    fun requestRebootConfirmation() {
        _state.update { it.copy(rebootDialogVisible = true, errorMessage = null) }
    }

    fun dismissRebootConfirmation() {
        _state.update { it.copy(rebootDialogVisible = false) }
    }

    fun confirmReboot() {
        if (!_state.value.rebootDialogVisible) return
        _state.update { it.copy(rebootDialogVisible = false) }
        val message = if (deviceAdapter.openRestartSettings()) {
            "Opened Android settings. Choose Restart there if an update is ready."
        } else {
            "Hold Power + Volume Up and choose Restart to finish applying updates."
        }
        _state.update { it.copy(statusMessage = message, errorMessage = null) }
    }

    companion object {
        fun parseHeadlessUpdateState(obj: SettingsJsonValue.Obj?): HeadlessUpdateState {
            if (obj == null) return HeadlessUpdateState()
            return HeadlessUpdateState(
                pending = obj.bool("pending") == true,
                idle = obj.bool("idle") ?: (obj.bool("pending") != true),
                phase = obj.str("phase").orEmpty(),
                activationId = obj.str("activationId").orEmpty(),
                automatic = obj.bool("automatic") == true,
                canContinue = obj.bool("canContinue") == true,
                outcome = obj.str("outcome").orEmpty(),
                installFailure = obj.obj("installFailure")?.let { failure ->
                    val digest = failure.str("sha256")
                    val version = failure.long("versionCode")
                    val status = failure.str("status")
                    if (digest == null || !Regex("^[0-9a-f]{64}$").matches(digest) || version == null || version <= 0L || status.isNullOrBlank()) null
                    else InstallFailure(status, version, digest)
                },
            )
        }
    }
}

internal fun formatUpdateBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        val kb = bytes.toDouble() / 1024.0
        String.format(Locale.US, "%.0f KB", kb)
    }
}

internal fun formatCheckTime(epochMs: Long?): String {
    if (epochMs == null || epochMs <= 0L) return "Not checked yet"
    return runCatching {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.US)
            .format(Date(epochMs))
    }.getOrDefault("Checked")
}
