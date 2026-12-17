# Storage import

Stored device state imported into Alpha's stores. Device import slots hold
drafts and pending records in encrypted slots of the connection plugin,
and preferences and saved places under page storage keys. Alpha keeps secrets
in the phone's secure store and each machine's state under the machine's
own key. An archived on-device agent's conversations, memories and tasks
are brought into the agent's store of the account that owns that archive,
and of no other, and the source store stays where it was.
An area that imports a stored slot names the
source place beside its own, and the value moves the first time the area
reads it; which places an area imports is the area's to say, and the table
under "A source slot that no area moves stays where it is"
names the area that owns each place of the source store.

## Story: Import stored device state

> As the owner, I want stored drafts, pending records, preferences and places
> on my phone to be carried into Alpha's stores, and never to lose
> one in the move.

### A value is moved by copying it only where the target place is still empty, and its source place is cleared only once the target place holds a value

The copy is the area's own reading of the source value in its current
format. A value the target place already holds, the copy or a newer one the
area saved since, wins. A value that could not be read, copied or written stays
where it was, to be moved on a later reading; a source place that could
not be cleared is cleared on a later reading, once the target place is seen
to hold a value.

```quint
type Adoption = NothingToAdopt | Adopted | AlreadyKept | NotAdopted

pure def adoptionOf(sourceHeld: bool, currentHeld: bool, copied: bool): Adoption =
  if (not(sourceHeld)) NothingToAdopt
  else if (currentHeld) AlreadyKept
  else if (copied) Adopted
  else NotAdopted

pure def sourceCleared(a: Adoption): bool = a == Adopted or a == AlreadyKept

pure def lawASourceValueIsClearedOnlyWhenTheTargetHoldsOne(sourceHeld: bool, currentHeld: bool, copied: bool): bool =
  sourceCleared(adoptionOf(sourceHeld, currentHeld, copied)) implies (currentHeld or copied)

pure def lawAnUncopiedValueStaysWhereItWas(sourceHeld: bool): bool = not(sourceCleared(adoptionOf(sourceHeld, false, false)))

pure def lawANewerValueIsNeverOverwritten(sourceHeld: bool, copied: bool): bool =
  adoptionOf(sourceHeld, true, copied) != Adopted
```

### The page reads the encrypted import store where it is and never writes it: it may only read one of the page's own slots, or clear it while it still holds what was read

The import store holds one file per slot in the
app's `no_backup/connection-credentials`, named by the SHA-256 of the
slot's name and sealed by the phone's Keystore key
`alpha.connection.aes.v1`. The directory, the key's alias and the slot
names are installed identity, read as written on disk. The page reaches the
store through `AlphaConnection`, which answers only `secureRead` and a
`secureCompareExchange` whose replacement value is empty, and only for the
page-owned slots (the drafts and pending records the table gives to an area
to move). It refuses every other call and slot: the Cloud
sign-in, the phone's enrolment and the phone's own journals are never
handed to the page. Imported Messages drafts use the dedicated composer
port, which binds reads and exact retirement to the current owner visit.
A value is read under its slot's byte limit; one over it, a file the key does
not open, or a key the phone no longer holds is a failed reading, and the
value stays where it is. Reading never creates the key or the store; only Notes
recordings still write their own metadata there, and only erasing
Alpha's data removes the store.

```quint
type ImportCall = ReadSource | ClearSource | WriteSource

pure def importAnswers(call: ImportCall, pageSlot: bool): bool = pageSlot and call != WriteSource

pure def lawTheSourceStoreIsNeverWritten(pageSlot: bool): bool = not(importAnswers(WriteSource, pageSlot))

pure def lawASlotThePageDidNotKeepIsNeverReached(call: ImportCall): bool = not(importAnswers(call, false))
```

### A journal of the phone that keeps its source slot's name is moved into Alpha's secure store the first time it is read, and one held only in the source store that cannot be moved is never read as empty

The phone's own journals use their established slot names: the
approved actions (`action-journal:v1:…`), the texts sent
(`sms-send-ledger:v1:device` and `alpha-sms-operation:v1:…`) and the
workflow notices (`workflow-notice-delivery:v1`,
`workflow-approval-notices:v1`, `workflow-notice-taps:v1`,
`workflow-notice-owner:v1`). eliza reads them in their stored shape,
so the copy is the value as it is. Alpha keeps them in
the phone's secure store, and the first time a run of the app reads one
of them it is moved there by the rule above. Where the source store holds
one that could not be copied, the reading gives the source value as it
is, and the move is tried again at the next reading: a text or action
recorded only there is never taken as absent and done a second time. One
that cannot be read at all stays where it is, and the reading goes on
from Alpha's secure store, except the texts' journal while the secure store
holds none: its reading fails until the source one can be read, so no
text is sent meanwhile ([Sending](../messages/sending.md)). Removing such a
slot from Alpha's secure store clears its source place too.

```quint
type JournalReading = ReadsCurrent | ReadsSource

pure def journalReadingOf(a: Adoption): JournalReading = if (a == NotAdopted) ReadsSource else ReadsCurrent

pure def lawAJournalHeldOnlyInTheSourceStoreIsNeverReadAsEmpty(copied: bool): bool =
  val a = adoptionOf(true, false, copied)
  journalReadingOf(a) == ReadsSource or a == Adopted
```

### A source slot that no area moves stays where it is: only the area that moves a slot clears it, or erasing Alpha's data

| Source slot | Area | What becomes of it |
|---|---|---|
| `action-journal:v1:…` | Approvals | moved the first time it is read |
| `sms-send-ledger:v1:device`, `alpha-sms-operation:v1:…` | [Messages](../messages/) | moved the first time it is read |
| `workflow-notice-delivery:v1`, `workflow-approval-notices:v1`, `workflow-notice-taps:v1`, `workflow-notice-owner:v1` | [Notices](../notices/) | moved the first time it is read |
| `inbox-drafts:v1:…`, `inbox-operation:v1:…` | [Inbox](../inbox/) | the area's to move, through `AlphaConnection` |
| `sms-draft:v1:new`, `sms-draft:v1:thread:…` | [Messages](../messages/) | the owner's composer moves the exact draft through its dedicated import port |
| `alpha-sms-operation:claim:v1:…` | [Messages](../messages/) | left unread: Alpha sends a text the owner approved in a chat under that approval's own number, so an approval names one send only, and the journal, moved, refuses a number it holds |
| `assistant-draft:v1:…`, `alpha-proposal:v1`, `stage-session:v1` | [Assistant](../assistant/) | the area's to move, through `AlphaConnection` |
| `workflow-draft:v1:…`, `clock-handoff:v1:device` | [Workflows](../workflows/) | the area's to move, through `AlphaConnection` |
| `reminder-creations:v1:device`, `reminder-deletions:v1:device` | [Reminders](../reminders/) | the area's to move, through `AlphaConnection` |
| `calendar-linked-sync:v1:…` | [Calendar](../calendar/) | the area's to move, through `AlphaConnection` |
| `notes-draft:v1:device`, `note-origins:v1:device`, `notes-audio-deletions:v1:device` | [Notes](../notes/) | the area's to move, through `AlphaConnection` |
| `notes-records:v1:device`, `notes-trash:v1:device`, `notes-folders:v1:device` | [Notes](../notes/savedImport.md) | read where it is and never changed |
| `note-audio-metadata:v1:…` | [Notes](../notes/recording.md) | kept where it is: Notes recordings keep theirs there too |
| `device:…` | Platform | left unread: Alpha enrols the phone under its own slot in its own store |
| `cloud:production`, `cloud:staging`, `cloud-signin:…`, `google-workspace-return:…`, `cloud-delegation:v1:…`, `local-agent-provider:v1` | [Account](../account/) | left unread: eliza's sign-in keeps its own |
| `native-delete-journal:v1`, `native-delete-installation:v1` | [Calendar](../calendar/) | left unread: a Calendar deletion in a pending undo slot is never carried out, and telephony deletions keep these names in Alpha's own store |
| `gmail-background:v1`, `hosted-…`, `native-digest-source…`, `resident-results…`, `native-calendar-sync:v1`, `canonical-notification-owner…`, `reminder-taps…`, `connected-read-cache:v1:…` | [Inbox](../inbox/), [Digests](../digests/), [Calendar](../calendar/), [Notices](../notices/), [Reminders](../reminders/) | left unread: background checks and copies of what the Cloud holds, which Alpha does not keep |

A slot left unread, or not yet moved, is never cleared or changed: it is
there for an area that comes to move it.

```quint
type SlotFate = MovedWhenRead | MovedByArea | ReadWhereItIs | LeftUnread

pure def sourceClearedFor(fate: SlotFate, a: Adoption): bool =
  (fate == MovedWhenRead or fate == MovedByArea) and sourceCleared(a)

pure def lawASlotNoAreaMovesIsNeverCleared(a: Adoption): bool =
  not(sourceClearedFor(LeftUnread, a)) and not(sourceClearedFor(ReadWhereItIs, a))
```

### Background work queued under an unshipped worker never runs: at every start the phone cancels that work, and only that

Android's work manager queue may hold background work for
Mail checks (`alpha-gmail-periodic`, `alpha-gmail-catchup`) under its Gmail
worker, hosted result checks and source renewals
(`alpha-hosted-results-periodic`, `alpha-hosted-results-catchup`,
`alpha-source-renewal-…`) under its hosted delivery worker, the Calendar
deletion window (`alpha-delete-window`) under its deletion worker and the
Notes Trash backstop (`alpha-notes-trash-backstop`) under its Trash
worker. Alpha queues its own Mail checks under the Gmail worker and its
hosted result checks under its digest worker. Each start of the app cancels
the work queued under the unshipped hosted delivery, deletion and Trash
workers, and no other: active Mail and hosted result checks are kept. The
checks the cancelled work ran are not carried: what they did is each area's to
say.

```quint
type QueuedJob = UnderUnshippedWorker | UnderActiveWorker

pure def cancelledAtStart(job: QueuedJob): bool = job == UnderUnshippedWorker

pure def lawOnlyUnshippedWorkIsCancelled(job: QueuedJob): bool = cancelledAtStart(job) iff job == UnderUnshippedWorker
```

## Story: Import archived on-device agent state

> As the owner, I want my phone's agent to start with the conversations,
> memories, schedules and workflows from an archived on-device agent store
> for my account only, never into another account, and with the source
> store left untouched in place.

An archived agent keeps its PGlite store in `files/.eliza/workspace/.elizadb`,
its secrets in `files/.eliza/.vault-pglite` and its runtime in `files/agent`,
which is also the parent of eliza's per-account state directories
(`files/agent/<sha-256 of the user and organization>`). eliza's agent keeps
its own store for each account, so Alpha's product plugin imports the
archived store once, when the agent starts and before it is ready. The
encrypted `local-agent-provider:v1` slot records `verifiedCloudIdentity`
(a user and an organization), directly or under `cloudServices`;
that account is the archived store's owner.

### The archived store is never moved, changed or deleted, and any staged copy is restored in place

The archived store is never moved aside and never opened in place. If
`files/agent-legacy/eliza-workspace`, `files/agent-legacy/vault-pglite`, or
`files/agent-legacy/payload` exists on disk, before every launch each of them
is renamed back to its original path, the runtime's bundle last. Each move is
one rename within the app's files: nothing is copied, opened, rewritten or
deleted, and a link is moved as the link. An entry moves back only to a name
that is free; otherwise, or when the rename fails, it stays where it is and is
tried again at the next launch. The launch never waits on the move and is never
refused by it. Only erasing Alpha's data removes the archived store.

```quint
type Move = NothingToMove | MovedAside | KeptInPlace

pure def moveOf(sourceHeld: bool, archiveHeld: bool, renamed: bool): Move =
  if (not(sourceHeld)) NothingToMove
  else if (archiveHeld or not(renamed)) KeptInPlace
  else MovedAside

pure def lawASourceMovesOnlyIntoAFreeArchiveName(sourceHeld: bool, archiveHeld: bool, renamed: bool): bool =
  moveOf(sourceHeld, archiveHeld, renamed) == MovedAside implies (sourceHeld and not(archiveHeld) and renamed)

pure def lawAnArchivedEntryIsNeverWrittenOver(sourceHeld: bool, renamed: bool): bool =
  moveOf(sourceHeld, true, renamed) != MovedAside

pure def lawAFailedRenameKeepsTheSourceInPlace(sourceHeld: bool, archiveHeld: bool): bool =
  sourceHeld implies moveOf(sourceHeld, archiveHeld, false) == KeptInPlace
```

### The archived store is brought in only for the account that owns it

The phone passes the agent the archived store and its owner only when the
owner slot names both a user and an organization and they match the account
signing in; the agent checks them again against the account its launch names,
and every other account starts without it. A store with no known owner, or an
owner without an organization, is brought in for no account. Only the workspace
store is ever a source: the vault, which holds the archived agent's secrets, is
never read, copied or brought in.

```quint
pure def isImportOwner(ownerUser: str, ownerOrganization: str, user: str, organization: str): bool =
  ownerUser != "" and ownerOrganization != "" and ownerUser == user and ownerOrganization == organization

pure def lawAnotherAccountIsNeverTheOwner(ownerUser: str, ownerOrganization: str, user: str, organization: str): bool =
  (user != ownerUser or organization != ownerOrganization) implies not(isImportOwner(ownerUser, ownerOrganization, user, organization))

pure def lawAnUnknownOwnerOwnsNothing(user: str, organization: str): bool =
  not(isImportOwner("", "", user, organization)) and not(isImportOwner(user, "", user, organization))
```

### The archived store is brought in once, into an empty store, in at most three launches

The agent's store holds a marker once the archived store is in, written in
the same transaction as everything brought in, so it is never brought in
twice. It is brought in only while the agent's store holds no memory, no
room and no world but the conversation world the agent makes at every
start, so nothing the owner wrote since is mixed with it. Each launch that
reaches the end of its tries counts an attempt in `earlier-import.json` in
the account's state directory; after three, it is not tried again. A
launch stopped part way, as when the phone ends the agent for memory, is
not an attempt: it is counted as stopped, and after three stopped launches
in a row the import waits a day after the last before it is tried again,
with the count of stopped launches started over, so a store that keeps the
agent from starting stops it at most three times a day and is never given
up for it. What a launch found is written there and
logged: brought in with the counts, not the owner, no import store (which
is all an account the phone passes nothing to can find), the store in use,
or failed with the kind of error only, never its text. Once a record says
brought in or given up, no later launch writes over it.

```quint
type Bringing = BringIn | NotTheOwner | NoImportStore | AlreadyBroughtIn | StoreInUse | GaveUp

pure val maxImportAttempts: int = 3

pure def bringingOf(owner: bool, storeHeld: bool, marked: bool, populated: bool, attempts: int): Bringing =
  if (not(owner)) NotTheOwner
  else if (not(storeHeld)) NoImportStore
  else if (marked) AlreadyBroughtIn
  else if (populated) StoreInUse
  else if (attempts >= maxImportAttempts) GaveUp
  else BringIn

pure def lawOnlyTheOwnerIsBroughtIn(storeHeld: bool, marked: bool, populated: bool, attempts: int): bool =
  bringingOf(false, storeHeld, marked, populated, attempts) == NotTheOwner

pure def lawItIsBroughtInOnceIntoAnEmptyStore(owner: bool, storeHeld: bool, marked: bool, populated: bool, attempts: int): bool =
  bringingOf(owner, storeHeld, marked, populated, attempts) == BringIn implies (owner and storeHeld and not(marked) and not(populated))

pure def lawAttemptsAreBounded(owner: bool, storeHeld: bool, marked: bool, populated: bool, attempts: int): bool =
  attempts >= maxImportAttempts implies bringingOf(owner, storeHeld, marked, populated, attempts) != BringIn

type Start = TryNow | HeldForADay

pure val maxStoppedLaunches: int = 3

pure val stoppedHoldMs: int = 86400000

pure def startOf(stopped: int, sinceLastStopMs: int): Start =
  if (stopped >= maxStoppedLaunches and sinceLastStopMs < stoppedHoldMs) HeldForADay else TryNow

pure def lawStoppedLaunchesNeverEndTheImport(stopped: int, sinceLastStopMs: int): bool =
  sinceLastStopMs >= stoppedHoldMs implies startOf(stopped, sinceLastStopMs) == TryNow

pure def lawThreeStoppedLaunchesWaitADay(stopped: int, sinceLastStopMs: int): bool =
  (stopped >= maxStoppedLaunches and sinceLastStopMs < stoppedHoldMs) implies startOf(stopped, sinceLastStopMs) == HeldForADay
```

### Within a launch, a failed bringing-in is tried three times, one and then four seconds apart

A store that is briefly busy or a read that fails is tried again in the
same launch, after one second and then after four; the third failure ends
the attempt, and the agent starts with its own store.

```quint
pure val triesPerLaunch: int = 3

pure def retryDelayMs(failures: int): int = if (failures <= 1) 1000 else 4000

pure def lawARetryWaitsAtMostFourSeconds(failures: int): bool =
  retryDelayMs(failures) >= 1000 and retryDelayMs(failures) <= 4000
```

### No copy of the archived store is written to disk: it is read into memory, and any leftover scratch copies are removed at start

The archived store's files are read, never opened or written, into an image
in memory, and the archived database is opened from that image in memory, so
a stopped launch leaves nothing behind. The image is let go as soon as the
archived database is open, and a store whose files add up to more than
192 MiB is not read, and the attempt is recorded as failed: opening holds
about three to four times the store in memory, and an archived store of tens
of thousands of memories with their embeddings is about 100 MiB. Every start
of the agent removes any leftover `.earlier-import-*` scratch directories in
its own account's directory before it looks for the archived store.

```quint
pure val scratchOnDisk: bool = false

pure val maxImportStoreBytes: int = 201326592
```

### What is brought in never acts on its own: every task is paused, a task past its time is marked missed, and source grants are left out

The archived agent's tasks carry reminders, triggers and workflows,
with their times and repeats. Each is brought in paused, under a name and
tags no scheduler of eliza's reads, with its original name, tags and time
kept beside it, so that nothing it did fires in a burst or under the active
agent's permissions; a task whose time has passed is marked missed, and
none is run. The owner may set one up again. The roles and ownership the
archived worlds granted are left out. The archived agent's cache, which held
its running state (approval queues, confirmations, its embedding model's
identity, its pseudonym map), is not brought in, and neither are its
embeddings, which another model may have made, so the memories brought in
are kept as history without embeddings and do not come up in a search by
meaning.

```quint
type BroughtTask = Paused | Missed

pure def broughtTaskOf(timed: bool, dueAt: int, now: int): BroughtTask =
  if (timed and dueAt <= now) Missed else Paused

pure def lawATaskPastItsTimeIsMissed(dueAt: int, now: int): bool =
  dueAt <= now implies broughtTaskOf(true, dueAt, now) == Missed

pure def lawAnUntimedTaskIsPaused(dueAt: int, now: int): bool =
  broughtTaskOf(false, dueAt, now) == Paused
```
