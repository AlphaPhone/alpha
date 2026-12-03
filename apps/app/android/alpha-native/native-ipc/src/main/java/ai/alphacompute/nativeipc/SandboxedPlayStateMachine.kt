package ai.alphacompute.nativeipc

/**
 * Pure Kotlin fail-closed state machine for Sandboxed Google Play (`GmsCompat`) matching
 * `SandboxedPlayPolicy` (`GSF -> GMS -> Play Store`, strictly inside `/data/app`, zero privileged grants).
 */
class SandboxedPlayStateMachine(
    private val gmsCompatPresent: Boolean = true,
    private val installerServiceReady: Boolean = true,
) {
    companion object {
        const val PACKAGE_GSF = "com.google.android.gsf"
        const val PACKAGE_GMS = "com.google.android.gms"
        const val PACKAGE_VENDING = "com.android.vending"
        const val OFFICIAL_GOOGLE_SIGNER_SHA256 =
            "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"

        val REQUIRED_INSTALL_ORDER: List<String> = listOf(
            PACKAGE_GSF,
            PACKAGE_GMS,
            PACKAGE_VENDING,
        )

        val REQUIRED_UNINSTALL_ORDER: List<String> = listOf(
            PACKAGE_VENDING,
            PACKAGE_GMS,
            PACKAGE_GSF,
        )

        /** Validate that a package install path lives strictly in unprivileged `/data/app/`. */
        fun isSandboxedPath(path: String?): Boolean =
            !path.isNullOrBlank() && path.startsWith("/data/app/") && !path.contains("..")

        /** Verify a package's next-step install order strictly follows GSF -> GMS -> Play Store. */
        fun isValidNextInstallPackage(targetPackage: String, installedPackages: Set<String>): Boolean {
            val expected = REQUIRED_INSTALL_ORDER.firstOrNull { it !in installedPackages }
            return expected != null && expected == targetPackage
        }
    }

    private var state: SandboxedPlayState = createInitialState(
        gsfInstalled = false,
        gmsInstalled = false,
        storeInstalled = false,
    )

    fun currentState(): SandboxedPlayState = state

    /** Sync with real inspected device packages while enforcing fail-closed sandbox invariants. */
    fun syncFromDevice(
        gsfInstalled: Boolean,
        gmsInstalled: Boolean,
        storeInstalled: Boolean,
        privilegedGrantCount: Int = 0,
        allInDataApp: Boolean = true,
        signersVerified: Boolean = true,
    ): SandboxedPlayState {
        if (privilegedGrantCount > 0) {
            state = createInitialState(gsfInstalled, gmsInstalled, storeInstalled).copy(
                phase = PlayInstallPhase.FAILED,
                privilegedGrantCount = privilegedGrantCount,
                officialGoogleSignerVerified = signersVerified,
                failureMessage = "Google packages must hold 0 privileged grants",
            )
            return state
        }
        if (!allInDataApp) {
            state = createInitialState(gsfInstalled, gmsInstalled, storeInstalled).copy(
                phase = PlayInstallPhase.FAILED,
                installPartition = "unsandboxed",
                officialGoogleSignerVerified = signersVerified,
                failureMessage = "Google packages must reside strictly inside /data/app",
            )
            return state
        }
        if (!signersVerified) {
            state = createInitialState(gsfInstalled, gmsInstalled, storeInstalled).copy(
                phase = PlayInstallPhase.FAILED,
                officialGoogleSignerVerified = false,
                failureMessage = "Installed Google package does not match pinned Google certificate",
            )
            return state
        }
        if ((gmsInstalled && !gsfInstalled) || (storeInstalled && !gmsInstalled)) {
            state = createInitialState(gsfInstalled, gmsInstalled, storeInstalled).copy(
                phase = PlayInstallPhase.FAILED,
                failureMessage = "Dependency order violated (requires GSF -> GMS -> Play Store)",
            )
            return state
        }
        state = createInitialState(gsfInstalled, gmsInstalled, storeInstalled)
        return state
    }

    /** Begin step 1 (GSF) of the strict 3-step Sandboxed Play install sequence. */
    fun beginInstall(): SandboxedPlayState {
        if (!gmsCompatPresent || !installerServiceReady) {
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
            steps = buildSteps(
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
                steps = buildSteps(
                    gsfStatus = PlayStepStatus.INSTALLED,
                    gmsStatus = PlayStepStatus.IN_PROGRESS,
                    storeStatus = PlayStepStatus.PENDING,
                ),
            )
            PlayInstallPhase.INSTALLING_GMS -> state.copy(
                phase = PlayInstallPhase.INSTALLING_STORE,
                steps = buildSteps(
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
                steps = buildSteps(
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
        state = createInitialState(
            gsfInstalled = false,
            gmsInstalled = false,
            storeInstalled = false,
        )
        return state
    }

    private fun createInitialState(
        gsfInstalled: Boolean,
        gmsInstalled: Boolean,
        storeInstalled: Boolean,
    ): SandboxedPlayState {
        val allInstalled = gsfInstalled && gmsInstalled && storeInstalled
        return SandboxedPlayState(
            phase = if (allInstalled) PlayInstallPhase.INSTALLED else PlayInstallPhase.IDLE,
            gmsCompatPresent = gmsCompatPresent,
            installerServiceReady = installerServiceReady,
            steps = buildSteps(
                gsfStatus = if (gsfInstalled) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                gmsStatus = if (gmsInstalled) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
                storeStatus = if (storeInstalled) PlayStepStatus.INSTALLED else PlayStepStatus.PENDING,
            ),
            installPartition = "/data/app",
            privilegedGrantCount = 0,
            officialGoogleSignerVerified = true,
        )
    }

    private fun buildSteps(
        gsfStatus: PlayStepStatus,
        gmsStatus: PlayStepStatus,
        storeStatus: PlayStepStatus,
    ): List<PlayComponentStep> = listOf(
        PlayComponentStep(
            stepIndex = 1,
            packageName = PACKAGE_GSF,
            displayName = "Google Services Framework",
            roleSummary = "Step 1 · Account & IPC shim inside GmsCompat",
            status = gsfStatus,
            installPath = "/data/app/$PACKAGE_GSF",
        ),
        PlayComponentStep(
            stepIndex = 2,
            packageName = PACKAGE_GMS,
            displayName = "Google Play Services",
            roleSummary = "Step 2 · Unprivileged user-space runtime",
            status = gmsStatus,
            installPath = "/data/app/$PACKAGE_GMS",
        ),
        PlayComponentStep(
            stepIndex = 3,
            packageName = PACKAGE_VENDING,
            displayName = "Google Play Store",
            roleSummary = "Step 3 · Standard APK installer without priv-app grants",
            status = storeStatus,
            installPath = "/data/app/$PACKAGE_VENDING",
        ),
    )
}
