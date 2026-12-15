package ai.alphacompute.nativeipc

import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.playbridge.AlphaPlayBridge

/** Resident agent runtime summary surfaced on the Alpha OS Settings Hub. */
data class AgentRuntimeStatus(
    val modelLabel: String = "Gemma 4 E2B",
    val routingLabel: String = "Local + Eliza Cloud",
    val deviceRamGb: Double = 8.0,
    val meetsLocalRamGuardrail: Boolean = true,
) {
    val summaryLine: String
        get() = "$modelLabel · $routingLabel"
}

/** Control execution target: foreground display or isolated background VirtualDisplay sandbox. */
enum class PhoneUseExecutionMode(
    val id: String,
    val label: String,
    val summary: String,
) {
    FOREGROUND(
        id = "foreground",
        label = "Foreground display",
        summary = "Runs directly on the visible screen with live status HUD.",
    ),
    VIRTUAL_DISPLAY(
        id = "virtual_display",
        label = "Background VirtualDisplay",
        summary = "Isolated headless sandbox via AlphaControlBridge v2 without interrupting you.",
    ),
    ;

    companion object {
        fun fromId(rawId: String?): PhoneUseExecutionMode =
            entries.firstOrNull { it.id.equals(rawId?.trim(), ignoreCase = true) } ?: VIRTUAL_DISPLAY
    }
}

/** Discovered Android 16/17 AppFunction schema entry. */
data class DiscoveredAppFunction(
    val functionId: String,
    val packageName: String,
    val appLabel: String,
    val displayName: String,
    val description: String,
    val parameters: List<String>,
    val enabled: Boolean = true,
)

/** Mandatory human-takeover boundary that pauses automation unconditionally. */
data class TakeoverGuardItem(
    val id: String,
    val title: String,
    val summary: String,
    val mandatory: Boolean = true,
)

/** Single setting diff row for reversible OS profile preview. */
data class ProfileDiffRow(
    val key: ReversibleProfileController.SettingKey,
    val label: String,
    val beforeValue: String,
    val targetValue: String,
)

/** Dry-run preview of a reversible OS profile before applying any changes. */
data class ProfilePreviewState(
    val visit: Long,
    val profileId: String,
    val displayName: String,
    val changes: List<ProfileDiffRow>,
    val unchangedLabels: List<String>,
)

/** Active applied reversible profile receipt snapshot. */
data class ActiveProfileState(
    val receiptId: String,
    val profileId: String,
    val displayName: String,
    val appliedKeyCount: Int,
)

sealed interface ProfileChange {
    val active: ActiveProfileState?
    val failedKeys: List<ReversibleProfileController.SettingKey>
}

data class ProfileApplication(
    override val active: ActiveProfileState?,
    override val failedKeys: List<ReversibleProfileController.SettingKey>,
) : ProfileChange

data class ProfileRestoreSummary(
    override val active: ActiveProfileState?,
    override val failedKeys: List<ReversibleProfileController.SettingKey>,
    val restoredLabels: List<String>,
    val preservedEditDescriptions: List<String>,
) : ProfileChange

/** Phone Use & APK Control subsystem state backed by Phase 1 control bridges & Android OS stores. */
data class PhoneUseState(
    val appFunctionsAvailable: Boolean = false,
    val accessibilityActive: Boolean = false,
    val controlBridgeV2Connected: Boolean = false,
    val virtualDisplaySupported: Boolean = false,
    val virtualDisplaySessionState: String = "Idle",
    val liveOsSettingsBacked: Boolean = false,
    val liveOsWritePermissionsGranted: Boolean = false,
    val controlTierLabel: String = "No screen control confirmed",
    val executionMode: PhoneUseExecutionMode = PhoneUseExecutionMode.VIRTUAL_DISPLAY,
    val discoveredFunctions: List<DiscoveredAppFunction> = emptyList(),
    val takeoverGuards: List<TakeoverGuardItem> = defaultTakeoverGuards(),
    val currentSettingValues: Map<ReversibleProfileController.SettingKey, String> = emptyMap(),
    val previewingProfile: ProfilePreviewState? = null,
    val profileChange: ProfileChange? = null,
) {
    val activeProfile: ActiveProfileState? get() = profileChange?.active

    companion object {
        fun defaultTakeoverGuards(): List<TakeoverGuardItem> = listOf(
            TakeoverGuardItem(
                id = "sign-in",
                title = "Sign-in & authentication",
                summary = "Pauses on passkeys, passwords, OAuth prompts, and 2FA screens.",
            ),
            TakeoverGuardItem(
                id = "payments",
                title = "Payments & billing",
                summary = "Blocks checkout, wallet confirmations, and Play billing flows.",
            ),
            TakeoverGuardItem(
                id = "permissions",
                title = "System permissions",
                summary = "Hard-blocked from PermissionController, PackageInstaller, and Settings.",
            ),
        )
    }
}

/** Hybrid summarization inference mode for zero-GMS Notification Summaries. */
enum class NotificationSummaryMode(
    val id: String,
    val title: String,
    val summary: String,
) {
    HYBRID(
        id = "hybrid",
        title = "Local Gemma + Eliza Cloud",
        summary = "Summarizes on-device with Gemma 4 E2B; falls back to Eliza Cloud for long threads.",
    ),
    LOCAL_ONLY(
        id = "local_only",
        title = "On-device Gemma only",
        summary = "All summaries stay strictly on-device with zero network traffic.",
    ),
    CLOUD_ONLY(
        id = "cloud_only",
        title = "Eliza Cloud fallback",
        summary = "Uses encrypted Eliza Cloud routing; sensitive items stay strictly excluded.",
    ),
    ;

    companion object {
        fun fromId(rawId: String?): NotificationSummaryMode =
            entries.firstOrNull { it.id.equals(rawId?.trim(), ignoreCase = true) } ?: HYBRID
    }
}

/** Discovered installed Android app passed from `PackageManager` into [NotificationPolicyEngine]. */
data class InstalledAppDescriptor(
    val packageName: String,
    val appName: String,
    val categoryLabel: String = "Installed app",
)

/** Per-app notification summarization toggle entry. */
data class AppNotificationPolicy(
    val packageName: String,
    val appName: String,
    val categoryLabel: String,
    val summarizeEnabled: Boolean,
    val lockedByPrivacyShield: Boolean = false,
    val privacyReason: String? = null,
)

/** Notification Summaries (Zero GMS) subsystem state backed by real RAM, PackageManager, and Privacy Shield. */
data class NotificationSummaryState(
    val shadeSummariesEnabled: Boolean = true,
    val smartBundlesEnabled: Boolean = true,
    val mode: NotificationSummaryMode = NotificationSummaryMode.HYBRID,
    val deviceRamGb: Double = 8.0,
    val meetsLocalModelRamGuardrail: Boolean = true,
    val refreshingApps: Boolean = false,
    val privacyShieldBlockedCategories: List<String> = listOf(
        "OTP & 2FA codes",
        "Banking & payment alerts",
        "Password managers & passkeys",
        "Lockscreen private notifications",
    ),
    val appPolicies: List<AppNotificationPolicy> = emptyList(),
    val preferenceError: String? = null,
) {
    val installedUserAppsCount: Int get() = appPolicies.size
    val livePackagesDiscovered: Boolean get() = !refreshingApps && appPolicies.isNotEmpty()
}

/** Lifecycle phase for Sandboxed Google Play installation. */
enum class PlayInstallPhase {
    IDLE,
    DOWNLOADING,
    VERIFYING,
    INSTALLING_GMS,
    INSTALLING_STORE,
    INSTALLED,
    UNINSTALLING,
    FAILED,
}

/** Individual step status in the strict GMS -> Play Store sequence. */
enum class PlayStepStatus {
    PENDING,
    IN_PROGRESS,
    INSTALLED,
    FAILED,
}

/** One component in the strict 2-step Sandboxed Google Play dependency order. */
data class PlayComponentStep(
    val stepIndex: Int,
    val packageName: String,
    val displayName: String,
    val roleSummary: String,
    val status: PlayStepStatus,
    val installPath: String = "/data/app",
    val liveDeviceStatus: String? = null,
)

/** Sandboxed Google Play (`GmsCompat`) subsystem state backed by Phase 1's [AlphaPlayBridge]. */
data class SandboxedPlayState(
    val phase: PlayInstallPhase = PlayInstallPhase.IDLE,
    val gmsCompatPresent: Boolean = false,
    val installerServiceReady: Boolean = false,
    val usingStockRomPreview: Boolean = true,
    val installerBinderDescriptor: String = AlphaPlayBridge.INSTALLER_BINDER_DESCRIPTOR,
    val steps: List<PlayComponentStep> = emptyList(),
    val installPartition: String = "/data/app",
    val privilegedGrantCount: Int = 0,
    val systemInstalledGoogleCount: Int = 0,
    val liveDeviceAuditSummary: String = "Inspecting PackageManager…",
    val officialGoogleSignerVerified: Boolean = true,
    val signerPinPrefix: String = "f0fd6c5b... / 7ce83c1b... / 5f239127...",
    val progressDetail: String? = null,
    val downloadProgressFraction: Float? = null,
    val failureMessage: String? = null,
) {
    val isBusy: Boolean
        get() = phase == PlayInstallPhase.DOWNLOADING ||
            phase == PlayInstallPhase.VERIFYING ||
            phase == PlayInstallPhase.INSTALLING_GMS ||
            phase == PlayInstallPhase.INSTALLING_STORE ||
            phase == PlayInstallPhase.UNINSTALLING

    val supportsChanges: Boolean
        get() = !usingStockRomPreview && gmsCompatPresent && installerServiceReady

    val hasInstalledComponents: Boolean
        get() = steps.any { it.status == PlayStepStatus.INSTALLED }

    val isFullyInstalled: Boolean
        get() = phase == PlayInstallPhase.INSTALLED
}

/** Toggleable AOSP Launcher3 navigation policy modes matching `AlphaThemeCatalog`. */
enum class NavPolicyMode(
    val id: String,
    val title: String,
    val summary: String,
    val overlayPackage: String,
    val homeBackOnly: Boolean,
) {
    STOCK_RECENTS(
        id = "stock-recents",
        title = "Stock Android gestures",
        summary = "Home, Back, Recents overview, and quick app switching.",
        overlayPackage = "ai.alphacompute.alpha.navmode.stockrecents",
        homeBackOnly = false,
    ),
    FOCUSED_HOME_BACK(
        id = "focused-home-back",
        title = "Focused Home & Back",
        summary = "Direct Home and Back gestures with Recents overview disabled.",
        overlayPackage = "ai.alphacompute.alpha.navmode.focusedhomeback",
        homeBackOnly = true,
    ),
    ;

    companion object {
        fun fromId(rawId: String?): NavPolicyMode =
            entries.firstOrNull { it.id.equals(rawId?.trim(), ignoreCase = true) } ?: STOCK_RECENTS
    }
}

/** One AOSP RRO overlay target tracked by Themes & Navigation. */
data class RroTargetStatus(
    val targetKey: String,
    val displayName: String,
    val targetPackage: String,
    val overlayPackage: String,
    val activeOnSystem: Boolean,
    val enabledInOverlayManager: Boolean = false,
)

/** Themes & Navigation subsystem state backed by Phase 1's `AlphaThemeBridge` + durable SharedPreferences. */
data class ThemesAndNavState(
    val activeThemeMode: AlphaThemeMode = AlphaThemeMode.MaterialYou,
    val activeNavMode: NavPolicyMode = NavPolicyMode.STOCK_RECENTS,
    val osOverlaysSupported: Boolean = false,
    val activeSystemOverlayCount: Int = 0,
    val persistedPrefsName: String = SettingsPreferenceStore.PREFS_NAME,
    val rroTargets: List<RroTargetStatus> = emptyList(),
    val failedTheme: AlphaThemeMode? = null,
    val overlayReadFailed: Boolean = false,
    val customSystemThemeRemains: Boolean = false,
) {
    val appearanceNotice: String?
        get() = when {
            failedTheme != null -> "Couldn’t apply ${failedTheme.displayName}. Try again."
            customSystemThemeRemains -> "Material You is set for Alpha apps. Android still uses a custom theme."
            overlayReadFailed -> "Couldn’t check the system theme."
            !activeThemeMode.isCuratedPack -> null
            !osOverlaysSupported || activeSystemOverlayCount == 0 -> "${activeThemeMode.displayName} is set for Alpha apps only."
            activeSystemOverlayCount != 4 -> "Only part of Android uses ${activeThemeMode.displayName}."
            else -> null
        }

    internal fun confirmsTheme(mode: AlphaThemeMode, localOnly: Boolean): Boolean =
        activeThemeMode == mode && failedTheme == null && when {
            localOnly -> !osOverlaysSupported
            overlayReadFailed || customSystemThemeRemains -> false
            mode.isCuratedPack -> osOverlaysSupported && activeSystemOverlayCount == 4
            else -> true
        }
}

/** AVF Linux Terminal (`com.android.virtualization.terminal` + `pvmfw`) and 8 GB RAM guard state. */
data class AvfTerminalState(
    val availability: String = "unsupported",
    val statusLabel: String = "Unsupported",
    val summaryLine: String = "Requires Android Virtualization Framework",
    val protectedVmSupported: Boolean = false,
    val nonProtectedVmSupported: Boolean = false,
    val terminalInstalled: Boolean = false,
    val terminalEnabled: Boolean = false,
    val requiresLocalLlmEviction: Boolean = true,
    val lastEvictedBeforeLaunch: Boolean = false,
    val lastLaunchMessage: String? = null,
)

/** Opt-in AVF Linux loopback bridge (`alpha` CLI) operational state without storing raw bearer secrets. */
data class LinuxCliBridgeState(
    val brokerConnected: Boolean = false,
    val running: Boolean = false,
    val port: Int = 0,
    val baseUrl: String? = null,
    val cliAsset: String = "alpha-cli.sh",
    val cliAvailable: Boolean = false,
    val hasSessionToken: Boolean = false,
    val busy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/** Result of preparing a one-shot Debian setup command; [toString] redacts the command body. */
class LinuxCliSetupResult(
    val ok: Boolean,
    val command: String? = null,
    val errorMessage: String? = null,
) {
    override fun toString(): String =
        "LinuxCliSetupResult(ok=$ok, hasCommand=${!command.isNullOrBlank()}, errorMessage=$errorMessage)"
}

/** Persisted AI execution mode matching AlphaLocalModelManager.VALID_MODES. */
enum class LocalAiMode(
    val id: String,
    val title: String,
    val summary: String,
) {
    LOCAL(
        id = "local",
        title = "This phone (Local)",
        summary = "Runs downloaded GGUF models on-device with zero cloud inference calls.",
    ),
    CLOUD(
        id = "cloud",
        title = "Alpha Cloud",
        summary = "Routes assistant inference to Alpha Cloud and releases resident local weights.",
    ),
    OWN_KEY(
        id = "own-key",
        title = "Your own API key",
        summary = "Uses your configured provider key and keeps local model memory released.",
    ),
    ;

    companion object {
        fun fromId(rawId: String?): LocalAiMode? {
            val normalized = rawId?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.id == normalized }
        }
    }
}

/** Hardware RAM and disk compatibility verdict reported by Alpha Core for a local model. */
data class LocalAiModelFit(
    val fits: Boolean = false,
    val fitsRam: Boolean = false,
    val fitsDisk: Boolean = false,
    val ramTier: String = "",
    val reason: String = "",
    val recommendedContextTokens: Int = 0,
)

/** Curated local GGUF model entry reported live by Alpha Core's AlphaLocalModelManager. */
data class LocalAiModelItem(
    val id: String,
    val displayName: String,
    val family: String,
    val role: String,
    val sizeBytes: Long,
    val minRamMb: Long,
    val contextLength: Int,
    val recommended: Boolean,
    val description: String,
    val installPhase: String,
    val installed: Boolean,
    val active: Boolean,
    val downloadedBytes: Long,
    val percent: Int,
    val installedOptionalArtifacts: List<String> = emptyList(),
    val lastError: String? = null,
    val fit: LocalAiModelFit = LocalAiModelFit(),
) {
    val isDownloading: Boolean
        get() = installPhase == "downloading" || installPhase == "verifying"

    val isPartial: Boolean
        get() = !installed && (installPhase == "partial" || installPhase == "cancelled") && downloadedBytes > 0L

    val isChatModel: Boolean
        get() = role == "chat"
}

/** On-device Local AI management state backed strictly by Alpha Core's AlphaPlatformBrokerService. */
class LocalAiMeteredPrompt(val modelId: String)

data class LocalAiState(
    val brokerConnected: Boolean = false,
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val busyModelId: String? = null,
    val mode: LocalAiMode? = null,
    val activeModelId: String? = null,
    val activeStatus: String = "idle",
    val engineAvailable: Boolean = false,
    val metered: Boolean = false,
    val deviceRamMb: Long = 0L,
    val availableRamMb: Long = -1L,
    val lowMemory: Boolean = false,
    val constrainedRamDevice: Boolean = false,
    val freeDiskMb: Long = 0L,
    val ramTier: String = "",
    val lastEvictionReason: String? = null,
    val lastEvictionAtMs: Long = 0L,
    val models: List<LocalAiModelItem> = emptyList(),
    val meteredPrompt: LocalAiMeteredPrompt? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val activeModel: LocalAiModelItem?
        get() = models.firstOrNull { it.active } ?: models.firstOrNull { it.id == activeModelId }

    val installedCount: Int
        get() = models.count { it.installed }

    val downloadingCount: Int
        get() = models.count { it.isDownloading }

    val summaryLine: String
        get() = when {
            !brokerConnected -> "Alpha Core disconnected - tap to retry"
            !loaded && busy -> "Connecting to Alpha Core..."
            !loaded -> errorMessage ?: "Local AI status unavailable"
            else -> {
                val modeTitle = mode?.title ?: "Unknown mode"
                val modelName = activeModel?.displayName
                if (!modelName.isNullOrBlank() && mode == LocalAiMode.LOCAL) {
                    "$modeTitle - $modelName ($activeStatus)"
                } else {
                    "$modeTitle - $installedCount installed"
                }
            }
        }
}

/** Top-level immutable state snapshot exposed by [AlphaOsClient]. */
data class AlphaOsUiState(
    val agent: AgentRuntimeStatus = AgentRuntimeStatus(),
    val phoneUse: PhoneUseState = PhoneUseState(),
    val notifications: NotificationSummaryState = NotificationSummaryState(),
    val sandboxedPlay: SandboxedPlayState = SandboxedPlayState(),
    val themes: ThemesAndNavState = ThemesAndNavState(),
    val avfTerminal: AvfTerminalState = AvfTerminalState(),
    val linuxBridge: LinuxCliBridgeState = LinuxCliBridgeState(),
    val localAi: LocalAiState = LocalAiState(),
)
