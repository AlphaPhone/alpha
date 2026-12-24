# Safari Co-Pilot

Safari Web Extension passive capture policy, active-tab on-device analysis, and
owner-approved Safari browser actions in Browser. Sensitive domains (banking,
auth, private sessions) are never passively captured or acted upon, and no
Safari browser action executes before the owner explicitly approves it.

## Story: Co-pilot Safari with privacy controls and owner-approved actions

> As the owner, I want Browser to show my Safari Web Extension status and
> captured pages, check my active Safari tab for hidden fees or conflicts on
> device, never capture sensitive banking or auth domains, and always require
> my explicit approval before running any action in Safari.

### Safari Co-Pilot tracks availability, capture policy, active tab sensitivity, analysis state, and owner-approved actions

Co-Pilot starts with the extension unavailable, no active tab, nothing
captured, and no analysis or action. Passive capture and the overlay pill
start on: capture is not opt-in, so once the phone reports the extension, a
non-sensitive page may be captured before the owner changes any policy.

```quint
type Actor = Owner | Agent | Phone
type Effect =
  | SavePolicy({ passiveCapture: bool, overlayPill: bool })
  | AnalyzeTab({ ticket: int })
  | ExecuteSafariAction({ actionId: int })
type SafariCopilot = {
  available: bool,
  passiveCapture: bool,
  overlayPill: bool,
  captured: int,
  hasActiveTab: bool,
  sensitiveTab: bool,
  analyzing: bool,
  analyzeTicket: int,
  analyzed: bool,
  pendingAction: int,
  approvedAction: int,
  executed: int,
}
type Step = { state: SafariCopilot, out: List[Effect] }

pure val initial: SafariCopilot = {
  available: false,
  passiveCapture: true,
  overlayPill: true,
  captured: 0,
  hasActiveTab: false,
  sensitiveTab: false,
  analyzing: false,
  analyzeTicket: 0,
  analyzed: false,
  pendingAction: 0,
  approvedAction: 0,
  executed: 0,
}

pure def captureAllowed(available: bool, passiveCapture: bool, sensitive: bool): bool =
  available and passiveCapture and not(sensitive)

pure val ticketValues = Set(1, 2)
pure val actionIdValues = Set(1, 2)
pure val weight_bind = 10
pure val weight_syncTab = 15
pure val weight_capturePage = 15
pure val weight_analyzeTab = 15
pure val weight_finishAnalysis = 15
pure val weight_proposeAction = 15
pure val weight_approveAction = 15
pure val weight_declineAction = 10
pure val weight_completeAction = 15
```

### The host binds availability, and losing the extension clears active tab, analysis, and pending actions

Only the phone reports whether the extension is present, and only when that
changes. Losing it forgets the active tab and its sensitivity, drops any
analysis, and drops both a pending action and one already approved and sent
out to run. That approved action's late outcome is refused and is not counted
as executed. When the extension comes back, Co-Pilot marks it available and
restores nothing else.

```quint
pure def canBind(s: SafariCopilot, present: bool, by: Actor): bool =
  by == Phone and s.available != present

pure def bind(s: SafariCopilot, present: bool, by: Actor): SafariCopilot =
  if (present) { ...s, available: true }
  else {
    ...s,
    available: false,
    hasActiveTab: false,
    sensitiveTab: false,
    analyzing: false,
    analyzed: false,
    pendingAction: 0,
    approvedAction: 0,
  }
```

### Only the owner changes passive capture and overlay pill policy

The owner changes it only while the extension is available, so not before it
first binds or after it is lost. A change must differ from the current policy,
and each change saves the new policy.

```quint
pure def canSetPolicy(s: SafariCopilot, passiveCapture: bool, overlayPill: bool, by: Actor): bool =
  by == Owner and s.available and (s.passiveCapture != passiveCapture or s.overlayPill != overlayPill)

pure def setPolicy(s: SafariCopilot, passiveCapture: bool, overlayPill: bool, by: Actor): Step =
  {
    state: { ...s, passiveCapture: passiveCapture, overlayPill: overlayPill },
    out: List(SavePolicy({ passiveCapture: passiveCapture, overlayPill: overlayPill })),
  }
```

### The policy shown is the one the extension has saved

The extension keeps the policy through a restart of Alpha. When the phone
reports a saved policy other than the one held, Co-Pilot takes it over and
saves nothing.

```quint
pure def canReportPolicy(s: SafariCopilot, passiveCapture: bool, overlayPill: bool, by: Actor): bool =
  by == Phone and s.available and (s.passiveCapture != passiveCapture or s.overlayPill != overlayPill)

pure def reportPolicy(s: SafariCopilot, passiveCapture: bool, overlayPill: bool, by: Actor): SafariCopilot =
  { ...s, passiveCapture: passiveCapture, overlayPill: overlayPill }
```

### Changing or losing the active page clears its analysis and pending or approved actions

The extension reports the active page's URL and availability. A different URL,
a change in sensitivity, or losing contact with the extension invalidates the
previous page. Two tabs reporting the same URL have no distinct tab identifier
in this native interface.

It stops an analysis under way too, so its late reply is ignored.

```quint
pure def canSyncTab(s: SafariCopilot, hasTab: bool, sensitive: bool, changed: bool, by: Actor): bool =
  by == Phone and s.available and (changed or s.hasActiveTab != hasTab or s.sensitiveTab != (hasTab and sensitive))

pure def syncTab(s: SafariCopilot, hasTab: bool, sensitive: bool, changed: bool, by: Actor): SafariCopilot =
  {
    ...s,
    hasActiveTab: hasTab,
    sensitiveTab: hasTab and sensitive,
    analyzing: false,
    analyzed: false,
    pendingAction: 0,
    approvedAction: 0,
  }
```

### Passive capture records a page only when available, enabled, and not on a sensitive domain

```quint
pure def canCapturePage(s: SafariCopilot, sensitive: bool, by: Actor): bool =
  by == Phone and captureAllowed(s.available, s.passiveCapture, sensitive)

pure def capturePage(s: SafariCopilot, sensitive: bool, by: Actor): SafariCopilot =
  { ...s, captured: s.captured + 1 }
```

### Active-tab analysis runs one at a time on a non-sensitive active tab and ignores stale replies

The owner or the agent starts an analysis while the extension is
available, there is an active tab, the tab is not sensitive, and no
analysis is under way; the phone never starts one. Starting one issues a
fresh ticket and drops any earlier result. The phone accepts the pending
ticket’s result while the extension is available and the active page is
still eligible for analysis. A successful result marks the page analyzed;
a failed one leaves it unanalyzed.

```quint
pure def canAnalyzeTab(s: SafariCopilot, by: Actor): bool =
  (by == Owner or by == Agent) and s.available and s.hasActiveTab and not(s.sensitiveTab) and not(s.analyzing)

pure def analyzeTab(s: SafariCopilot, by: Actor): Step =
  val ticket = s.analyzeTicket + 1
  { state: { ...s, analyzing: true, analyzed: false, analyzeTicket: ticket }, out: List(AnalyzeTab({ ticket: ticket })) }

pure def canFinishAnalysis(s: SafariCopilot, ticket: int, ok: bool, by: Actor): bool =
  by == Phone and s.analyzing and ticket == s.analyzeTicket and s.available and s.hasActiveTab and not(s.sensitiveTab)

pure def finishAnalysis(s: SafariCopilot, ticket: int, ok: bool, by: Actor): SafariCopilot =
  { ...s, analyzing: false, analyzed: ok }
```

### A Safari action is proposed without executing, and executes only after explicit owner approval on a non-sensitive tab

```quint
pure def canProposeAction(s: SafariCopilot, actionId: int, by: Actor): bool =
  (by == Agent or by == Owner) and s.available and s.hasActiveTab and not(s.sensitiveTab)
    and actionId > 0 and s.pendingAction == 0 and s.approvedAction == 0

pure def proposeAction(s: SafariCopilot, actionId: int, by: Actor): SafariCopilot =
  { ...s, pendingAction: actionId }

pure def canApproveAction(s: SafariCopilot, actionId: int, by: Actor): bool =
  by == Owner and s.available and s.hasActiveTab and not(s.sensitiveTab)
    and s.pendingAction == actionId and actionId > 0 and s.approvedAction == 0

pure def approveAction(s: SafariCopilot, actionId: int, by: Actor): Step =
  {
    state: { ...s, pendingAction: 0, approvedAction: actionId },
    out: List(ExecuteSafariAction({ actionId: actionId })),
  }

pure def canDeclineAction(s: SafariCopilot, actionId: int, by: Actor): bool =
  by == Owner and s.pendingAction == actionId and actionId > 0

pure def declineAction(s: SafariCopilot, actionId: int, by: Actor): SafariCopilot =
  { ...s, pendingAction: 0 }

pure def canCompleteAction(s: SafariCopilot, actionId: int, ok: bool, by: Actor): bool =
  by == Phone and s.approvedAction == actionId and actionId > 0

pure def completeAction(s: SafariCopilot, actionId: int, ok: bool, by: Actor): SafariCopilot =
  { ...s, approvedAction: 0, executed: if (ok) s.executed + 1 else s.executed }
```

### Sensitive domains are never passively captured or acted upon, and every executed Safari action requires owner approval

```quint
pure def lawSensitivePageNeverCaptured(available: bool, passiveCapture: bool): bool =
  not(captureAllowed(available, passiveCapture, true))

pure def alwaysNoActionOnSensitiveTab(s: SafariCopilot): bool =
  s.sensitiveTab implies (s.pendingAction == 0 and s.approvedAction == 0 and not(s.analyzing))

pure def alwaysAnalysisBelongsToAnEligiblePage(s: SafariCopilot): bool =
  ((s.analyzing or s.analyzed) implies (s.available and s.hasActiveTab and not(s.sensitiveTab)))
    and not(s.analyzing and s.analyzed)

pure def stepPageChangeClearsPageState(before: SafariCopilot, via: str, after: SafariCopilot, out: List[Effect]): bool =
  (via == "syncTab" or (via == "bind" and not(after.available))) implies
    (not(after.analyzing) and not(after.analyzed) and after.pendingAction == 0 and after.approvedAction == 0)

pure def alwaysCountsNonNegative(s: SafariCopilot): bool =
  s.captured >= 0 and s.executed >= 0 and s.pendingAction >= 0 and s.approvedAction >= 0

pure def stepSafariActionRequiresOwnerApproval(before: SafariCopilot, via: str, after: SafariCopilot, out: List[Effect]): bool =
  out.every(e => match e {
    | ExecuteSafariAction(a) =>
        via == "approveAction" and before.available and before.hasActiveTab and not(before.sensitiveTab)
          and before.pendingAction == a.actionId and after.approvedAction == a.actionId
    | AnalyzeTab(t) =>
        via == "analyzeTab" and before.available and before.hasActiveTab and not(before.sensitiveTab)
          and t.ticket == after.analyzeTicket
    | SavePolicy(p) =>
        via == "setPolicy" and before.available
  })

pure def sometimesAnalyzedTab(s: SafariCopilot): bool =
  s.available and s.hasActiveTab and not(s.sensitiveTab) and s.analyzed and s.captured > 0

pure def sometimesOwnerApprovedAction(s: SafariCopilot): bool =
  s.available and s.executed > 0
```
