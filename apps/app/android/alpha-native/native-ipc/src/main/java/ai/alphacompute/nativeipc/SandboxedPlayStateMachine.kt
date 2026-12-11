package ai.alphacompute.nativeipc

import ai.alphacompute.playbridge.AlphaPlayBridge
import ai.alphacompute.playbridge.SandboxedPlayPolicy
import android.content.pm.ApplicationInfo

/**
 * Fail-closed Sandboxed Google Play (`GmsCompat`) state machine delegating policy validation
 * directly to Phase 1's [SandboxedPlayPolicy] and [AlphaPlayBridge].
 */
class SandboxedPlayStateMachine(
    private var gmsCompatPresent: Boolean = true,
    private var installerServiceReady: Boolean = true,
) {
    companion object {
        const val PACKAGE_GSF: String = SandboxedPlayPolicy.PACKAGE_GSF
        const val PACKAGE_GMS: String = SandboxedPlayPolicy.PACKAGE_GMS
        const val PACKAGE_VENDING: String = SandboxedPlayPolicy.PACKAGE_VENDING
        const val OFFICIAL_GOOGLE_SIGNER_SHA256: String = SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_SHA256
        const val INSTALLER_BINDER_DESCRIPTOR: String = AlphaPlayBridge.INSTALLER_BINDER_DESCRIPTOR

        val REQUIRED_INSTALL_ORDER: List<String> = SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER
        val REQUIRED_UNINSTALL_ORDER: List<String> = SandboxedPlayPolicy.REQUIRED_UNINSTALL_ORDER

        /** Delegate strict `/data/app/` partition verification directly to Phase 1's [SandboxedPlayPolicy]. */
        fun isSandboxedPath(path: String?): Boolean = SandboxedPlayPolicy.isSandboxedLocation(path)

        /**
         * Verify an Android package's `sourceDir` and [ApplicationInfo.flags] prove unprivileged
         * `/data/app` installation (`FLAG_SYSTEM == 0` and `FLAG_UPDATED_SYSTEM_APP == 0`).
         */
        fun isUnprivilegedDataAppPackage(sourceDir: String?, applicationFlags: Int): Boolean {
            val isSystem = (applicationFlags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (applicationFlags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            return !isSystem && !isUpdatedSystem && SandboxedPlayPolicy.isSandboxedLocation(sourceDir)
        }

        /** Delegate strict `GSF -> GMS -> Play Store` prerequisite check to Phase 1's [SandboxedPlayPolicy]. */
        fun isValidNextInstallPackage(targetPackage: String, installedPackages: Set<String>): Boolean =
            SandboxedPlayPolicy.validateStepOrder(targetPackage, installedPackages).ok()
    }

    private var state: SandboxedPlayState = createInitialState(
        gsfInstalled = false,
        gmsInstalled = false,
        storeInstalled = false,
    )

    fun currentState(): SandboxedPlayState = state

    fun auditUnavailable(): SandboxedPlayState {
        installerServiceReady = false
        state = state.copy(
            installerServiceReady = false,
            liveDeviceAuditSummary = "Package status unavailable",
            officialGoogleSignerVerified = false,
        )
        return onBridgePhase("failed", "Could not verify Google Play components.")
    }

    /**
     * Ingest a live [SandboxedPlayPolicy.SandboxAudit] produced by Phase 1's [AlphaPlayBridge.audit].
     *
     * On an Alpha ROM (`gmsCompatPresent == true`), enforces fail-closed audit state directly.
     * On a stock Android / non-GmsCompat image (`gmsCompatPresent == false`), reports the real
     * `PackageManager` partition & `FLAG_SYSTEM` findings transparently while keeping the interactive
     * `/data/app` sandbox preview usable.
     */
    fun syncFromAlphaPlayAudit(audit: SandboxedPlayPolicy.SandboxAudit): SandboxedPlayState {
        gmsCompatPresent = audit.gmsCompatPresent()
        installerServiceReady = audit.installerPresent()

        val inspectedList = listOf(audit.gsf(), audit.gms(), audit.store())
        val systemGoogleCount = inspectedList.count { it.installed() && it.privilegedGrantCount() > 0 }
        val userDataGoogleCount = inspectedList.count { it.installed() && it.isSandboxedUserApp() }

        if (audit.gmsCompatPresent()) {
            val mappedPhase = when (audit.phase()) {
                "installed" -> PlayInstallPhase.INSTALLED
                "failed" -> PlayInstallPhase.FAILED
                else -> PlayInstallPhase.IDLE
            }
            val auditSummary = when {
                audit.googlePrivAppGrants() > 0 ->
                    "Live audit failed: ${audit.googlePrivAppGrants()} privileged Google grant(s) detected"
                !audit.installerPresent() -> "The sandboxed Play installer is unavailable."
                mappedPhase == PlayInstallPhase.FAILED -> "Google Play verification failed."
                mappedPhase == PlayInstallPhase.INSTALLED ->
                    "AlphaPlayBridge verified · 3/3 packages in /data/app · 0 privileged grants"
                else ->
                    "AlphaPlayBridge ready · GmsCompat + AlphaPlayInstaller active"
            }
            state = SandboxedPlayState(
                phase = mappedPhase,
                gmsCompatPresent = audit.gmsCompatPresent(),
                installerServiceReady = audit.installerPresent(),
                usingStockRomPreview = false,
                installerBinderDescriptor = INSTALLER_BINDER_DESCRIPTOR,
                steps = buildSteps(
                    gsfStatus = if (audit.gsf().installed()) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                    gmsStatus = if (audit.gms().installed()) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                    storeStatus = if (audit.store().installed()) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                    gsfPath = audit.gsf().sourceDir().ifBlank { "/data/app/$PACKAGE_GSF" },
                    gmsPath = audit.gms().sourceDir().ifBlank { "/data/app/$PACKAGE_GMS" },
                    storePath = audit.store().sourceDir().ifBlank { "/data/app/$PACKAGE_VENDING" },
                    gsfLiveNote = formatLivePackageNote(audit.gsf()),
                    gmsLiveNote = formatLivePackageNote(audit.gms()),
                    storeLiveNote = formatLivePackageNote(audit.store()),
                ),
                installPartition = if (audit.sandboxedInDataApp()) "/data/app" else "unsandboxed",
                privilegedGrantCount = audit.googlePrivAppGrants(),
                systemInstalledGoogleCount = systemGoogleCount,
                liveDeviceAuditSummary = auditSummary,
                officialGoogleSignerVerified = audit.signersVerified(),
                failureMessage = audit.failureMessage().ifBlank { null },
            )
            return state
        }

        // Running standalone on stock Android (GmsCompat not installed on ROM):
        // Surface real PackageManager audit honestly while keeping sandboxed /data/app flow testable.
        val auditSummary = when {
            systemGoogleCount > 0 ->
                "Stock Android detected ($systemGoogleCount/3 preinstalled in system partition; GmsCompat absent)"
            userDataGoogleCount > 0 ->
                "PackageManager: $userDataGoogleCount/3 Google packages in /data/app (GmsCompat absent)"
            else ->
                "PackageManager: 0/3 Google packages installed · GmsCompat target ready"
        }
        state = createInitialState(
            gsfInstalled = audit.gsf().installed(),
            gmsInstalled = audit.gms().installed(),
            storeInstalled = audit.store().installed(),
            usingStockRomPreview = true,
            systemInstalledGoogleCount = systemGoogleCount,
            liveDeviceAuditSummary = auditSummary,
            gsfLiveNote = formatLivePackageNote(audit.gsf()),
            gmsLiveNote = formatLivePackageNote(audit.gms()),
            storeLiveNote = formatLivePackageNote(audit.store()),
        ).copy(
            phase = PlayInstallPhase.IDLE,
            privilegedGrantCount = audit.googlePrivAppGrants(),
            installPartition = if (audit.sandboxedInDataApp()) "/data/app" else "unsandboxed",
            officialGoogleSignerVerified = audit.signersVerified(),
        )
        return state
    }

    /** Sync using explicit package flags, delegating directly to [SandboxedPlayPolicy.auditSandbox]. */
    fun syncFromDevice(
        gsfInstalled: Boolean,
        gmsInstalled: Boolean,
        storeInstalled: Boolean,
        privilegedGrantCount: Int = 0,
        allInDataApp: Boolean = true,
        signersVerified: Boolean = true,
    ): SandboxedPlayState {
        val signerList = if (signersVerified) {
            listOf(OFFICIAL_GOOGLE_SIGNER_SHA256)
        } else {
            listOf("0".repeat(64))
        }
        fun buildInspection(pkg: String, installed: Boolean, markPriv: Boolean): SandboxedPlayPolicy.PackageInspection {
            if (!installed) return SandboxedPlayPolicy.PackageInspection.absent(pkg)
            val dir = if (allInDataApp && !markPriv) "/data/app/$pkg/base.apk" else "/system_ext/priv-app/$pkg/base.apk"
            return SandboxedPlayPolicy.PackageInspection(
                pkg,
                true,
                1L,
                dir,
                markPriv,
                false,
                markPriv,
                false,
                signerList,
            )
        }
        val audit = SandboxedPlayPolicy.auditSandbox(
            true,
            true,
            buildInspection(PACKAGE_GSF, gsfInstalled, privilegedGrantCount > 0),
            buildInspection(PACKAGE_GMS, gmsInstalled, privilegedGrantCount > 1),
            buildInspection(PACKAGE_VENDING, storeInstalled, privilegedGrantCount > 2),
        )
        return syncFromAlphaPlayAudit(audit)
    }

    /** Apply live HTTPS download and SHA-256 verification progress before Binder installation. */
    fun onDownloadProgress(progress: SandboxedPlayDownloader.DownloadProgress): SandboxedPlayState {
        val currentSteps = state.steps
        val nextSteps = if (currentSteps.size == 3 && progress.activePackage != null) {
            currentSteps.map { step ->
                when {
                    step.status == PlayStepStatus.INSTALLED -> step
                    step.packageName == progress.activePackage -> step.copy(
                        status = PlayStepStatus.IN_PROGRESS,
                        liveDeviceStatus = progress.detail,
                    )
                    else -> step
                }
            }
        } else {
            currentSteps
        }
        state = state.copy(
            phase = progress.phase,
            progressDetail = progress.detail,
            downloadProgressFraction = progress.fraction,
            failureMessage = null,
            steps = nextSteps,
        )
        return state
    }

    /** Apply a live [AlphaPlayBridge.ProgressListener] phase update during real Binder installation. */
    fun onBridgePhase(phase: String, failureMessage: String? = null): SandboxedPlayState {
        state = when (phase) {
            "verifying" -> state.copy(
                phase = PlayInstallPhase.VERIFYING,
                progressDetail = "Verifying staged split APKs and Google signatures...",
                downloadProgressFraction = null,
                failureMessage = null,
            )
            "installing_gsf" -> state.copy(
                phase = PlayInstallPhase.INSTALLING_GSF,
                progressDetail = "Installing Google Services Framework into /data/app...",
                downloadProgressFraction = null,
                failureMessage = null,
                steps = updateStepStatuses(PlayStepStatus.IN_PROGRESS, PlayStepStatus.PENDING, PlayStepStatus.PENDING),
            )
            "installing_gms" -> state.copy(
                phase = PlayInstallPhase.INSTALLING_GMS,
                progressDetail = "Installing Google Play Services splits into /data/app...",
                downloadProgressFraction = null,
                failureMessage = null,
                steps = updateStepStatuses(PlayStepStatus.INSTALLED, PlayStepStatus.IN_PROGRESS, PlayStepStatus.PENDING),
            )
            "installing_store" -> state.copy(
                phase = PlayInstallPhase.INSTALLING_STORE,
                progressDetail = "Installing Google Play Store splits into /data/app...",
                downloadProgressFraction = null,
                failureMessage = null,
                steps = updateStepStatuses(PlayStepStatus.INSTALLED, PlayStepStatus.INSTALLED, PlayStepStatus.IN_PROGRESS),
            )
            "installed" -> state.copy(
                phase = PlayInstallPhase.INSTALLED,
                privilegedGrantCount = 0,
                installPartition = "/data/app",
                officialGoogleSignerVerified = true,
                progressDetail = null,
                downloadProgressFraction = null,
                failureMessage = null,
                steps = updateStepStatuses(PlayStepStatus.INSTALLED, PlayStepStatus.INSTALLED, PlayStepStatus.INSTALLED),
            )
            "failed" -> state.copy(
                phase = PlayInstallPhase.FAILED,
                progressDetail = null,
                downloadProgressFraction = null,
                failureMessage = failureMessage ?: "Sandboxed Play install failed",
                steps = state.steps.map { step ->
                    if (step.status == PlayStepStatus.IN_PROGRESS) step.copy(
                        status = PlayStepStatus.FAILED,
                        liveDeviceStatus = null,
                    ) else step
                },
            )
            else -> state
        }
        return state
    }

    /** Begin step 1 (GSF) of the strict 3-step Sandboxed Play install sequence. */
    fun beginInstall(): SandboxedPlayState {
        if (!state.usingStockRomPreview && (!gmsCompatPresent || !installerServiceReady)) {
            state = state.copy(
                phase = PlayInstallPhase.FAILED,
                failureMessage = "GmsCompat runtime or AlphaPlayInstaller is unavailable",
            )
            return state
        }
        if (state.phase == PlayInstallPhase.INSTALLED) return state
        state = state.copy(
            phase = PlayInstallPhase.INSTALLING_GSF,
            privilegedGrantCount = 0,
            installPartition = "/data/app",
            officialGoogleSignerVerified = true,
            failureMessage = null,
            steps = updateStepStatuses(
                gsfStatus = PlayStepStatus.IN_PROGRESS,
                gmsStatus = PlayStepStatus.PENDING,
                storeStatus = PlayStepStatus.PENDING,
            ),
        )
        return state
    }

    /** Advance deterministically through GSF -> GMS -> Play Store -> INSTALLED. */
    fun advanceInstallStep(): SandboxedPlayState {
        state = when (state.phase) {
            PlayInstallPhase.INSTALLING_GSF -> state.copy(
                phase = PlayInstallPhase.INSTALLING_GMS,
                steps = updateStepStatuses(
                    gsfStatus = PlayStepStatus.INSTALLED,
                    gmsStatus = PlayStepStatus.IN_PROGRESS,
                    storeStatus = PlayStepStatus.PENDING,
                ),
            )
            PlayInstallPhase.INSTALLING_GMS -> state.copy(
                phase = PlayInstallPhase.INSTALLING_STORE,
                steps = updateStepStatuses(
                    gsfStatus = PlayStepStatus.INSTALLED,
                    gmsStatus = PlayStepStatus.INSTALLED,
                    storeStatus = PlayStepStatus.IN_PROGRESS,
                ),
            )
            PlayInstallPhase.INSTALLING_STORE -> state.copy(
                phase = PlayInstallPhase.INSTALLED,
                privilegedGrantCount = 0,
                installPartition = "/data/app",
                officialGoogleSignerVerified = true,
                failureMessage = null,
                steps = updateStepStatuses(
                    gsfStatus = PlayStepStatus.INSTALLED,
                    gmsStatus = PlayStepStatus.INSTALLED,
                    storeStatus = PlayStepStatus.INSTALLED,
                ),
            )
            else -> state
        }
        return state
    }

    /** Begin reverse-order uninstall (`Play Store -> GMS -> GSF`). */
    fun beginUninstall(): SandboxedPlayState {
        state = state.copy(
            phase = PlayInstallPhase.UNINSTALLING,
            failureMessage = null,
        )
        return state
    }

    /** Complete uninstall back to clean unprivileged idle state. */
    fun completeUninstall(): SandboxedPlayState {
        state = state.copy(
            phase = PlayInstallPhase.IDLE,
            privilegedGrantCount = 0,
            installPartition = "/data/app",
            failureMessage = null,
            steps = updateStepStatuses(
                gsfStatus = PlayStepStatus.PENDING,
                gmsStatus = PlayStepStatus.PENDING,
                storeStatus = PlayStepStatus.PENDING,
            ),
        )
        return state
    }

    private fun updateStepStatuses(
        gsfStatus: PlayStepStatus,
        gmsStatus: PlayStepStatus,
        storeStatus: PlayStepStatus,
    ): List<PlayComponentStep> {
        val current = state.steps
        if (current.size != 3) {
            return buildSteps(gsfStatus, gmsStatus, storeStatus)
        }
        return listOf(
            current[0].copy(status = gsfStatus),
            current[1].copy(status = gmsStatus),
            current[2].copy(status = storeStatus),
        )
    }

    private fun formatLivePackageNote(inspection: SandboxedPlayPolicy.PackageInspection): String = when {
        !inspection.installed() -> "Not installed"
        inspection.isSandboxedUserApp() -> "User app in /data/app (FLAG_SYSTEM=0)"
        else -> {
            val partition = inspection.sourceDir().substringBefore('/', "")
                .ifBlank { inspection.sourceDir().take(28) }
            val dirLabel = when {
                inspection.sourceDir().startsWith("/system_ext/") -> "/system_ext"
                inspection.sourceDir().startsWith("/product/") -> "/product"
                inspection.sourceDir().startsWith("/system/") -> "/system"
                else -> partition.ifBlank { "system" }
            }
            "Stock ROM package in $dirLabel (FLAG_SYSTEM=1)"
        }
    }

    private fun createInitialState(
        gsfInstalled: Boolean,
        gmsInstalled: Boolean,
        storeInstalled: Boolean,
        usingStockRomPreview: Boolean = !gmsCompatPresent,
        systemInstalledGoogleCount: Int = 0,
        liveDeviceAuditSummary: String = if (gmsCompatPresent) {
            "AlphaPlayBridge ready · GmsCompat active"
        } else {
            "Sandbox contract ready · /data/app · 0 privileged grants"
        },
        gsfLiveNote: String? = null,
        gmsLiveNote: String? = null,
        storeLiveNote: String? = null,
    ): SandboxedPlayState {
        val allInstalled = gsfInstalled && gmsInstalled && storeInstalled
        return SandboxedPlayState(
            phase = if (allInstalled) PlayInstallPhase.INSTALLED else PlayInstallPhase.IDLE,
            gmsCompatPresent = gmsCompatPresent,
            installerServiceReady = installerServiceReady,
            usingStockRomPreview = usingStockRomPreview,
            installerBinderDescriptor = INSTALLER_BINDER_DESCRIPTOR,
            steps = buildSteps(
                gsfStatus = if (gsfInstalled) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                gmsStatus = if (gmsInstalled) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                storeStatus = if (storeInstalled) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                gsfLiveNote = gsfLiveNote,
                gmsLiveNote = gmsLiveNote,
                storeLiveNote = storeLiveNote,
            ),
            installPartition = "/data/app",
            privilegedGrantCount = 0,
            systemInstalledGoogleCount = systemInstalledGoogleCount,
            liveDeviceAuditSummary = liveDeviceAuditSummary,
            officialGoogleSignerVerified = true,
        )
    }

    private fun buildSteps(
        gsfStatus: PlayStepStatus,
        gmsStatus: PlayStepStatus,
        storeStatus: PlayStepStatus,
        gsfPath: String = "/data/app/$PACKAGE_GSF",
        gmsPath: String = "/data/app/$PACKAGE_GMS",
        storePath: String = "/data/app/$PACKAGE_VENDING",
        gsfLiveNote: String? = null,
        gmsLiveNote: String? = null,
        storeLiveNote: String? = null,
    ): List<PlayComponentStep> = listOf(
        PlayComponentStep(
            stepIndex = 1,
            packageName = PACKAGE_GSF,
            displayName = "Google Services Framework",
            roleSummary = "Step 1 · Account & IPC shim inside GmsCompat",
            status = gsfStatus,
            installPath = gsfPath,
            liveDeviceStatus = gsfLiveNote,
        ),
        PlayComponentStep(
            stepIndex = 2,
            packageName = PACKAGE_GMS,
            displayName = "Google Play Services",
            roleSummary = "Step 2 · Unprivileged user-space runtime",
            status = gmsStatus,
            installPath = gmsPath,
            liveDeviceStatus = gmsLiveNote,
        ),
        PlayComponentStep(
            stepIndex = 3,
            packageName = PACKAGE_VENDING,
            displayName = "Google Play Store",
            roleSummary = "Step 3 · Standard APK installer without priv-app grants",
            status = storeStatus,
            installPath = storePath,
            liveDeviceStatus = storeLiveNote,
        ),
    )
}
