# Approvals

An approval a running workflow waits for on the phone: the owner's answer,
sent once and shown as the agent took it, and the run a notice opens. The
agent asks and decides what an answer does (eliza's `workflow/approvals`,
whose states these are); the notices area (`spec/app/notices`) posts each
notice, keeps Android's notification permission and takes each tap once.
This machine says only when a notice is wanted and no longer wanted, and
what a tap opens.

Whether the run is still going, and which run ended, are facts of
[Runs](./runs.md); who is signed in is a fact of the account area. Time
enters as `now`. A decision is an [Attempt](../../kit/attempt.md).

## Story: Answer a run's approval on the phone

> As the owner, I want a run that needs my approval to tell me with a
> notice, my answer to apply only to what I was shown, once, and to see
> whether the agent took it.

### Approvals holds the owner, the asking waiting with its number and deadline, the decision, its review, whether a notice is wanted, the sheet, and the check a tap starts

```quint
import read as R from "../../kit/read"
import review as V from "../../kit/review"
import attempt as A from "../../kit/attempt"

type Approval = NoApproval | Waiting | Deciding | Approved | Denied | NotApplied | Unsettled | Expired
type Opening = NotOpening | Checking | Ready | Gone | OtherAgent | Lapsed | Unreadable
type Answer = Unanswered | WasApproved | WasDenied
type DevicePhase = DeviceIdle | DeviceShown | DeviceSending | DeviceAnswered | DeviceUnconfirmed
type DeviceReview = { number: int, runNumber: int, until: int, phase: DevicePhase }
type Effect =
  | WantNotice({ runId: int, digest: int })
  | DropNotice({ runId: int, digest: int })
  | Decide({ id: int, runId: int, digest: int, approve: bool })
  | ReadApproval({ ticket: int, runId: int, digest: int, owner: int })
  | SendDeviceDecision({ number: int, runNumber: int, approved: bool })
type Approvals = {
  owner: int, runId: int, digest: int, expires: int, now: int,
  approval: Approval, approve: bool, decision: A::Attempt, decided: int,
  asking: V::Review, noticed: bool, sheet: bool,
  check: R::Read, opened: Opening, tapRun: int, tapDigest: int, device: DeviceReview,
}
type Moved = { state: Approvals, out: List[Effect] }

pure val noDevice: DeviceReview = { number: 0, runNumber: 0, until: 0, phase: DeviceIdle }
pure val initial: Approvals = {
  owner: 0, runId: 0, digest: 0, expires: 0, now: 0,
  approval: NoApproval, approve: false, decision: A::plan(0), decided: 0,
  asking: V::unreviewed, noticed: false, sheet: false,
  check: R::unread, opened: NotOpening, tapRun: 0, tapDigest: 0, device: noDevice,
}

pure val ticketValues = Set(1, 2, 3)
pure val idValues = Set(1, 2)
pure val runIdValues = Set(1, 2)
pure val digestValues = Set(1, 2, 3)
pure val ownerValues = Set(0, 1, 2)
pure val nowValues = Set(0, 1, 5)
pure val expiresValues = Set(0, 4, 9)
```

### The notice wanted is dropped whenever its approval stops waiting

```quint
pure def drop(a: Approvals): List[Effect] =
  if (a.noticed) List(DropNotice({ runId: a.runId, digest: a.digest })) else List()

pure def waits(a: Approvals, now: int): bool = a.approval == Waiting and now < a.expires
```

### A running run may ask for one approval at a time, each asking with a higher number and a deadline, and a notice is wanted for it

A run that asks again replaces what it asked, and an answer to the old
asking no longer counts. The notice says only that the run waits: no step's
content is ever in it.

```quint
pure def canApprovalAsked(a: Approvals, runId: int, digest: int, expires: int, owner: int, now: int, running: bool): bool =
  running and owner == a.owner and owner >= 1 and runId >= 1 and digest > a.digest and expires > now and now >= a.now
    and a.decision.outcome != A::Sent

pure def approvalAsked(a: Approvals, runId: int, digest: int, expires: int, owner: int, now: int, running: bool): Moved =
  val after = { ...a, runId: runId, digest: digest, expires: expires, now: now, approval: Waiting, noticed: true,
    asking: if (a.sheet and runId == a.runId) V::present(V::revise(a.asking)) else V::dismiss(V::revise(a.asking)),
    sheet: a.sheet and runId == a.runId }
  { state: after, out: drop(a).append(WantNotice({ runId: runId, digest: digest })) }
```

### The approval is shown on the run's sheet while it waits, and only there can the owner answer it

```quint
pure def canOpenApproval(a: Approvals, now: int): bool = waits(a, now) and not(a.sheet) and now >= a.now

pure def openApproval(a: Approvals, now: int): Approvals = { ...a, now: now, sheet: true, asking: V::present(a.asking) }

pure def canCloseApproval(a: Approvals): bool = a.sheet

pure def closeApproval(a: Approvals): Approvals = { ...a, sheet: false, asking: V::dismiss(a.asking) }
```

### The owner's answer is recorded and sent once, for the asking shown, before its deadline

```quint
pure def canDecide(a: Approvals, approve: bool, now: int): bool =
  a.sheet and waits(a, now) and now >= a.now and V::canConfirm(a.asking) and a.decision.outcome != A::Sent

pure def decide(a: Approvals, approve: bool, now: int): Moved =
  val sent = A::dispatch(A::record(A::plan(a.decision.id + 1)))
  { state: { ...a, now: now, approval: Deciding, approve: approve, decision: sent, decided: a.digest,
      asking: V::confirm(a.asking), noticed: false },
    out: List(Decide({ id: sent.id, runId: a.runId, digest: a.digest, approve: approve })).concat(drop(a)) }
```

### The agent's answer shows what it took: approved, denied, or not applied because the asking moved on

Closing the review or leaving Workflows before the answer is sent cancels
that review. After dispatch, the signed-in visit still receives the answer
for that exact request. A confirmed answer stays settled even if an older
list or run history arrives later. It cannot close a newer review or remove
a replacement request. A change of account retires the previous visit.

If the reply is lost, only a fresh read started after the loss can show
that the same request is still waiting. The owner must review it again.
Reading the request never sends an answer.

```quint
pure def canDecisionAnswered(a: Approvals, id: int): bool = A::canConclude(a.decision, id)

pure def decisionAnswered(a: Approvals, id: int, applied: bool): Approvals =
  { ...a, decision: A::conclude(a.decision, applied, true),
    approval: if (not(applied)) NotApplied else if (a.approve) Approved else Denied }
```

### An approval stops waiting when its run ends or its deadline passes, and its notice goes with it

```quint
pure def canRunEnded(a: Approvals, runId: int): bool =
  runId == a.runId and runId >= 1 and (a.approval == Waiting or a.approval == Expired)

pure def runEnded(a: Approvals, runId: int): Moved =
  { state: { ...a, approval: NoApproval, noticed: false, sheet: false, asking: V::dismiss(a.asking) }, out: drop(a) }

pure def canExpire(a: Approvals, now: int): bool = a.approval == Waiting and now >= a.expires and now >= a.now

pure def expire(a: Approvals, now: int): Moved =
  { state: { ...a, now: now, approval: Expired, noticed: false, sheet: false, asking: V::dismiss(a.asking) }, out: drop(a) }
```

### A notice is wanted only while its approval waits, and only the owner's approvals are held

Discovered by the proof: a waiting approval is either newer than any decided
asking or unsettled with an unknown decision, and an in-flight notice check
always names a positive owner, run and digest.

```quint
pure def alwaysANoticeIsForAWaitingApproval(a: Approvals): bool = and {
  a.noticed implies a.approval == Waiting,
  a.approval != NoApproval implies (a.owner >= 1 and a.runId >= 1 and a.digest >= 1),
  a.asking.showing implies (a.sheet and a.approval == Waiting),
  a.approval == Waiting implies (a.decided < a.digest or a.decision.outcome == A::Unknown),
  a.check.status == R::Loading implies (a.owner >= 1 and a.tapRun >= 1 and a.tapDigest >= 1),
  (a.approval == Deciding) iff (a.decision.outcome == A::Sent),
  a.approval == Unsettled implies a.decision.outcome == A::Unknown,
  a.decision.outcome != A::Recorded, a.decision.id >= 0, a.decided <= a.digest, a.digest >= 0,
}
```

### An answer is sent only from a confirmed review of the asking shown, once per asking unless the agent's record says it never arrived

```quint
pure def stepADecisionIsSentOncePerAsking(before: Approvals, via: str, after: Approvals, out: List[Effect]): bool =
  out.every(e => match e {
    | Decide(d) => via == "decide" and V::canConfirm(before.asking) and before.approval == Waiting
        and d.digest == before.digest and d.runId == before.runId and d.id == before.decision.id + 1
        and after.approval == Deciding and (before.decided != before.digest or before.decision.outcome == A::Unknown)
    | WantNotice(w) => via == "approvalAsked" and w.digest == after.digest and after.noticed
    | DropNotice(d) => before.noticed and d.digest == before.digest and d.runId == before.runId
    | _ => true
  })
```

### An approval is shown approved or denied only when the agent said so

```quint
pure def stepTheAnswerShownIsTheAgents(before: Approvals, via: str, after: Approvals): bool =
  ((after.approval == Approved or after.approval == Denied) and after.approval != before.approval)
    implies (via == "decisionAnswered" or via == "approvalRead")
```

### An approval can be approved, denied, not applied, ended with its run, or expire

```quint
pure def sometimesAnApprovalIsApproved(a: Approvals): bool = a.approval == Approved and a.decision.outcome == A::Confirmed

pure def sometimesAnApprovalIsDenied(a: Approvals): bool = a.approval == Denied

pure def sometimesAnAnswerIsNotApplied(a: Approvals): bool = a.approval == NotApplied

pure def sometimesAWaitingApprovalEndsWithItsRun(a: Approvals): bool =
  a.approval == NoApproval and a.digest >= 1 and a.decision.id == 0 and not(a.noticed)

pure def sometimesAnApprovalExpires(a: Approvals): bool = a.approval == Expired and not(a.noticed)
```

## Story: Open the run a notice names

> As the owner, I want a tap on an approval notice to open that run's
> approval if it still waits for me, and otherwise to be told why not.

### A tap reads the approval it names again from the agent, whatever the phone believed

The phone’s route ledger uses a stable digest of its workflow notice
namespace and the current owner binding. The same owner can open a notice
after a restart.

The notices area takes each tap once; a tap after a restart, or while
another workflow is open, is read again all the same. Android names the
notice and its owner. Alpha checks the current signed-in account and
resident launch, and opens the exact workflow, run and version only after
the agent confirms the notice still names a pending approval. Android takes
the tap after the review opens. The tap sends no decision.

Core verifies the caller is the sole signed package for its caller ID,
either standalone Workflows or native Workflows for the current Android user. Only that app in a
focused visit on the unlocked phone can request, read or settle an
approval notice. The generic plugin bridge grants none of these
operations. Core checks that focus and the resident epoch again when
posting or returning a tap. A notice names the local agent origin, the
organization and user together as ownerId, and the agentId. The scope is
the digest of that identity in the workflow notice namespace.

The shade opens the signed Workflows activity with an opaque token.
Core keeps the route and delivery receipt. A change of account takes the
old notices down. A still pending approval may return quietly only after
the original owner returns and the agent confirms it again. Its old
token cannot open the replacement. Another review, sheet or draft
stays in place until the Workflows list can handle a pending tap.

Native Workflows and standalone Workflows share one receipt. Native
Workflows offers only waiting workflow approvals, never other agent
proposals. Core derives the notice identity through the signed-in
resident. A tap returns only the token, run, workflow and version.
Before offering a notice or opening a review, Workflows reads the current
workflow, then the exact running execution, then its pending approvals.
Removal, completion or cancellation ends the request. A new offer or
quiet return requires the same definition version. A tap names the
execution's own version even after an edit. Only the same node, iteration,
request digest and unexpired deadline can open the review. An unreadable
request or missing deadline cannot spend a tap. The
focused review can settle it. When the agent confirms the request
ended, Workflows dismisses the obsolete notice and tells the owner.

```quint
type NoticeSession = { origin: str, ownerId: str, agentId: str, scope: str, epoch: int }

pure val activeNoticeVisit: NoticeSession = {
  origin: "agent:local", ownerId: "owner", agentId: "agent", scope: "scope", epoch: 1,
}
pure val visitValues = Set(
  activeNoticeVisit,
  { ...activeNoticeVisit, origin: "remote" },
  { ...activeNoticeVisit, ownerId: "replacement" },
  { ...activeNoticeVisit, agentId: "" },
  { ...activeNoticeVisit, scope: "" },
  { ...activeNoticeVisit, epoch: 0 },
  { ...activeNoticeVisit, epoch: 2 },
)
pure val askedValues = visitValues
pure val observedValues = visitValues
pure val callerValues = Set("ai.alphacompute.workflows", "ai.alphacompute.native.workflows", "ai.alphacompute.native.notes", "")

pure def sameNoticeVisit(asked: NoticeSession, observed: NoticeSession): bool =
  asked.origin == "agent:local" and asked.ownerId != "" and asked.agentId != "" and
    asked.scope != "" and asked.epoch > 0 and asked == observed

pure def splitNoticeAdmitted(caller: str, signedAlone: bool, sameUser: bool, focused: bool,
    unlocked: bool, asked: NoticeSession, observed: NoticeSession): bool =
  (caller == "ai.alphacompute.workflows" or caller == "ai.alphacompute.native.workflows") and signedAlone and sameUser and focused and unlocked and
    sameNoticeVisit(asked, observed)

pure def lawSplitNoticesNeedTheCurrentUnlockedOwner(caller: str, signedAlone: bool, sameUser: bool, focused: bool,
    unlocked: bool, asked: NoticeSession, observed: NoticeSession): bool =
  splitNoticeAdmitted(caller, signedAlone, sameUser, focused, unlocked, asked, observed) implies
    ((caller == "ai.alphacompute.workflows" or caller == "ai.alphacompute.native.workflows") and signedAlone and sameUser and focused and unlocked and
      observed.epoch == asked.epoch and observed.ownerId == asked.ownerId and observed.agentId == asked.agentId and
      observed.scope == asked.scope and observed.origin == "agent:local")

pure def lawSplitNoticesRemainAvailableToTheVerifiedVisit(visit: NoticeSession): bool =
  sameNoticeVisit(visit, visit) implies
    (splitNoticeAdmitted("ai.alphacompute.workflows", true, true, true, true, visit, visit) and
      splitNoticeAdmitted("ai.alphacompute.native.workflows", true, true, true, true, visit, visit))

type NoticeRequest = {
  workflowId: str, versionId: str, runId: str, nodeId: str, iteration: int, requestDigest: str, expiresAt: int,
}
pure val listedRequest: NoticeRequest = {
  workflowId: "workflow", versionId: "version", runId: "run", nodeId: "approval", iteration: 0,
  requestDigest: "request", expiresAt: 5,
}
pure val listedValues = Set(listedRequest, { ...listedRequest, expiresAt: 1 })
pure val reloadedValues = listedValues.union(Set(
  { ...listedRequest, requestDigest: "changed" }, { ...listedRequest, iteration: 1 },
  { ...listedRequest, versionId: "new" }, { ...listedRequest, nodeId: "replacement" },
))

pure def nativeApprovalReview(listed: NoticeRequest, reloaded: NoticeRequest, now: int,
    sameVisit: bool, exactReceipt: bool, clearList: bool, liveRun: bool): bool =
  sameVisit and exactReceipt and clearList and liveRun and listed == reloaded and now < reloaded.expiresAt

pure def lawNoStaleTapCanOpenAReview(listed: NoticeRequest, reloaded: NoticeRequest, now: int,
    sameVisit: bool, exactReceipt: bool, clearList: bool, liveRun: bool): bool =
  nativeApprovalReview(listed, reloaded, now, sameVisit, exactReceipt, clearList, liveRun) implies
    (sameVisit and exactReceipt and clearList and liveRun and listed.requestDigest == reloaded.requestDigest and
      listed.expiresAt == reloaded.expiresAt and listed.expiresAt > now and
      listed.workflowId == reloaded.workflowId and listed.versionId == reloaded.versionId and
      listed.runId == reloaded.runId and listed.nodeId == reloaded.nodeId and listed.iteration == reloaded.iteration)

pure def canNoticeOpened(a: Approvals, runId: int, digest: int): bool =
  runId >= 1 and digest >= 1 and a.owner >= 1 and a.check.status != R::Loading

pure def noticeOpened(a: Approvals, runId: int, digest: int): Moved =
  val asked = R::ask(a.check)
  { state: { ...a, check: asked, opened: Checking, tapRun: runId, tapDigest: digest, noticed: false },
    out: List(ReadApproval({ ticket: asked.ticket, runId: runId, digest: digest, owner: a.owner })) }
```

### The approval opens only if it still waits, for this owner, under the number tapped, before its deadline; otherwise the owner is told it is gone, another agent's, past its deadline, or could not be checked

```quint
pure def opening(a: Approvals, ok: bool, owner: int, waiting: bool, expires: int, now: int): Opening =
  if (not(ok)) Unreadable
  else if (owner != a.owner) OtherAgent
  else if (not(waiting) or a.tapDigest < a.digest or a.decision.outcome == A::Sent
    or (a.tapDigest == a.decided and a.decision.outcome != A::Unknown)) Gone
  else if (expires <= now) Lapsed
  else Ready

pure def canApprovalRead(a: Approvals, ticket: int, now: int): bool = R::canAnswer(a.check, ticket) and now >= a.now

pure def approvalRead(a: Approvals, ticket: int, ok: bool, owner: int, waiting: bool, answered: Answer, expires: int, now: int): Approvals =
  val found = opening(a, ok, owner, waiting, expires, now)
  val read = { ...a, now: now, check: R::answer(a.check, ok), opened: found }
  val settles = ok and owner == a.owner and a.approval == Unsettled and a.tapDigest == a.digest
  if (found == Ready)
    { ...read, runId: a.tapRun, digest: a.tapDigest, expires: expires, approval: Waiting, sheet: true,
      asking: V::present(V::revise(a.asking)) }
  else if (settles and answered == WasApproved) { ...read, approval: Approved }
  else if (settles and answered == WasDenied) { ...read, approval: Denied }
  else read
```

### A decision whose answer was lost is settled by reading the approval again

```quint
pure def canCheckDecision(a: Approvals): bool = a.approval == Unsettled and a.check.status != R::Loading

pure def checkDecision(a: Approvals): Moved =
  val asked = R::ask(a.check)
  { state: { ...a, check: asked, opened: Checking, tapRun: a.runId, tapDigest: a.digest },
    out: List(ReadApproval({ ticket: asked.ticket, runId: a.runId, digest: a.digest, owner: a.owner })) }
```

### The sheet opens from a tap only when the agent says the approval still waits for this owner

```quint
pure def stepATapOpensOnlyAWaitingApproval(before: Approvals, via: str, after: Approvals): bool =
  (after.sheet and not(before.sheet)) implies (via == "openApproval" or (via == "approvalRead" and after.opened == Ready))
```

### A tap can open its approval, find it gone, another agent's or past its deadline, or fail to check; a lost decision can be settled

```quint
pure def sometimesATapAnswersItsApproval(a: Approvals): bool = a.opened == Ready and a.approval == Approved

pure val eval_witness_sometimesATapAnswersItsApproval = (
  ("ownerChanged", 1), ("noticeOpened", 1, 1),
  ("approvalRead", 1, true, 1, true, Unanswered, 9, 0),
  ("decide", true, 0), ("decisionAnswered", 1, true))

pure def sometimesATapFindsItGone(a: Approvals): bool = a.opened == Gone

pure def sometimesATapFindsAnotherAgent(a: Approvals): bool = a.opened == OtherAgent

pure def sometimesATapIsTooLate(a: Approvals): bool = a.opened == Lapsed

pure def sometimesATapCannotBeChecked(a: Approvals): bool = a.opened == Unreadable

pure def sometimesALostDecisionIsSettled(a: Approvals): bool = a.decision.outcome == A::Unknown and a.approval == Denied

pure val eval_witness_sometimesALostDecisionIsSettled = (
  ("ownerChanged", 1), ("approvalAsked", 1, 1, 9, 1, 0, true), ("openApproval", 0),
  ("decide", false, 0), "restart", "checkDecision",
  ("approvalRead", 1, true, 1, false, WasDenied, 9, 0))
```

## Story: Keep approvals to their owner and through a restart

> As the owner, I want a decision on its way when Alpha restarted never to
> look decided, and nothing of mine shown to whoever signs in next.

### A restart closes the sheet and the check; a decision awaiting its answer becomes unsettled

```quint
pure def restart(a: Approvals): Approvals = {
  ...a, sheet: false, asking: V::dismiss(a.asking), check: { ...a.check, status: R::Idle }, opened: NotOpening, device: { ...noDevice, number: a.device.number },
  decision: if (a.decision.outcome == A::Sent) A::conclude(a.decision, false, false) else a.decision,
  approval: if (a.approval == Deciding) Unsettled else a.approval,
}
```

### When another owner signs in, the previous owner's approval and its notice are gone

On a split phone Core checks the saved notices at startup even when
Workflows stays closed. A new sign-in ends the last visit. Renewing a
live key or restarting during that visit leaves its pending work intact.
An earlier build's route without a saved visit can stay only for the
same signed-in account. Opening still needs the exact agent and receipt.
If retirement or its record fails, the phone retries before it accepts
new notice work. It suspends a visible approval for a later fresh check
and removes the earlier step text. Neither action answers the approval.
A delayed sign-out asks Core to read the current owner again. Only the
expiry of the current sign-in can force that same visit to retire. An
expiry from an earlier visit leaves the current notice alone.

```quint
pure def keepWorkflowPresentation(previous: int, activeOwner: int, savedVisit: int, signedVisit: int, ended: bool): bool =
  not(ended) and activeOwner > 0 and previous == activeOwner and signedVisit > 0 and
    (savedVisit == 0 or savedVisit == signedVisit)

pure def lawWorkflowRestartDropsAnEarlierVisit(previous: int, activeOwner: int, savedVisit: int, signedVisit: int, ended: bool): bool =
  (ended or previous != activeOwner or (savedVisit > 0 and savedVisit != signedVisit)) implies
    not(keepWorkflowPresentation(previous, activeOwner, savedVisit, signedVisit, ended))

pure def lawWorkflowRestartKeepsTheCurrentVisit(activeOwner: int, signedVisit: int): bool =
  activeOwner > 0 and signedVisit > 0 implies keepWorkflowPresentation(activeOwner, activeOwner, signedVisit, signedVisit, false)

pure def expiredWorkflowVisit(signedVisit: int, expiredVisit: int): bool =
  signedVisit > 0 and signedVisit == expiredVisit

pure def lawEarlierExpiryKeepsANewerWorkflowVisit(activeOwner: int, signedVisit: int, expiredVisit: int): bool =
  activeOwner > 0 and signedVisit > 0 and expiredVisit != signedVisit implies
    keepWorkflowPresentation(activeOwner, activeOwner, signedVisit, signedVisit, expiredWorkflowVisit(signedVisit, expiredVisit))

pure def canOwnerChanged(a: Approvals, owner: int): bool = owner != a.owner and owner >= 0

pure def ownerChanged(a: Approvals, owner: int): Moved =
  { state: { ...initial, owner: owner, now: a.now, check: { ...a.check, status: R::Idle },
      device: { ...noDevice, number: a.device.number },
      decision: if (a.decision.outcome == A::Sent) A::conclude(a.decision, false, false) else a.decision },
    out: drop(a) }
```

### A decision can be left unsettled by a restart

```quint
pure def sometimesADecisionIsUnsettled(a: Approvals): bool = a.approval == Unsettled and not(a.sheet)
```


## Story: Confirm exactly what this workflow does on my phone

> As the owner, I want to review the exact notes, calendar range, or
> reminder day my workflow will read, or the exact note, notification,
> or spoken text it will produce, before I let my enrolled phone do it.

### The run shows one exact device offer until it changes or expires

The agent first records its workflow approval. The device's own proposal
then names the run, version, step and saved specification. Alpha checks
these and the current enrollment against the agent's run before showing
the device review. Only a tap while the same review is visible may send a
decision. Leaving that run or changing owners dismisses it. While Alpha
reads approved text aloud, I can stop playback from the run. Alpha only
confirms completion after playback finishes.

```quint
pure val numberValues = Set(1, 2, 3)
pure val runNumberValues = Set(1, 2)
pure val untilValues = Set(1, 4, 9)

pure def canPresentDevice(a: Approvals, number: int, runNumber: int, until: int, now: int): bool =
  a.owner > 0 and runNumber > 0 and number > a.device.number and until > now and now >= a.now and
    a.device.phase != DeviceSending

pure def presentDevice(a: Approvals, number: int, runNumber: int, until: int, now: int): Approvals =
  { ...a, now: now, device: { number: number, runNumber: runNumber, until: until, phase: DeviceShown } }

pure def canRetireDevice(a: Approvals, number: int): bool = a.device.phase != DeviceIdle and a.device.number == number

pure def retireDevice(a: Approvals, number: int): Approvals =
  { ...a, device: { ...noDevice, number: number } }

pure def canDecideDevice(a: Approvals, number: int, runNumber: int, approved: bool, now: int): bool =
  a.device.number == number and a.device.runNumber == runNumber and a.device.phase == DeviceShown and
    now >= a.now and now < a.device.until

pure def decideDevice(a: Approvals, number: int, runNumber: int, approved: bool, now: int): Moved =
  { state: { ...a, now: now, device: { ...a.device, phase: DeviceSending } },
    out: List(SendDeviceDecision({ number: number, runNumber: runNumber, approved: approved })) }

pure def canDeviceAnswered(a: Approvals, number: int): bool =
  a.device.number == number and a.device.phase == DeviceSending

pure def deviceAnswered(a: Approvals, number: int, acknowledged: bool): Approvals =
  { ...a, device: { ...a.device, phase: if (acknowledged) DeviceAnswered else DeviceUnconfirmed } }

pure def canExpireDevice(a: Approvals, number: int, now: int): bool =
  a.device.number == number and a.device.phase == DeviceShown and now >= a.device.until and now >= a.now

pure def expireDevice(a: Approvals, number: int, now: int): Approvals =
  { ...retireDevice(a, number), now: now }

pure def alwaysDeviceReviewNamesItsRun(a: Approvals): bool =
  a.device.number >= 0 and (a.device.phase != DeviceIdle implies (a.device.number > 0 and a.device.runNumber > 0 and a.owner > 0))

pure def stepDeviceSendUsesTheExactReview(before: Approvals, via: str, after: Approvals): bool =
  (after.device.phase == DeviceSending and before.device.phase != DeviceSending) implies
    (via == "decideDevice" and before.device.phase == DeviceShown and before.device.number == after.device.number and
      before.device.runNumber == after.device.runNumber and after.now < before.device.until)

pure def sometimesADeviceDecisionIsAnswered(a: Approvals): bool = a.device.phase == DeviceAnswered
```
