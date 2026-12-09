package ai.alphacompute.os.settings.updates

import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    FAILED,
}

enum class RebootOutcome {
    REBOOT_INITIATED,
    OPENED_SYSTEM_UPDATE,
    MANUAL_RESTART_REQUIRED,
}

interface SystemUpdatesDeviceAdapter {
    fun readLocalBuildInfo(): LocalDeviceBuildInfo
    fun openAndroidSystemUpdateSettings(): Boolean
    fun performReboot(reason: String): RebootOutcome
}

class AndroidSystemUpdatesDeviceAdapter(
    context: Context,
) : SystemUpdatesDeviceAdapter {
    private val appContext = context.applicationContext

    override fun readLocalBuildInfo(): LocalDeviceBuildInfo {
        val pkgInfo = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }.getOrNull()
        val versionCode = pkgInfo?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                it.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                it.versionCode.toLong()
            }
        } ?: 0L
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

    override fun openAndroidSystemUpdateSettings(): Boolean {
        val primary = Intent("android.settings.SYSTEM_UPDATE_SETTINGS")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { appContext.startActivity(primary); true }.getOrDefault(false)) {
            return true
        }
        val fallback = Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { appContext.startActivity(fallback); true }.getOrDefault(false)
    }

    override fun performReboot(reason: String): RebootOutcome {
        val hasRebootPermission = runCatching {
            appContext.checkSelfPermission(Manifest.permission.REBOOT) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (hasRebootPermission) {
            val power = appContext.getSystemService(PowerManager::class.java)
            if (power != null && runCatching { power.reboot(reason); true }.getOrDefault(false)) {
                return RebootOutcome.REBOOT_INITIATED
            }
        }
        return if (openAndroidSystemUpdateSettings()) {
            RebootOutcome.OPENED_SYSTEM_UPDATE
        } else {
            RebootOutcome.MANUAL_RESTART_REQUIRED
        }
    }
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
) {
    val installedCoreVersionCode: Long
        get() = coreDiagnostics.versionCode

    val effectiveVersionLabel: String
        get() = when {
            coreDiagnostics.appVersion.isNotBlank() && coreDiagnostics.versionCode > 0L ->
                "${coreDiagnostics.appVersion} (${coreDiagnostics.versionCode})"
            coreDiagnostics.appVersion.isNotBlank() ->
                coreDiagnostics.appVersion
            else ->
                "${localBuild.settingsVersionName} (${localBuild.settingsVersionCode})"
        }

    val confirmationId: String?
        get() = coordinatorState.confirmationId.takeIf { brokerConnected && confirmingActivation == null }

    val rebootRecommended: Boolean
        get() = coordinatorState.outcome.equals("installed", ignoreCase = true) ||
            coordinatorState.outcome.equals("reboot-required", ignoreCase = true)

    val hubStatusPill: String
        get() = when {
            coordinatorState.pending -> "Updating"
            checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE -> "Update ready"
            rebootRecommended -> "Restart"
            checkStatus == UpdateCheckStatus.UP_TO_DATE -> "Up to date"
            else -> coreDiagnostics.buildType.ifBlank { "OTA" }.replaceFirstChar { it.uppercase() }
        }

    val hubSummaryLine: String
        get() = when {
            availableOffer != null ->
                "Version ${availableOffer.versionName.ifBlank { availableOffer.versionCode.toString() }} ready (${availableOffer.formattedSize})"
            coordinatorState.pending ->
                "Update ${coordinatorState.phase.ifBlank { "in progress" }} via Alpha Core"
            coreDiagnostics.appVersion.isNotBlank() ->
                "Alpha Core ${coreDiagnostics.appVersion} - Android ${localBuild.androidRelease.ifBlank { coreDiagnostics.androidRelease }}"
            else ->
                "Check for Alpha Core and Android system updates"
        }
}

object UpdateManifestParser {
    private val HEX_64 = Regex("^[0-9a-f]{64}$")

    fun parseBestOffer(
        manifestText: String?,
        manifestSha256: String?,
    ): UpdateChannelOffer? {
        val root = SettingsJson.parseObject(manifestText) ?: return null
        val schema = root.str("schema") ?: return null
        val rows: List<SettingsJsonValue.Obj> = when (schema) {
            "alpha-update/v1" -> listOf(root)
            "alpha-update/index-v1" -> root.arr("releases")?.objects().orEmpty()
            else -> return null
        }
        val validDigest = manifestSha256?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { HEX_64.matches(it) }
            .orEmpty()
        val parsed = rows.mapNotNull { row -> parseRow(row, validDigest) }
        if (parsed.isEmpty()) return null
        val launcherMatches = parsed.filter {
            it.variant.equals("launcher", ignoreCase = true) || it.variant.equals("core", ignoreCase = true)
        }
        val pool = if (launcherMatches.isNotEmpty()) launcherMatches else parsed
        return pool.maxByOrNull { it.versionCode }
    }

    private fun parseRow(
        row: SettingsJsonValue.Obj,
        manifestSha256: String,
    ): UpdateChannelOffer? {
        if (row.str("schema") != "alpha-update/v1") return null
        val versionCode = row.long("versionCode") ?: return null
        val sizeBytes = row.long("sizeBytes") ?: return null
        if (versionCode <= 0L || sizeBytes <= 0L) return null
        val variant = row.str("variant")?.trim().orEmpty()
        val signer = row.str("signerSha256")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val sha256 = row.str("sha256")?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val apkUrl = row.str("apkUrl")?.trim().orEmpty()
        if (!HEX_64.matches(signer) || !HEX_64.matches(sha256)) return null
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

    suspend fun observeWhileVisible() {
        refresh()
        refreshJob?.join()
        state.map { it.coordinatorState.pending || it.installing }.distinctUntilChanged().collectLatest { active ->
            if (active) while (true) {
                delay(1_000)
                if (actionJob?.isActive == true || refreshJob?.isActive == true) continue
                val previous = state.value
                val reply = bridge.corePluginCall("AlphaDevice", "updateState", "{}")
                if (actionJob?.isActive == true || refreshJob?.isActive == true || state.value !== previous) continue
                if (reply.ok && reply.result != null) {
                    _state.update { current -> current.copy(brokerConnected = true).observed(parseHeadlessUpdateState(reply.result)) }
                } else {
                    _state.update { it.copy(brokerConnected = false, errorMessage = "Cannot read the current Alpha Core update. Reconnect to check its progress.") }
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
        val current = copy(coordinatorState = coord, installing = false)
        val failure = coord.installFailure
        if (failure == null || coord.pending || (availableOffer == null && checkStatus != UpdateCheckStatus.NEVER_CHECKED) ||
            availableOffer?.let { it.versionCode != failure.versionCode || it.sha256 != failure.sha256 } == true) {
            return if (!coord.pending && coordinatorState.pending && failure == null) {
                current.copy(statusMessage = if (coord.outcome == "installed") "Alpha Core reports the update was installed."
                    else "Alpha Core reports no active installation.")
            } else current
        }
        val target = "Alpha Core build ${failure.versionCode}"
        return when (failure.status) {
            "permission-required" -> current.copy(installPermissionRequired = true, statusMessage = "Android requires install permission for $target.", errorMessage = null)
            "offer-withdrawn", "offer-unavailable", "offer-response-changed" -> current.copy(availableOffer = null, checkStatus = UpdateCheckStatus.WITHDRAWN,
                statusMessage = "The offer for $target changed. Check for updates again.", errorMessage = null)
            else -> current.copy(statusMessage = null, errorMessage = "Installation of $target failed.")
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        _state.update { it.copy(loading = true, errorMessage = null) }
        refreshJob = scope.launch {
            val localBuild = deviceAdapter.readLocalBuildInfo()
            val diagRaw = bridge.diagnosticsFactsJson()
            val diagPlugin = bridge.corePluginCall("AlphaDevice", "diagnosticsFacts", "{}")
            val settingsFacts = bridge.corePluginCall("AlphaDevice", "settingsFacts", "{}")
            val updateStateReply = bridge.corePluginCall("AlphaDevice", "updateState", "{}")

            val diagObj = diagPlugin.result ?: SettingsJson.parseObject(diagRaw)
            val factsObj = settingsFacts.result
            val connected = diagObj != null || updateStateReply.ok || (!updateStateReply.disconnected && bridge.isPlatformConnected)

            val diagnostics = CoreDiagnosticsInfo(
                appVersion = diagObj?.str("appVersion").orEmpty(),
                versionCode = diagObj?.long("versionCode") ?: 0L,
                variant = diagObj?.str("variant").orEmpty(),
                buildType = diagObj?.str("buildType").orEmpty(),
                androidRelease = diagObj?.str("androidRelease") ?: factsObj?.str("androidRelease").orEmpty(),
                sdkInt = diagObj?.int("sdkInt") ?: localBuild.sdkInt,
                securityPatch = diagObj?.str("securityPatch").orEmpty(),
                upstreamPin = diagObj?.str("upstreamPin").orEmpty(),
                systemUpdaterAvailable = factsObj?.bool("systemUpdaterAvailable") == true,
                bootCount = factsObj?.int("bootCount"),
            )

            val coordState = parseHeadlessUpdateState(updateStateReply.result)

            _state.update { current ->
                current.copy(
                    loaded = true,
                    loading = false,
                    brokerConnected = connected,
                    localBuild = localBuild,
                    coreDiagnostics = diagnostics,
                ).let { refreshed ->
                    if (updateStateReply.ok && updateStateReply.result != null) refreshed.observed(coordState)
                    else refreshed.copy(brokerConnected = false)
                }
            }
        }
    }

    fun checkForUpdates() {
        if (actionJob?.isActive == true) return
        _state.update {
            it.copy(
                checkStatus = UpdateCheckStatus.CHECKING,
                errorMessage = null,
                statusMessage = null,
            )
        }
        actionJob = scope.launch {
            val checkReply = bridge.corePluginCall("AlphaDevice", "checkForUpdate", "{}")
            val stateReply = bridge.corePluginCall("AlphaDevice", "updateState", "{}")
            val now = clockMs()
            val updatedCoord = if (stateReply.ok) {
                parseHeadlessUpdateState(stateReply.result)
            } else {
                _state.value.coordinatorState
            }

            if (!checkReply.ok) {
                _state.update { current ->
                    current.copy(
                        brokerConnected = !checkReply.disconnected,
                        coordinatorState = updatedCoord,
                        checkStatus = UpdateCheckStatus.FAILED,
                        lastCheckedAtMs = now,
                        errorMessage = if (checkReply.disconnected) {
                            "Alpha Core is disconnected. Start Alpha Core to check the signed OTA manifest."
                        } else {
                            checkReply.errorMessage ?: "Could not reach the Alpha update channel."
                        },
                    )
                }
                return@launch
            }

            val manifestText = checkReply.result?.str("manifest")
            val manifestSha256 = checkReply.result?.str("manifestSha256")
            if (manifestText.isNullOrBlank()) {
                _state.update { current ->
                    current.copy(
                        brokerConnected = true,
                        coordinatorState = updatedCoord,
                        checkStatus = UpdateCheckStatus.WITHDRAWN,
                        availableOffer = null,
                        lastCheckedAtMs = now,
                        statusMessage = "No active update offer on this channel. Your installation is up to date.",
                    )
                }
                return@launch
            }

            val offer = UpdateManifestParser.parseBestOffer(manifestText, manifestSha256)
            if (offer == null) {
                _state.update { current ->
                    current.copy(
                        brokerConnected = true,
                        coordinatorState = updatedCoord,
                        checkStatus = UpdateCheckStatus.FAILED,
                        lastCheckedAtMs = now,
                        errorMessage = "Update manifest failed schema or HTTPS/SHA-256 verification.",
                    )
                }
                return@launch
            }

            val installedCode = _state.value.installedCoreVersionCode
            if (installedCode > 0L && offer.versionCode <= installedCode) {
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
                        statusMessage = "Verified update ${offer.versionName.ifBlank { offer.versionCode.toString() }} is available.",
                    )
                }
            }
        }
    }

    fun installAvailableUpdate() {
        val offer = _state.value.availableOffer ?: return
        if (actionJob?.isActive == true || state.value.coordinatorState.pending) return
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
            val reply = bridge.corePluginCall("AlphaDevice", "installUpdate", payload)
            val refreshedState = bridge.corePluginCall("AlphaDevice", "updateState", "{}")
            val hasReadback = refreshedState.ok && refreshedState.result != null
            val coord = if (hasReadback) {
                parseHeadlessUpdateState(refreshedState.result)
            } else {
                _state.value.coordinatorState
            }

            val status = reply.result?.str("status")
            _state.update { current ->
                val settled = current.copy(installing = false)
                val reported = when {
                    !reply.ok -> settled.copy(errorMessage = reply.errorMessage ?: "Update install request failed.")
                    status == "permission-required" -> settled.copy(installPermissionRequired = true,
                        statusMessage = "Grant install permission for Alpha Core to stage OTA updates.")
                    status in setOf("offer-withdrawn", "offer-unavailable", "offer-response-changed") -> settled.copy(
                        availableOffer = null, checkStatus = UpdateCheckStatus.WITHDRAWN,
                        statusMessage = "This update offer changed on the channel. Check for updates again.")
                    status == "unsupported" -> settled.copy(errorMessage = "This Alpha Core build does not support installing this update.")
                    status == "started" || status == "in-progress" -> settled.copy(
                        installPermissionRequired = false, installing = !hasReadback, statusMessage = when {
                            !hasReadback -> "Alpha Core accepted the request. Its current installation state is unavailable."
                            coord.pending -> "Alpha Core is preparing the update."
                            else -> "Alpha Core reports no active installation."
                        })
                    else -> settled.copy(errorMessage = "Alpha Core did not confirm starting this installation.")
                }
                if (hasReadback && (status == "started" || status == "in-progress")) reported.observed(coord)
                else reported.copy(coordinatorState = coord)
            }
        }
    }

    fun openInstallPermissionSettings() {
        if (actionJob?.isActive == true) return
        actionJob = scope.launch {
            val reply = bridge.corePluginCall("AlphaDevice", "openUpdatePermissionSettings", "{}")
            val status = reply.result?.str("status").orEmpty()
            if (reply.ok && status == "opened") {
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

    fun openAndroidSystemUpdate() {
        if (actionJob?.isActive == true) return
        actionJob = scope.launch {
            val reply = bridge.corePluginCall(
                pluginName = "AlphaDevice",
                method = "openSettings",
                argsJson = SettingsJson.obj("page" to SettingsJson.quote("system-update")),
            )
            if (reply.ok || deviceAdapter.openAndroidSystemUpdateSettings()) {
                _state.update {
                    it.copy(
                        statusMessage = "Opened Android System Update.",
                        errorMessage = null,
                    )
                }
            } else {
                _state.update {
                    it.copy(errorMessage = "Android System Update settings page is unavailable on this build.")
                }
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
        _state.update { it.copy(rebootDialogVisible = false) }
        val outcome = deviceAdapter.performReboot("alpha_ota_update")
        val message = when (outcome) {
            RebootOutcome.REBOOT_INITIATED -> "Restarting device to apply updates."
            RebootOutcome.OPENED_SYSTEM_UPDATE ->
                "Direct reboot requires system privilege. Opened Android System Update to finish restarting."
            RebootOutcome.MANUAL_RESTART_REQUIRED ->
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
