package ai.alphacompute.os.overlay.model

/**
 * Alpha OS 4-tier external-app & OS actuation ladder.
 * Ordered from highest structured reliability to privileged pixel/display fallback.
 */
enum class ControlLadderTier(val displayName: String) {
    DIRECT_OS("Direct OS"),
    APP_FUNCTIONS("AppFunctions"),
    ACCESSIBILITY("Accessibility"),
    CONTROL_BRIDGE_V2("Control Bridge v2"),
}

/** Where the active Phone Use lease renders and accepts input. */
enum class ExecutionSurface(val pillLabel: String, val shortLabel: String) {
    VIRTUAL_DISPLAY("Phone Use · VirtualDisplay", "VirtualDisplay"),
    FOREGROUND("Phone Use · Foreground", "Foreground"),
}

/** Lifecycle of the live Phone Use HUD mirroring `VirtualDisplaySessionManager.SessionState`. */
enum class HudLifecycleState {
    IDLE,
    RUNNING,
    PAUSED_FOR_TAKEOVER,
    STOPPED,
}

/** Mandatory human takeover pauses mirroring `VirtualDisplaySessionManager.TakeoverReason`. */
enum class TakeoverTrigger(
    val title: String,
    val badgeLabel: String,
    val defaultGuidance: String,
) {
    NONE(
        title = "",
        badgeLabel = "",
        defaultGuidance = "",
    ),
    SIGN_IN(
        title = "Sign-in requires you",
        badgeLabel = "Sign-in",
        defaultGuidance = "Credentials and passkeys are never observed by Alpha. Complete sign-in directly, then resume or stop.",
    ),
    PAYMENT(
        title = "Payment confirmation required",
        badgeLabel = "Payment",
        defaultGuidance = "Alpha paused before checkout. Review the total and confirm payment directly.",
    ),
    PERMISSION(
        title = "System permission prompt",
        badgeLabel = "Permission",
        defaultGuidance = "Android permission dialogs are strictly human-only. Grant or deny directly.",
    ),
    PROTECTED_SCREEN(
        title = "Protected screen detected",
        badgeLabel = "Protected",
        defaultGuidance = "FLAG_SECURE or private view active. Screen capture and actuation are halted.",
    ),
}

/** Verification status for each executed Phone Use step (gist b0ecc04e invariant #2). */
enum class StepReadbackStatus {
    PENDING,
    VERIFIED,
    BLOCKED_STALE_READBACK,
    PAUSED_FOR_TAKEOVER,
}

/** One step inside the active bounded Phone Use lease. */
data class PhoneUseStep(
    val id: Int,
    val tier: ControlLadderTier,
    val summary: String,
    val boundSnapId: Int,
    val readbackSnapId: Int? = null,
    val requiresSnapshot: Boolean = true,
    val status: StepReadbackStatus = StepReadbackStatus.PENDING,
) {
    /**
     * Invariant #2 (spec/app/control/index.md `lawUiCompletionRequiresObservedReadback`):
     * UI actuation is verified ONLY when post-action readback strictly advances past `boundSnapId`.
     */
    val isReadbackVerified: Boolean
        get() = status == StepReadbackStatus.VERIFIED &&
            (!requiresSnapshot || (readbackSnapId != null && readbackSnapId > boundSnapId))
}

/** Active tab inside the expandable native Phone Use HUD sheet. */
enum class HudSheetTab(val label: String) {
    PHONE_USE("Phone Use"),
    NOTIFICATION_DIGEST("Digest"),
}

/** Immutable UI and control state for `AlphaPhoneUseHudActivity`. */
data class PhoneUseHudState(
    val sessionId: Int,
    val targetAppName: String,
    val targetPackage: String,
    val surface: ExecutionSurface,
    val displayId: Int,
    val activeTier: ControlLadderTier,
    val lifecycle: HudLifecycleState,
    val usedOps: Int,
    val maxOps: Int,
    val latestSnapId: Int,
    val reconciliationRequired: Boolean,
    val takeoverTrigger: TakeoverTrigger,
    val takeoverCardExpanded: Boolean,
    val ownerInControl: Boolean,
    val sheetExpanded: Boolean,
    val activeTab: HudSheetTab,
    val steps: List<PhoneUseStep>,
    val digestEntries: List<NotificationDigestEntry>,
) {
    /** Top floating pill title always reflects the live surface or halted status cleanly. */
    val statusPillTitle: String
        get() = when (lifecycle) {
            HudLifecycleState.STOPPED -> "Phone Use · Stopped"
            HudLifecycleState.IDLE -> "Phone Use · Ready"
            HudLifecycleState.PAUSED_FOR_TAKEOVER ->
                if (ownerInControl) "Owner in control · ${surface.shortLabel}"
                else surface.pillLabel
            HudLifecycleState.RUNNING -> surface.pillLabel
        }

    /** True when the red instant-Stop pill is actionable (spec/app/control/overlay.md `canHalt`). */
    val canStop: Boolean
        get() = lifecycle == HudLifecycleState.RUNNING || lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER

    companion object {
        const val DEFAULT_VIRTUAL_DISPLAY_ID: Int = 2
        const val FOREGROUND_DISPLAY_ID: Int = 0

        /**
         * Rich realistic initial state for direct inspection of both the live VirtualDisplay HUD,
         * observed readback checkmarks, and the expandable Human Takeover card.
         */
        fun defaultInteractiveState(
            initialTab: HudSheetTab = HudSheetTab.PHONE_USE,
            startPausedForTakeover: Boolean = true,
        ): PhoneUseHudState {
            val baseSteps = listOf(
                PhoneUseStep(
                    id = 1,
                    tier = ControlLadderTier.APP_FUNCTIONS,
                    summary = "Open trip itinerary in Firefox",
                    boundSnapId = 40,
                    readbackSnapId = 41,
                    requiresSnapshot = true,
                    status = StepReadbackStatus.VERIFIED,
                ),
                PhoneUseStep(
                    id = 2,
                    tier = ControlLadderTier.CONTROL_BRIDGE_V2,
                    summary = "Tap Check-in on VirtualDisplay #2",
                    boundSnapId = 41,
                    readbackSnapId = 42,
                    requiresSnapshot = true,
                    status = StepReadbackStatus.VERIFIED,
                ),
                PhoneUseStep(
                    id = 3,
                    tier = ControlLadderTier.ACCESSIBILITY,
                    summary = if (startPausedForTakeover) {
                        "Sign-in gate detected - paused for owner"
                    } else {
                        "Confirm boarding pass details"
                    },
                    boundSnapId = 42,
                    readbackSnapId = if (startPausedForTakeover) null else 43,
                    requiresSnapshot = true,
                    status = if (startPausedForTakeover) {
                        StepReadbackStatus.PAUSED_FOR_TAKEOVER
                    } else {
                        StepReadbackStatus.VERIFIED
                    },
                ),
            )
            return PhoneUseHudState(
                sessionId = 7,
                targetAppName = "Firefox",
                targetPackage = "org.mozilla.firefox",
                surface = if (startPausedForTakeover) ExecutionSurface.FOREGROUND else ExecutionSurface.VIRTUAL_DISPLAY,
                displayId = if (startPausedForTakeover) FOREGROUND_DISPLAY_ID else DEFAULT_VIRTUAL_DISPLAY_ID,
                activeTier = ControlLadderTier.CONTROL_BRIDGE_V2,
                lifecycle = if (startPausedForTakeover) HudLifecycleState.PAUSED_FOR_TAKEOVER else HudLifecycleState.RUNNING,
                usedOps = if (startPausedForTakeover) 2 else 3,
                maxOps = 6,
                latestSnapId = if (startPausedForTakeover) 42 else 43,
                reconciliationRequired = startPausedForTakeover,
                takeoverTrigger = if (startPausedForTakeover) TakeoverTrigger.SIGN_IN else TakeoverTrigger.NONE,
                takeoverCardExpanded = startPausedForTakeover,
                ownerInControl = false,
                sheetExpanded = true,
                activeTab = initialTab,
                steps = baseSteps,
                digestEntries = NotificationDigestEntry.defaultSampleDigest(),
            )
        }

        /** Clean running VirtualDisplay session used as starting point for unit tests and live demos. */
        fun runningVirtualDisplay(
            targetAppName: String = "Firefox",
            targetPackage: String = "org.mozilla.firefox",
            maxOps: Int = 6,
            initialSnapId: Int = 10,
            virtualDisplayId: Int = DEFAULT_VIRTUAL_DISPLAY_ID,
        ): PhoneUseHudState = PhoneUseHudState(
            sessionId = 1,
            targetAppName = targetAppName,
            targetPackage = targetPackage,
            surface = ExecutionSurface.VIRTUAL_DISPLAY,
            displayId = virtualDisplayId,
            activeTier = ControlLadderTier.CONTROL_BRIDGE_V2,
            lifecycle = HudLifecycleState.RUNNING,
            usedOps = 0,
            maxOps = maxOps,
            latestSnapId = initialSnapId,
            reconciliationRequired = false,
            takeoverTrigger = TakeoverTrigger.NONE,
            takeoverCardExpanded = false,
            ownerInControl = false,
            sheetExpanded = true,
            activeTab = HudSheetTab.PHONE_USE,
            steps = emptyList(),
            digestEntries = NotificationDigestEntry.defaultSampleDigest(),
        )
    }
}

/**
 * Pure deterministic reducer for the Phone Use Live HUD enforcing:
 * - Bounded lease ops (`usedOps < maxOps`).
 * - Observed post-action readback (`readbackSnapId > boundSnapId`) before marking UI steps verified.
 * - Mandatory foreground surfacing & reconciliation flag on human takeover triggers.
 * - Instant one-tap Stop kill-switch releasing any VirtualDisplay immediately.
 */
object PhoneUseHudReducer {

    /** Begins a new bounded step bound to `state.latestSnapId`. Refuses if paused, stopped, or unreconciled. */
    fun startStep(
        state: PhoneUseHudState,
        tier: ControlLadderTier,
        summary: String,
        requiresSnapshot: Boolean = true,
    ): PhoneUseHudState {
        if (state.lifecycle != HudLifecycleState.RUNNING) return state
        if (state.reconciliationRequired) return state
        if (state.usedOps >= state.maxOps) return state
        val sanitizedSummary = AntiSlopPolicy.stripCannedAckPrefix(summary)
        if (sanitizedSummary.isEmpty()) return state

        val nextId = (state.steps.maxOfOrNull { it.id } ?: 0) + 1
        val step = PhoneUseStep(
            id = nextId,
            tier = tier,
            summary = sanitizedSummary,
            boundSnapId = state.latestSnapId,
            readbackSnapId = null,
            requiresSnapshot = requiresSnapshot,
            status = StepReadbackStatus.PENDING,
        )
        return state.copy(
            activeTier = tier,
            steps = state.steps + step,
        )
    }

    /**
     * Completes a pending step ONLY when observed post-action readback advances strictly
     * beyond the step's `boundSnapId` (honoring `spec/app/control/index.md` invariant #2).
     */
    fun verifyStepReadback(
        state: PhoneUseHudState,
        stepId: Int,
        observedReadbackSnapId: Int,
    ): PhoneUseHudState {
        if (state.lifecycle != HudLifecycleState.RUNNING) return state
        val target = state.steps.firstOrNull { it.id == stepId } ?: return state
        if (target.status != StepReadbackStatus.PENDING) return state

        val staleReadback = target.requiresSnapshot && observedReadbackSnapId <= target.boundSnapId
        if (staleReadback) {
            val blockedSteps = state.steps.map { step ->
                if (step.id == stepId) {
                    step.copy(
                        readbackSnapId = observedReadbackSnapId,
                        status = StepReadbackStatus.BLOCKED_STALE_READBACK,
                    )
                } else {
                    step
                }
            }
            return state.copy(steps = blockedSteps)
        }

        val updatedSteps = state.steps.map { step ->
            if (step.id == stepId) {
                step.copy(
                    readbackSnapId = observedReadbackSnapId,
                    status = StepReadbackStatus.VERIFIED,
                )
            } else {
                step
            }
        }
        return state.copy(
            usedOps = (state.usedOps + 1).coerceAtMost(state.maxOps),
            latestSnapId = maxOf(state.latestSnapId, observedReadbackSnapId),
            steps = updatedSteps,
        )
    }

    /**
     * Triggers a mandatory human takeover pause (Sign-in / Payment / Permission / Protected).
     * Automatically surfaces a headless `VIRTUAL_DISPLAY` session to `FOREGROUND` (`displayId = 0`)
     * and marks `reconciliationRequired = true` so no blind retry can happen.
     */
    fun triggerTakeover(
        state: PhoneUseHudState,
        trigger: TakeoverTrigger,
    ): PhoneUseHudState {
        if (trigger == TakeoverTrigger.NONE) return state
        if (state.lifecycle == HudLifecycleState.STOPPED) return state

        val updatedSteps = state.steps.map { step ->
            if (step.status == StepReadbackStatus.PENDING) {
                step.copy(status = StepReadbackStatus.PAUSED_FOR_TAKEOVER)
            } else {
                step
            }
        }
        return state.copy(
            lifecycle = HudLifecycleState.PAUSED_FOR_TAKEOVER,
            surface = ExecutionSurface.FOREGROUND,
            displayId = PhoneUseHudState.FOREGROUND_DISPLAY_ID,
            reconciliationRequired = true,
            takeoverTrigger = trigger,
            takeoverCardExpanded = true,
            ownerInControl = false,
            steps = updatedSteps,
        )
    }

    /** Owner accepts takeover to interact directly in the foreground while keeping automation halted. */
    fun ownerTakeOver(state: PhoneUseHudState): PhoneUseHudState {
        if (state.lifecycle != HudLifecycleState.PAUSED_FOR_TAKEOVER) return state
        return state.copy(
            surface = ExecutionSurface.FOREGROUND,
            displayId = PhoneUseHudState.FOREGROUND_DISPLAY_ID,
            reconciliationRequired = true,
            ownerInControl = true,
            takeoverCardExpanded = true,
        )
    }

    /**
     * Reconciles state with a fresh post-takeover snapshot (`freshSnapId > latestSnapId`)
     * and resumes execution on the chosen surface (`VIRTUAL_DISPLAY` or `FOREGROUND`).
     */
    fun reconcileAndResume(
        state: PhoneUseHudState,
        freshSnapId: Int,
        targetSurface: ExecutionSurface = ExecutionSurface.VIRTUAL_DISPLAY,
        virtualDisplayId: Int = PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID,
    ): PhoneUseHudState {
        if (state.lifecycle != HudLifecycleState.PAUSED_FOR_TAKEOVER) return state
        if (freshSnapId <= state.latestSnapId) return state
        val resolvedDisplayId = when (targetSurface) {
            ExecutionSurface.VIRTUAL_DISPLAY -> virtualDisplayId.coerceAtLeast(1)
            ExecutionSurface.FOREGROUND -> PhoneUseHudState.FOREGROUND_DISPLAY_ID
        }
        return state.copy(
            lifecycle = HudLifecycleState.RUNNING,
            surface = targetSurface,
            displayId = resolvedDisplayId,
            latestSnapId = freshSnapId,
            reconciliationRequired = false,
            takeoverTrigger = TakeoverTrigger.NONE,
            takeoverCardExpanded = false,
            ownerInControl = false,
        )
    }

    /**
     * Switches between headless VirtualDisplay and visible Foreground execution while running.
     * Refuses moving back to VirtualDisplay while paused for human takeover.
     */
    fun switchSurface(
        state: PhoneUseHudState,
        targetSurface: ExecutionSurface,
        virtualDisplayId: Int = PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID,
    ): PhoneUseHudState {
        if (state.lifecycle == HudLifecycleState.STOPPED) return state
        if (state.lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER &&
            targetSurface == ExecutionSurface.VIRTUAL_DISPLAY
        ) {
            return state
        }
        val nextDisplayId = when (targetSurface) {
            ExecutionSurface.VIRTUAL_DISPLAY -> virtualDisplayId.coerceAtLeast(1)
            ExecutionSurface.FOREGROUND -> PhoneUseHudState.FOREGROUND_DISPLAY_ID
        }
        return state.copy(
            surface = targetSurface,
            displayId = nextDisplayId,
        )
    }

    /**
     * Instant one-tap kill switch: halts actuation, releases any owned VirtualDisplay,
     * and revokes the active lease immediately.
     */
    fun instantStop(state: PhoneUseHudState): PhoneUseHudState = state.copy(
        lifecycle = HudLifecycleState.STOPPED,
        surface = ExecutionSurface.FOREGROUND,
        displayId = PhoneUseHudState.FOREGROUND_DISPLAY_ID,
        reconciliationRequired = false,
        takeoverTrigger = TakeoverTrigger.NONE,
        takeoverCardExpanded = false,
        ownerInControl = false,
    )

    /** Restarts a fresh demo lease after an instant Stop so emulator testers can replay flows. */
    fun restartFreshLease(
        state: PhoneUseHudState,
        surface: ExecutionSurface = ExecutionSurface.VIRTUAL_DISPLAY,
    ): PhoneUseHudState {
        val nextSnap = state.latestSnapId + 1
        return PhoneUseHudState.runningVirtualDisplay(
            targetAppName = state.targetAppName,
            targetPackage = state.targetPackage,
            maxOps = state.maxOps,
            initialSnapId = nextSnap,
        ).copy(
            sessionId = state.sessionId + 1,
            surface = surface,
            displayId = if (surface == ExecutionSurface.VIRTUAL_DISPLAY) {
                PhoneUseHudState.DEFAULT_VIRTUAL_DISPLAY_ID
            } else {
                PhoneUseHudState.FOREGROUND_DISPLAY_ID
            },
            activeTab = state.activeTab,
        )
    }

    fun toggleSheetExpanded(state: PhoneUseHudState): PhoneUseHudState =
        state.copy(sheetExpanded = !state.sheetExpanded)

    fun toggleTakeoverCard(state: PhoneUseHudState): PhoneUseHudState {
        if (state.lifecycle == HudLifecycleState.STOPPED) return state
        return if (state.lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER) {
            state.copy(takeoverCardExpanded = !state.takeoverCardExpanded)
        } else {
            triggerTakeover(state, TakeoverTrigger.SIGN_IN)
        }
    }

    fun selectTab(state: PhoneUseHudState, tab: HudSheetTab): PhoneUseHudState =
        state.copy(activeTab = tab, sheetExpanded = true)
}
