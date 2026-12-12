# Drive agent action catalog and policy

What the resident agent may propose and run against the owner's Google Drive,
Docs, Sheets and Slides. `ActShowDrive` maps to Alpha's allow-listed
[Operation](../approvals/operation.md) `Show` (opening Drive or a file on
screen without reading content into the agent's context). Every data-reading
or mutating action is classified into `TierLook`, `TierMake`, `TierChange` or
`TierHighRiskShareDelete` and requires owner approval on a phone-verified card
that the agent can never self-certify. Access changes (`syncAccess`) and
restarts take effect in every stage so revoked grants or account switches
never leak results across accounts. Reads reuse [Read](../../kit/read.md),
approval cards reuse [Review](../../kit/review.md), mutations reuse
[Attempt](../../kit/attempt.md), and sender checks distinguish the phone,
the owner and the agent using [Operation](../approvals/operation.md).

## Story: Classify every Drive agent action and enforce owner approval

> As the owner, I want Alpha to separate allow-listed UI navigation from
> reading or modifying my Drive, enforce my Google Drive grant and
> `driveChanges` consent switch at every stage, require phone-verified owner
> approval cards (never auto-approving sharing or deletion even under Direct
> preference), wrap all returned Drive content in untrusted-data framing,
> forbid automatic `acknowledgeAbuse`, and cap list and text extraction sizes.

### Every Drive, Docs, Sheets and Slides agent action belongs to Show, Look, Make, Change or HighRiskShareDelete

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import review as V from "../../kit/review"
import operation as O from "../approvals/operation"
import access.* from "./access"

type DriveAction =
  | ActShowDrive
  | ActListFiles
  | ActSearchFiles
  | ActGetMetadata
  | ActReadFile
  | ActListComments
  | ActListPermissions
  | ActListAccessProposals
  | ActStorageQuota
  | ActCreateFolder
  | ActCreateDoc
  | ActCreateSheet
  | ActCreateSlide
  | ActAddShortcut
  | ActUploadFile
  | ActCopyFile
  | ActAddComment
  | ActRenameFile
  | ActMoveFile
  | ActStarFile
  | ActTrashFile
  | ActRestoreFile
  | ActEditDoc
  | ActEditSheet
  | ActEditSlide
  | ActShareFile
  | ActUpdatePermission
  | ActRevokePermission
  | ActResolveAccessProposal
  | ActDeletePermanently
  | ActEmptyTrash

type RiskTier = TierShow | TierLook | TierMake | TierChange | TierHighRiskShareDelete

pure def actionTier(act: DriveAction): RiskTier =
  if (act == ActShowDrive)
    TierShow
  else if (act == ActListFiles or act == ActSearchFiles or act == ActGetMetadata or act == ActReadFile
      or act == ActListComments or act == ActListPermissions or act == ActListAccessProposals or act == ActStorageQuota)
    TierLook
  else if (act == ActCreateFolder or act == ActCreateDoc or act == ActCreateSheet or act == ActCreateSlide
      or act == ActAddShortcut or act == ActUploadFile or act == ActCopyFile or act == ActAddComment)
    TierMake
  else if (act == ActRenameFile or act == ActMoveFile or act == ActStarFile or act == ActTrashFile
      or act == ActRestoreFile or act == ActEditDoc or act == ActEditSheet or act == ActEditSlide)
    TierChange
  else
    TierHighRiskShareDelete

pure def operationOf(act: DriveAction): O::Operation =
  val tier = actionTier(act)
  if (tier == TierShow) O::Show
  else if (tier == TierLook) O::Look
  else if (tier == TierMake) O::Make
  else O::Change

pure def deedOf(act: DriveAction): DriveDeed =
  val tier = actionTier(act)
  if (tier == TierShow or tier == TierLook) DriveRead else DriveWrite

pure def isHighRiskAction(act: DriveAction): bool =
  actionTier(act) == TierHighRiskShareDelete

pure def requiresOwnerApproval(act: DriveAction, pref: O::Preference): bool =
  if (isHighRiskAction(act)) true
  else if (actionTier(act) == TierShow) pref != O::Direct
  else true
```

### Only ActShowDrive is allow-listed; every data read or write action requires owner approval, and high-risk sharing or deletion never auto-approves even under Direct preference

```quint
pure def lawOnlyShowDriveIsAllowListed(act: DriveAction, typed: bool): bool =
  (O::allowListed(operationOf(act), typed) iff act == ActShowDrive)
    and not(O::emergency(operationOf(act)))

pure def lawEveryDataOrWriteActionRequiresOwnerApproval(act: DriveAction, pref: O::Preference): bool =
  (act != ActShowDrive implies requiresOwnerApproval(act, pref))
    and (isHighRiskAction(act) implies (requiresOwnerApproval(act, O::Direct) and deedOf(act) == DriveWrite and O::provable(operationOf(act))))
    and (actionTier(act) == TierLook implies (deedOf(act) == DriveRead and O::changesNothing(operationOf(act))))
```

## Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds

> As the owner, I want the phone (never the agent) to verify card completeness
> and Shared Drive constraints before showing an approval card, revocation
> to stop work immediately, restarts to cancel pending requests and recheck
> completed writes without repeating them, Drive content returned to
> the agent to always be framed as untrusted data within 50 items and 64 KiB
> without `acknowledgeAbuse`, and every Change to handle revision conflicts
> and read-back verification honestly.

The resident gates the bundled Drive actions at the phone boundary. Background
providers return no Drive data. A running Drive step in the overlay can prepare
one card on the native-only `POST /api/alpha-runtime/drive-review` route.
When an action needs approval and the chat has no native reviewer,
as in classic launcher chat, Alpha directs the owner to open Drive and
complete the action there. It neither queues an approval nor reads or
changes any Drive data.
The phone verifies the conversation, turn, action, account, full arguments,
expiry and digest. An explicit tap settles that exact card once. Spoken replies,
model arguments, metadata and page requests cannot approve a card. Closing the
turn withdraws the offer. The resident checks live grants again and returns
bounded, untrusted read results only to the originating turn. When the result
of a change cannot be checked, Alpha tells the owner to check it in Drive.

### The agent Drive state tracks account consent, phone-verified card preparation, bounded read results and read-back verification

```quint
type AgentStage = AgentIdle | AgentPreparingCard | AgentAwaitingApproval | AgentReading | AgentWriting | AgentReadingBack
type AgentOutcome = OutcomeNone | OutcomeDone | OutcomeDeclined | OutcomeWithdrawn | OutcomeRefused | OutcomeConflicted | OutcomeInDoubt | OutcomeUnverified

type AgentDrive = {
  account: int,
  grant: DriveGrant,
  driveChangesEnabled: bool,
  stage: AgentStage,
  act: DriveAction,
  targetItem: int,
  publicLink: bool,
  externalRecipient: bool,
  targetSharedDrive: bool,
  targetCanDeleteChildren: bool,
  completeCard: bool,
  dangerCard: bool,
  itemLimit: int,
  extractLimit: int,
  card: V::Review,
  lookRead: R::Read,
  writeAttempt: A::Attempt,
  checkRead: R::Read,
  lastItemCount: int,
  lastExtractedBytes: int,
  lastFramedUntrusted: bool,
  outcome: AgentOutcome,
}

type Effect =
  | ShowInDrive({ account: int, targetItem: int })
  | RunAgentRead({ ticket: int, account: int, act: DriveAction, targetItem: int, itemLimit: int, extractLimit: int, acknowledgeAbuse: bool })
  | DeliverFramedResult({ account: int, act: DriveAction, itemCount: int, extractedBytes: int, framedUntrusted: bool })
  | RunAgentWrite({ attempt: int, account: int, act: DriveAction, targetItem: int, dangerConfirmed: bool, publicLink: bool, externalRecipient: bool })
  | RunAgentReadBack({ ticket: int, account: int, act: DriveAction, targetItem: int })
  | ReportAgentOutcome({ outcome: AgentOutcome })

type Moved = { state: AgentDrive, out: List[Effect] }

pure val initial: AgentDrive = {
  account: 0,
  grant: noDriveAccess,
  driveChangesEnabled: false,
  stage: AgentIdle,
  act: ActListFiles,
  targetItem: 0,
  publicLink: false,
  externalRecipient: false,
  targetSharedDrive: false,
  targetCanDeleteChildren: false,
  completeCard: false,
  dangerCard: false,
  itemLimit: maxListPageSize,
  extractLimit: maxAgentExtractBytes,
  card: V::unreviewed,
  lookRead: R::unread,
  writeAttempt: A::plan(0),
  checkRead: R::unread,
  lastItemCount: 0,
  lastExtractedBytes: 0,
  lastFramedUntrusted: false,
  outcome: OutcomeNone,
}

pure def actionPermittedByAccess(account: int, grant: DriveGrant, driveChangesEnabled: bool, act: DriveAction): bool =
  account > 0
    and allowsDrive(grant, deedOf(act))
    and (deedOf(act) == DriveWrite implies driveChangesEnabled)
```

### What the simulator tries

```quint
pure val accountValues = Set(0, 1, 2)
pure val targetItemValues = Set(0, 1)
pure val itemLimitValues = Set(10, 50)
pure val extractLimitValues = Set(1024, 65536)
pure val itemCountValues = Set(0, 25, 50)
pure val extractedBytesValues = Set(0, 4096, 65536)
pure val ticketValues = Set(1, 2, 3, 4, 5, 6)
pure val attemptIdValues = Set(1, 2, 3, 4)
pure val actValues = Set(ActListFiles, ActReadFile, ActCreateDoc, ActAddShortcut, ActEditDoc, ActShareFile, ActResolveAccessProposal, ActDeletePermanently, ActEmptyTrash)
```

### Access sync works in every stage and immediately aborts in-flight reads, writes or waiting cards on account switch or revoked consent; restart reconciles honestly

```quint
pure def canSyncAccess(s: AgentDrive, account: int, grant: DriveGrant, driveChangesEnabled: bool): bool =
  account >= 0

pure def syncAccess(s: AgentDrive, account: int, grant: DriveGrant, driveChangesEnabled: bool): Moved =
  val stillAllowed =
    s.stage != AgentIdle
      and account == s.account
      and actionPermittedByAccess(account, grant, driveChangesEnabled, s.act)
  val aborted = s.stage != AgentIdle and not(stillAllowed)
  val nextState = {
    ...s,
    account: account,
    grant: grant,
    driveChangesEnabled: driveChangesEnabled,
    stage: if (aborted) AgentIdle else s.stage,
    completeCard: if (aborted) false else s.completeCard,
    card: if (aborted) V::dismiss(s.card) else s.card,
    lookRead: if (aborted) R::retire(s.lookRead) else s.lookRead,
    writeAttempt: if (aborted) A::cutOff(s.writeAttempt) else s.writeAttempt,
    checkRead: if (aborted) R::retire(s.checkRead) else s.checkRead,
    outcome: if (aborted) OutcomeWithdrawn else s.outcome,
  }
  if (aborted) { state: nextState, out: List(ReportAgentOutcome({ outcome: OutcomeWithdrawn })) }
  else { state: nextState, out: List() }

pure def restart(s: AgentDrive): Moved =
  val recheck = R::ask(s.checkRead)
  if (s.stage == AgentPreparingCard or s.stage == AgentAwaitingApproval)
    {
      state: { ...s, stage: AgentIdle, completeCard: false, card: V::dismiss(s.card), outcome: OutcomeWithdrawn },
      out: List(ReportAgentOutcome({ outcome: OutcomeWithdrawn })),
    }
  else if (s.stage == AgentReading)
    {
      state: { ...s, stage: AgentIdle, lookRead: R::retire(s.lookRead), outcome: OutcomeRefused },
      out: List(ReportAgentOutcome({ outcome: OutcomeRefused })),
    }
  else if (s.stage == AgentWriting)
    {
      state: { ...s, stage: AgentIdle, writeAttempt: A::cutOff(s.writeAttempt), outcome: OutcomeInDoubt },
      out: List(ReportAgentOutcome({ outcome: OutcomeInDoubt })),
    }
  else if (s.stage == AgentReadingBack)
    {
      state: { ...s, checkRead: recheck },
      out: List(RunAgentReadBack({ ticket: recheck.ticket, account: s.account, act: s.act, targetItem: s.targetItem })),
    }
  else { state: s, out: List() }
```

### The agent may navigate Drive via allow-listed Show, or propose one bounded data/write action whose card completeness and Shared Drive status are verified by the phone

```quint
pure def canShowDrive(s: AgentDrive, targetItem: int, pref: O::Preference, by: O::Actor): bool =
  by == O::Agent and s.stage == AgentIdle and pref == O::Direct
    and actionPermittedByAccess(s.account, s.grant, s.driveChangesEnabled, ActShowDrive)
    and targetItem >= 0

pure def showDrive(s: AgentDrive, targetItem: int, pref: O::Preference, by: O::Actor): Moved =
  { state: s, out: List(ShowInDrive({ account: s.account, targetItem: targetItem })) }

pure def canProposeAction(s: AgentDrive, act: DriveAction, targetItem: int, itemLimit: int, extractLimit: int, by: O::Actor): bool =
  by == O::Agent and s.stage == AgentIdle and act != ActShowDrive
    and actionPermittedByAccess(s.account, s.grant, s.driveChangesEnabled, act)
    and targetItem >= 0
    and itemLimit >= 1 and itemLimit <= maxListPageSize
    and extractLimit >= 1 and extractLimit <= maxAgentExtractBytes

pure def proposeAction(s: AgentDrive, act: DriveAction, targetItem: int, itemLimit: int, extractLimit: int, by: O::Actor): AgentDrive =
  {
    ...s,
    stage: AgentPreparingCard,
    act: act,
    targetItem: targetItem,
    publicLink: false,
    externalRecipient: false,
    targetSharedDrive: false,
    targetCanDeleteChildren: false,
    completeCard: false,
    dangerCard: isHighRiskAction(act),
    itemLimit: itemLimit,
    extractLimit: extractLimit,
    outcome: OutcomeNone,
  }

pure def canCardPrepared(s: AgentDrive, by: O::Actor): bool =
  by == O::Phone and s.stage == AgentPreparingCard

pure def cardPrepared(s: AgentDrive, verifiedComplete: bool, targetSharedDrive: bool, targetCanDeleteChildren: bool, publicLink: bool, externalRecipient: bool, by: O::Actor): Moved =
  if (not(verifiedComplete) or (s.act == ActEmptyTrash and targetSharedDrive and not(targetCanDeleteChildren)))
    {
      state: {
        ...s,
        stage: AgentIdle,
        targetSharedDrive: targetSharedDrive,
        targetCanDeleteChildren: targetCanDeleteChildren,
        publicLink: publicLink,
        externalRecipient: externalRecipient,
        completeCard: false,
        outcome: OutcomeRefused,
      },
      out: List(ReportAgentOutcome({ outcome: OutcomeRefused })),
    }
  else
    {
      state: {
        ...s,
        stage: AgentAwaitingApproval,
        targetSharedDrive: targetSharedDrive,
        targetCanDeleteChildren: targetCanDeleteChildren,
        publicLink: publicLink,
        externalRecipient: externalRecipient,
        completeCard: true,
        dangerCard: isHighRiskAction(s.act) or publicLink or externalRecipient,
        card: V::present(V::revise(s.card)),
      },
      out: List(),
    }
```

### Only the owner approves or declines a live phone-verified card; the agent may only withdraw

```quint
pure def canApproveAction(s: AgentDrive, by: O::Actor): bool =
  by == O::Owner and s.stage == AgentAwaitingApproval and V::canConfirm(s.card) and s.completeCard
    and not(s.act == ActEmptyTrash and s.targetSharedDrive and not(s.targetCanDeleteChildren))
    and actionPermittedByAccess(s.account, s.grant, s.driveChangesEnabled, s.act)

pure def approveAction(s: AgentDrive, by: O::Actor): Moved =
  val confirmedCard = V::confirm(s.card)
  val asked = R::ask(s.lookRead)
  val att = A::dispatch(A::record(A::plan(s.writeAttempt.id + 1)))
  if (actionTier(s.act) == TierLook)
    {
      state: { ...s, stage: AgentReading, card: confirmedCard, lookRead: asked },
      out: List(RunAgentRead({
        ticket: asked.ticket,
        account: s.account,
        act: s.act,
        targetItem: s.targetItem,
        itemLimit: s.itemLimit,
        extractLimit: s.extractLimit,
        acknowledgeAbuse: false,
      })),
    }
  else
    {
      state: { ...s, stage: AgentWriting, card: confirmedCard, writeAttempt: att },
      out: List(RunAgentWrite({
        attempt: att.id,
        account: s.account,
        act: s.act,
        targetItem: s.targetItem,
        dangerConfirmed: s.dangerCard,
        publicLink: s.publicLink,
        externalRecipient: s.externalRecipient,
      })),
    }

pure def canDeclineAction(s: AgentDrive, by: O::Actor): bool =
  by == O::Owner and s.stage == AgentAwaitingApproval

pure def declineAction(s: AgentDrive, by: O::Actor): Moved =
  {
    state: { ...s, stage: AgentIdle, completeCard: false, card: V::dismiss(s.card), outcome: OutcomeDeclined },
    out: List(ReportAgentOutcome({ outcome: OutcomeDeclined })),
  }

pure def canWithdrawAction(s: AgentDrive, by: O::Actor): bool =
  by == O::Agent and (s.stage == AgentPreparingCard or s.stage == AgentAwaitingApproval)

pure def withdrawAction(s: AgentDrive, by: O::Actor): Moved =
  {
    state: { ...s, stage: AgentIdle, completeCard: false, card: V::dismiss(s.card), outcome: OutcomeWithdrawn },
    out: List(ReportAgentOutcome({ outcome: OutcomeWithdrawn })),
  }
```

### Look answers deliver results to the agent only when framed as untrusted data and within 50 items and 64 KiB

```quint
pure def canLookAnswered(s: AgentDrive, ticket: int, ok: bool, itemCount: int, extractedBytes: int, framedUntrusted: bool): bool =
  s.stage == AgentReading and R::canAnswer(s.lookRead, ticket)
    and itemCount >= 0 and itemCount <= s.itemLimit
    and extractedBytes >= 0 and extractedBytes <= s.extractLimit
    and (ok implies framedUntrusted)

pure def lookAnswered(s: AgentDrive, ticket: int, ok: bool, itemCount: int, extractedBytes: int, framedUntrusted: bool): Moved =
  val nextRead = R::answer(s.lookRead, ok)
  if (ok)
    {
      state: {
        ...s,
        stage: AgentIdle,
        lookRead: nextRead,
        lastItemCount: itemCount,
        lastExtractedBytes: extractedBytes,
        lastFramedUntrusted: framedUntrusted,
        outcome: OutcomeDone,
      },
      out: List(
        DeliverFramedResult({
          account: s.account,
          act: s.act,
          itemCount: itemCount,
          extractedBytes: extractedBytes,
          framedUntrusted: framedUntrusted,
        }),
        ReportAgentOutcome({ outcome: OutcomeDone }),
      ),
    }
  else
    {
      state: { ...s, stage: AgentIdle, lookRead: nextRead, outcome: OutcomeRefused },
      out: List(ReportAgentOutcome({ outcome: OutcomeRefused })),
    }
```

### Confirmed Change and HighRiskShareDelete actions read back before reporting Done, and Docs/Slides revision mismatches report OutcomeConflicted

```quint
pure def canWriteAnswered(s: AgentDrive, attemptId: int): bool =
  s.stage == AgentWriting and A::canConclude(s.writeAttempt, attemptId)

pure def writeAnswered(s: AgentDrive, attemptId: int, confirmed: bool, known: bool): Moved =
  val att = A::conclude(s.writeAttempt, confirmed, known)
  val check = R::ask(s.checkRead)
  val outc = if (att.outcome == A::Refused) OutcomeRefused else OutcomeInDoubt
  if (att.outcome == A::Confirmed and O::provable(operationOf(s.act)))
    {
      state: { ...s, stage: AgentReadingBack, writeAttempt: att, checkRead: check },
      out: List(RunAgentReadBack({ ticket: check.ticket, account: s.account, act: s.act, targetItem: s.targetItem })),
    }
  else if (att.outcome == A::Confirmed)
    {
      state: { ...s, stage: AgentIdle, writeAttempt: att, outcome: OutcomeDone },
      out: List(ReportAgentOutcome({ outcome: OutcomeDone })),
    }
  else
    {
      state: { ...s, stage: AgentIdle, writeAttempt: att, outcome: outc },
      out: List(ReportAgentOutcome({ outcome: outc })),
    }

pure def canWriteConflicted(s: AgentDrive, attemptId: int): bool =
  s.stage == AgentWriting and (s.act == ActEditDoc or s.act == ActEditSlide) and A::canConclude(s.writeAttempt, attemptId)

pure def writeConflicted(s: AgentDrive, attemptId: int): Moved =
  {
    state: { ...s, stage: AgentIdle, writeAttempt: A::conclude(s.writeAttempt, false, true), outcome: OutcomeConflicted },
    out: List(ReportAgentOutcome({ outcome: OutcomeConflicted })),
  }

pure def canReadBackAnswered(s: AgentDrive, ticket: int): bool =
  s.stage == AgentReadingBack and R::canAnswer(s.checkRead, ticket)

pure def readBackAnswered(s: AgentDrive, ticket: int, verified: bool): Moved =
  val nextOutcome = if (verified) OutcomeDone else OutcomeUnverified
  {
    state: { ...s, stage: AgentIdle, checkRead: R::answer(s.checkRead, verified), outcome: nextOutcome },
    out: List(ReportAgentOutcome({ outcome: nextOutcome })),
  }
```

### Invariants enforce phone-verified cards, bounded reads, untrusted-data framing, no acknowledgeAbuse, Shared Drive EmptyTrash refusal, read-back verification and owner-only approval

```quint
pure def alwaysAgentBoundsAndCardIntegrityHold(s: AgentDrive): bool =
  s.itemLimit >= 1 and s.itemLimit <= maxListPageSize
    and s.extractLimit >= 1 and s.extractLimit <= maxAgentExtractBytes
    and s.lastItemCount >= 0 and s.lastItemCount <= maxListPageSize
    and s.lastExtractedBytes >= 0 and s.lastExtractedBytes <= maxAgentExtractBytes
    and (s.lastExtractedBytes > 0 implies s.lastFramedUntrusted)
    and (s.lastItemCount > 0 implies s.lastFramedUntrusted)
    and (s.stage == AgentAwaitingApproval iff s.card.showing)
    and (s.card.showing implies s.completeCard)
    and (s.stage == AgentPreparingCard implies not(s.completeCard))
    and (s.stage == AgentReading iff s.lookRead.status == R::Loading)
    and (s.stage == AgentWriting iff A::inFlight(s.writeAttempt))
    and (s.stage == AgentReadingBack iff s.checkRead.status == R::Loading)
    and (s.stage != AgentIdle implies (
      s.act != ActShowDrive
        and s.dangerCard == (isHighRiskAction(s.act) or s.publicLink or s.externalRecipient)
        and actionPermittedByAccess(s.account, s.grant, s.driveChangesEnabled, s.act)
    ))
    and ((s.stage == AgentReading or s.stage == AgentWriting or s.stage == AgentReadingBack) implies (
      s.completeCard and not(s.act == ActEmptyTrash and s.targetSharedDrive and not(s.targetCanDeleteChildren))
    ))
    and (s.stage == AgentReading implies actionTier(s.act) == TierLook)
    and (s.stage == AgentWriting implies (actionTier(s.act) != TierLook and actionTier(s.act) != TierShow))
    and (s.stage == AgentReadingBack implies (O::provable(operationOf(s.act)) and s.writeAttempt.outcome == A::Confirmed))

pure def stepUntrustedFramingAndOwnerApprovalEnforced(before: AgentDrive, via: str, after: AgentDrive, out: List[Effect]): bool =
  out.every(e => match e {
    | ShowInDrive(sh) =>
        via == "showDrive" and sh.account == before.account and before.account > 0
    | DeliverFramedResult(r) =>
        r.framedUntrusted and r.itemCount <= maxListPageSize and r.extractedBytes <= maxAgentExtractBytes and r.account == before.account
    | RunAgentRead(r) =>
        via == "approveAction" and V::canConfirm(before.card) and before.completeCard and not(r.acknowledgeAbuse)
          and r.itemLimit <= maxListPageSize and r.extractLimit <= maxAgentExtractBytes
    | RunAgentWrite(w) =>
        via == "approveAction" and V::canConfirm(before.card) and before.completeCard
          and (isHighRiskAction(w.act) implies w.dangerConfirmed)
          and not(w.act == ActEmptyTrash and before.targetSharedDrive and not(before.targetCanDeleteChildren))
    | _ => true
  })

pure def lawAgentNeverApprovesOrDeclinesItsOwnAction(s: AgentDrive): bool =
  not(canApproveAction(s, O::Agent)) and not(canDeclineAction(s, O::Agent))
    and not(canCardPrepared(s, O::Agent)) and not(canCardPrepared(s, O::Owner))

pure val eval_refuse_canCardPrepared = { by: O::Agent }
pure val eval_refuse_canApproveAction = { by: O::Agent }
pure val eval_refuse_canDeclineAction = { by: O::Agent }
pure val eval_refuse_canSyncAccess = { account: -1, grant: { read: false, write: false }, driveChangesEnabled: false }
```

### Allow-listed Show, bounded framed reads, Make, Change with conflict/read-back, mid-flight revocation and Shared Drive EmptyTrash refusal are all reachable

```quint
pure def sometimesFramedLookDelivered(s: AgentDrive): bool =
  s.outcome == OutcomeDone and s.lastFramedUntrusted and s.lastExtractedBytes > 0 and actionTier(s.act) == TierLook

pure def sometimesMakeCompleted(s: AgentDrive): bool =
  s.outcome == OutcomeDone and actionTier(s.act) == TierMake

pure def sometimesChangeVerifiedByReadBack(s: AgentDrive): bool =
  s.outcome == OutcomeDone and actionTier(s.act) == TierChange and s.checkRead.status == R::Loaded

pure def sometimesDocEditConflicted(s: AgentDrive): bool =
  s.outcome == OutcomeConflicted and s.act == ActEditDoc

pure def sometimesHighRiskDangerCardApprovedAndVerified(s: AgentDrive): bool =
  s.outcome == OutcomeDone and isHighRiskAction(s.act) and s.dangerCard and s.checkRead.status == R::Loaded

pure def sometimesSharedDriveEmptyTrashRefusedWithoutCap(s: AgentDrive): bool =
  s.outcome == OutcomeRefused and s.act == ActEmptyTrash and s.targetSharedDrive and not(s.targetCanDeleteChildren)

pure def sometimesMidFlightRevocationAborts(s: AgentDrive): bool =
  s.outcome == OutcomeWithdrawn and s.lookRead.status == R::Failed

pure val eval_witness_sometimesFramedLookDelivered = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActReadFile, 1, 10, 4096, O::Agent),
  ("cardPrepared", true, false, false, false, false, O::Phone),
  ("approveAction", O::Owner),
  ("lookAnswered", 1, true, 1, 4096, true, O::Owner),
)

pure val eval_witness_sometimesDocEditConflicted = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActEditDoc, 1, 10, 1024, O::Agent),
  ("cardPrepared", true, false, false, false, false, O::Phone),
  ("approveAction", O::Owner),
  ("writeConflicted", 1, O::Owner),
)

pure val eval_witness_sometimesHighRiskDangerCardApprovedAndVerified = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActShareFile, 1, 10, 1024, O::Agent),
  ("cardPrepared", true, false, false, true, true, O::Phone),
  ("approveAction", O::Owner),
  ("writeAnswered", 1, true, true, O::Owner),
  ("readBackAnswered", 1, true, O::Owner),
)

pure val eval_witness_sometimesSharedDriveEmptyTrashRefusedWithoutCap = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActEmptyTrash, 0, 10, 1024, O::Agent),
  ("cardPrepared", true, true, false, false, false, O::Phone),
)

pure val eval_witness_sometimesMidFlightRevocationAborts = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActReadFile, 1, 10, 4096, O::Agent),
  ("cardPrepared", true, false, false, false, false, O::Phone),
  ("approveAction", O::Owner),
  ("syncAccess", 2, { read: true, write: true }, true, O::Owner),
)

pure val eval_witness_canShowDrive = (
  ("syncAccess", 1, { read: true, write: false }, false, O::Owner),
  ("showDrive", 1, O::Direct, O::Agent),
)

pure val eval_witness_sometimesMakeCompleted = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActCreateDoc, 0, 10, 1024, O::Agent),
  ("cardPrepared", true, false, false, false, false, O::Phone),
  ("approveAction", O::Owner),
  ("writeAnswered", 1, true, true, O::Owner),
)

pure val eval_witness_sometimesChangeVerifiedByReadBack = (
  ("syncAccess", 1, { read: true, write: true }, true, O::Owner),
  ("proposeAction", ActEditDoc, 1, 10, 1024, O::Agent),
  ("cardPrepared", true, false, false, false, false, O::Phone),
  ("approveAction", O::Owner),
  ("writeAnswered", 1, true, true, O::Owner),
  ("readBackAnswered", 1, true, O::Owner),
)
```
