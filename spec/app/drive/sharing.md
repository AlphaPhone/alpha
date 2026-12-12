# Drive sharing, permissions, access proposals and destructive actions

Access control and irreversible destructive operations in [Drive](./index.md):
managing collaborator roles (`reader`, `commenter`, `writer` — never silent
ownership transfer), switching General access between `Restricted` and
`AnyoneWithLink`, listing and resolving per-file access requests via Drive v3
`files.accessproposals.{list,resolve}` (`Accept` with two-step owner review,
`Deny` by owner), permanently deleting a trashed item (`DeleteForever`), and
emptying My Drive Trash or a Shared Drive Trash (`files.emptyTrash?driveId=`
when `canDeleteChildrenCap` is true). Permission reads reuse
[Read](../../kit/read.md), two-step danger confirmations reuse
[Review](../../kit/review.md), outbound API calls run at most once through
[Attempt](../../kit/attempt.md), and every mutating or confirming transition
requires `by == Owner` via [Actor](../../kit/actor.md). Live ACL, access
proposal and trash state never mutates optimistically on dispatch: it updates
only when Google confirms the attempt or delivers a fresh readback.

## Story: Share files, resolve access proposals and manage permissions safely

> As the owner, I want to add, update or revoke collaborators, review and
> resolve incoming access requests (`accessproposals`), and control General
> access under my Drive write grant and file capabilities, with an explicit
> two-step confirmation before making any file public, sharing externally,
> upgrading an external collaborator's role or approving an access proposal,
> and I never want Alpha to claim access was revoked when the server call
> failed.

### Sharing holds the active item, capabilities, privacy flag, live permissions, pending access proposals, two-step confirmation review and in-flight attempt target

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import review as V from "../../kit/review"
import actor.* from "../../kit/actor"
import access.* from "./access"

type ShareRole = RoleReader | RoleCommenter | RoleWriter
type GeneralAccess = Restricted | AnyoneWithLink
type PendingDanger =
  | NoDanger
  | ConfirmPublicLink
  | ConfirmExternalShare
  | ConfirmExternalUpgrade
  | ConfirmAcceptProposal
  | ConfirmDeleteForever
  | ConfirmEmptyTrash
type InFlightShare =
  | NoInFlight
  | InFlightAddInternal
  | InFlightAddExternal
  | InFlightUpdateRole
  | InFlightRevoke
  | InFlightRestrict
  | InFlightPublicLink
  | InFlightAcceptProposal
  | InFlightDenyProposal
  | InFlightDeleteForever
  | InFlightEmptyTrash

type Sharing = {
  account: int,
  grant: DriveGrant,
  online: bool,
  itemId: int,
  inTrash: bool,
  isSharedDrive: bool,
  canShareCap: bool,
  canDeleteCap: bool,
  canDeleteChildrenCap: bool,
  trashCount: int,
  secret: bool,
  permissionsRead: R::Read,
  collaborators: Set[int],
  pendingProposals: Set[int],
  generalAccess: GeneralAccess,
  linkRole: ShareRole,
  pending: PendingDanger,
  pendingPerson: int,
  pendingRole: ShareRole,
  pendingItem: int,
  pendingNotify: bool,
  confirmReview: V::Review,
  actionAttempt: A::Attempt,
  inFlightKind: InFlightShare,
  inFlightPerson: int,
  inFlightRole: ShareRole,
  inFlightItem: int,
}

type Effect =
  | LoadPermissions({ ticket: int, account: int, itemId: int })
  | AddPermission({ attempt: int, account: int, itemId: int, person: int, role: ShareRole, external: bool, notify: bool })
  | UpdatePermission({ attempt: int, account: int, itemId: int, person: int, role: ShareRole, external: bool })
  | RevokePermission({ attempt: int, account: int, itemId: int, person: int })
  | SetGeneral({ attempt: int, account: int, itemId: int, access: GeneralAccess, role: ShareRole })
  | ResolveAccessProposal({ attempt: int, account: int, itemId: int, proposalId: int, accept: bool, role: ShareRole })
  | RunDeleteForever({ attempt: int, account: int, itemId: int })
  | RunEmptyTrash({ attempt: int, account: int, sharedDrive: bool })

type Moved = { state: Sharing, out: List[Effect] }

pure val initial: Sharing = {
  account: 0,
  grant: noDriveAccess,
  online: true,
  itemId: 0,
  inTrash: false,
  isSharedDrive: false,
  canShareCap: false,
  canDeleteCap: false,
  canDeleteChildrenCap: false,
  trashCount: 0,
  secret: false,
  permissionsRead: R::unread,
  collaborators: Set(),
  pendingProposals: Set(),
  generalAccess: Restricted,
  linkRole: RoleReader,
  pending: NoDanger,
  pendingPerson: 0,
  pendingRole: RoleReader,
  pendingItem: 0,
  pendingNotify: true,
  confirmReview: V::unreviewed,
  actionAttempt: A::plan(0),
  inFlightKind: NoInFlight,
  inFlightPerson: 0,
  inFlightRole: RoleReader,
  inFlightItem: 0,
}

pure def hasWriteAccess(s: Sharing): bool =
  s.account > 0 and s.online and allowsDrive(s.grant, DriveWrite)

pure def idleForAction(s: Sharing): bool =
  not(s.confirmReview.showing) and s.pending == NoDanger and not(A::inFlight(s.actionAttempt)) and s.inFlightKind == NoInFlight
```

### What the simulator tries

```quint
pure val accountValues = Set(0, 1, 2)
pure val itemIdValues = Set(0, 1)
pure val personValues = Set(1, 2)
pure val proposalIdValues = Set(1, 2)
pure val ticketValues = Set(1, 2, 3)
pure val attemptIdValues = Set(1, 2, 3)
pure val trashCountValues = Set(0, 2)
pure val collaboratorsValues = Set(Set(), Set(1))
pure val proposalsValues = Set(Set(), Set(1))
```

### Opening the panel loads permissions and pending access proposals (or opens the Trash-root banner with itemId 0); losing access or restarting cuts off in-flight actions

```quint
pure def canOpenPanel(s: Sharing, account: int, grant: DriveGrant, online: bool, itemId: int, inTrash: bool, isSharedDrive: bool, canShareCap: bool, canDeleteCap: bool, canDeleteChildrenCap: bool, trashCount: int, by: Actor): bool =
  by == Owner and account > 0 and online and allowsDrive(grant, DriveRead) and itemId >= 0 and (itemId > 0 or inTrash) and trashCount >= 0 and not(A::inFlight(s.actionAttempt))

pure def openPanel(s: Sharing, account: int, grant: DriveGrant, online: bool, itemId: int, inTrash: bool, isSharedDrive: bool, canShareCap: bool, canDeleteCap: bool, canDeleteChildrenCap: bool, trashCount: int, by: Actor): Moved =
  val shouldLoad = itemId > 0 and online and allowsDrive(grant, DriveRead)
  val nextRead = if (shouldLoad) R::ask(s.permissionsRead) else R::drop(s.permissionsRead)
  val nextState = {
    ...s,
    account: account,
    grant: grant,
    online: online,
    itemId: itemId,
    inTrash: inTrash,
    isSharedDrive: isSharedDrive,
    canShareCap: canShareCap,
    canDeleteCap: canDeleteCap,
    canDeleteChildrenCap: canDeleteChildrenCap,
    trashCount: trashCount,
    secret: itemId > 0,
    permissionsRead: nextRead,
    collaborators: Set(),
    pendingProposals: Set(),
    generalAccess: Restricted,
    linkRole: RoleReader,
    pending: NoDanger,
    pendingPerson: 0,
    pendingRole: RoleReader,
    pendingItem: 0,
    pendingNotify: true,
    confirmReview: V::dismiss(s.confirmReview),
    inFlightKind: NoInFlight,
    inFlightPerson: 0,
    inFlightRole: RoleReader,
    inFlightItem: 0,
  }
  if (shouldLoad)
    { state: nextState, out: List(LoadPermissions({ ticket: nextRead.ticket, account: account, itemId: itemId })) }
  else { state: nextState, out: List() }

pure def canSyncAccess(s: Sharing, signedIn: bool, account: int, grant: DriveGrant, online: bool): bool =
  account >= 0 and (signedIn implies account > 0) and (not(signedIn) implies account == 0)

pure def syncAccess(s: Sharing, signedIn: bool, account: int, grant: DriveGrant, online: bool): Sharing =
  val switched = not(signedIn) or account != s.account
  val canWriteNow = signedIn and online and account > 0 and allowsDrive(grant, DriveWrite)
  val canReadNow = signedIn and online and account > 0 and allowsDrive(grant, DriveRead)
  val forget = switched or not(canReadNow)
  val keepFlight = not(switched) and canWriteNow and A::inFlight(s.actionAttempt)
  val keepPending = not(switched) and canWriteNow and s.confirmReview.showing
  {
    ...s,
    account: if (signedIn) account else 0,
    grant: if (signedIn) grant else noDriveAccess,
    online: online,
    itemId: if (forget) 0 else s.itemId,
    inTrash: if (forget) false else s.inTrash,
    secret: if (forget) false else (s.itemId > 0 or keepPending),
    permissionsRead: if (forget) R::drop(s.permissionsRead) else s.permissionsRead,
    collaborators: if (forget) Set() else s.collaborators,
    pendingProposals: if (forget) Set() else s.pendingProposals,
    generalAccess: if (forget) Restricted else s.generalAccess,
    linkRole: if (forget) RoleReader else s.linkRole,
    trashCount: if (forget) 0 else s.trashCount,
    isSharedDrive: if (forget) false else s.isSharedDrive,
    canShareCap: if (forget) false else s.canShareCap,
    canDeleteCap: if (forget) false else s.canDeleteCap,
    canDeleteChildrenCap: if (forget) false else s.canDeleteChildrenCap,
    pending: if (keepPending) s.pending else NoDanger,
    pendingRole: if (keepPending) s.pendingRole else RoleReader,
    pendingNotify: if (keepPending) s.pendingNotify else true,
    pendingPerson: if (keepPending) s.pendingPerson else 0,
    pendingItem: if (keepPending) s.pendingItem else 0,
    confirmReview: if (keepPending) s.confirmReview else V::dismiss(s.confirmReview),
    actionAttempt: if (keepFlight) s.actionAttempt else A::cutOff(s.actionAttempt),
    inFlightKind: if (keepFlight) s.inFlightKind else NoInFlight,
    inFlightRole: if (keepFlight) s.inFlightRole else RoleReader,
    inFlightPerson: if (keepFlight) s.inFlightPerson else 0,
    inFlightItem: if (keepFlight) s.inFlightItem else 0,
  }

pure def restart(s: Sharing): Sharing =
  {
    ...initial,
    account: s.account,
    grant: s.grant,
    online: s.online,
    permissionsRead: R::drop(s.permissionsRead),
    confirmReview: V::dismiss(s.confirmReview),
    actionAttempt: A::cutOff(s.actionAttempt),
  }

pure def canPermissionsLoaded(s: Sharing, ticket: int): bool =
  s.itemId > 0 and s.online and allowsDrive(s.grant, DriveRead) and R::canAnswer(s.permissionsRead, ticket)

pure def permissionsLoaded(s: Sharing, ticket: int, ok: bool, collaborators: Set[int], proposals: Set[int], generalAccess: GeneralAccess, linkRole: ShareRole): Sharing =
  {
    ...s,
    permissionsRead: R::answer(s.permissionsRead, ok),
    collaborators: if (ok) collaborators else s.collaborators,
    pendingProposals: if (ok) proposals else s.pendingProposals,
    generalAccess: if (ok) generalAccess else s.generalAccess,
    linkRole: if (ok) linkRole else s.linkRole,
    confirmReview: if (s.confirmReview.showing) V::revise(s.confirmReview) else s.confirmReview,
  }
```

### Direct owner sharing actions and access-proposal denials require canShareCap and record in-flight intent without mutating live ACL state before confirmation

The shell checks the receiving address against the active account before
dispatch. Unknown recipients require review. Membership is keyed by the
provider permission ID, not an email address or access proposal ID. New grants
and accepted proposals therefore require a fresh permission read. Per-person
roles come from that read.

```quint
pure def canAddInternalCollaborator(s: Sharing, person: int, role: ShareRole, notify: bool, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and person > 0 and not(s.collaborators.contains(person))

pure def addInternalCollaborator(s: Sharing, person: int, role: ShareRole, notify: bool, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(s.actionAttempt.id + 1)))
  {
    state: {
      ...s,
      actionAttempt: att,
      inFlightKind: InFlightAddInternal,
      inFlightPerson: person,
      inFlightRole: role,
      inFlightItem: s.itemId,
    },
    out: List(AddPermission({ attempt: att.id, account: s.account, itemId: s.itemId, person: person, role: role, external: false, notify: notify })),
  }

pure def canUpdateInternalCollaboratorRole(s: Sharing, person: int, role: ShareRole, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and person > 0 and s.collaborators.contains(person)

pure def updateInternalCollaboratorRole(s: Sharing, person: int, role: ShareRole, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(s.actionAttempt.id + 1)))
  {
    state: {
      ...s,
      actionAttempt: att,
      inFlightKind: InFlightUpdateRole,
      inFlightPerson: person,
      inFlightRole: role,
      inFlightItem: s.itemId,
    },
    out: List(UpdatePermission({ attempt: att.id, account: s.account, itemId: s.itemId, person: person, role: role, external: false })),
  }

pure def canRevokeCollaborator(s: Sharing, person: int, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and person > 0 and s.collaborators.contains(person)

pure def revokeCollaborator(s: Sharing, person: int, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(s.actionAttempt.id + 1)))
  {
    state: {
      ...s,
      actionAttempt: att,
      inFlightKind: InFlightRevoke,
      inFlightPerson: person,
      inFlightItem: s.itemId,
    },
    out: List(RevokePermission({ attempt: att.id, account: s.account, itemId: s.itemId, person: person })),
  }

pure def canRestrictGeneralAccess(s: Sharing, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and s.generalAccess == AnyoneWithLink

pure def restrictGeneralAccess(s: Sharing, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(s.actionAttempt.id + 1)))
  {
    state: {
      ...s,
      actionAttempt: att,
      inFlightKind: InFlightRestrict,
      inFlightRole: RoleReader,
      inFlightItem: s.itemId,
    },
    out: List(SetGeneral({ attempt: att.id, account: s.account, itemId: s.itemId, access: Restricted, role: RoleReader })),
  }

pure def canDenyAccessProposal(s: Sharing, proposalId: int, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and proposalId > 0 and s.pendingProposals.contains(proposalId)

pure def denyAccessProposal(s: Sharing, proposalId: int, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(s.actionAttempt.id + 1)))
  {
    state: {
      ...s,
      actionAttempt: att,
      inFlightKind: InFlightDenyProposal,
      inFlightPerson: proposalId,
      inFlightItem: s.itemId,
    },
    out: List(ResolveAccessProposal({ attempt: att.id, account: s.account, itemId: s.itemId, proposalId: proposalId, accept: false, role: RoleReader })),
  }
```

## Story: Two-step confirmation for public links, external sharing, access-proposal approval and permanent deletion

> As the owner, I want public link sharing (`AnyoneWithLink`), external
> sharing, external role upgrades, accepting incoming access proposals,
> `DeleteForever` (requiring `canDeleteCap`) and `EmptyTrash` (allowed on My
> Drive and on Shared Drives where `canDeleteChildrenCap` is true) to require
> an explicit two-step owner confirmation, updating live state only after
> server confirmation.

### High-risk sharing, access-proposal acceptance and deletion actions stage into a Review before dispatching

```quint
pure def canStagePublicLink(s: Sharing, role: ShareRole, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and (s.generalAccess != AnyoneWithLink or role != s.linkRole)

pure def stagePublicLink(s: Sharing, role: ShareRole, by: Actor): Sharing =
  {
    ...s,
    secret: true,
    pending: ConfirmPublicLink,
    pendingPerson: 0,
    pendingRole: role,
    pendingItem: s.itemId,
    pendingNotify: false,
    confirmReview: V::present(V::revise(s.confirmReview)),
  }

pure def canStageExternalShare(s: Sharing, person: int, role: ShareRole, notify: bool, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and person > 0 and not(s.collaborators.contains(person))

pure def stageExternalShare(s: Sharing, person: int, role: ShareRole, notify: bool, by: Actor): Sharing =
  {
    ...s,
    secret: true,
    pending: ConfirmExternalShare,
    pendingPerson: person,
    pendingRole: role,
    pendingItem: s.itemId,
    pendingNotify: notify,
    confirmReview: V::present(V::revise(s.confirmReview)),
  }

pure def canStageExternalRoleUpgrade(s: Sharing, person: int, role: ShareRole, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and person > 0 and s.collaborators.contains(person) and role != RoleReader

pure def stageExternalRoleUpgrade(s: Sharing, person: int, role: ShareRole, by: Actor): Sharing =
  {
    ...s,
    secret: true,
    pending: ConfirmExternalUpgrade,
    pendingPerson: person,
    pendingRole: role,
    pendingItem: s.itemId,
    pendingNotify: false,
    confirmReview: V::present(V::revise(s.confirmReview)),
  }

pure def canStageAcceptProposal(s: Sharing, proposalId: int, role: ShareRole, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId > 0 and not(s.inTrash) and s.canShareCap and s.permissionsRead.status == R::Loaded
    and proposalId > 0 and s.pendingProposals.contains(proposalId)

pure def stageAcceptProposal(s: Sharing, proposalId: int, role: ShareRole, by: Actor): Sharing =
  {
    ...s,
    secret: true,
    pending: ConfirmAcceptProposal,
    pendingPerson: proposalId,
    pendingRole: role,
    pendingItem: s.itemId,
    pendingNotify: false,
    confirmReview: V::present(V::revise(s.confirmReview)),
  }

pure def canStageDeleteForever(s: Sharing, itemId: int, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and itemId > 0 and itemId == s.itemId and s.inTrash and s.canDeleteCap

pure def stageDeleteForever(s: Sharing, itemId: int, by: Actor): Sharing =
  {
    ...s,
    secret: true,
    pending: ConfirmDeleteForever,
    pendingPerson: 0,
    pendingRole: RoleReader,
    pendingItem: itemId,
    pendingNotify: false,
    confirmReview: V::present(V::revise(s.confirmReview)),
  }

pure def canStageEmptyTrash(s: Sharing, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and idleForAction(s)
    and s.itemId == 0 and s.inTrash and (not(s.isSharedDrive) or s.canDeleteChildrenCap) and s.trashCount > 0

pure def stageEmptyTrash(s: Sharing, by: Actor): Sharing =
  {
    ...s,
    secret: true,
    pending: ConfirmEmptyTrash,
    pendingPerson: 0,
    pendingRole: RoleReader,
    pendingItem: 0,
    pendingNotify: false,
    confirmReview: V::present(V::revise(s.confirmReview)),
  }
```

### Confirming dispatches the staged attempt without optimistic ACL mutation; live ACL, proposal and trash state changes only when actionEnded confirms success

```quint
pure def canConfirmPending(s: Sharing, by: Actor): bool =
  by == Owner and hasWriteAccess(s) and V::canConfirm(s.confirmReview) and s.pending != NoDanger
    and not(A::inFlight(s.actionAttempt)) and s.inFlightKind == NoInFlight

pure def confirmPending(s: Sharing, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(s.actionAttempt.id + 1)))
  val cleared = {
    ...s,
    pending: NoDanger,
    pendingPerson: 0,
    pendingRole: RoleReader,
    pendingItem: 0,
    pendingNotify: true,
    confirmReview: V::confirm(s.confirmReview),
    actionAttempt: att,
  }
  if (s.pending == ConfirmPublicLink)
    {
      state: { ...cleared, inFlightKind: InFlightPublicLink, inFlightRole: s.pendingRole, inFlightItem: s.pendingItem },
      out: List(SetGeneral({ attempt: att.id, account: s.account, itemId: s.pendingItem, access: AnyoneWithLink, role: s.pendingRole })),
    }
  else if (s.pending == ConfirmExternalShare)
    {
      state: { ...cleared, inFlightKind: InFlightAddExternal, inFlightPerson: s.pendingPerson, inFlightRole: s.pendingRole, inFlightItem: s.pendingItem },
      out: List(AddPermission({ attempt: att.id, account: s.account, itemId: s.pendingItem, person: s.pendingPerson, role: s.pendingRole, external: true, notify: s.pendingNotify })),
    }
  else if (s.pending == ConfirmExternalUpgrade)
    {
      state: { ...cleared, inFlightKind: InFlightUpdateRole, inFlightPerson: s.pendingPerson, inFlightRole: s.pendingRole, inFlightItem: s.pendingItem },
      out: List(UpdatePermission({ attempt: att.id, account: s.account, itemId: s.pendingItem, person: s.pendingPerson, role: s.pendingRole, external: true })),
    }
  else if (s.pending == ConfirmAcceptProposal)
    {
      state: { ...cleared, inFlightKind: InFlightAcceptProposal, inFlightPerson: s.pendingPerson, inFlightRole: s.pendingRole, inFlightItem: s.pendingItem },
      out: List(ResolveAccessProposal({ attempt: att.id, account: s.account, itemId: s.pendingItem, proposalId: s.pendingPerson, accept: true, role: s.pendingRole })),
    }
  else if (s.pending == ConfirmDeleteForever)
    {
      state: { ...cleared, inFlightKind: InFlightDeleteForever, inFlightItem: s.pendingItem },
      out: List(RunDeleteForever({ attempt: att.id, account: s.account, itemId: s.pendingItem })),
    }
  else
    {
      state: { ...cleared, inFlightKind: InFlightEmptyTrash },
      out: List(RunEmptyTrash({ attempt: att.id, account: s.account, sharedDrive: s.isSharedDrive })),
    }

pure def canDismissPending(s: Sharing, by: Actor): bool =
  by == Owner and s.confirmReview.showing

pure def dismissPending(s: Sharing, by: Actor): Sharing =
  {
    ...s,
    secret: s.itemId > 0,
    pending: NoDanger,
    pendingPerson: 0,
    pendingRole: RoleReader,
    pendingItem: 0,
    pendingNotify: true,
    confirmReview: V::dismiss(s.confirmReview),
  }

pure def canActionEnded(s: Sharing, attemptId: int): bool =
  A::canConclude(s.actionAttempt, attemptId)

pure def actionEnded(s: Sharing, attemptId: int, confirmed: bool, known: bool): Moved =
  val ok = confirmed and known
  val nextCollab =
    if (not(ok)) s.collaborators
    else if (s.inFlightKind == InFlightRevoke) s.collaborators.exclude(Set(s.inFlightPerson))
    else if (s.inFlightKind == InFlightDeleteForever) Set()
    else s.collaborators
  val nextProposals =
    if (not(ok)) s.pendingProposals
    else if (s.inFlightKind == InFlightAcceptProposal or s.inFlightKind == InFlightDenyProposal)
      s.pendingProposals.exclude(Set(s.inFlightPerson))
    else if (s.inFlightKind == InFlightDeleteForever) Set()
    else s.pendingProposals
  val nextGeneral =
    if (not(ok)) s.generalAccess
    else if (s.inFlightKind == InFlightPublicLink) AnyoneWithLink
    else if (s.inFlightKind == InFlightRestrict or s.inFlightKind == InFlightDeleteForever) Restricted
    else s.generalAccess
  val nextLinkRole =
    if (ok and s.inFlightKind == InFlightPublicLink) s.inFlightRole
    else if (ok and (s.inFlightKind == InFlightRestrict or s.inFlightKind == InFlightDeleteForever)) RoleReader
    else s.linkRole
  val nextItem = if (ok and s.inFlightKind == InFlightDeleteForever) 0 else s.itemId
  val nextInTrash = if (ok and s.inFlightKind == InFlightDeleteForever) false else s.inTrash
  val nextTrashCount =
    if (ok and s.inFlightKind == InFlightEmptyTrash) 0
    else if (ok and s.inFlightKind == InFlightDeleteForever and s.trashCount > 0) s.trashCount - 1
    else s.trashCount
  val refresh = ok and nextItem > 0 and (
    s.inFlightKind == InFlightAddInternal or s.inFlightKind == InFlightAddExternal or s.inFlightKind == InFlightAcceptProposal
  )
  val nextRead =
    if (refresh) R::ask(s.permissionsRead)
    else if (nextItem == 0) R::drop(s.permissionsRead)
    else s.permissionsRead
  val completed = {
    ...s,
    itemId: nextItem,
    permissionsRead: nextRead,
    inTrash: nextInTrash,
    secret: nextItem > 0,
    trashCount: nextTrashCount,
    collaborators: nextCollab,
    pendingProposals: nextProposals,
    generalAccess: nextGeneral,
    linkRole: nextLinkRole,
    actionAttempt: A::conclude(s.actionAttempt, confirmed, known),
    inFlightKind: NoInFlight,
    inFlightPerson: 0,
    inFlightRole: RoleReader,
    inFlightItem: 0,
  }
  if (refresh)
    { state: completed, out: List(LoadPermissions({ ticket: nextRead.ticket, account: s.account, itemId: nextItem })) }
  else { state: completed, out: List() }
```

### Security invariants prove no optimistic ACL mutation, two-step confirmation, Shared Drive EmptyTrash capability gating, access-proposal safety, privacy, and total agent refusal

```quint
pure def alwaysConfirmationAndFlightIntegrityHold(s: Sharing): bool =
  (s.confirmReview.showing iff (s.pending != NoDanger))
    and (A::inFlight(s.actionAttempt) iff (s.inFlightKind != NoInFlight))
    and not(s.confirmReview.showing and A::inFlight(s.actionAttempt))
    and ((s.itemId > 0 or s.confirmReview.showing) implies s.secret)
    and (s.pending == ConfirmEmptyTrash implies (s.itemId == 0 and s.inTrash and (not(s.isSharedDrive) or s.canDeleteChildrenCap) and s.trashCount > 0))
    and (s.pending == ConfirmDeleteForever implies (s.inTrash and s.canDeleteCap and s.pendingItem > 0))
    and (s.pending == ConfirmExternalShare implies (s.canShareCap and s.pendingPerson > 0 and s.pendingItem > 0 and not(s.inTrash)))
    and (s.pending == ConfirmExternalUpgrade implies (s.canShareCap and s.pendingPerson > 0 and s.pendingItem > 0 and not(s.inTrash)))
    and (s.pending == ConfirmAcceptProposal implies (s.canShareCap and s.pendingPerson > 0 and s.pendingItem > 0 and not(s.inTrash)))
    and (s.pending == ConfirmPublicLink implies (s.canShareCap and s.pendingItem > 0 and not(s.inTrash)))

pure def stepHighRiskConfirmationAndNoOptimisticAclMutation(before: Sharing, via: str, after: Sharing, out: List[Effect]): bool =
  val dispatchStep =
    via == "addInternalCollaborator" or via == "updateInternalCollaboratorRole"
      or via == "revokeCollaborator" or via == "restrictGeneralAccess"
      or via == "denyAccessProposal" or via == "confirmPending"
  (dispatchStep implies (
    after.generalAccess == before.generalAccess
      and after.itemId == before.itemId
      and after.trashCount == before.trashCount
      and after.collaborators.subseteq(before.collaborators)
      and before.collaborators.subseteq(after.collaborators)
      and after.pendingProposals.subseteq(before.pendingProposals)
      and before.pendingProposals.subseteq(after.pendingProposals)
  ))
    and (via == "restart" implies (not(A::inFlight(after.actionAttempt)) and not(after.confirmReview.showing)))
    and out.every(e => match e {
      | SetGeneral(g) =>
          (g.access == AnyoneWithLink) implies (via == "confirmPending" and before.pending == ConfirmPublicLink and V::canConfirm(before.confirmReview))
      | AddPermission(a) =>
          a.external implies (via == "confirmPending" and before.pending == ConfirmExternalShare and V::canConfirm(before.confirmReview))
      | UpdatePermission(u) =>
          u.external implies (via == "confirmPending" and before.pending == ConfirmExternalUpgrade and V::canConfirm(before.confirmReview))
      | ResolveAccessProposal(p) =>
          p.accept implies (via == "confirmPending" and before.pending == ConfirmAcceptProposal and V::canConfirm(before.confirmReview))
      | RunDeleteForever(d) =>
          via == "confirmPending" and before.pending == ConfirmDeleteForever and V::canConfirm(before.confirmReview) and before.inTrash and before.canDeleteCap
      | RunEmptyTrash(t) =>
          via == "confirmPending" and before.pending == ConfirmEmptyTrash and V::canConfirm(before.confirmReview) and before.itemId == 0 and (not(before.isSharedDrive) or before.canDeleteChildrenCap)
      | _ => true
    })

pure def lawUnapprovedAgentCannotSharePubliclyExternallyOrDelete(s: Sharing, role: ShareRole, person: int, proposalId: int, itemId: int, notify: bool): bool =
  not(canStagePublicLink(s, role, Agent))
    and not(canStageExternalShare(s, person, role, notify, Agent))
    and not(canStageExternalRoleUpgrade(s, person, role, Agent))
    and not(canStageAcceptProposal(s, proposalId, role, Agent))
    and not(canDenyAccessProposal(s, proposalId, Agent))
    and not(canStageDeleteForever(s, itemId, Agent))
    and not(canStageEmptyTrash(s, Agent))
    and not(canConfirmPending(s, Agent))
    and not(canAddInternalCollaborator(s, person, role, notify, Agent))
    and not(canUpdateInternalCollaboratorRole(s, person, role, Agent))
    and not(canRevokeCollaborator(s, person, Agent))
    and not(canRestrictGeneralAccess(s, Agent))

pure val eval_refuse_canStagePublicLink = { role: RoleReader, by: Agent }
pure val eval_refuse_canStageExternalShare = { person: 1, role: RoleWriter, notify: true, by: Agent }
pure val eval_refuse_canStageExternalRoleUpgrade = { person: 1, role: RoleWriter, by: Agent }
pure val eval_refuse_canStageAcceptProposal = { proposalId: 1, role: RoleReader, by: Agent }
pure val eval_refuse_canDenyAccessProposal = { proposalId: 1, by: Agent }
pure val eval_refuse_canStageDeleteForever = { itemId: 1, by: Agent }
pure val eval_refuse_canStageEmptyTrash = { by: Agent }
pure val eval_refuse_canConfirmPending = { by: Agent }
pure val eval_refuse_canAddInternalCollaborator = { person: 1, role: RoleReader, notify: true, by: Agent }
```

### Public links, external sharing, access-proposal accept/deny, failed revoke keeping ACL intact, Shared Drive EmptyTrash and DeleteForever are all reachable

```quint
pure def sometimesPublicLinkGranted(s: Sharing): bool = s.generalAccess == AnyoneWithLink and s.actionAttempt.outcome == A::Confirmed
pure def sometimesFailedRevokeKeepsCollaborator(s: Sharing): bool = s.collaborators.contains(1) and s.actionAttempt.outcome == A::Refused
pure def sometimesAccessProposalAccepted(s: Sharing): bool = s.collaborators.contains(1) and not(s.pendingProposals.contains(2)) and s.permissionsRead.status == R::Loaded and s.actionAttempt.outcome == A::Confirmed
pure def sometimesDeleteForeverConfirmed(s: Sharing): bool = s.itemId == 0 and s.actionAttempt.outcome == A::Confirmed
pure def sometimesSharedDriveEmptyTrashConfirmed(s: Sharing): bool = s.isSharedDrive and s.canDeleteChildrenCap and s.trashCount == 0 and s.actionAttempt.outcome == A::Confirmed
pure def sometimesPendingDismissed(s: Sharing): bool = not(s.confirmReview.showing) and s.confirmReview.revision > 0 and s.actionAttempt.id == 0

pure val eval_witness_sometimesPublicLinkGranted = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(), Restricted, RoleReader, Owner),
  ("stagePublicLink", RoleReader, Owner),
  ("confirmPending", Owner),
  ("actionEnded", 1, true, true, Owner),
)

pure val eval_witness_sometimesFailedRevokeKeepsCollaborator = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(1), Set(), Restricted, RoleReader, Owner),
  ("revokeCollaborator", 1, Owner),
  ("actionEnded", 1, false, true, Owner),
)

pure val eval_witness_sometimesAccessProposalAccepted = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(2), Restricted, RoleReader, Owner),
  ("stageAcceptProposal", 2, RoleCommenter, Owner),
  ("confirmPending", Owner),
  ("actionEnded", 1, true, true, Owner),
  ("permissionsLoaded", 2, true, Set(1), Set(), Restricted, RoleReader, Owner),
)

pure val eval_witness_sometimesSharedDriveEmptyTrashConfirmed = (
  ("openPanel", 1, { read: true, write: true }, true, 0, true, true, false, true, true, 2, Owner),
  ("stageEmptyTrash", Owner),
  ("confirmPending", Owner),
  ("actionEnded", 1, true, true, Owner),
)

pure val eval_witness_sometimesDeleteForeverConfirmed = (
  ("openPanel", 1, { read: true, write: true }, true, 1, true, false, false, true, true, 2, Owner),
  ("stageDeleteForever", 1, Owner),
  ("confirmPending", Owner),
  ("actionEnded", 1, true, true, Owner),
)

pure val eval_witness_sometimesPendingDismissed = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(), Restricted, RoleReader, Owner),
  ("stagePublicLink", RoleReader, Owner),
  ("dismissPending", Owner),
)

pure val eval_witness_canStageExternalShare = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(), Restricted, RoleReader, Owner),
  ("stageExternalShare", 1, RoleWriter, true, Owner),
)

pure val eval_witness_canStageExternalRoleUpgrade = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(1), Set(), Restricted, RoleReader, Owner),
  ("stageExternalRoleUpgrade", 1, RoleWriter, Owner),
)

pure val eval_witness_canAddInternalCollaborator = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(), Restricted, RoleReader, Owner),
  ("addInternalCollaborator", 1, RoleReader, true, Owner),
)

pure val eval_witness_canUpdateInternalCollaboratorRole = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(1), Set(), Restricted, RoleReader, Owner),
  ("updateInternalCollaboratorRole", 1, RoleWriter, Owner),
)

pure val eval_witness_canRestrictGeneralAccess = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(), AnyoneWithLink, RoleReader, Owner),
  ("restrictGeneralAccess", Owner),
)

pure val eval_witness_canDenyAccessProposal = (
  ("openPanel", 1, { read: true, write: true }, true, 1, false, false, true, true, true, 0, Owner),
  ("permissionsLoaded", 1, true, Set(), Set(1), Restricted, RoleReader, Owner),
  ("denyAccessProposal", 1, Owner),
)
```
