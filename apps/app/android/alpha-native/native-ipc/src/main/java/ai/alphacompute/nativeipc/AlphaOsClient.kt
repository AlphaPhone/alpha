package ai.alphacompute.nativeipc

import ai.alphacompute.control.AlphaControlBridgeClient
import ai.alphacompute.control.AppFunctionsBridge
import ai.alphacompute.control.AvfTerminalBridge
import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.control.VirtualDisplaySessionManager
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaEventCallback
import ai.alphacompute.ipc.IAlphaPlatformBroker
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private val playDownloader: SandboxedPlayDownloader? = context?.let { SandboxedPlayDownloader.forAndroid(it.applicationContext) },
    private val avfBridge: AvfTerminalBridge? = context?.let { AvfTerminalBridge.forAndroid(it.applicationContext) },
    private val onEvictLocalLlm: (() -> Boolean)? = null,
    private val onLifecycleCommand: ((String) -> String?)? = null,
    private val onPlatformPluginCall: ((String, String, String) -> String?)? = null,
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

    @Volatile
    private var agentBroker: IAlphaAgentBroker? = null
    private var agentServiceBound: Boolean = false
    @Volatile
    private var platformBroker: IAlphaPlatformBroker? = null
    @Volatile
    private var platformServiceBound: Boolean = false
    private var playJob: Job? = null
    private var avfLaunchJob: Job? = null
    private var linuxBridgeJob: Job? = null
    @Volatile
    private var localAiJob: Job? = null
    @Volatile
    private var platformBindTimeoutJob: Job? = null
    @Volatile
    private var activeLinuxBridgeToken: String? = null

    private val platformEventCallback = object : IAlphaEventCallback.Stub() {
        override fun onEvent(subId: String?, index: Long, eventJson: String?) {
            if (subId == "downloadProgress" && !eventJson.isNullOrBlank()) {
                applyLocalAiDownloadProgressJson(eventJson)
            }
        }

        override fun onEnd(subId: String?, kind: String?, failCode: String?) {
        }
    }

    private val platformConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            platformBindTimeoutJob?.cancel()
            platformBindTimeoutJob = null
            val proxy = IAlphaPlatformBroker.Stub.asInterface(service)
            platformBroker = proxy
            if (proxy != null) {
                runCatching { proxy.registerSignInObserver(platformEventCallback) }
            }
            _state.update { current ->
                current.copy(
                    localAi = current.localAi.copy(
                        brokerConnected = proxy != null,
                        errorMessage = if (proxy != null) null else current.localAi.errorMessage,
                    ),
                )
            }
            if (proxy != null) {
                refreshLocalAiStatus()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            platformBindTimeoutJob?.cancel()
            platformBindTimeoutJob = null
            platformBroker = null
            applyLocalAiDisconnected("Alpha Core platform service disconnected.")
        }

        override fun onBindingDied(name: ComponentName?) {
            platformBindTimeoutJob?.cancel()
            platformBindTimeoutJob = null
            unbindPlatformBroker()
            applyLocalAiDisconnected("Alpha Core platform connection ended. Tap Retry connection.")
        }

        override fun onNullBinding(name: ComponentName?) {
            platformBindTimeoutJob?.cancel()
            platformBindTimeoutJob = null
            unbindPlatformBroker()
            applyLocalAiDisconnected("Alpha Core declined platform broker binding.")
        }
    }

    private sealed class BrokerCallOutcome {
        data class Ok(val rawJson: String) : BrokerCallOutcome()
        data object Disconnected : BrokerCallOutcome()
        data class Failed(val message: String) : BrokerCallOutcome()
    }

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
                    linuxBridge = current.linuxBridge.copy(
                        brokerConnected = proxy != null,
                        errorMessage = if (proxy != null) null else current.linuxBridge.errorMessage,
                    ),
                )
            }
            if (proxy != null) {
                refreshLinuxBridgeStatus()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            applyAgentDisconnected("Resident agent service disconnected.")
        }

        override fun onBindingDied(name: ComponentName?) {
            unbindAgentBroker()
            applyAgentDisconnected("Resident agent service binding ended.")
        }

        override fun onNullBinding(name: ComponentName?) {
            unbindAgentBroker()
            applyAgentDisconnected("Alpha Core declined resident agent binding.")
        }
    }

    private fun applyAgentDisconnected(message: String) {
        agentBroker = null
        activeLinuxBridgeToken = null
        _state.update { current ->
            current.copy(
                agent = current.agent.copy(
                    connectedViaBinder = false,
                    runtimeStatusLabel = "Local standby",
                ),
                linuxBridge = current.linuxBridge.copy(
                    brokerConnected = false,
                    running = false,
                    port = 0,
                    baseUrl = null,
                    hasSessionToken = false,
                    busy = false,
                    errorMessage = message,
                ),
            )
        }
    }

    private fun unbindAgentBroker() {
        agentBroker = null
        val ctx = context?.applicationContext
        if (ctx != null && agentServiceBound) {
            runCatching { ctx.unbindService(agentConnection) }
        }
        agentServiceBound = false
    }

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<AlphaOsUiState> = _state.asStateFlow()

    /** Begin non-blocking Binder and live Android OS runtime probes. */
    fun start() {
        val ctx = context?.applicationContext ?: return
        bindAgentBroker(ctx)
        if (!bindPlatformBroker(ctx)) {
            applyLocalAiDisconnected("Alpha Core is not connected. Start Alpha Core to manage local AI models.")
        } else {
            _state.update { current ->
                current.copy(localAi = current.localAi.copy(busy = true, errorMessage = null))
            }
            schedulePlatformBindTimeout()
        }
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
        linuxBridgeJob?.cancel()
        localAiJob?.cancel()
        platformBindTimeoutJob?.cancel()
        platformBindTimeoutJob = null
        activeLinuxBridgeToken = null
        runCatching { virtualDisplaySessionManager.stopSession("client_closed") }
        unbindPlatformBroker()
        unbindAgentBroker()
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

    fun previewProfile(profileId: String, onlyWhenClosed: Boolean): ProfilePreviewState? {
        if (onlyWhenClosed && _state.value.phoneUse.previewingProfile != null) return null
        val preview = activeProfileManager.preview(profileId) ?: return null
        _state.update { current ->
            current.copy(
                phoneUse = current.phoneUse.copy(
                    previewingProfile = preview,
                    currentSettingValues = activeProfileManager.currentValues(),
                ),
            )
        }
        return preview
    }

    fun dismissProfilePreview(visit: Long): Boolean {
        if (_state.value.phoneUse.previewingProfile?.visit != visit || !activeProfileManager.dismissPreview(visit)) return false
        _state.update { current ->
            current.copy(phoneUse = current.phoneUse.copy(previewingProfile = null))
        }
        return true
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

    fun setSmartBundlesEnabled(enabled: Boolean): Boolean {
        val next = notificationEngine.setSmartBundlesEnabled(enabled)
        _state.update { it.copy(notifications = next) }
        return next.smartBundlesEnabled == enabled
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

        // On real Alpha ROM with GmsCompat + AlphaPlayInstallerService: fetch, verify, stage, and install.
        if (playBridge != null && currentPlay.gmsCompatPresent && currentPlay.installerServiceReady && !currentPlay.usingStockRomPreview) {
            playJob = scope.launch(ioDispatcher) {
                var stagedRelease: SandboxedPlayDownloader.StagedPlayRelease? = null
                try {
                    val manifestJson = if (playDownloader != null) {
                        stagedRelease = playDownloader.fetchAndStage { progress ->
                            val next = playStateMachine.onDownloadProgress(progress)
                            _state.update { current -> current.copy(sandboxedPlay = next) }
                        }
                        stagedRelease.manifestJson
                    } else {
                        null
                    }
                    val result = runCatching {
                        playBridge.installSuite(manifestJson) { phase, _, failureCode ->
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
                                    synced.copy(
                                        phase = PlayInstallPhase.FAILED,
                                        progressDetail = null,
                                        downloadProgressFraction = null,
                                        failureMessage = failure,
                                    )
                                } else {
                                    synced
                                },
                            )
                        }
                    }
                } catch (downloadError: SandboxedPlayDownloader.DownloadFailureException) {
                    val failed = playStateMachine.onBridgePhase(
                        phase = "failed",
                        failureMessage = downloadError.message ?: downloadError.failureCode,
                    )
                    _state.update { current -> current.copy(sandboxedPlay = failed) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (unexpected: Exception) {
                    val failed = playStateMachine.onBridgePhase(
                        phase = "failed",
                        failureMessage = unexpected.message ?: "Sandboxed Play download failed",
                    )
                    _state.update { current -> current.copy(sandboxedPlay = failed) }
                } finally {
                    stagedRelease?.cleanup()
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

    fun refreshSandboxedPlay(): Deferred<SandboxedPlayState?> = scope.async(ioDispatcher) {
        val audit = runCatching { playBridge?.audit() }.getOrNull() ?: return@async null
        val synced = playStateMachine.syncFromAlphaPlayAudit(audit)
        _state.update { it.copy(sandboxedPlay = synced) }
        synced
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

    fun selectThemeMode(mode: AlphaThemeMode, localOnly: Boolean = false): Boolean {
        val updated = activeThemeController.selectTheme(mode, localOnly)
        _state.update { it.copy(themes = updated) }
        return updated.activeThemeMode == mode && (!localOnly || !updated.osOverlaysSupported)
    }

    fun selectNavPolicyMode(mode: NavPolicyMode) {
        val updated = activeThemeController.selectNavMode(mode)
        _state.update { it.copy(themes = updated) }
    }

    fun refreshAvfTerminal(): Deferred<AvfTerminalState?> = scope.async(ioDispatcher) {
        val refreshed = readAvfState()
        _state.update { it.copy(avfTerminal = refreshed ?: AvfTerminalState()) }
        refreshed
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
                    "Released local model weights and launched Linux Terminal"
                outcome.launched() && outcome.status().requiresLocalLlmEviction() ->
                    "Launched Linux Terminal (could not confirm local model eviction)"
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

    // ---- Opt-in AVF Linux CLI Loopback Bridge ----

    fun refreshLinuxBridgeStatus(): Deferred<LinuxCliBridgeState?>? {
        if (linuxBridgeJob?.isActive == true) return null
        val refresh = scope.async(ioDispatcher) {
            refreshLinuxBridgeStatusSync()
        }
        linuxBridgeJob = refresh
        return refresh
    }

    fun startLinuxBridge() {
        if (linuxBridgeJob?.isActive == true) return
        _state.update { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    busy = true,
                    errorMessage = null,
                ),
            )
        }
        linuxBridgeJob = scope.launch(ioDispatcher) {
            when (val outcome = invokeBrokerLifecycle(CMD_LINUX_BRIDGE_START)) {
                is BrokerCallOutcome.Disconnected -> applyLinuxBridgeDisconnected()
                is BrokerCallOutcome.Failed -> applyLinuxBridgeError(outcome.message)
                is BrokerCallOutcome.Ok -> applyLinuxBridgeSessionReply(
                    rawJson = outcome.rawJson,
                    rotated = false,
                )
            }
        }
    }

    fun stopLinuxBridge() {
        if (linuxBridgeJob?.isActive == true) return
        activeLinuxBridgeToken = null
        _state.update { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    busy = true,
                    hasSessionToken = false,
                    errorMessage = null,
                ),
            )
        }
        linuxBridgeJob = scope.launch(ioDispatcher) {
            when (val outcome = invokeBrokerLifecycle(CMD_LINUX_BRIDGE_STOP)) {
                is BrokerCallOutcome.Disconnected -> applyLinuxBridgeDisconnected()
                is BrokerCallOutcome.Failed -> applyLinuxBridgeError(outcome.message)
                is BrokerCallOutcome.Ok -> applyLinuxBridgeStatusReply(
                    rawJson = outcome.rawJson,
                    overrideMessage = "Loopback bridge stopped.",
                )
            }
        }
    }

    fun rotateLinuxBridgeToken() {
        if (linuxBridgeJob?.isActive == true) return
        _state.update { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    busy = true,
                    errorMessage = null,
                ),
            )
        }
        linuxBridgeJob = scope.launch(ioDispatcher) {
            when (val outcome = invokeBrokerLifecycle(CMD_LINUX_BRIDGE_ROTATE_TOKEN)) {
                is BrokerCallOutcome.Disconnected -> applyLinuxBridgeDisconnected()
                is BrokerCallOutcome.Failed -> applyLinuxBridgeError(outcome.message)
                is BrokerCallOutcome.Ok -> applyLinuxBridgeSessionReply(
                    rawJson = outcome.rawJson,
                    rotated = true,
                )
            }
        }
    }

    suspend fun prepareLinuxBridgeSetupCommand(): LinuxCliSetupResult = withContext(ioDispatcher) {
        val current = _state.value.linuxBridge
        if (!current.running || current.baseUrl.isNullOrBlank()) {
            return@withContext LinuxCliSetupResult(
                ok = false,
                errorMessage = "Start the Linux CLI bridge first.",
            )
        }
        val token = activeLinuxBridgeToken
        if (token.isNullOrBlank()) {
            return@withContext LinuxCliSetupResult(
                ok = false,
                errorMessage = "Tap Rotate token to issue a fresh session credential for Debian setup.",
            )
        }
        when (val outcome = invokeBrokerLifecycle(CMD_LINUX_BRIDGE_CLI_SCRIPT)) {
            is BrokerCallOutcome.Disconnected -> LinuxCliSetupResult(
                ok = false,
                errorMessage = "Resident agent service is disconnected.",
            )
            is BrokerCallOutcome.Failed -> LinuxCliSetupResult(
                ok = false,
                errorMessage = outcome.message,
            )
            is BrokerCallOutcome.Ok -> {
                val parsed = runCatching { JSONObject(outcome.rawJson) }.getOrNull()
                    ?: return@withContext LinuxCliSetupResult(
                        ok = false,
                        errorMessage = "Unable to read bundled alpha CLI script.",
                    )
                if (!parsed.optBoolean("ok", false)) {
                    val err = parsed.optString("error", "").ifBlank { "Bundled alpha CLI script is unavailable." }
                    return@withContext LinuxCliSetupResult(ok = false, errorMessage = err)
                }
                val script = parsed.optString("script", "")
                LinuxBridgeSetupCommand.build(
                    baseUrl = current.baseUrl,
                    bearerToken = token,
                    cliScript = script,
                )
            }
        }
    }

    private fun refreshLinuxBridgeStatusSync(): LinuxCliBridgeState? {
        val broker = agentBroker
        val outcome = invokeBrokerLifecycle(CMD_LINUX_BRIDGE_STATUS)
        if (onLifecycleCommand == null && broker !== agentBroker) return null
        return when (outcome) {
            is BrokerCallOutcome.Disconnected -> {
                applyLinuxBridgeDisconnected()
                null
            }
            is BrokerCallOutcome.Failed -> {
                applyLinuxBridgeError(outcome.message)
                null
            }
            is BrokerCallOutcome.Ok -> applyLinuxBridgeStatusReply(
                rawJson = outcome.rawJson,
                overrideMessage = null,
            )
        }
    }

    private fun applyLinuxBridgeDisconnected() {
        activeLinuxBridgeToken = null
        _state.update { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    brokerConnected = false,
                    running = false,
                    port = 0,
                    baseUrl = null,
                    hasSessionToken = false,
                    busy = false,
                    errorMessage = "Resident agent service is disconnected.",
                ),
            )
        }
    }

    private fun applyLinuxBridgeError(message: String) {
        _state.update { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    busy = false,
                    errorMessage = message,
                ),
            )
        }
    }

    private fun applyLinuxBridgeStatusReply(rawJson: String, overrideMessage: String?): LinuxCliBridgeState? {
        val parsed = runCatching { JSONObject(rawJson) }.getOrNull()
        if (parsed == null) {
            applyLinuxBridgeError("Invalid bridge status reply.")
            return null
        }
        if (!parsed.optBoolean("ok", false)) {
            val err = parsed.optString("error", "").ifBlank { "Linux CLI bridge unavailable." }
            applyLinuxBridgeError(err)
            return null
        }
        val running = parsed.optBoolean("running", false)
        val port = if (running) parsed.optInt("port", 0) else 0
        val rawUrl = if (running && !parsed.isNull("baseUrl")) parsed.optString("baseUrl", "").trim() else null
        val validUrl = rawUrl?.takeIf { LinuxBridgeSetupCommand.isValidLoopbackUrl(it) }
        val cliAsset = parsed.optString("cliAsset", "alpha-cli.sh").ifBlank { "alpha-cli.sh" }
        val cliAvailable = parsed.optBoolean("cliAvailable", false)
        if (running && validUrl == null) {
            activeLinuxBridgeToken = null
            _state.update { current ->
                current.copy(
                    linuxBridge = current.linuxBridge.copy(
                        brokerConnected = true,
                        running = false,
                        port = 0,
                        baseUrl = null,
                        cliAsset = cliAsset,
                        cliAvailable = cliAvailable,
                        hasSessionToken = false,
                        busy = false,
                        errorMessage = "Rejected non-loopback bridge endpoint.",
                    ),
                )
            }
            return null
        }
        if (!running) {
            activeLinuxBridgeToken = null
        }
        val hasToken = running && validUrl != null && !activeLinuxBridgeToken.isNullOrBlank()
        return _state.updateAndGet { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    brokerConnected = true,
                    running = running && validUrl != null,
                    port = if (validUrl != null) port else 0,
                    baseUrl = validUrl,
                    cliAsset = cliAsset,
                    cliAvailable = cliAvailable,
                    hasSessionToken = hasToken,
                    busy = false,
                    statusMessage = overrideMessage ?: current.linuxBridge.statusMessage,
                    errorMessage = null,
                ),
            )
        }.linuxBridge
    }

    private fun applyLinuxBridgeSessionReply(rawJson: String, rotated: Boolean) {
        val parsed = runCatching { JSONObject(rawJson) }.getOrNull()
        if (parsed == null) {
            applyLinuxBridgeError("Invalid bridge session reply.")
            return
        }
        if (!parsed.optBoolean("ok", false)) {
            val code = parsed.optString("code", "")
            val err = parsed.optString("error", "").ifBlank {
                if (code == "NOT_RUNNING") "Start the loopback bridge before rotating the token."
                else "Unable to update Linux CLI bridge."
            }
            if (code == "NOT_RUNNING") {
                activeLinuxBridgeToken = null
                _state.update { current ->
                    current.copy(
                        linuxBridge = current.linuxBridge.copy(
                            brokerConnected = true,
                            running = false,
                            port = 0,
                            baseUrl = null,
                            hasSessionToken = false,
                            busy = false,
                            errorMessage = err,
                        ),
                    )
                }
            } else {
                applyLinuxBridgeError(err)
            }
            return
        }
        val running = parsed.optBoolean("running", false)
        val port = parsed.optInt("port", 0)
        val baseUrl = if (!parsed.isNull("baseUrl")) parsed.optString("baseUrl", "").trim() else null
        val token = if (!parsed.isNull("bearerToken")) parsed.optString("bearerToken", "").trim() else null
        if (!running || port !in 1..65535 || !LinuxBridgeSetupCommand.isValidLoopbackUrl(baseUrl) ||
            !LinuxBridgeSetupCommand.isValidBearerToken(token)
        ) {
            activeLinuxBridgeToken = null
            applyLinuxBridgeError("Received malformed loopback bridge session.")
            return
        }
        activeLinuxBridgeToken = token
        val statusMsg = if (rotated) {
            "Session token rotated. Copy the updated Debian setup command."
        } else {
            "Loopback bridge running on $baseUrl."
        }
        _state.update { current ->
            current.copy(
                linuxBridge = current.linuxBridge.copy(
                    brokerConnected = true,
                    running = true,
                    port = port,
                    baseUrl = baseUrl,
                    cliAvailable = current.linuxBridge.cliAvailable,
                    hasSessionToken = true,
                    busy = false,
                    statusMessage = statusMsg,
                    errorMessage = null,
                ),
            )
        }
    }

    private fun invokeBrokerLifecycle(command: String): BrokerCallOutcome {
        val hook = onLifecycleCommand
        if (hook != null) {
            return try {
                val raw = hook.invoke(command)
                if (raw.isNullOrBlank()) {
                    BrokerCallOutcome.Disconnected
                } else {
                    BrokerCallOutcome.Ok(raw)
                }
            } catch (denied: SecurityException) {
                BrokerCallOutcome.Failed("Alpha Core denied Linux bridge access.")
            } catch (failed: RuntimeException) {
                BrokerCallOutcome.Failed("Resident agent service unavailable.")
            }
        }
        val broker = agentBroker ?: return BrokerCallOutcome.Disconnected
        return try {
            val raw = broker.lifecycleCommand(command)
            if (raw.isNullOrBlank()) {
                BrokerCallOutcome.Failed("Empty reply from Alpha Core.")
            } else {
                BrokerCallOutcome.Ok(raw)
            }
        } catch (denied: SecurityException) {
            BrokerCallOutcome.Failed("Alpha Core denied Linux bridge access.")
        } catch (failed: Exception) {
            BrokerCallOutcome.Failed("Resident agent service unavailable.")
        }
    }

    private fun requestCoreLocalLlmEviction(): Boolean {
        val overrideHook = onEvictLocalLlm
        if (overrideHook != null) {
            return runCatching { overrideHook.invoke() }.getOrDefault(false)
        }
        return when (val outcome = invokeBrokerLifecycle("evictLocalLlm")) {
            is BrokerCallOutcome.Ok -> runCatching {
                val parsed = JSONObject(outcome.rawJson)
                parsed.optBoolean("ok", false) && parsed.optBoolean("evicted", false)
            }.getOrDefault(false)
            else -> false
        }
    }

    // ---- On-Device Local AI (AlphaCore AlphaPlatformBroker) ----

    fun refreshLocalAiStatus(): Deferred<LocalAiState?>? {
        if (localAiJob?.isActive == true) return null
        val ctx = context?.applicationContext
        if (platformBroker == null && onPlatformPluginCall == null && ctx != null) {
            if (!bindPlatformBroker(ctx)) {
                applyLocalAiDisconnected("Alpha Core is not connected. Start Alpha Core to manage local AI models.")
            } else {
                _state.update { current ->
                    current.copy(
                        localAi = current.localAi.copy(
                            busy = true,
                            busyModelId = null,
                            errorMessage = null,
                        ),
                    )
                }
                schedulePlatformBindTimeout()
            }
            return null
        }
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = null,
                    errorMessage = null,
                ),
            )
        }
        val refresh = scope.async(ioDispatcher) {
            refreshLocalAiStatusSync(statusMessage = null)
        }
        localAiJob = refresh
        return refresh
    }

    fun setLocalAiMode(mode: LocalAiMode, modelId: String? = null) {
        if (localAiJob?.isActive == true) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = modelId,
                    meteredPrompt = null,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            val args = JSONObject().put("mode", mode.id)
            if (!modelId.isNullOrBlank()) {
                args.put("modelId", modelId)
            }
            when (val outcome = invokeLocalLlmPlugin("setMode", args)) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                    is LocalAiJsonParser.PluginEnvelope.Ok ->
                        refreshLocalAiStatusSync(statusMessage = "AI mode set to ${mode.title}.")
                }
            }
        }
    }

    fun downloadLocalAiModel(modelId: String, allowMetered: Boolean = false) {
        if (localAiJob?.isActive == true) return
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = trimmed,
                    meteredPrompt = null,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            val args = JSONObject()
                .put("modelId", trimmed)
                .put("allowMetered", allowMetered)
            when (val outcome = invokeLocalLlmPlugin("download", args)) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> {
                        if (env.code == LocalAiJsonParser.ERROR_METERED_NETWORK) {
                            val prompt = LocalAiMeteredPrompt(trimmed)
                            _state.update { current ->
                                current.copy(
                                    localAi = current.localAi.copy(
                                        busy = false,
                                        busyModelId = null,
                                        metered = true,
                                        meteredPrompt = prompt,
                                        errorMessage = env.message,
                                    ),
                                )
                            }
                        } else {
                            applyLocalAiError(env.message)
                        }
                    }
                    is LocalAiJsonParser.PluginEnvelope.Ok ->
                        refreshLocalAiStatusSync(statusMessage = "Download started for $trimmed.")
                }
            }
        }
    }

    fun dismissMeteredDownloadPrompt(prompt: LocalAiMeteredPrompt): Boolean {
        fun LocalAiState.canDismiss() = meteredPrompt === prompt && !busy
        return _state.getAndUpdate { current ->
            if (current.localAi.canDismiss()) {
                current.copy(localAi = current.localAi.copy(meteredPrompt = null, errorMessage = null))
            } else current
        }.localAi.canDismiss()
    }

    fun cancelLocalAiDownload(modelId: String) {
        if (localAiJob?.isActive == true) return
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = trimmed,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            val args = JSONObject().put("modelId", trimmed)
            when (val outcome = invokeLocalLlmPlugin("cancelDownload", args)) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                    is LocalAiJsonParser.PluginEnvelope.Ok ->
                        refreshLocalAiStatusSync(statusMessage = "Download paused. Partial file kept for resume.")
                }
            }
        }
    }

    fun activateLocalAiModel(modelId: String) {
        if (localAiJob?.isActive == true) return
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = trimmed,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            val args = JSONObject().put("modelId", trimmed)
            when (val outcome = invokeLocalLlmPlugin("activate", args)) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                    is LocalAiJsonParser.PluginEnvelope.Ok -> {
                        val modeArgs = JSONObject()
                            .put("mode", LocalAiMode.LOCAL.id)
                            .put("modelId", trimmed)
                        when (val modeOutcome = invokeLocalLlmPlugin("setMode", modeArgs)) {
                            is BrokerCallOutcome.Disconnected ->
                                applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                            is BrokerCallOutcome.Failed -> applyLocalAiError(modeOutcome.message)
                            is BrokerCallOutcome.Ok -> when (val modeEnv = LocalAiJsonParser.parseEnvelope(modeOutcome.rawJson)) {
                                is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(modeEnv.message)
                                is LocalAiJsonParser.PluginEnvelope.Ok ->
                                    refreshLocalAiStatusSync(statusMessage = "Verified and activated $trimmed.")
                            }
                        }
                    }
                }
            }
        }
    }

    fun deleteLocalAiModel(modelId: String) {
        if (localAiJob?.isActive == true) return
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = trimmed,
                    meteredPrompt = null,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            val args = JSONObject().put("modelId", trimmed)
            when (val outcome = invokeLocalLlmPlugin("delete", args)) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                    is LocalAiJsonParser.PluginEnvelope.Ok ->
                        refreshLocalAiStatusSync(statusMessage = "Deleted local model files for $trimmed.")
                }
            }
        }
    }

    fun unloadLocalAiModels() {
        if (localAiJob?.isActive == true) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = null,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            when (val outcome = invokeLocalLlmPlugin("unload", JSONObject())) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                    is LocalAiJsonParser.PluginEnvelope.Ok ->
                        refreshLocalAiStatusSync(statusMessage = "Released resident local model weights from RAM.")
                }
            }
        }
    }

    fun adoptPreStagedLocalAiModels() {
        if (localAiJob?.isActive == true) return
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = true,
                    busyModelId = null,
                    errorMessage = null,
                ),
            )
        }
        localAiJob = scope.launch(ioDispatcher) {
            when (val outcome = invokeLocalLlmPlugin("adoptPreStaged", JSONObject())) {
                is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
                is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
                is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                    is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                    is LocalAiJsonParser.PluginEnvelope.Ok -> {
                        val adoptedCount = env.result.optInt("adoptedCount", 0)
                        val msg = if (adoptedCount > 0) {
                            "Detected $adoptedCount pre-staged local model(s)."
                        } else {
                            "No additional pre-staged models found."
                        }
                        val parsed = LocalAiJsonParser.parseStatusPayload(
                            payload = env.result,
                            previous = _state.value.localAi,
                            statusMessage = msg,
                        )
                        if (parsed != null) {
                            applyParsedLocalAiState(parsed)
                        } else {
                            refreshLocalAiStatusSync(statusMessage = msg)
                        }
                    }
                }
            }
        }
    }

    fun applyLocalAiDownloadProgressJson(eventJson: String) {
        val event = LocalAiJsonParser.parseDownloadProgress(eventJson) ?: return
        _state.update { current ->
            current.copy(localAi = LocalAiJsonParser.applyDownloadProgress(current.localAi, event))
        }
        if (event.phase == "installed" || event.phase == "failed" || event.phase == "cancelled") {
            scope.launch {
                if (localAiJob?.isActive != true) {
                    localAiJob = scope.launch(ioDispatcher) {
                        refreshLocalAiStatusSync(statusMessage = _state.value.localAi.statusMessage)
                    }
                }
            }
        }
    }

    private fun refreshLocalAiStatusSync(statusMessage: String?): LocalAiState? {
        when (val outcome = invokeLocalLlmPlugin("status", JSONObject())) {
            is BrokerCallOutcome.Disconnected -> applyLocalAiDisconnected("Alpha Core platform service is disconnected.")
            is BrokerCallOutcome.Failed -> applyLocalAiError(outcome.message)
            is BrokerCallOutcome.Ok -> when (val env = LocalAiJsonParser.parseEnvelope(outcome.rawJson)) {
                is LocalAiJsonParser.PluginEnvelope.Failure -> applyLocalAiError(env.message)
                is LocalAiJsonParser.PluginEnvelope.Ok -> {
                    val parsed = LocalAiJsonParser.parseStatusPayload(
                        payload = env.result,
                        previous = _state.value.localAi,
                        statusMessage = statusMessage,
                    )
                    if (parsed == null) {
                        applyLocalAiError("Received invalid Local AI status from Alpha Core.")
                    } else {
                        applyParsedLocalAiState(parsed)
                        return parsed
                    }
                }
            }
        }
        return null
    }

    private fun applyParsedLocalAiState(next: LocalAiState) {
        _state.update { current ->
            val resolvedModelLabel = next.activeModel?.displayName ?: current.agent.modelLabel
            val resolvedRoutingLabel = next.mode?.title ?: current.agent.routingLabel
            current.copy(
                localAi = next,
                agent = current.agent.copy(
                    modelLabel = resolvedModelLabel,
                    routingLabel = resolvedRoutingLabel,
                ),
            )
        }
    }

    private fun applyLocalAiDisconnected(message: String) {
        _state.update { current ->
            current.copy(
                localAi = LocalAiState(
                    brokerConnected = false,
                    loaded = false,
                    busy = false,
                    errorMessage = message,
                ),
            )
        }
    }

    private fun applyLocalAiError(message: String) {
        _state.update { current ->
            current.copy(
                localAi = current.localAi.copy(
                    busy = false,
                    busyModelId = null,
                    errorMessage = message,
                ),
            )
        }
    }

    private fun invokeLocalLlmPlugin(method: String, args: JSONObject): BrokerCallOutcome {
        val argsJson = args.toString()
        val hook = onPlatformPluginCall
        if (hook != null) {
            return try {
                val raw = hook.invoke(PLUGIN_LOCAL_LLM, method, argsJson)
                if (raw.isNullOrBlank()) {
                    BrokerCallOutcome.Disconnected
                } else {
                    BrokerCallOutcome.Ok(raw)
                }
            } catch (denied: SecurityException) {
                BrokerCallOutcome.Failed("Alpha Core denied Local AI access.")
            } catch (failed: RuntimeException) {
                BrokerCallOutcome.Failed("Alpha Core platform service unavailable.")
            }
        }
        val broker = platformBroker ?: return BrokerCallOutcome.Disconnected
        return try {
            val raw = broker.corePluginCall(PLUGIN_LOCAL_LLM, method, argsJson)
            if (raw.isNullOrBlank()) {
                BrokerCallOutcome.Failed("Empty reply from Alpha Core.")
            } else {
                BrokerCallOutcome.Ok(raw)
            }
        } catch (denied: SecurityException) {
            BrokerCallOutcome.Failed("Alpha Core denied Local AI access.")
        } catch (failed: Exception) {
            BrokerCallOutcome.Failed("Alpha Core platform service unavailable.")
        }
    }

    private fun unbindPlatformBroker() {
        val currentBroker = platformBroker
        platformBroker = null
        if (currentBroker != null) {
            runCatching { currentBroker.unregisterSignInObserver(platformEventCallback) }
        }
        val ctx = context?.applicationContext
        if (ctx != null && platformServiceBound) {
            runCatching { ctx.unbindService(platformConnection) }
        }
        platformServiceBound = false
    }

    private fun schedulePlatformBindTimeout() {
        platformBindTimeoutJob?.cancel()
        platformBindTimeoutJob = scope.launch {
            delay(PLATFORM_BIND_TIMEOUT_MS)
            if (platformBroker == null) {
                unbindPlatformBroker()
                applyLocalAiDisconnected("Timed out connecting to Alpha Core. Tap Retry connection.")
            }
        }
    }

    private fun bindPlatformBroker(ctx: Context): Boolean {
        if (platformServiceBound && platformBroker != null) return true
        if (platformServiceBound && platformBroker == null) {
            unbindPlatformBroker()
        }
        if (!AlphaIpcContract.hasCoreSignature(ctx, AlphaIpcContract.CORE_PACKAGE)) return false
        val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER).apply {
            setPackage(AlphaIpcContract.CORE_PACKAGE)
        }
        val canResolve = runCatching {
            ctx.packageManager.resolveService(intent, 0) != null
        }.getOrDefault(false)
        if (!canResolve) return false
        platformServiceBound = runCatching {
            ctx.bindService(intent, platformConnection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        return platformServiceBound
    }

    companion object {
        const val PLUGIN_LOCAL_LLM = "AlphaLocalLlm"
        private const val PLATFORM_BIND_TIMEOUT_MS = 4_000L
        const val CMD_LINUX_BRIDGE_STATUS = "linuxBridgeStatus"
        const val CMD_LINUX_BRIDGE_START = "linuxBridgeStart"
        const val CMD_LINUX_BRIDGE_STOP = "linuxBridgeStop"
        const val CMD_LINUX_BRIDGE_ROTATE_TOKEN = "linuxBridgeRotateToken"
        const val CMD_LINUX_BRIDGE_CLI_SCRIPT = "linuxBridgeCliScript"
    }

    private fun probeAvfState(): AvfTerminalState = readAvfState() ?: AvfTerminalState()

    private fun readAvfState(): AvfTerminalState? = avfBridge?.let { bridge ->
        runCatching { mapAvfStatus(bridge.probe(), lastEvicted = false, lastMessage = null) }.getOrNull()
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
        if (agentServiceBound && agentBroker != null) return
        if (agentServiceBound && agentBroker == null) {
            unbindAgentBroker()
        }
        if (!AlphaIpcContract.hasCoreSignature(ctx, AlphaIpcContract.CORE_PACKAGE)) return
        val intent = Intent(AlphaIpcContract.ACTION_AGENT_BROKER).apply {
            setPackage(AlphaIpcContract.CORE_PACKAGE)
        }
        val canResolve = runCatching {
            ctx.packageManager.resolveService(intent, 0) != null
        }.getOrDefault(false)
        if (!canResolve) return
        agentServiceBound = runCatching {
            ctx.bindService(intent, agentConnection, agentBrokerBindFlags())
        }.getOrDefault(false)
    }

    internal fun agentBrokerBindFlags(sdkInt: Int = android.os.Build.VERSION.SDK_INT): Int =
        if (sdkInt >= android.os.Build.VERSION_CODES.Q) {
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES
        } else {
            Context.BIND_AUTO_CREATE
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
