package ai.alphacompute.nativeipc

import ai.alphacompute.control.AlphaControlBridgeClient
import ai.alphacompute.control.AppFunctionsBridge
import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * Pure Kotlin coroutine + [StateFlow] client for Alpha OS native settings and apps.
 *
 * Binds opportunistically to Alpha's resident [IAlphaAgentBroker], [AlphaControlBridgeClient],
 * Android 16/17 [AppFunctionsBridge], [NotificationPolicyEngine], [SandboxedPlayStateMachine],
 * and [AlphaThemeOverlayController], while providing responsive interactive local state when
 * running standalone on stock Android 16 emulators.
 */
class AlphaOsClient(
    private val context: Context? = null,
    private val themeController: AlphaThemeOverlayController? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val playStepDelayMs: Long = 450L,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val profileManager = ReversibleProfileManager()
    private val resolvedRamGb: Double = detectDeviceRamGb(context)
    private val notificationEngine = NotificationPolicyEngine(
        deviceRamGb = if (resolvedRamGb >= 8.0) resolvedRamGb else 8.0,
    )
    private val playStateMachine = SandboxedPlayStateMachine(
        gmsCompatPresent = true,
        installerServiceReady = true,
    )
    private val activeThemeController: AlphaThemeOverlayController = themeController
        ?: if (context != null) {
            AlphaThemeOverlayController.createAndroid(context)
        } else {
            AlphaThemeOverlayController(
                backend = object : AlphaThemeOverlayController.OverlayBackend {
                    override fun isSupported(): Boolean = false
                    override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean = false
                },
                store = InMemoryKeyValueStore(),
            )
        }

    private val controlBridgeClient: AlphaControlBridgeClient? =
        context?.let { AlphaControlBridgeClient(it.applicationContext) }

    private var agentBroker: IAlphaAgentBroker? = null
    private var agentServiceBound: Boolean = false
    private var playJob: Job? = null

    private val agentConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val proxy = IAlphaAgentBroker.Stub.asInterface(service)
            agentBroker = proxy
            val statusJson = runCatching { proxy?.statusJson }.getOrNull()
            val parsedModel = runCatching {
                if (!statusJson.isNullOrBlank()) {
                    JSONObject(statusJson).optString("model", "").takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }.getOrNull()
            _state.update { current ->
                current.copy(
                    agent = current.agent.copy(
                        connectedViaBinder = proxy != null,
                        modelLabel = parsedModel ?: current.agent.modelLabel,
                        runtimeStatusLabel = if (proxy != null) "Connected" else "Standby",
                    ),
                )
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            agentBroker = null
            _state.update { current ->
                current.copy(
                    agent = current.agent.copy(
                        connectedViaBinder = false,
                        runtimeStatusLabel = "Local standby",
                    ),
                )
            }
        }
    }

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<AlphaOsUiState> = _state.asStateFlow()

    /** Begin non-blocking Binder and Android runtime probes. */
    fun start() {
        val ctx = context?.applicationContext ?: return
        bindAgentBroker(ctx)
        scope.launch(Dispatchers.IO) {
            val bridgeConnected = runCatching {
                controlBridgeClient?.connect(600L) ?: false
            }.getOrDefault(false)
            val appFunctions = discoverAppFunctions(ctx)
            syncRealPlayPackagesIfGmsCompatPresent(ctx)
            _state.update { current ->
                val tierLabel = buildControlTierLabel(
                    appFunctionsReady = appFunctions.isNotEmpty() || Build.VERSION.SDK_INT >= AppFunctionsBridge.MIN_APP_FUNCTIONS_API,
                    bridgeV2 = bridgeConnected && (controlBridgeClient?.supportsVirtualDisplay() == true),
                )
                current.copy(
                    phoneUse = current.phoneUse.copy(
                        appFunctionsAvailable = Build.VERSION.SDK_INT >= AppFunctionsBridge.MIN_APP_FUNCTIONS_API,
                        controlBridgeV2Connected = bridgeConnected,
                        controlTierLabel = tierLabel,
                        discoveredFunctions = appFunctions,
                    ),
                    sandboxedPlay = playStateMachine.currentState(),
                    themes = activeThemeController.currentState(),
                )
            }
        }
    }

    /** Release Binder bindings and background jobs. */
    fun close() {
        playJob?.cancel()
        val ctx = context?.applicationContext
        if (ctx != null && agentServiceBound) {
            runCatching { ctx.unbindService(agentConnection) }
            agentServiceBound = false
        }
        runCatching { controlBridgeClient?.disconnect() }
        scope.cancel()
    }

    // ---- Phone Use & APK Control ----

    fun setExecutionMode(mode: PhoneUseExecutionMode) {
        _state.update { current ->
            current.copy(phoneUse = current.phoneUse.copy(executionMode = mode))
        }
    }

    fun setAccessibilityEnabled(enabled: Boolean) {
        runCatching { controlBridgeClient?.setAlphaAccessibilityEnabled(enabled) }
        _state.update { current ->
            current.copy(phoneUse = current.phoneUse.copy(accessibilityActive = enabled))
        }
    }

    fun previewProfile(profileId: String) {
        val preview = profileManager.preview(profileId) ?: return
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    previewingProfile = preview,
                    currentSettingValues = profileManager.currentValues(),
                ),
            )
        }
    }

    fun dismissProfilePreview() {
        profileManager.dismissPreview()
        _state.update { current ->
            current.copy(phoneUse = current.phoneUse.copy(previewingProfile = null))
        }
    }

    fun applyProfile(profileId: String) {
        val active = profileManager.apply(profileId) ?: return
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    currentSettingValues = profileManager.currentValues(),
                    previewingProfile = null,
                    activeProfile = active,
                    lastRestoreSummary = null,
                ),
            )
        }
    }

    /**
     * Simulate or apply an owner manual setting override mid-profile (e.g. changing Do Not Disturb
     * or Screen timeout manually) so Restore proves manual-edit preservation live.
     */
    fun applyManualProfileEdit(
        key: ReversibleProfileController.SettingKey = ReversibleProfileController.SettingKey.DO_NOT_DISTURB,
        value: String = "total_silence",
    ) {
        val updated = profileManager.applyManualEdit(key, value)
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    currentSettingValues = profileManager.currentValues(),
                    activeProfile = updated,
                ),
            )
        }
    }

    fun restoreActiveProfile() {
        val summary = profileManager.restore() ?: return
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    currentSettingValues = profileManager.currentValues(),
                    activeProfile = null,
                    previewingProfile = null,
                    lastRestoreSummary = summary,
                ),
            )
        }
    }

    // ---- Notification Summaries ----

    fun setShadeSummariesEnabled(enabled: Boolean) {
        val next = notificationEngine.setShadeSummariesEnabled(enabled)
        _state.update { it.copy(notifications = next) }
    }

    fun setSmartBundlesEnabled(enabled: Boolean) {
        val next = notificationEngine.setSmartBundlesEnabled(enabled)
        _state.update { it.copy(notifications = next) }
    }

    fun setNotificationSummaryMode(mode: NotificationSummaryMode) {
        val next = notificationEngine.setSummaryMode(mode)
        _state.update { it.copy(notifications = next) }
    }

    fun setAppNotificationSummarize(packageName: String, enabled: Boolean) {
        val next = notificationEngine.setAppSummarizeEnabled(packageName, enabled)
        _state.update { it.copy(notifications = next) }
    }

    // ---- Sandboxed Google Play ----

    fun startSandboxedPlayInstall() {
        if (_state.value.sandboxedPlay.isBusy || _state.value.sandboxedPlay.isFullyInstalled) return
        playJob?.cancel()
        val started = playStateMachine.beginInstall()
        _state.update { it.copy(sandboxedPlay = started) }
        if (started.phase == PlayInstallPhase.FAILED) return

        playJob = scope.launch {
            repeat(3) {
                delay(playStepDelayMs)
                val next = playStateMachine.advanceInstallStep()
                _state.update { current -> current.copy(sandboxedPlay = next) }
            }
        }
    }

    fun uninstallSandboxedPlay() {
        if (_state.value.sandboxedPlay.isBusy) return
        playJob?.cancel()
        val removing = playStateMachine.beginUninstall()
        _state.update { it.copy(sandboxedPlay = removing) }
        playJob = scope.launch {
            delay(playStepDelayMs)
            val clean = playStateMachine.completeUninstall()
            _state.update { current -> current.copy(sandboxedPlay = clean) }
        }
    }

    // ---- Themes & Navigation ----

    fun selectThemeMode(mode: AlphaThemeMode) {
        val updated = activeThemeController.selectTheme(mode)
        _state.update { it.copy(themes = updated) }
    }

    fun selectNavPolicyMode(mode: NavPolicyMode) {
        val updated = activeThemeController.selectNavMode(mode)
        _state.update { it.copy(themes = updated) }
    }

    // ---- Internal helpers ----

    private fun buildInitialState(): AlphaOsUiState {
        val meetsGuardrail = resolvedRamGb >= NotificationPolicyEngine.MIN_LOCAL_MODEL_RAM_GB
        val notifState = notificationEngine.currentState().copy(
            deviceRamGb = resolvedRamGb,
            meetsLocalModelRamGuardrail = meetsGuardrail,
        )
        return AlphaOsUiState(
            agent = AgentRuntimeStatus(
                connectedViaBinder = false,
                modelLabel = "Gemma 4 E2B",
                routingLabel = "Local + Eliza Cloud",
                runtimeStatusLabel = "Active",
                deviceRamGb = resolvedRamGb,
                meetsLocalRamGuardrail = meetsGuardrail,
            ),
            phoneUse = PhoneUseState(
                appFunctionsAvailable = Build.VERSION.SDK_INT >= AppFunctionsBridge.MIN_APP_FUNCTIONS_API,
                accessibilityActive = true,
                controlBridgeV2Connected = false,
                controlTierLabel = buildControlTierLabel(
                    appFunctionsReady = true,
                    bridgeV2 = false,
                ),
                executionMode = PhoneUseExecutionMode.VIRTUAL_DISPLAY,
                discoveredFunctions = defaultDiscoveredAppFunctions(),
                takeoverGuards = PhoneUseState.defaultTakeoverGuards(),
                currentSettingValues = profileManager.currentValues(),
            ),
            notifications = notifState,
            sandboxedPlay = playStateMachine.currentState(),
            themes = activeThemeController.currentState(),
        )
    }

    private fun bindAgentBroker(ctx: Context) {
        val intent = Intent(AlphaIpcContract.ACTION_AGENT_BROKER).apply {
            setPackage(AlphaIpcContract.CORE_PACKAGE)
        }
        val canResolve = runCatching {
            ctx.packageManager.resolveService(intent, 0) != null
        }.getOrDefault(false)
        if (!canResolve) return
        agentServiceBound = runCatching {
            ctx.bindService(intent, agentConnection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
    }

    private fun discoverAppFunctions(ctx: Context): List<DiscoveredAppFunction> {
        val discovered = runCatching {
            val bridge = AppFunctionsBridge(ctx)
            val outcome = bridge.discover("")
            if (outcome.ok && outcome.functions.isNotEmpty()) {
                outcome.functions.map { fn ->
                    DiscoveredAppFunction(
                        functionId = fn.functionId,
                        packageName = fn.packageName,
                        appLabel = fn.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() },
                        displayName = fn.displayName.ifBlank { fn.functionId },
                        description = fn.description.ifBlank { "Structured Android 17 AppFunction" },
                        parameters = fn.parameterNames,
                        enabled = fn.enabled,
                    )
                }
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())
        return discovered.ifEmpty { defaultDiscoveredAppFunctions() }
    }

    private fun syncRealPlayPackagesIfGmsCompatPresent(ctx: Context) {
        val pm = ctx.packageManager
        val gmsCompatInstalled = isPackageInstalled(pm, "app.grapheneos.gmscompat")
        if (!gmsCompatInstalled) {
            // Running on stock Android / non-GmsCompat emulator: keep interactive local sandbox mode.
            return
        }
        val gsf = inspectPackage(pm, SandboxedPlayStateMachine.PACKAGE_GSF)
        val gms = inspectPackage(pm, SandboxedPlayStateMachine.PACKAGE_GMS)
        val store = inspectPackage(pm, SandboxedPlayStateMachine.PACKAGE_VENDING)
        val packages = listOf(gsf, gms, store)
        val privGrants = packages.count { it.installed && it.privileged }
        val allInData = packages.all { !it.installed || SandboxedPlayStateMachine.isSandboxedPath(it.sourceDir) }
        val signersOk = packages.all { !it.installed || it.matchesGoogleSigner }
        playStateMachine.syncFromDevice(
            gsfInstalled = gsf.installed,
            gmsInstalled = gms.installed,
            storeInstalled = store.installed,
            privilegedGrantCount = privGrants,
            allInDataApp = allInData,
            signersVerified = signersOk,
        )
    }

    private data class LocalPkgFacts(
        val installed: Boolean,
        val sourceDir: String,
        val privileged: Boolean,
        val matchesGoogleSigner: Boolean,
    )

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean = try {
        pm.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun inspectPackage(pm: PackageManager, pkg: String): LocalPkgFacts {
        return try {
            val info: PackageInfo = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val appInfo = info.applicationInfo
            val flags = appInfo?.flags ?: 0
            val privileged = (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val sourceDir = appInfo?.sourceDir ?: ""
            val signers = info.signingInfo?.apkContentsSigners?.map { sig ->
                sha256Hex(sig.toByteArray())
            } ?: emptyList()
            val matches = signers.size == 1 &&
                signers.first().equals(SandboxedPlayStateMachine.OFFICIAL_GOOGLE_SIGNER_SHA256, ignoreCase = true)
            LocalPkgFacts(
                installed = true,
                sourceDir = sourceDir,
                privileged = privileged,
                matchesGoogleSigner = matches,
            )
        } catch (_: PackageManager.NameNotFoundException) {
            LocalPkgFacts(false, "", false, true)
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildControlTierLabel(appFunctionsReady: Boolean, bridgeV2: Boolean): String = when {
        appFunctionsReady && bridgeV2 -> "AppFunctions + Accessibility · Control Bridge v2 active"
        appFunctionsReady -> "AppFunctions + Accessibility · Control Bridge v2 standby"
        else -> "Accessibility Service · Tier 1"
    }

    private fun detectDeviceRamGb(ctx: Context?): Double {
        if (ctx == null) return 8.0
        return runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return 8.0
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            val gb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            ((gb * 10.0).roundToInt() / 10.0).coerceAtLeast(1.0)
        }.getOrDefault(8.0)
    }

    private fun defaultDiscoveredAppFunctions(): List<DiscoveredAppFunction> = listOf(
        DiscoveredAppFunction(
            functionId = "calendar.createEvent",
            packageName = "ai.alphacompute.calendar",
            appLabel = "Calendar",
            displayName = "Create calendar event",
            description = "Schedule an event directly via structured AppFunction schema.",
            parameters = listOf("title", "startTime", "durationMin"),
        ),
        DiscoveredAppFunction(
            functionId = "notes.appendChecklist",
            packageName = "ai.alphacompute.native.notes",
            appLabel = "Notes",
            displayName = "Add checklist item",
            description = "Append an item to a pinned note without UI tapping.",
            parameters = listOf("noteId", "itemText"),
        ),
        DiscoveredAppFunction(
            functionId = "messages.draftReply",
            packageName = "ai.alphacompute.native.messages",
            appLabel = "Messages",
            displayName = "Draft message reply",
            description = "Prepare an SMS/RCS draft for owner review before sending.",
            parameters = listOf("threadId", "body"),
        ),
        DiscoveredAppFunction(
            functionId = "media.togglePlayback",
            packageName = "com.android.music",
            appLabel = "Media",
            displayName = "Control media playback",
            description = "Play, pause, or skip active audio sessions.",
            parameters = listOf("command"),
        ),
    )

    private class InMemoryKeyValueStore : AlphaThemeOverlayController.KeyValueStore {
        private val map = mutableMapOf<String, String>()
        override fun getString(key: String, defaultValue: String): String = map[key] ?: defaultValue
        override fun putString(key: String, value: String) {
            map[key] = value
        }
    }
}
