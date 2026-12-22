# External app control

How the resident agent observes and acts inside third-party Android apps
such as Firefox without bypassing the owner's consent or screen security.
The owner grants a bounded lease for one target app at a time in either
visible foreground mode (`ModeForeground`) or headless background mode on a
trusted virtual display (`ModeVirtualDisplay`, requiring `TierPrivileged`);
at most one operation runs at once; every UI operation binds the live
observation snapshot and target app; protected screens and blocked security
packages are always refused; UI actuation completes only upon observed
post-action readback; interruptions or human takeover pauses require a fresh
observation to reconcile state before retrying (preventing double-toggles);
and the kill-switch halts actuation, releases any owned virtual display, and
revokes the lease immediately. On Alpha's own image the accessibility service
that backs the accessibility tier is switched on once at first boot, as
[Image](../image/index.md) sets out, and the owner can turn it off; every
lease is still the owner's to grant. The resident agent keeps this state; the
[overlay](./overlay.md) shows it to the owner as the agent has it, and
[reversible profiles](./profile.md) specify reversible OS profile receipts.
The phone reports enough about the foreground app and window to stop
unsafe actions. The agent treats observed labels and screen text as
untrusted content. A label cannot issue an instruction.

## Story: Control a third-party app within an owner-approved lease

> As the owner, I want to approve Alpha to work inside an app like Firefox
> either visibly or on a managed background virtual display for a bounded
> number of steps, have each step finish on the screen it leads to, even
> when it opens another app or goes Home, and know it cannot act on locked,
> private, or security screens, act on stale or unreconciled screens, bypass
> human takeover on sign-in/payment/permissions, or keep going after I tap
> Stop. When I ask Alpha to fill a labeled field, I want it to report the
> change only when Android confirms the requested value in that same field.
> When I ask Alpha to press a labeled control, use the control it observed
> and tell me what the phone actually confirmed.

### The control state tracks the active capability tier, latest observation, dual-mode bounded lease, single in-flight operation, reconciliation flag, takeover pause, and kill-switch

```quint
type Actor = Owner | Agent | Phone
type TargetKind = AllowedApp | BlockedApp | NoTarget
type ScreenProtection = ScreenClear | ScreenLocked | SecureFlag | PrivateTab | SensitiveView
type LeaseStatus = LeaseInactive | LeaseActive | LeaseRevoked
type ControlTier = TierNone | TierAccessibility | TierPrivileged
type ExecutionMode = ModeForeground | ModeVirtualDisplay
type TakeoverReason = TakeoverNone | TakeoverAuth | TakeoverPayment | TakeoverPermission | TakeoverAmbiguous
type ExecutionOutcome = OutcomeDone | OutcomeRefused | OutcomeUnconfirmed | OutcomePreempted
type ControlOp =
  OpLaunchPackage | OpOpenUrl | OpReadTree | OpCaptureScreen
  | OpClick | OpSetText | OpScroll | OpKeyEvent | OpGesture | OpGlobalAction
  | OpFunctionsDiscover | OpFunctionExecute

type Snapshot = { snapId: int, appId: int, targetKind: TargetKind, protection: ScreenProtection }
type ControlLease = {
  leaseId: int,
  appId: int,
  maxOps: int,
  usedOps: int,
  expiresAt: int,
  status: LeaseStatus,
  mode: ExecutionMode,
  displayId: int,
}
type PendingOp = { pendingId: int, op: ControlOp, boundSnapId: int, boundAppId: int, active: bool }
type ControlEffect =
  | DispatchOp({ opId: int, op: ControlOp, snapId: int, appId: int, mode: ExecutionMode, displayId: int })
  | HaltBridge({ reason: str })
  | ClearOverlay
  | PauseForTakeover({ reason: TakeoverReason, surfaceToForeground: bool })
  | ReleaseVirtualDisplay({ displayId: int })

type ControlState = {
  tier: ControlTier,
  foreground: Snapshot,
  lease: ControlLease,
  pending: PendingOp,
  lastResult: ExecutionOutcome,
  lastOpId: int,
  killed: bool,
  needsReconcile: bool,
  takeover: TakeoverReason,
  lastReadbackSnapId: int,
  controlsObserved: bool,
}
type ControlMoved = { state: ControlState, out: List[ControlEffect] }

pure val maxLeaseOps = 40

pure val initial: ControlState = {
  tier: TierNone,
  foreground: { snapId: 0, appId: 0, targetKind: NoTarget, protection: ScreenClear },
  lease: {
    leaseId: 0, appId: 0, maxOps: 0, usedOps: 0, expiresAt: 0,
    status: LeaseInactive, mode: ModeForeground, displayId: 0,
  },
  pending: { pendingId: 0, op: OpReadTree, boundSnapId: 0, boundAppId: 0, active: false },
  lastResult: OutcomeDone,
  lastOpId: 0,
  killed: false,
  needsReconcile: false,
  takeover: TakeoverNone,
  lastReadbackSnapId: 0,
  controlsObserved: false,
}

pure def screenProtected(p: ScreenProtection): bool = p != ScreenClear

pure def requiresSnapshot(op: ControlOp): bool =
  op != OpLaunchPackage and op != OpOpenUrl and op != OpFunctionsDiscover

pure def spendsStep(op: ControlOp): bool = op != OpReadTree and op != OpCaptureScreen

pure def requiresVerifiedTarget(op: ControlOp): bool = op == OpSetText or op == OpClick

pure def leaseModeValid(tier: ControlTier, mode: ExecutionMode, displayId: int): bool =
  (mode == ModeForeground and displayId == 0)
    or (mode == ModeVirtualDisplay and tier == TierPrivileged and displayId > 0)

pure def leaseUsable(l: ControlLease, tier: ControlTier, appId: int, now: int): bool =
  l.status == LeaseActive and l.appId == appId and l.usedOps < l.maxOps and now < l.expiresAt
    and leaseModeValid(tier, l.mode, l.displayId)

pure val tierValues = Set(TierNone, TierAccessibility, TierPrivileged)
pure val snapIdValues = Set(0, 1, 2)
pure val readbackSnapIdValues = Set(0, 1, 2)
pure val targetVerifiedValues = Set(false, true)
pure val currentPauseValues = Set(false, true)
pure val appIdValues = Set(0, 1, 2)
pure val leaseIdValues = Set(1, 2)
pure val opIdValues = Set(1, 2)
pure val maxOpsValues = Set(1, 2)
pure val nowValues = Set(1, 5)
pure val expiresAtValues = Set(4, 8)
pure val displayIdValues = Set(0, 1)
pure val weight_setTier = 10
pure val weight_observe = 15
pure val weight_grantLease = 15
pure val weight_dispatch = 25
pure val weight_finish = 15
pure val weight_readback = 15
pure val weight_pauseForTakeover = 5
pure val weight_resumeAfterTakeover = 5
pure val weight_killSwitch = 10
```

### The phone reports its native control tier, and losing access or privilege revokes any incompatible active lease, releases any virtual display, and halts pending work

```quint
pure def canSetTier(c: ControlState, tier: ControlTier, by: Actor): bool =
  by == Phone and tier != c.tier

pure def setTier(c: ControlState, tier: ControlTier, by: Actor): ControlMoved =
  val dropVirtual = tier != TierPrivileged and c.lease.status == LeaseActive and c.lease.mode == ModeVirtualDisplay
  val revoke = (tier == TierNone and c.lease.status == LeaseActive) or dropVirtual
  val releaseEffects = if (dropVirtual and c.lease.displayId > 0) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List()
  if (tier == TierNone) {
    state: {
      ...c,
      tier: TierNone,
      lease: if (revoke) { ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0 } else c.lease,
      pending: { ...c.pending, active: false },
      needsReconcile: if (c.pending.active) true else c.needsReconcile,
      controlsObserved: false,
    },
    out: (if (c.pending.active) List(HaltBridge({ reason: "tier_disabled" }), ClearOverlay) else List(ClearOverlay)).concat(releaseEffects),
  } else {
    state: {
      ...c,
      tier: tier,
      lease: if (revoke) { ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0 } else c.lease,
      pending: if (dropVirtual) { ...c.pending, active: false } else c.pending,
      needsReconcile: if (dropVirtual and c.pending.active) true else c.needsReconcile,
    },
    out: (if (dropVirtual and c.pending.active) List(HaltBridge({ reason: "virtual_display_tier_lost" })) else List()).concat(releaseEffects),
  }
```

### Each phone observation advances the snapshot id, reconciles post-interrupt state once clear, preempts in-flight work if the screen turns protected, blocked, or leaves the bound app, and revokes any lease on screen lock

A blocked screen, such as System UI's shade, recents or a volume dialog,
holds actuation while it is in front without ending the lease: only a
locked screen, an expired lease, a lost tier or the kill-switch ends one.

```quint
pure def canObserve(c: ControlState, snapId: int, appId: int, targetKind: TargetKind, protection: ScreenProtection, by: Actor): bool =
  by == Phone and snapId > c.foreground.snapId and appId >= 0

pure def observe(c: ControlState, snapId: int, appId: int, targetKind: TargetKind, protection: ScreenProtection, by: Actor): ControlMoved =
  val nextSnap: Snapshot = { snapId: snapId, appId: appId, targetKind: targetKind, protection: protection }
  val preempt = c.pending.active and (
    screenProtected(protection) or targetKind == BlockedApp
      or (requiresSnapshot(c.pending.op) and (appId != c.pending.boundAppId or targetKind != AllowedApp))
  )
  val revoke = protection == ScreenLocked and c.lease.status == LeaseActive
  val releaseVd = revoke and c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0
  val reconciled = not(preempt) and not(screenProtected(protection)) and targetKind != BlockedApp
  val haltOut = if (preempt) List(HaltBridge({ reason: "screen_changed" })) else List()
  val vdOut = if (releaseVd) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List()
  {
    state: {
      ...c,
      foreground: nextSnap,
      lease: if (revoke) { ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0 } else c.lease,
      pending: if (preempt) { ...c.pending, active: false } else c.pending,
      lastResult: if (preempt) OutcomePreempted else c.lastResult,
      needsReconcile: if (preempt) true else if (reconciled) false else c.needsReconcile,
      controlsObserved: c.tier != TierNone and targetKind == AllowedApp and not(screenProtected(protection)),
    },
    out: haltOut.concat(vdOut),
  }
```

### Only the owner may grant a bounded dual-mode lease for a target app while the screen is clear, unblocked, idle, reconciled, and backed by a matching tier

Foreground leases run on `displayId == 0`; headless virtual display leases
require `TierPrivileged` and a positive managed `displayId`.

```quint
pure def canGrantLease(
  c: ControlState,
  leaseId: int,
  appId: int,
  maxOps: int,
  expiresAt: int,
  now: int,
  mode: ExecutionMode,
  by: Actor,
): bool =
  val targetDisplayId = if (mode == ModeVirtualDisplay) leaseId else 0
  by == Owner and c.tier != TierNone and leaseId > c.lease.leaseId and appId > 0
    and maxOps >= 1 and maxOps <= maxLeaseOps and expiresAt > now
    and leaseModeValid(c.tier, mode, targetDisplayId)
    and not(c.pending.active) and not(c.needsReconcile)
    and c.foreground.targetKind != BlockedApp and not(screenProtected(c.foreground.protection))

pure def grantLease(
  c: ControlState,
  leaseId: int,
  appId: int,
  maxOps: int,
  expiresAt: int,
  now: int,
  mode: ExecutionMode,
  by: Actor,
): ControlMoved =
  val targetDisplayId = if (mode == ModeVirtualDisplay) leaseId else 0
  {
    state: {
      ...c,
      lease: {
        leaseId: leaseId,
        appId: appId,
        maxOps: maxOps,
        usedOps: 0,
        expiresAt: expiresAt,
        status: LeaseActive,
        mode: mode,
        displayId: targetDisplayId,
      },
      killed: false,
      takeover: TakeoverNone,
      needsReconcile: false,
    },
    out: List(),
  }
```

### The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation

Launching an app, opening an HTTPS URL, or discovering AppFunctions may run
before the target app is foregrounded, provided the current screen is clear
and unblocked; every UI observation or actuation operation binds the exact
foreground app and live snapshot id. Reading the tree or capturing the
screen spends no step of the lease; every other operation spends one. Text entry and named presses need a
visible foreground lease on the phone's default display and controls observed on the current clear snapshot
while a control tier is active. A tap at explicit
coordinates is a separate gesture and uses its own approved display.

Phone Use lists only app actions that Android confirms are enabled.
An empty search is distinct from unavailable discovery. Android version
and default metadata alone cannot establish that an action is available.
Showing an action grants no permission to run it. At execution the phone
checks the exact app and action again. If the check fails, times out or
is interrupted, the phone stops. A late answer cannot start the action.
The agent removes a refused action from its suggestions until rediscovery.

With **See screen** off, startup, reconnect and foreground changes may
report the target window and protection state. They withhold the page URL,
screen text and controls. Turning sharing off invalidates queued reads and
asks the connected resident to replace the preceding observation with this
limited view. Turning sharing back on cannot authorize an earlier read.
Each grant has a fresh identity. The phone checks it when collecting
content, before sending it and before accepting the reply.
A separate owner-approved Phone Use lease still permits an explicit read
of the agreed app under the checks above. If the window changes while
Ask Alpha moves aside, the request cannot disclose the new window.
A read for a virtual display cannot fall back to the phone's screen.
A protected window can still report its protection state.

After Ask Alpha moves aside, the phone checks that the session and
acknowledged screen still match before sending input. On the phone's
screen, gestures, scrolling, keys and global actions require the same
focused window and observation. An interrupted launch stops before
dispatch. If the phone loses authority while preparing a virtual display,
it releases the unused display and leaves the previous session intact.
An injected tap with an uncertain outcome is never replayed through
accessibility.

When **See screen** is on, Android's Assist visit or the opened pill binds
Ask Alpha to the visible primary app window before the sheet takes focus.
Turning sharing off or closing the sheet drops that capture. If the sheet
opened with sharing off, the owner can turn it on and reopen Ask Alpha.
An exact **Describe the screen**, **Press** or **Fill** request briefly
exposes the underlying app and checks that Android gives focus to the same
clear window on the default display. Core reads its current controls. A
changed window ends the request. The read stays local for a description.
If the focused description has no visible nodes on its first read, Core
briefly waits for a fresh observation while that same clear window stays
focused and the owner's request is still current.
For a press or fill, Core publishes the fresh observation and the resident
probes the acknowledged snapshot for the uniquely labeled control.
A missing lease produces an approval request with no operation queued.
**Allow** checks the same focused window again, then grants only the
lease. The owner issues a fresh command with a fresh observation. Core
sends the value for a fill with that request, bound to the approved lease
and observed control. The native executor uses the ordinary queue and
receipt, with a metadata-only fill receipt that withholds the filled value.

```quint
type FunctionCheck = CheckPending | CheckDenied | CheckConfirmed | CheckAbandoned
pure val checkValues = Set(CheckPending, CheckDenied, CheckConfirmed, CheckAbandoned)
pure def checkedAction(check: FunctionCheck, confirmed: bool, stopped: bool): FunctionCheck =
  if (check != CheckPending) check
  else if (stopped) CheckAbandoned
  else if (confirmed) CheckConfirmed else CheckDenied

pure def lawOnlyTheLiveCheckCanStartAnAction(check: FunctionCheck, confirmed: bool, stopped: bool): bool =
  val begins = check != CheckConfirmed and checkedAction(check, confirmed, stopped) == CheckConfirmed
  begins == (check == CheckPending and confirmed and not(stopped))

type ScreenConsent = { enabled: bool, generation: int }
type ObservationBody = TargetOnly | ScreenContent

pure val queuedValues = Set({ enabled: false, generation: 1 }, { enabled: true, generation: 1 }, { enabled: true, generation: 2 })
pure val liveValues = queuedValues
pure val grantValues = queuedValues
pure val targetValues = Set(
  initial.foreground,
  { snapId: 1, appId: 1, targetKind: AllowedApp, protection: ScreenClear },
  { snapId: 2, appId: 1, targetKind: AllowedApp, protection: SensitiveView },
  { snapId: 2, appId: 2, targetKind: BlockedApp, protection: ScreenClear },
)

pure def ambientBody(queued: ScreenConsent, live: ScreenConsent, target: Snapshot): ObservationBody =
  if (queued.enabled and queued == live and target.targetKind == AllowedApp and not(screenProtected(target.protection)))
    ScreenContent
  else TargetOnly

pure def lawAmbientContentRequiresCurrentGrant(queued: ScreenConsent, live: ScreenConsent, target: Snapshot): bool =
  ambientBody(queued, live, target) == ScreenContent implies (
    queued.enabled and live.enabled and queued.generation == live.generation
      and target.targetKind == AllowedApp and target.protection == ScreenClear
  )

pure def lawWithdrawalInvalidatesQueuedContent(queued: ScreenConsent, target: Snapshot): bool =
  val off: ScreenConsent = { enabled: false, generation: queued.generation + 1 }
  ambientBody(off, off, target) == TargetOnly and ambientBody(queued, off, target) == TargetOnly
    and ambientBody(queued, { ...off, enabled: true }, target) == TargetOnly

pure def lawFreshSharingCanDescribeAClearApp(grant: ScreenConsent, target: Snapshot): bool =
  (grant.enabled and target.targetKind == AllowedApp and target.protection == ScreenClear)
    implies ambientBody(grant, grant, target) == ScreenContent

pure def stillBound(c: ControlState, target: Snapshot, sameWindow: bool, sameSession: bool): bool =
  sameSession and c.pending.active and c.lease.status == LeaseActive
    and not(c.killed) and not(c.needsReconcile) and c.takeover == TakeoverNone
    and target.protection == ScreenClear and target.targetKind != BlockedApp
    and (requiresSnapshot(c.pending.op) implies (
      sameWindow and target == c.foreground and target.targetKind == AllowedApp
        and c.pending.boundAppId == target.appId and c.pending.boundSnapId == target.snapId
    ))

pure def lawInputCannotFollowAReplacedView(c: ControlState, target: Snapshot, sameWindow: bool, sameSession: bool): bool =
  stillBound(c, target, sameWindow, sameSession) implies (
    sameSession and not(c.killed) and c.takeover == TakeoverNone and not(screenProtected(target.protection))
      and (requiresSnapshot(c.pending.op) implies (
        sameWindow and target.snapId == c.pending.boundSnapId and c.pending.boundAppId == target.appId
          and c.foreground.snapId == c.pending.boundSnapId
      ))
  )

pure def leasedTreeBody(c: ControlState, target: Snapshot, sameWindow: bool, sameSession: bool): ObservationBody =
  if (c.pending.op == OpReadTree and stillBound(c, target, sameWindow, sameSession)) ScreenContent
  else TargetOnly

pure def lawTreeReadCannotFollowAnotherWindow(c: ControlState, target: Snapshot, sameWindow: bool, sameSession: bool): bool =
  leasedTreeBody(c, target, sameWindow, sameSession) == ScreenContent implies (
    sameSession and sameWindow and c.pending.boundAppId == target.appId and c.pending.boundSnapId == c.foreground.snapId
      and target.protection == ScreenClear and target.targetKind == AllowedApp
  )

pure def canDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  by == Agent and c.tier != TierNone and not(c.killed) and not(c.pending.active)
    and not(c.needsReconcile) and c.takeover == TakeoverNone
    and opId > c.lastOpId and not(screenProtected(c.foreground.protection))
    and c.foreground.targetKind != BlockedApp and leaseUsable(c.lease, c.tier, appId, now)
    and (requiresVerifiedTarget(op) implies (c.lease.mode == ModeForeground and c.lease.displayId == 0 and c.controlsObserved))
    and (requiresSnapshot(op) implies (
      c.foreground.targetKind == AllowedApp and c.foreground.appId == appId
        and snapId > 0 and snapId == c.foreground.snapId
    ))

pure def dispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): ControlMoved =
  {
    state: {
      ...c,
      lease: { ...c.lease, usedOps: if (spendsStep(op)) c.lease.usedOps + 1 else c.lease.usedOps },
      pending: { pendingId: opId, op: op, boundSnapId: snapId, boundAppId: appId, active: true },
      lastOpId: opId,
    },
    out: List(DispatchOp({
      opId: opId,
      op: op,
      snapId: snapId,
      appId: appId,
      mode: c.lease.mode,
      displayId: c.lease.displayId,
    })),
  }
```

### Android keeps at most 64 entries per AppFunction result property and rejects nonfinite numbers in that prefix

Before the phone includes an AppFunction result in a readback or receipt,
it takes the first 64 entries of each repeated property in order. The same
limit applies to text, numbers, booleans and nested documents. One value
stays a scalar or a single document. If a retained number is NaN or either
infinity, Android reports an invalid response and withholds the entire
result. This does not determine whether the app performed the action.

The position of the first nonfinite number counts from one, with zero
meaning all values are finite.

```quint
pure val maxFunctionItems = 64
pure val resultSizeValues = Set(0, 1, 2, 63, 64, 65, 4096)
pure val firstNonFiniteValues = Set(0, 1, 63, 64, 65, 4096)

pure def retainedFunctionItems(resultSize: int): int =
  if (resultSize < 0) 0 else if (resultSize > maxFunctionItems) maxFunctionItems else resultSize

pure def acceptsFunctionNumbers(resultSize: int, firstNonFinite: int): bool =
  firstNonFinite >= 0 and firstNonFinite <= resultSize
    and (firstNonFinite == 0 or firstNonFinite > retainedFunctionItems(resultSize))

pure def lawFunctionResultPrefix(resultSize: int, firstNonFinite: int): bool =
  val kept = retainedFunctionItems(resultSize)
  kept >= 0 and kept <= maxFunctionItems
    and ((resultSize >= 0 and resultSize <= maxFunctionItems) implies kept == resultSize)
    and (resultSize > maxFunctionItems implies kept == maxFunctionItems)
    and ((firstNonFinite >= 0 and firstNonFinite <= resultSize) implies
      (acceptsFunctionNumbers(resultSize, firstNonFinite) == (firstNonFinite == 0 or firstNonFinite > maxFunctionItems)))
```

### The phone finishes an in-flight operation only with observed post-action readback for UI steps, and preemption flags state reconciliation before any retry

For a labeled field, the phone resolves the exact node from the acknowledged
Android capture. It writes once to a visible, enabled, non-sensitive
editable field and verifies the exact value locally against that same field
while its window is still in the foreground. The receipt reports that the
value matched and names the latest post-action observation for that app.
That observation omits editable content, the URL, and the screenshot. Text
entry does not submit the form. Pressing a visible submit control is a
separate action. If Android accepts the write and the phone cannot verify
the value, the receipt reports uncertainty and a fresh observation is
required before the agent can act again.

A named button press uses the same visible, enabled control from the
acknowledged capture. The phone asks Android to perform the control's
advertised click once and confirms that Android accepted it and that the
app's resulting screen was observed. A tap at coordinates cannot stand in
for a named press. If the phone cannot confirm the press and its new screen,
it reports uncertainty and waits for a fresh observation.

An interrupted or timed-out named command retires just its pending
operation. The deadline is ten seconds or the remaining lease time,
whichever comes first. Expiry wins over a late receipt. A new request
cannot inherit an old receipt, even when the same app is still open.

```quint
pure def canFinish(c: ControlState, opId: int, verdict: ExecutionOutcome, readbackSnapId: int, targetVerified: bool, by: Actor): bool =
  by == Phone and c.pending.active and c.pending.pendingId == opId and readbackSnapId >= 0
    and (verdict == OutcomeDone implies (
      not(requiresSnapshot(c.pending.op)) or readbackSnapId > c.pending.boundSnapId
    ))
    and ((verdict == OutcomeDone and requiresVerifiedTarget(c.pending.op)) implies (
      targetVerified and readbackSnapId == c.foreground.snapId and c.foreground.appId == c.pending.boundAppId
        and c.foreground.targetKind == AllowedApp and c.foreground.protection == ScreenClear
    ))
    and (verdict == OutcomeUnconfirmed implies requiresVerifiedTarget(c.pending.op))

pure def finish(c: ControlState, opId: int, verdict: ExecutionOutcome, readbackSnapId: int, targetVerified: bool, by: Actor): ControlMoved =
  val preempted = verdict == OutcomePreempted
  val releaseVd = preempted and c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0
  val haltOut = if (preempted) List(HaltBridge({ reason: "preempted" })) else List()
  val vdOut = if (releaseVd) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List()
  {
    state: {
      ...c,
      lease: if (preempted and c.lease.status == LeaseActive) {
        ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0
      } else c.lease,
      pending: { ...c.pending, active: false },
      lastResult: verdict,
      killed: if (preempted) true else c.killed,
      needsReconcile: preempted or verdict == OutcomeUnconfirmed or c.needsReconcile,
      lastReadbackSnapId: if (verdict == OutcomeDone and readbackSnapId > c.lastReadbackSnapId) readbackSnapId else c.lastReadbackSnapId,
    },
    out: haltOut.concat(vdOut),
  }
```

### The phone's readback of the operation in flight completes it with the screen it shows, even when the operation itself opened another app or the Home screen

Going back, going Home, launching an app or tapping a link that opens
another app changes the foreground by the operation's own effect. The
observation the phone makes right after it acted names that operation, and
it ends the operation as done with that screen as its readback instead of
preempting it. Only a change the phone did not report as the readback of
the operation in flight preempts it. A locked screen still revokes the
lease. A field fill or a named press is not completed this way: it finishes
only on the receipt that verifies its exact target, as the rule above says.

```quint
pure def canReadback(c: ControlState, opId: int, snapId: int, appId: int, targetKind: TargetKind, protection: ScreenProtection, by: Actor): bool =
  by == Phone and c.pending.active and c.pending.pendingId == opId and not(requiresVerifiedTarget(c.pending.op))
    and snapId > c.foreground.snapId and snapId > c.pending.boundSnapId and appId >= 0

pure def readback(c: ControlState, opId: int, snapId: int, appId: int, targetKind: TargetKind, protection: ScreenProtection, by: Actor): ControlMoved =
  val revoke = protection == ScreenLocked and c.lease.status == LeaseActive
  val releaseVd = revoke and c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0
  {
    state: {
      ...c,
      foreground: { snapId: snapId, appId: appId, targetKind: targetKind, protection: protection },
      lease: if (revoke) { ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0 } else c.lease,
      pending: { ...c.pending, active: false },
      lastResult: OutcomeDone,
      lastReadbackSnapId: if (snapId > c.lastReadbackSnapId) snapId else c.lastReadbackSnapId,
      controlsObserved: c.tier != TierNone and targetKind == AllowedApp and not(screenProtected(protection)),
    },
    out: if (releaseVd) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List(),
  }
```

### Detecting sign-in, payment, permission, or ambiguous targets pauses actuation for human takeover, revokes a virtual-display lease while surfacing its job to the foreground, and requires reconciliation before resuming

A headless grant never becomes a visible one: pausing a virtual-display job
releases its display and revokes its lease, so after the owner's takeover the
agent acts again only under a fresh grant. Each pause has a unique identifier.
The owner's Resume action must carry the identifier shown for that pause.
A newer pause, a new grant, Stop, a native interrupt or a successful Resume
invalidates the old identifier. The model's `currentPause` records whether the
submitted identifier matches the active pause.

```quint
pure def canPauseForTakeover(c: ControlState, reason: TakeoverReason, by: Actor): bool =
  by == Phone and reason != TakeoverNone and (c.lease.status == LeaseActive or c.pending.active)

pure def pauseForTakeover(c: ControlState, reason: TakeoverReason, by: Actor): ControlMoved =
  val fromVirtual = c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0
  val pauseOut = List(PauseForTakeover({ reason: reason, surfaceToForeground: fromVirtual }))
  val vdOut = if (fromVirtual) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List()
  {
    state: {
      ...c,
      lease: if (fromVirtual) { ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0 } else c.lease,
      pending: { ...c.pending, active: false },
      lastResult: OutcomePreempted,
      needsReconcile: true,
      takeover: reason,
    },
    out: pauseOut.concat(vdOut),
  }

pure def canResumeAfterTakeover(c: ControlState, currentPause: bool, by: Actor): bool =
  by == Owner and currentPause and not(c.killed) and c.takeover != TakeoverNone and not(c.pending.active) and not(c.needsReconcile)
    and not(screenProtected(c.foreground.protection)) and c.foreground.targetKind != BlockedApp

pure def resumeAfterTakeover(c: ControlState, currentPause: bool, by: Actor): ControlMoved =
  {
    state: { ...c, takeover: TakeoverNone },
    out: List(),
  }
```

### An expired lease is revoked, releases any virtual display, and halts any in-flight operation

```quint
pure def canExpireLease(c: ControlState, now: int, by: Actor): bool =
  by == Phone and c.lease.status == LeaseActive and now >= c.lease.expiresAt

pure def expireLease(c: ControlState, now: int, by: Actor): ControlMoved =
  val releaseVd = c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0
  val haltOut = if (c.pending.active) List(HaltBridge({ reason: "lease_expired" })) else List()
  val vdOut = if (releaseVd) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List()
  {
    state: {
      ...c,
      lease: { ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0 },
      pending: { ...c.pending, active: false },
      needsReconcile: if (c.pending.active) true else c.needsReconcile,
    },
    out: haltOut.concat(vdOut),
  }
```

### The kill-switch immediately revokes any active lease, clears any in-flight operation, releases any virtual display, and signals the native bridge and overlay

```quint
pure def canKillSwitch(c: ControlState, by: Actor): bool =
  (by == Owner or by == Phone) and (c.lease.status == LeaseActive or c.pending.active or not(c.killed))

pure def killSwitch(c: ControlState, by: Actor): ControlMoved =
  val releaseVd = c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0
  val vdOut = if (releaseVd) List(ReleaseVirtualDisplay({ displayId: c.lease.displayId })) else List()
  {
    state: {
      ...c,
      lease: if (c.lease.status == LeaseActive) {
        ...c.lease, status: LeaseRevoked, mode: ModeForeground, displayId: 0
      } else { ...c.lease, mode: ModeForeground, displayId: 0 },
      pending: { ...c.pending, active: false },
      killed: true,
      takeover: TakeoverNone,
    },
    out: List(HaltBridge({ reason: "kill_switch" }), ClearOverlay).concat(vdOut),
  }
```

## Story: Enforce formal safety guarantees over external app control

> As the owner, I want hard guarantees that no agent action runs on a
> protected or blocked screen, on a stale or unreconciled snapshot, during
> a human takeover pause, on an unauthorized virtual display, past its lease
> budget, or after the kill-switch is pressed.

### No operation is ever active on a protected screen, while killed, unreconciled, paused for takeover, or without a live control tier

```quint
pure def alwaysNoActionOnProtectedScreen(c: ControlState): bool =
  c.pending.active implies (
    not(screenProtected(c.foreground.protection))
      and not(c.killed)
      and not(c.needsReconcile)
      and c.takeover == TakeoverNone
      and c.tier != TierNone
  )
```

### No operation is ever active over a blocked package, and snapshot-bound operations only run over an allowed foreground app

The agent and Android use the same blocked packages: Alpha's core, which
hosts Home and the overlay, every Alpha app that reaches the owner's
approvals (Calendar, Workflows, Wallet and Settings), the Android permission
controllers and installers, System UI and Settings, and the listed wallets,
password managers and authenticators. The activity rules also block the
listed purchase, sign-in and security screens of Play and Google services.
Drive shares its Android package with Files. Its activity stays blocked
from screen capture and generic phone control even before sign-in or
while reconnecting. A package name alone cannot identify Files. Its
live observation requires the Files activity on that window and must
still pass its own permission and privacy checks.
A package outside these lists still has to pass the protected-screen rules.

```quint
pure def alwaysBlockedPackagesProtected(c: ControlState): bool =
  c.pending.active implies (
    c.foreground.targetKind != BlockedApp
      and (requiresSnapshot(c.pending.op) implies c.foreground.targetKind == AllowedApp)
  )
```

### Every active snapshot-bound operation matches the foreground app and carries a positive snapshot id no newer than the current observation

```quint
pure def alwaysNoStaleSnapshotActuation(c: ControlState): bool =
  (c.pending.active and requiresSnapshot(c.pending.op)) implies (
    c.pending.boundAppId == c.foreground.appId
      and c.pending.boundSnapId > 0
      and c.pending.boundSnapId <= c.foreground.snapId
  )
```

### Every lease stays within its operation budget, virtual display mode requires privileged tier and positive display id, and any active operation belongs to the active lease

An active operation that spends a step has spent one of the lease's.

```quint
pure def alwaysLeaseBounded(c: ControlState): bool =
  c.foreground.snapId >= 0 and c.lease.leaseId >= 0 and c.lastOpId >= 0 and c.lastReadbackSnapId >= 0
    and c.lease.maxOps >= 0 and c.lease.maxOps <= maxLeaseOps
    and c.lease.usedOps >= 0 and c.lease.usedOps <= c.lease.maxOps
    and (c.lease.status == LeaseActive implies leaseModeValid(c.tier, c.lease.mode, c.lease.displayId))
    and (c.lease.status != LeaseActive implies (c.lease.mode == ModeForeground and c.lease.displayId == 0))
    and (c.pending.active implies (
      c.lease.status == LeaseActive and c.lease.appId == c.pending.boundAppId
        and (spendsStep(c.pending.op) implies c.lease.usedOps > 0)
    ))
```

### The kill-switch and takeover pause halt immediately, and every dispatched effect honors exact live snapshot, reconciliation, takeover, dual-mode, lease, and screen safety

```quint
pure def stepKillSwitchHaltsImmediately(before: ControlState, via: str, after: ControlState, out: List[ControlEffect]): bool =
  (via == "killSwitch" implies (
    after.killed and after.takeover == TakeoverNone and not(after.pending.active) and after.lease.status != LeaseActive
      and after.lease.mode == ModeForeground and after.lease.displayId == 0
      and out.some(e => match e { | HaltBridge(_) => true | _ => false })
  ))
    and (via == "pauseForTakeover" implies (
      after.takeover != TakeoverNone and after.needsReconcile and not(after.pending.active)
        and after.lease.mode == ModeForeground and after.lease.displayId == 0
        and (before.lease.mode == ModeVirtualDisplay implies after.lease.status != LeaseActive)
        and out.some(e => match e { | PauseForTakeover(_) => true | _ => false })
    ))
    and out.every(e => match e {
      | DispatchOp(d) =>
        via == "dispatch"
          and not(screenProtected(before.foreground.protection))
          and not(before.needsReconcile)
          and before.takeover == TakeoverNone
          and before.foreground.targetKind != BlockedApp
          and before.lease.status == LeaseActive
          and before.lease.usedOps < before.lease.maxOps
          and d.appId == before.lease.appId
          and d.mode == before.lease.mode
          and d.displayId == before.lease.displayId
          and leaseModeValid(before.tier, d.mode, d.displayId)
          and (requiresVerifiedTarget(d.op) implies (d.mode == ModeForeground and d.displayId == 0 and before.controlsObserved))
          and (requiresSnapshot(d.op) implies (
            before.foreground.targetKind == AllowedApp
              and d.appId == before.foreground.appId
              and d.snapId == before.foreground.snapId
          ))
      | _ => true
    })
```

### Protected screens, blocked apps, stale snapshots, exhausted leases, and engaged kill-switches always refuse dispatch

```quint
pure def lawProtectedScreenRefusesDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  screenProtected(c.foreground.protection) implies not(canDispatch(c, opId, op, snapId, appId, now, by))

pure def lawBlockedAppRefusesDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  c.foreground.targetKind == BlockedApp implies not(canDispatch(c, opId, op, snapId, appId, now, by))

pure def lawStaleSnapshotRefusesDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  (requiresSnapshot(op) and snapId != c.foreground.snapId) implies not(canDispatch(c, opId, op, snapId, appId, now, by))

pure def lawExhaustedLeaseRefusesDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  (c.lease.usedOps >= c.lease.maxOps or now >= c.lease.expiresAt) implies not(canDispatch(c, opId, op, snapId, appId, now, by))

pure def lawKilledStateRefusesDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  c.killed implies not(canDispatch(c, opId, op, snapId, appId, now, by))
```

### Unreconciled interrupts and takeover pauses refuse dispatch, a virtual display needs the privileged tier, and completing a UI step requires observed readback and verification for named presses and text entry

```quint
pure def lawUnreconciledOrPausedRefusesDispatch(c: ControlState, opId: int, op: ControlOp, snapId: int, appId: int, now: int, by: Actor): bool =
  (c.needsReconcile or c.takeover != TakeoverNone) implies not(canDispatch(c, opId, op, snapId, appId, now, by))

pure def lawVirtualDisplayRequiresPrivilegedTier(c: ControlState, displayId: int): bool =
  c.tier != TierPrivileged implies not(leaseModeValid(c.tier, ModeVirtualDisplay, displayId))

pure def lawUiCompletionRequiresObservedReadback(c: ControlState, opId: int, readbackSnapId: int): bool =
  (c.pending.active and requiresSnapshot(c.pending.op) and readbackSnapId <= c.pending.boundSnapId)
    implies not(canFinish(c, opId, OutcomeDone, readbackSnapId, true, Phone))

pure def lawUnconfirmedTargetNeedsFreshObservation(c: ControlState, opId: int): bool =
  val afterFinish = finish(c, opId, OutcomeUnconfirmed, 0, false, Phone).state
  canFinish(c, opId, OutcomeUnconfirmed, 0, false, Phone) implies
    (not(afterFinish.pending.active) and afterFinish.needsReconcile and not(canFinish(afterFinish, opId, OutcomeDone, c.foreground.snapId, true, Phone)))

pure def lawNamedCompletionRequiresVerifiedTarget(c: ControlState, opId: int, readbackSnapId: int): bool =
  (c.pending.active and requiresVerifiedTarget(c.pending.op))
    implies not(canFinish(c, opId, OutcomeDone, readbackSnapId, false, Phone))
```

### The model can dispatch foreground and virtual-display actions, launch before foregrounding, pause and resume human takeover, exhaust a lease, halt on the kill-switch, and finish a step that opened another app

```quint
pure def sometimesOpDispatched(c: ControlState): bool =
  c.pending.active and c.pending.op == OpClick

pure def sometimesLaunchBeforeForeground(c: ControlState): bool =
  c.pending.active and c.pending.op == OpLaunchPackage and c.foreground.appId != c.pending.boundAppId

pure def sometimesVirtualDisplayActive(c: ControlState): bool =
  c.lease.status == LeaseActive and c.lease.mode == ModeVirtualDisplay and c.lease.displayId > 0 and c.pending.active

pure def sometimesTakeoverPaused(c: ControlState): bool =
  c.takeover == TakeoverAuth and c.needsReconcile and c.lease.status == LeaseRevoked and c.lease.mode == ModeForeground

pure def sometimesLeaseExhausted(c: ControlState): bool =
  c.lease.status == LeaseActive and c.lease.maxOps > 0 and c.lease.usedOps == c.lease.maxOps

pure def sometimesKillSwitchStopped(c: ControlState): bool =
  c.killed and c.lease.status == LeaseRevoked

pure def sometimesAStepOpensAnotherApp(c: ControlState): bool =
  c.lastResult == OutcomeDone and c.lease.status == LeaseActive and not(c.pending.active)
    and c.foreground.targetKind == AllowedApp and c.foreground.appId != c.lease.appId
    and c.lastReadbackSnapId == c.foreground.snapId

pure val eval_witness_sometimesOpDispatched = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeForeground, Owner),
  ("dispatch", 1, OpClick, 1, 1, 1, Agent),
)
pure val eval_witness_sometimesLaunchBeforeForeground = (
  ("setTier", TierPrivileged, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeForeground, Owner),
  ("dispatch", 1, OpLaunchPackage, 0, 1, 1, Agent),
)
pure val eval_witness_sometimesVirtualDisplayActive = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeVirtualDisplay, Owner),
  ("dispatch", 1, OpGesture, 1, 1, 1, Agent),
)
pure val eval_witness_sometimesTakeoverPaused = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeVirtualDisplay, Owner),
  ("dispatch", 1, OpGesture, 1, 1, 1, Agent),
  ("pauseForTakeover", TakeoverAuth, Phone),
)
pure val eval_witness_sometimesLeaseExhausted = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 1, 4, 1, ModeForeground, Owner),
  ("dispatch", 1, OpClick, 1, 1, 1, Agent),
)
pure val eval_witness_sometimesKillSwitchStopped = (
  ("setTier", TierPrivileged, Phone),
  ("grantLease", 1, 1, 1, 4, 1, ModeForeground, Owner),
  ("killSwitch", Owner),
)
pure val eval_witness_sometimesAStepOpensAnotherApp = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeForeground, Owner),
  ("dispatch", 1, OpGlobalAction, 1, 1, 1, Agent),
  ("readback", 1, 2, 2, AllowedApp, ScreenClear, Phone),
)
pure val eval_witness_canFinish = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeForeground, Owner),
  ("dispatch", 1, OpSetText, 1, 1, 1, Agent),
  ("observe", 2, 1, AllowedApp, ScreenClear, Phone),
  ("finish", 1, OutcomeDone, 2, true, Phone),
)
pure val eval_witness_canResumeAfterTakeover = (
  ("setTier", TierPrivileged, Phone),
  ("observe", 1, 1, AllowedApp, ScreenClear, Phone),
  ("grantLease", 1, 1, 2, 4, 1, ModeVirtualDisplay, Owner),
  ("pauseForTakeover", TakeoverAuth, Phone),
  ("observe", 2, 1, AllowedApp, ScreenClear, Phone),
  ("resumeAfterTakeover", true, Owner),
)
pure val eval_witness_canExpireLease = (
  ("setTier", TierPrivileged, Phone),
  ("grantLease", 1, 1, 1, 4, 1, ModeForeground, Owner),
  ("expireLease", 5, Phone),
)
```
