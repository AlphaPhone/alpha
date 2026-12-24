package ai.alphacompute.os.overlay.model

import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import ai.alphacompute.os.overlay.ipc.OverlayHudTransport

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
    VIRTUAL_DISPLAY("Phone Use - VirtualDisplay", "VirtualDisplay"),
    FOREGROUND("Phone Use - Foreground", "Foreground"),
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

/** Verification status for each executed Phone Use step (spec/app/control/index.md invariant #2). */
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
    val brokerConnected: Boolean = false,
    val digestLoaded: Boolean = false,
    val digestPartial: Boolean = false,
    val digestError: String? = null,
    val actionError: String? = null,
    val takeoverId: String? = null,
) {
    val digestVisible: Boolean
        get() = sheetExpanded && activeTab == HudSheetTab.NOTIFICATION_DIGEST

    val canTakeOver: Boolean
        get() = brokerConnected && lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER && takeoverId != null

    val canResume: Boolean
        get() = canTakeOver && ownerInControl && !reconciliationRequired


    /** Top floating pill title always reflects the live surface or halted/idle status cleanly. */
    val statusPillTitle: String
        get() = when (lifecycle) {
            HudLifecycleState.STOPPED -> "Phone Use - Stopped"
            HudLifecycleState.IDLE ->
                if (brokerConnected) "Phone Use - Idle" else "Phone Use - Disconnected"
            HudLifecycleState.PAUSED_FOR_TAKEOVER ->
                if (ownerInControl) "Owner in control - ${surface.shortLabel}"
                else surface.pillLabel
            HudLifecycleState.RUNNING -> surface.pillLabel
        }

    /** Subtitle under the top floating pill summarizing honest live session status. */
    val statusPillSubtitle: String
        get() = when (lifecycle) {
            HudLifecycleState.IDLE ->
                if (brokerConnected) "No active Phone Use lease" else "Alpha Core is not connected"
            HudLifecycleState.STOPPED ->
                if (targetAppName.isNotBlank()) "$targetAppName - Lease revoked" else "Lease revoked"
            HudLifecycleState.RUNNING, HudLifecycleState.PAUSED_FOR_TAKEOVER -> {
                val appLabel = targetAppName.ifBlank { "Active app" }
                val stepLabel = if (maxOps > 0) "$usedOps/$maxOps steps" else "$usedOps steps"
                "$appLabel - $stepLabel - ${activeTier.displayName}"
            }
        }

    /** True when the red instant-Stop pill is actionable (spec/app/control/overlay.md `canHalt`). */
    val canStop: Boolean
        get() = lifecycle == HudLifecycleState.RUNNING || lifecycle == HudLifecycleState.PAUSED_FOR_TAKEOVER

    companion object {
        const val DEFAULT_VIRTUAL_DISPLAY_ID: Int = 2
        const val FOREGROUND_DISPLAY_ID: Int = 0

        /** Honest idle initial state before Alpha Core reports a live control lease or notifications. */
        fun idleState(
            initialTab: HudSheetTab = HudSheetTab.PHONE_USE,
            brokerConnected: Boolean = false,
        ): PhoneUseHudState = PhoneUseHudState(
            sessionId = 0,
            targetAppName = "",
            targetPackage = "",
            surface = ExecutionSurface.FOREGROUND,
            displayId = FOREGROUND_DISPLAY_ID,
            activeTier = ControlLadderTier.DIRECT_OS,
            lifecycle = HudLifecycleState.IDLE,
            usedOps = 0,
            maxOps = 0,
            latestSnapId = 0,
            reconciliationRequired = false,
            takeoverTrigger = TakeoverTrigger.NONE,
            takeoverCardExpanded = false,
            ownerInControl = false,
            sheetExpanded = true,
            activeTab = initialTab,
            steps = emptyList(),
            digestEntries = emptyList(),
            brokerConnected = brokerConnected,
            digestLoaded = false,
            digestError = null,
            actionError = null,
        )
    }
}

/**
 * Pure deterministic reducer for the Phone Use Live HUD enforcing:
 * - Bounded lease ops (`usedOps < maxOps`).
 * - Observed post-action readback (`readbackSnapId > boundSnapId`) before marking UI steps verified.
 * - Mandatory foreground surfacing & reconciliation flag on human takeover triggers.
 * - Instant one-tap Stop kill-switch releasing any VirtualDisplay immediately.
 * - Honest live broker connection, control-action error, and notification digest updates.
 */
object PhoneUseHudReducer {
    internal const val REFRESH_ERROR: String = "Could not refresh Phone Use status."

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
        if (state.lifecycle == HudLifecycleState.STOPPED || state.lifecycle == HudLifecycleState.IDLE) return state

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
            takeoverId = null,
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
            actionError = null,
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
            takeoverId = null,
            takeoverCardExpanded = false,
            ownerInControl = false,
            actionError = null,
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
        if (state.lifecycle == HudLifecycleState.STOPPED || state.lifecycle == HudLifecycleState.IDLE) return state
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
        takeoverId = null,
        takeoverCardExpanded = false,
        ownerInControl = false,
        actionError = null,
    )

    fun setBrokerConnected(state: PhoneUseHudState, connected: Boolean): PhoneUseHudState =
        if (connected) {
            state.copy(brokerConnected = true)
        } else {
            state.copy(
                brokerConnected = false,
                ownerInControl = false,
                takeoverId = null,
                digestEntries = emptyList(),
                digestLoaded = false,
                digestPartial = false,
                digestError = null,
            )
        }

    fun applyNotificationsFeedOutcome(
        state: PhoneUseHudState,
        outcome: AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome,
    ): PhoneUseHudState = when (outcome) {
        is AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Loaded -> state.copy(
            digestEntries = outcome.entries,
            digestLoaded = true,
            digestPartial = outcome.partial,
            digestError = null,
        )
        is AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable -> state.copy(
            digestEntries = emptyList(),
            digestLoaded = false,
            digestPartial = false,
            digestError = outcome.reason,
        )
        is AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed -> state.copy(
            digestEntries = emptyList(),
            digestLoaded = false,
            digestPartial = false,
            digestError = outcome.message,
        )
    }

    fun applyActionError(state: PhoneUseHudState, error: String?): PhoneUseHudState =
        state.copy(actionError = error)

    suspend fun refreshControlState(
        transport: OverlayHudTransport,
        resolveAppLabel: (String) -> String? = { null },
        updateState: ((PhoneUseHudState) -> PhoneUseHudState) -> Unit,
    ) {
        val snapshot = transport.fetchControlState()
        if (snapshot == null) {
            updateState { current ->
                current.copy(
                    takeoverId = null,
                    ownerInControl = false,
                    actionError = current.actionError ?: REFRESH_ERROR,
                )
            }
            return
        }
        val label = resolveAppLabel(snapshot.packageName)
        updateState { current ->
            AlphaOverlayBrokerProtocol.applyControlSnapshot(
                current = current,
                snapshot = snapshot,
                resolvedAppLabel = label,
            )
        }
    }

    suspend fun refreshNotificationsDigest(
        transport: OverlayHudTransport,
        updateState: ((PhoneUseHudState) -> PhoneUseHudState) -> Unit,
    ) {
        val outcome = transport.fetchNotificationsFeed()
        updateState { current ->
            if (current.digestVisible) applyNotificationsFeedOutcome(current, outcome) else clearDigest(current)
        }
    }

    suspend fun executeControlStop(
        transport: OverlayHudTransport,
        reason: String = AlphaOverlayBrokerProtocol.DEFAULT_STOP_REASON,
        resolveAppLabel: (String) -> String? = { null },
        updateState: ((PhoneUseHudState) -> PhoneUseHudState) -> Unit,
    ) {
        when (val outcome = transport.sendControlStop(reason)) {
            is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted -> {
                val snapshot = outcome.snapshot
                if (snapshot != null) {
                    val label = resolveAppLabel(snapshot.packageName)
                    updateState { current ->
                        AlphaOverlayBrokerProtocol.applyControlSnapshot(
                            current = applyActionError(current, null),
                            snapshot = snapshot,
                            resolvedAppLabel = label,
                        )
                    }
                } else {
                    updateState { current -> instantStop(current) }
                    refreshControlState(transport, resolveAppLabel, updateState)
                }
            }
            is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable -> {
                updateState { current -> applyActionError(current, outcome.reason) }
                refreshControlState(transport, resolveAppLabel, updateState)
            }
            is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected -> {
                refreshControlState(transport, resolveAppLabel, updateState)
                updateState { current -> applyActionError(current, outcome.message) }
            }
        }
    }

    suspend fun executeControlResume(
        transport: OverlayHudTransport,
        takeoverId: String,
        resolveAppLabel: (String) -> String? = { null },
        updateState: ((PhoneUseHudState) -> PhoneUseHudState) -> Unit,
    ) {
        when (val outcome = transport.sendControlResume(takeoverId)) {
            is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted -> {
                val snapshot = outcome.snapshot
                if (snapshot != null) {
                    val label = resolveAppLabel(snapshot.packageName)
                    updateState { current ->
                        AlphaOverlayBrokerProtocol.applyControlSnapshot(
                            current = applyActionError(current, null),
                            snapshot = snapshot,
                            resolvedAppLabel = label,
                        )
                    }
                } else {
                    updateState { current -> applyActionError(current, null) }
                    refreshControlState(transport, resolveAppLabel, updateState)
                }
            }
            is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable -> {
                updateState { current -> applyActionError(current, outcome.reason) }
            }
            is AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected -> {
                refreshControlState(transport, resolveAppLabel, updateState)
                updateState { current -> applyActionError(current, outcome.message) }
            }
        }
    }

    fun clearDigest(state: PhoneUseHudState): PhoneUseHudState =
        state.copy(digestEntries = emptyList(), digestLoaded = false, digestPartial = false, digestError = null)

    fun toggleSheetExpanded(state: PhoneUseHudState): PhoneUseHudState =
        if (state.sheetExpanded) clearDigest(state).copy(sheetExpanded = false) else state.copy(sheetExpanded = true)

    fun toggleTakeoverCard(state: PhoneUseHudState): PhoneUseHudState {
        if (state.lifecycle != HudLifecycleState.PAUSED_FOR_TAKEOVER) return state
        return state.copy(takeoverCardExpanded = !state.takeoverCardExpanded)
    }

    fun selectTab(state: PhoneUseHudState, tab: HudSheetTab): PhoneUseHudState =
        (if (tab == HudSheetTab.NOTIFICATION_DIGEST) state else clearDigest(state))
            .copy(activeTab = tab, sheetExpanded = true)
}
