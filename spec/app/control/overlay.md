# Overlay

What the system overlay shows of [external app control](./index.md). The
resident agent keeps the control state; the overlay reads it every 1.5
seconds and keeps only the last answer, so a finished operation, a screen
change, a Stop or a restarted agent is shown as the agent has it, never
through a second copy that could disagree with it. From the overlay the
owner approves or dismisses a lease the agent asked for, and taps Stop.

The asking is the agent's: the app it asked to work in and when it asked,
never the app that happened to be in front when the owner spoke.

## Story: Approve and stop Alpha in another app

> As the owner, I want to see when Alpha asks to work in an app and while it
> works there, to approve or dismiss its asking, to stop it at once, to be
> asked again after I stopped it, and to be told when Alpha could not start
> or stop. The control indicator should never repeat what I typed, the
> contents of the app, or the arguments of an action.

### The overlay holds the agent's control state as last read, the asking the owner dismissed, and one approval and one stop at a time

What is shown is the agent's: whether a lease is active and for which app,
the steps used of the steps allowed, whether an operation is under way, and
the app the agent last asked to work in, with when it asked ("" for none).
The overlay holds no kill-switch of its own: what the agent asks after a
Stop is shown like any other asking.

The renderer receives the app, operation kind, protection state, lease
and progress summaries. Screen nodes, screenshots, addresses, typed
values, action arguments and raw receipts stay out of the indicator.
Only a summary from the current lease may be shown.

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"

type Effect =
  | Fetch({ ticket: int })
  | Grant({ id: int, app: str, askedAt: int, maxOps: int, durationMs: int })
  | Halt({ id: int })
type Shown = { leased: bool, acting: bool, app: str, usedOps: int, maxOps: int, asked: str, askedAt: int }
type Overlay = {
  control: R::Read, shown: Shown, pollAt: int, dismissed: int,
  grant: A::Attempt, granting: str, stopping: A::Attempt,
}
type Moved = { state: Overlay, out: List[Effect] }

pure val nothingShown: Shown = { leased: false, acting: false, app: "", usedOps: 0, maxOps: 0, asked: "", askedAt: 0 }

pure val initial: Overlay = {
  control: R::unread, shown: nothingShown, pollAt: 0, dismissed: 0,
  grant: A::plan(0), granting: "", stopping: A::plan(0),
}

pure val shownAsked: Shown = { leased: false, acting: false, app: "", usedOps: 0, maxOps: 0, asked: "f", askedAt: 1 }
pure val shownAskedAgain: Shown = { leased: false, acting: false, app: "", usedOps: 0, maxOps: 0, asked: "f", askedAt: 2 }
pure val shownLeasedAskedOther: Shown = { leased: true, acting: false, app: "f", usedOps: 1, maxOps: 40, asked: "g", askedAt: 2 }
pure val shownLeased: Shown = { leased: true, acting: false, app: "f", usedOps: 0, maxOps: 40, asked: "", askedAt: 0 }
pure val shownActing: Shown = { leased: true, acting: true, app: "f", usedOps: 1, maxOps: 40, asked: "", askedAt: 0 }

pure val shownValues = Set(nothingShown, shownAsked, shownAskedAgain, shownLeased, shownActing, shownLeasedAskedOther)
pure val nowValues = Set(0, 1500, 3000)
pure val ticketValues = Set(1, 2, 3)
pure val idValues = Set(1, 2)
pure val appValues = Set("", "f", "g")
pure val askedAtValues = Set(0, 1, 2)
```

### The overlay asks the agent again 1.5 seconds after it last asked, once that asking was answered

```quint
pure val pollEvery = 1500

pure def canRefresh(o: Overlay, now: int): bool = o.control.status != R::Loading and now >= o.pollAt

pure def refresh(o: Overlay, now: int): Moved =
  { state: { ...o, control: R::ask(o.control), pollAt: now + pollEvery }, out: List(Fetch({ ticket: o.control.ticket + 1 })) }
```

### Only the newest asking's answer is taken: what the agent has replaces what was shown, and a failure keeps it

```quint
pure def canLoaded(o: Overlay, ticket: int): bool = R::canAnswer(o.control, ticket)

pure def loaded(o: Overlay, ticket: int, shown: Shown): Overlay =
  { ...o, control: R::answer(o.control, true), shown: shown }

pure def canFailed(o: Overlay, ticket: int): bool = R::canAnswer(o.control, ticket)

pure def failed(o: Overlay, ticket: int): Overlay = { ...o, control: R::answer(o.control, false) }
```

### The agent's asking is offered to the owner unless the app it asked for already holds the lease, and an approval that was refused or is unknown while no lease is active, until the owner dismisses them

An asking the agent makes later, after a dismissal or a Stop, is offered
again. Alpha holds one lease at a time, so an asking for another app is
offered while Alpha works in the first one, and approving it moves the
lease to the new app. A refused or unknown approval is said with the app it was for, even
once the agent has withdrawn its asking. When another app asks, the owner sees
both the earlier outcome and the name of the app they can now approve.

```quint
pure def asking(o: Overlay): bool =
  o.shown.asked != "" and o.shown.askedAt > o.dismissed and not(o.shown.leased and o.shown.app == o.shown.asked)

pure def sometimesAnotherAppAsksWhileLeased(o: Overlay): bool = asking(o) and o.shown.leased

pure val eval_witness_sometimesAnotherAppAsksWhileLeased = (
  ("refresh", 0),
  ("loaded", 1, shownLeasedAskedOther),
)

pure def told(o: Overlay): bool =
  (o.grant.outcome == A::Refused or o.grant.outcome == A::Unknown) and not(o.shown.leased)

pure def canDismiss(o: Overlay): bool = (asking(o) or told(o)) and not(A::inFlight(o.grant))

pure def dismiss(o: Overlay): Overlay =
  { ...o, dismissed: if (o.shown.askedAt > o.dismissed) o.shown.askedAt else o.dismissed, grant: A::plan(o.grant.id) }
```

### Approving asks the agent, once at a time, for a lease of forty steps over five minutes on the app it asked for

This is the web overlay's approval. Native Phone Use offers the shorter
lease below. Approval names the app and the time of the request the owner saw. A changed
request cannot use that approval, including one changed before it reaches
the agent. What was said of an earlier stop is cleared, unless that stop is
still under way.

```quint
pure val approvedOps = 40
pure val approvedMs = 300000

pure def canApprove(o: Overlay, app: str, askedAt: int): bool =
  asking(o) and not(A::inFlight(o.grant)) and app == o.shown.asked and askedAt == o.shown.askedAt

pure def approve(o: Overlay, app: str, askedAt: int): Moved =
  val id = o.grant.id + 1
  {
    state: {
      ...o,
      grant: A::dispatch(A::record(A::plan(id))),
      granting: app,
      stopping: if (A::inFlight(o.stopping)) o.stopping else A::plan(o.stopping.id),
    },
    out: List(Grant({ id: id, app: app, askedAt: askedAt, maxOps: approvedOps, durationMs: approvedMs })),
  }
```

### Native Phone Use limits approval to six steps for one minute

The phone's native prompt and its accessibility label tell the owner the
same limits. The request carries those limits for the app and request
time the owner reviewed. Core confirms the returned lease only for that
app on the foreground display, with a positive lease number, no steps spent, the approved step
count and a positive remaining lifetime of at most one minute. A wider,
expired or otherwise mismatched receipt leaves approval unconfirmed.

```quint
import control as C from "./index"

pure val nativeApprovedOps = 6
pure val nativeApprovedMs = 60000

pure def nativeLimitsMatch(ops: int, remainingMs: int): bool =
  ops == nativeApprovedOps and remainingMs > 0 and remainingMs <= nativeApprovedMs

pure def lawNativeApprovalCannotUseTheLongerWebLease(ops: int, remainingMs: int): bool =
  nativeLimitsMatch(ops, remainingMs) implies
    ops == 6 and remainingMs > 0 and remainingMs <= 60000 and ops < approvedOps and remainingMs < approvedMs

pure val nativeExample: C::ControlLease = {
  leaseId: 1, appId: 1, status: C::LeaseActive, mode: C::ModeForeground, displayId: 0,
  usedOps: 0, maxOps: 6, expiresAt: 60000,
}

pure val lValues = Set(
  nativeExample, { ...nativeExample, leaseId: 0 }, { ...nativeExample, appId: 2 },
  { ...nativeExample, status: C::LeaseRevoked }, { ...nativeExample, usedOps: 1 },
  { ...nativeExample, expiresAt: 0 }, { ...nativeExample, expiresAt: 60001 },
  { ...nativeExample, maxOps: 40 }, { ...nativeExample, displayId: 1 },
  { ...nativeExample, mode: C::ModeVirtualDisplay, displayId: 1 }
)
pure val appIdValues = Set(0, 1, 2)

pure def nativeLeaseMatches(l: C::ControlLease, appId: int, now: int): bool =
  appId > 0 and l.leaseId > 0 and l.usedOps == 0 and l.mode == C::ModeForeground
    and C::leaseUsable(l, C::TierAccessibility, appId, now)
    and nativeLimitsMatch(l.maxOps, l.expiresAt - now)

pure def lawNativeApprovalConfirmsOnlyTheReviewedApp(l: C::ControlLease, appId: int, now: int): bool =
  nativeLeaseMatches(l, appId, now) implies
    (l.appId == appId and l.status == C::LeaseActive and l.leaseId > 0 and l.mode == C::ModeForeground
      and l.displayId == 0 and l.usedOps == 0 and l.maxOps == 6 and now < l.expiresAt and l.expiresAt <= now + 60000)

pure def lawFreshNativeLeaseMatches(now: int): bool =
  nativeLeaseMatches({ ...nativeExample, expiresAt: now + nativeApprovedMs }, 1, now)
```

### The agent's answer ends the approval as it says, or unknown, and the overlay asks the agent again at once

While the agent still asks, the owner may approve again.

```quint
pure def canGranted(o: Overlay, id: int): bool = A::canConclude(o.grant, id)

pure def granted(o: Overlay, id: int, confirmed: bool, known: bool): Moved =
  {
    state: { ...o, grant: A::conclude(o.grant, confirmed, known), control: R::ask(o.control) },
    out: List(Fetch({ ticket: o.control.ticket + 1 })),
  }
```

### Stop is offered while a lease is active or an operation is under way, and asks the agent to stop, once at a time

```quint
pure def canHalt(o: Overlay): bool = (o.shown.leased or o.shown.acting) and not(A::inFlight(o.stopping))

pure def halt(o: Overlay): Moved =
  val id = o.stopping.id + 1
  { state: { ...o, stopping: A::dispatch(A::record(A::plan(id))) }, out: List(Halt({ id: id })) }
```

### The agent's answer ends the stop as it says, or unknown, and the overlay asks the agent again at once

A stop that was refused or whose outcome is unknown is said, and Stop is
offered again while the agent still shows a lease.

```quint
pure def canHalted(o: Overlay, id: int): bool = A::canConclude(o.stopping, id)

pure def halted(o: Overlay, id: int, confirmed: bool, known: bool): Moved =
  {
    state: { ...o, stopping: A::conclude(o.stopping, confirmed, known), control: R::ask(o.control) },
    out: List(Fetch({ ticket: o.control.ticket + 1 })),
  }
```

### The agent is told to stop only when the owner taps Stop, and asked for a lease only when the owner approves its asking

A finished operation, a screen change or an expired lease never stops the
agent from the overlay: the agent settles those itself.

```quint
pure def stepOnlyTheOwnerStartsOrStops(before: Overlay, via: str, after: Overlay, out: List[Effect]): bool =
  out.every(e => match e {
    | Halt(h) => via == "halt" and (before.shown.leased or before.shown.acting)
    | Grant(g) => via == "approve" and asking(before) and g.app == before.shown.asked and g.askedAt == before.shown.askedAt
    | Fetch(f) => true
  })
```

### An approval under way names the app the agent asked for

```quint
pure def alwaysAnApprovalNamesItsApp(o: Overlay): bool =
  A::inFlight(o.grant) implies o.granting != ""
```

### The owner can be asked again after a Stop, see Alpha acting, and be told an approval was refused or a stop is unknown

```quint
pure def sometimesAskedAgainAfterStop(o: Overlay): bool = o.stopping.outcome == A::Confirmed and asking(o)

pure def sometimesActing(o: Overlay): bool = o.shown.acting

pure def sometimesApprovalRefused(o: Overlay): bool = o.grant.outcome == A::Refused

pure def sometimesStopUnknown(o: Overlay): bool = o.stopping.outcome == A::Unknown

pure val eval_witness_sometimesAskedAgainAfterStop = (
  ("refresh", 0),
  ("loaded", 1, shownLeased),
  "halt",
  ("halted", 1, true, true),
  ("loaded", 2, shownAskedAgain),
)
```
