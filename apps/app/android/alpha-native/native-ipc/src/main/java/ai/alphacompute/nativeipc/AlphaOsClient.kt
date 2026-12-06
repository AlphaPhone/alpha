package ai.alphacompute.nativeipc

import ai.alphacompute.control.AlphaControlBridgeClient
import ai.alphacompute.control.AppFunctionsBridge
import ai.alphacompute.control.AvfTerminalBridge
import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.control.VirtualDisplaySessionManager
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.playbridge.AlphaPlayBridge
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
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

/**
 * Pure Kotlin coroutine + [StateFlow] client for Alpha OS native settings and apps.
 *
 * Delegates directly to Phase 1's real Android bridges and live OS APIs:
 * - [IAlphaAgentBroker] (`AlphaIpcContract.ACTION_AGENT_BROKER`)
 * - [AlphaControlBridgeClient] v2 + [VirtualDisplaySessionManager] + [AppFunctionsBridge]
 * - [ReversibleProfileController.AndroidSettingStore] (via [ReversibleProfileManager])
 * - [AlphaPlayBridge] (`PackageManager` audit + `IAlphaPlayInstaller` Binder IPC)
 * - [ai.alphacompute.themebridge.AlphaThemeBridge] + `OverlayManager` (via [AlphaThemeOverlayController])
 * - `ActivityManager.MemoryInfo` live RAM + `PackageManager` installed launchable apps +
 *   `NotificationPrivacyFilter` + durable `SharedPreferences("alpha_os_settings_prefs")`
 */
class AlphaOsClient(
    private val context: Context? = null,
    prefsStore: SettingsPreferenceStore? = null,
    themeController: AlphaThemeOverlayController? = null,
    profileManager: ReversibleProfileManager? = null,
    private val playBridge: AlphaPlayBridge? = context?.let { AlphaPlayBridge(it.applicationContext) },
    private val avfBridge: AvfTerminalBridge? = context?.let { AvfTerminalBridge.forAndroid(it.applicationContext) },
    private val onEvictLocalLlm: (() -> Boolean)? = null,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val playStepDelayMs: Long = 450L,
    detectedRamGbOverride: Double? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val prefs: SettingsPreferenceStore = prefsStore
        ?: context?.let { AndroidSettingsPreferenceStore(it.applicationContext) }
        ?: InMemorySettingsPreferenceStore()

    private val activeProfileManager: ReversibleProfileManager = profileManager
        ?: context?.let { ReversibleProfileManager.createAndroid(it.applicationContext) }
        ?: ReversibleProfileManager()

    private val resolvedRamGb: Double = detectedRamGbOverride ?: detectDeviceRamGb(context)

    private val notificationEngine = NotificationPolicyEngine(
        deviceRamGb = resolvedRamGb,
        prefs = prefs,
    )

    private val playStateMachine = SandboxedPlayStateMachine(
        gmsCompatPresent = false,
        installerServiceReady = false,
    )

    private val activeThemeController: AlphaThemeOverlayController = themeController
        ?: if (context != null) {
            AlphaThemeOverlayController.createAndroid(context.applicationContext, prefs)
        } else {
            AlphaThemeOverlayController(
                backend = object : AlphaThemeOverlayController.OverlayBackend {
                    override fun isSupported(): Boolean = false
                    override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean = false
                },
                prefs = prefs,
            )
        }

    private val controlBridgeClient: AlphaControlBridgeClient? =
        context?.let { AlphaControlBridgeClient(it.applicationContext) }

    private val virtualDisplaySessionManager = VirtualDisplaySessionManager(
        VirtualDisplaySessionManager.fromClient(controlBridgeClient),
        VirtualDisplaySessionManager.SessionListener { snapshot ->
            _state.update { current ->
                current.copy(
                    phoneUse = current.phoneUse.copy(
                        virtualDisplaySessionState = formatSessionState(snapshot.state),
                    ),
                )
            }
        },
    )

    private var agentBroker: IAlphaAgentBroker? = null
    private var agentServiceBound: Boolean = false
    private var playJob: Job? = null
    private var avfLaunchJob: Job? = null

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

    /** Begin non-blocking Binder and live Android OS runtime probes. */
    fun start() {
        val ctx = context?.applicationContext ?: return
        bindAgentBroker(ctx)
        scope.launch(Dispatchers.IO) {
            val bridgeConnected = runCatching {
                controlBridgeClient?.connect(600L) ?: false
            }.getOrDefault(false)
            val vdSupported = bridgeConnected && (controlBridgeClient?.supportsVirtualDisplay() == true)
            val appFunctionsBridge = runCatching { AppFunctionsBridge(ctx) }.getOrNull()
            val appFunctionsLive = appFunctionsBridge?.isAvailable() ?: (Build.VERSION.SDK_INT >= AppFunctionsBridge.MIN_APP_FUNCTIONS_API)
            val appFunctions = discoverAppFunctions(appFunctionsBridge)

            // Real Phase 1 AlphaPlayBridge audit against live PackageManager.
            runCatching { playBridge?.audit() }?.getOrNull()?.let { audit ->
                playStateMachine.syncFromAlphaPlayAudit(audit)
            }

            // Real PackageManager installed user apps for per-app notification toggles.
            val installedApps = queryInstalledLauncherApps(ctx)
            if (installedApps.isNotEmpty()) {
                notificationEngine.updateInstalledApps(installedApps)
            }

            // Real ActivityManager RAM refresh.
            val liveRam = detectDeviceRamGb(ctx)
            notificationEngine.updateDeviceRamGb(liveRam)

            // Real AndroidSettingStore live reads + write-permission check.
            val liveSettings = activeProfileManager.currentValues()
            val hasWritePerms = ReversibleProfileManager.hasLiveOsWritePermissions(ctx)

            val refreshedThemes = activeThemeController.currentState()
            val refreshedAvf = probeAvfState()
            val tierLabel = buildControlTierLabel(
                appFunctionsReady = appFunctionsLive,
                bridgeV2 = vdSupported,
            )

            _state.update { current ->
                current.copy(
                    agent = current.agent.copy(
                        deviceRamGb = liveRam,
                        meetsLocalRamGuardrail = NotificationPolicyEngine.meetsLocalModelRamGuardrail(liveRam),
                    ),
                    phoneUse = current.phoneUse.copy(
                        appFunctionsAvailable = appFunctionsLive,
                        controlBridgeV2Connected = bridgeConnected,
                        virtualDisplaySupported = vdSupported,
                        virtualDisplaySessionState = formatSessionState(virtualDisplaySessionManager.currentSnapshot().state),
                        liveOsSettingsBacked = activeProfileManager.isLiveAndroidStore,
                        liveOsWritePermissionsGranted = hasWritePerms,
                        controlTierLabel = tierLabel,
                        discoveredFunctions = appFunctions,
                        currentSettingValues = liveSettings,
                    ),
                    notifications = notificationEngine.currentState(),
                    sandboxedPlay = playStateMachine.currentState(),
                    themes = refreshedThemes,
                    avfTerminal = refreshedAvf,
                )
            }
        }
    }

    /** Release Binder bindings and background jobs. */
    fun close() {
        playJob?.cancel()
        avfLaunchJob?.cancel()
        runCatching { virtualDisplaySessionManager.stopSession("client_closed") }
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
        prefs.putString(SettingsPreferenceStore.KEY_EXECUTION_MODE, mode.id)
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
        val preview = activeProfileManager.preview(profileId) ?: return
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    previewingProfile = preview,
                    currentSettingValues = activeProfileManager.currentValues(),
                ),
            )
        }
    }

    fun dismissProfilePreview() {
        activeProfileManager.dismissPreview()
        _state.update { current ->
            current.copy(phoneUse = current.phoneUse.copy(previewingProfile = null))
        }
    }

    fun applyProfile(profileId: String) {
        val active = activeProfileManager.apply(profileId) ?: return
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    currentSettingValues = activeProfileManager.currentValues(),
                    previewingProfile = null,
                    activeProfile = active,
                    lastRestoreSummary = null,
                ),
            )
        }
    }

    /**
     * Record an owner manual setting override mid-profile (e.g. changing Do Not Disturb manually)
     * so Restore proves Phase 1's [ReversibleProfileController] manual-edit preservation live.
     */
    fun applyManualProfileEdit(
        key: ReversibleProfileController.SettingKey = ReversibleProfileController.SettingKey.DO_NOT_DISTURB,
        value: String = "total_silence",
    ) {
        val updated = activeProfileManager.applyManualEdit(key, value)
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    currentSettingValues = activeProfileManager.currentValues(),
                    activeProfile = updated,
                ),
            )
        }
    }

    fun restoreActiveProfile() {
        val summary = activeProfileManager.restore() ?: return
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    currentSettingValues = activeProfileManager.currentValues(),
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
        val currentPlay = _state.value.sandboxedPlay
        if (currentPlay.isBusy || currentPlay.isFullyInstalled) return
        playJob?.cancel()

        // On real Alpha ROM with GmsCompat + AlphaPlayInstallerService: run real Binder IPC installSuite.
        if (playBridge != null && currentPlay.gmsCompatPresent && currentPlay.installerServiceReady && !currentPlay.usingStockRomPreview) {
            playJob = scope.launch(Dispatchers.IO) {
                val result = runCatching {
                    playBridge.installSuite(null) { phase, _, failureCode ->
                        val next = playStateMachine.onBridgePhase(
                            phase = phase,
                            failureMessage = failureCode.takeIf { it.isNotBlank() },
                        )
                        _state.update { current -> current.copy(sandboxedPlay = next) }
                    }
                }.getOrNull()
                val refreshedAudit = runCatching { playBridge.audit() }.getOrNull()
                if (refreshedAudit != null) {
                    val synced = playStateMachine.syncFromAlphaPlayAudit(refreshedAudit)
                    val failure = result?.optString("failureMessage", "")?.takeIf { it.isNotBlank() }
                    _state.update { current ->
                        current.copy(
                            sandboxedPlay = if (failure != null && !result.optBoolean("ok", false)) {
                                synced.copy(phase = PlayInstallPhase.FAILED, failureMessage = failure)
                            } else {
                                synced
                            },
                        )
                    }
                }
            }
            return
        }

        // Standalone stock Android / unit-test interactive sandbox progression.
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
        val currentPlay = _state.value.sandboxedPlay
        if (currentPlay.isBusy) return
        playJob?.cancel()

        if (playBridge != null && currentPlay.gmsCompatPresent && !currentPlay.usingStockRomPreview) {
            val removing = playStateMachine.beginUninstall()
            _state.update { it.copy(sandboxedPlay = removing) }
            playJob = scope.launch(Dispatchers.IO) {
                runCatching { playBridge.uninstallSuite() }
                val audit = runCatching { playBridge.audit() }.getOrNull()
                val next = if (audit != null) {
                    playStateMachine.syncFromAlphaPlayAudit(audit)
                } else {
                    playStateMachine.completeUninstall()
                }
                _state.update { current -> current.copy(sandboxedPlay = next) }
            }
            return
        }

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

    // ---- AVF Linux Terminal ----

    fun refreshAvfTerminal() {
        scope.launch(ioDispatcher) {
            val refreshed = probeAvfState()
            _state.update { it.copy(avfTerminal = refreshed) }
        }
    }

    fun launchLinuxTerminal() {
        val bridge = avfBridge ?: return
        if (avfLaunchJob?.isActive == true) return
        avfLaunchJob = scope.launch(ioDispatcher) {
            val outcome = bridge.prepareAndLaunch {
                requestCoreLocalLlmEviction()
            }
            val message = when {
                outcome.launched() && outcome.evictedLocalLlm() ->
                    "Released local Gemma weights and launched Linux Terminal"
                outcome.launched() && outcome.status().requiresLocalLlmEviction() ->
                    "Launched Linux Terminal (could not confirm local Gemma eviction)"
                outcome.launched() ->
                    "Launched Linux Terminal"
                outcome.openedDeveloperOptions() ->
                    "Opened Developer Options to enable Linux Terminal"
                else ->
                    outcome.error() ?: "Linux Terminal unavailable"
            }
            _state.update {
                it.copy(
                    avfTerminal = mapAvfStatus(
                        status = outcome.status(),
                        lastEvicted = outcome.evictedLocalLlm(),
                        lastMessage = message,
                    ),
                )
            }
        }
    }

    private fun requestCoreLocalLlmEviction(): Boolean {
        val overrideHook = onEvictLocalLlm
        if (overrideHook != null) {
            return runCatching { overrideHook.invoke() }.getOrDefault(false)
        }
        val broker = agentBroker ?: return false
        return runCatching {
            val raw = broker.lifecycleCommand("evictLocalLlm")
            if (raw.isNullOrBlank()) return@runCatching false
            val parsed = JSONObject(raw)
            parsed.optBoolean("ok", false) && parsed.optBoolean("evicted", false)
        }.getOrDefault(false)
    }

    private fun probeAvfState(): AvfTerminalState {
        val bridge = avfBridge ?: return AvfTerminalState()
        return runCatching { mapAvfStatus(bridge.probe(), lastEvicted = false, lastMessage = null) }
            .getOrDefault(AvfTerminalState())
    }

    private fun mapAvfStatus(
        status: AvfTerminalBridge.Status,
        lastEvicted: Boolean,
        lastMessage: String?,
    ): AvfTerminalState = AvfTerminalState(
        availability = status.availability().wireValue(),
        statusLabel = status.statusLabel(),
        summaryLine = status.summaryLine(),
        protectedVmSupported = status.protectedVmSupported(),
        nonProtectedVmSupported = status.nonProtectedVmSupported(),
        terminalInstalled = status.terminalInstalled(),
        terminalEnabled = status.terminalEnabled(),
        requiresLocalLlmEviction = status.requiresLocalLlmEviction(),
        lastEvictedBeforeLaunch = lastEvicted,
        lastLaunchMessage = lastMessage,
    )

    // ---- Internal helpers ----

    private fun buildInitialState(): AlphaOsUiState {
        val meetsGuardrail = NotificationPolicyEngine.meetsLocalModelRamGuardrail(resolvedRamGb)
        val savedExecutionMode = PhoneUseExecutionMode.fromId(
            prefs.getString(SettingsPreferenceStore.KEY_EXECUTION_MODE, PhoneUseExecutionMode.VIRTUAL_DISPLAY.id),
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
                virtualDisplaySupported = false,
                virtualDisplaySessionState = formatSessionState(virtualDisplaySessionManager.currentSnapshot().state),
                liveOsSettingsBacked = activeProfileManager.isLiveAndroidStore,
                liveOsWritePermissionsGranted = ReversibleProfileManager.hasLiveOsWritePermissions(context),
                controlTierLabel = buildControlTierLabel(
                    appFunctionsReady = true,
                    bridgeV2 = false,
                ),
                executionMode = savedExecutionMode,
                discoveredFunctions = defaultDiscoveredAppFunctions(),
                takeoverGuards = PhoneUseState.defaultTakeoverGuards(),
                currentSettingValues = activeProfileManager.currentValues(),
            ),
            notifications = notificationEngine.currentState(),
            sandboxedPlay = playStateMachine.currentState(),
            themes = activeThemeController.currentState(),
            avfTerminal = probeAvfState(),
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

    private fun discoverAppFunctions(bridge: AppFunctionsBridge?): List<DiscoveredAppFunction> {
        val discovered = runCatching {
            val outcome = bridge?.discover("")
            if (outcome != null && outcome.ok && outcome.functions.isNotEmpty()) {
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

    private fun queryInstalledLauncherApps(ctx: Context): List<InstalledAppDescriptor> {
        return runCatching {
            val pm = ctx.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            val ownPkg = ctx.packageName
            resolved.mapNotNull { info ->
                val activityInfo = info.activityInfo ?: return@mapNotNull null
                val pkg = activityInfo.packageName ?: return@mapNotNull null
                if (pkg == ownPkg) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                val isSystem = ((activityInfo.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
                val category = if (isSystem) "System app" else "User app"
                InstalledAppDescriptor(
                    packageName = pkg,
                    appName = label,
                    categoryLabel = category,
                )
            }
                .distinctBy { it.packageName }
                .take(24)
        }.getOrDefault(emptyList())
    }

    private fun formatSessionState(sessionState: VirtualDisplaySessionManager.SessionState): String =
        when (sessionState) {
            VirtualDisplaySessionManager.SessionState.IDLE -> "Idle"
            VirtualDisplaySessionManager.SessionState.RUNNING -> "Running"
            VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER -> "Paused for takeover"
            VirtualDisplaySessionManager.SessionState.STOPPED -> "Stopped"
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
            NotificationPolicyEngine.bytesToRamGb(info.totalMem)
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
}
