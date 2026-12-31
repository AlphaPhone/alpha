# Attachments

Choosing photos or documents to go with a message, and seeing an
attachment in place. What is chosen is added to the
[composer](./composer.md), which holds it until it is sent; a message the
agent keeps carries its attachments in the [conversation](./index.md).

## Story: Choose files to attach

> As the owner, I want to pick photos or documents a page at a time, to be
> asked for access once and sent to Settings after that, to try again when
> a folder fails to open, and to be told when a file I chose cannot go.
> I can search the current source, open a folder and choose files across
> both tabs before I attach them to the same draft.

### The picker shows photos or documents, with the room the composer has left, Android's access to each, a page of files, the files chosen and those refused

Reading the chosen files is an [attempt](../../kit/attempt.md); access is
a [permission](../../kit/permission.md); a page of files is a
[read](../../kit/read.md).

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import permission as P from "../../kit/permission"

type Tab = Photos | Documents
type Attachments = {
  open: bool, tab: Tab, room: int, photos: P::Permission, documents: P::Permission,
  rows: R::Read, more: bool, selected: int, reading: A::Attempt, refused: int, preview: int,
  query: str, folder: int, visit: int,
}

pure val initial: Attachments = {
  open: false, tab: Photos, room: 0, photos: P::unasked, documents: P::unasked,
  rows: R::unread, more: false, selected: 0, reading: A::plan(0), refused: 0, preview: 0,
  query: "", folder: 0, visit: 0,
}

pure def access(tab: Tab, a: Attachments): P::Permission = if (tab == Photos) a.photos else a.documents
```

### What the picker needs done outside comes back as an answer naming its ticket

A page of the tab's files listed, Android asked for access or its Settings
opened, or the chosen files read and checked against the upload limits.
The read's answer counts only files added to the same composer draft.

```quint
type AccessMode = Probe | Request | Settings | ChooseItems

type Effect =
  | Browse({ tab: Tab, more: bool, ticket: int, visit: int, query: str, folder: int })
  | Access({ tab: Tab, mode: AccessMode, visit: int })
  | ReadFiles({ attempt: int, count: int, visit: int })
type Moved = { state: Attachments, out: List[Effect] }

pure def browse(more: bool, a: Attachments): Moved =
  val rows = R::ask(a.rows)
  { state: { ...a, rows: rows, more: false }, out: List(Browse({
    tab: a.tab, more: more, ticket: rows.ticket, visit: a.visit, query: a.query,
    folder: if (a.tab == Documents) a.folder else 0,
  })) }

pure def requestObservation(tab: Tab, a: Attachments): Moved =
  { state: { ...a, tab: tab, rows: R::drop(a.rows), more: false }, out: List(Access({ tab: tab, mode: Probe, visit: a.visit })) }

pure def shown(tab: Tab, a: Attachments): Moved = requestObservation(tab, { ...a, query: "", refused: 0 })
```

### What the simulator tries

```quint
pure val ticketValues = Set(1, 2, 3, 4, 5)
pure val attemptValues = Set(1, 2)
pure val roomValues = Set(1, 4)
pure val countValues = Set(0, 1, 2, 4)
pure val acceptedValues = Set(0, 1, 2)
pure val attachmentValues = Set(1, 2)
pure val visitValues = Set(0, 1, 2, 3)
pure val folderValues = Set(0, 1, 2, 3)
pure val queryValues = Set("", "notes", "holiday")
pure val weight_listed = 4
pure val weight_granted = 3
```

### The picker opens on photos when the composer has room, and lists them if Android allows it

Each opening remembers its own visit. It asks what the selected source
allows without prompting. Answers from before this opening cannot fill it.

```quint
pure def canOpenPicker(a: Attachments, room: int): bool = not(a.open) and room > 0

pure def openPicker(a: Attachments, room: int): Moved =
  shown(Photos, { ...a, open: true, room: room, folder: 0, visit: a.visit + 1 })
```

### Switching sources starts a new listing and keeps the files already chosen

```quint
pure def canSwitchTab(a: Attachments, tab: Tab): bool = a.open and tab != a.tab and a.reading.outcome != A::Sent

pure def switchTab(a: Attachments, tab: Tab): Moved = shown(tab, a)

pure def stepSwitchingSourcesKeepsTheChoice(before: Attachments, via: str, after: Attachments): bool =
  via == "switchTab" implies (after.selected == before.selected and after.query == "")
```

### Searching, changing folders and refreshing leave the old listing behind

Search runs in the showing source and, for Files, its current folder.
Opening a folder or going up resets the search. The files already chosen
stay selected while other pages, sources and folders are shown.

```quint
pure def canSetQuery(a: Attachments, query: str): bool =
  a.open and a.reading.outcome != A::Sent and query != a.query

pure def setQuery(a: Attachments, query: str): Moved =
  val filtered = { ...a, query: query }
  if (P::allows(access(a.tab, a))) browse(false, filtered) else { state: filtered, out: List() }

pure def canSetFolder(a: Attachments, folder: int): bool =
  a.open and a.tab == Documents and a.reading.outcome != A::Sent and folder >= 0 and folder != a.folder
    and P::allows(access(a.tab, a))

pure def setFolder(a: Attachments, folder: int): Moved = browse(false, { ...a, folder: folder, query: "" })

pure def canRefresh(a: Attachments): bool = a.open and a.reading.outcome != A::Sent

pure def refresh(a: Attachments): Moved = requestObservation(a.tab, a)
```

### Access is asked of Android once; after that Settings is offered

```quint
pure def canRequestAccess(a: Attachments): bool = a.open and P::canAsk(access(a.tab, a))

pure def requestAccess(a: Attachments): Moved =
  { state: if (a.tab == Photos) { ...a, photos: P::ask(a.photos) } else { ...a, documents: P::ask(a.documents) },
    out: List(Access({ tab: a.tab, mode: Request, visit: a.visit })) }

pure def canOpenSettings(a: Attachments): bool = a.open and P::needsSettings(access(a.tab, a))

pure def openSettings(a: Attachments): Moved =
  { state: a, out: List(Access({ tab: a.tab, mode: Settings, visit: a.visit })) }
```

### Limited photo access offers Android's own chooser for more items

```quint
pure def canChoosePhotoItems(a: Attachments): bool =
  a.open and a.tab == Photos and a.photos.grant == P::Limited and a.reading.outcome != A::Sent

pure def choosePhotoItems(a: Attachments): Moved =
  { state: a, out: List(Access({ tab: Photos, mode: ChooseItems, visit: a.visit })) }
```

### What Android reports is believed: files are listed as soon as access allows, and dropped as soon as it is taken away

```quint
pure def canGranted(a: Attachments, tab: Tab, grant: P::Grant, visit: int): bool =
  a.open and visit == a.visit and tab == a.tab and a.reading.outcome != A::Sent

pure def granted(a: Attachments, tab: Tab, grant: P::Grant, visit: int): Moved =
  val seen = if (tab == Photos) { ...a, photos: P::observe(a.photos, grant) } else { ...a, documents: P::observe(a.documents, grant) }
  if (P::allows(access(tab, seen))) browse(false, seen)
  else { state: { ...seen, rows: R::drop(a.rows), more: false }, out: List() }
```

On a Contact, Chat actions opens the same picker over the current card. Cancel returns focus
to the card's Chat actions. Accepted files raise the conversation over the
same card. Leaving the card, reopening it, or replacing its selected subject
retires a pending chooser. Its reviewed files stay separate from the ordinary
Ask Alpha draft and are only offered to the agent on Send.

### Only the newest listing is shown; a denied folder asks for access, and one that fails offers Retry

```quint
type Listing = Rows | Last | Denied | Failure

pure def canListed(a: Attachments, ticket: int): bool = a.open and R::canAnswer(a.rows, ticket)

pure def listed(a: Attachments, ticket: int, listing: Listing): Attachments =
  val answered = { ...a, rows: R::answer(a.rows, listing == Rows or listing == Last), more: listing == Rows }
  if (listing == Denied and a.tab == Photos) { ...answered, photos: P::observe(a.photos, P::Denied) }
  else if (listing == Denied) { ...answered, documents: P::observe(a.documents, P::Denied) }
  else answered

pure def canRetryList(a: Attachments): bool = a.open and a.rows.status == R::Failed and P::allows(access(a.tab, a))

pure def retryList(a: Attachments): Moved = browse(false, a)

pure def canMore(a: Attachments): bool = a.open and a.rows.status == R::Loaded and a.more and P::allows(access(a.tab, a))

pure def more(a: Attachments): Moved = browse(true, a)
```

### Files are listed only while the picker is open and Android allows it

```quint
pure def stepFilesAreListedOnlyWithAccess(before: Attachments, via: str, after: Attachments, out: List[Effect]): bool =
  out.every(e => match e {
    | Browse(b) => after.open and b.tab == after.tab and P::allows(access(b.tab, after)) and b.ticket == after.rows.ticket
      and b.visit == after.visit and b.query == after.query and b.folder == (if (b.tab == Documents) after.folder else 0)
    | Access(x) => after.open and x.tab == after.tab and x.visit == after.visit
      and (x.mode != Request or not(access(x.tab, before).asked))
      and (x.mode != ChooseItems or (x.tab == Photos and after.photos.grant == P::Limited))
    | _ => true
  })
```

### The owner chooses up to the room the composer has left

```quint
pure def canChoose(a: Attachments, count: int): bool =
  a.open and a.reading.outcome != A::Sent and 0 <= count and count <= a.room
    and (count <= a.selected or a.rows.status == R::Loaded)

pure def choose(a: Attachments, count: int): Attachments = { ...a, selected: count, refused: 0 }
```

### An explicit system choice can be staged without permission to list the whole library

The system supplies only the files the owner chose. They count against the
same room as photos and documents chosen from a listing.

```quint
pure def canIncludePicked(a: Attachments, count: int): bool =
  a.open and a.reading.outcome != A::Sent and count > a.selected and count <= a.room

pure def includePicked(a: Attachments, count: int): Attachments = choose(a, count)
```

### Attach reads the chosen files once, and adds only those within the type, name and size limits

A file refused is named to the owner and never attached. When every file
went, the picker closes. The chooser opens over the current dock position.
A fully accepted selection raises a closed or typing dock to the sheet
while its original draft and route are still current.

```quint
pure def canAttachChosen(a: Attachments): bool =
  a.open and a.selected > 0 and a.reading.outcome != A::Sent

pure def attachChosen(a: Attachments): Moved =
  val reading = A::dispatch(A::record(A::plan(a.reading.id + 1)))
  { state: { ...a, reading: reading }, out: List(ReadFiles({ attempt: reading.id, count: a.selected, visit: a.visit })) }

pure def canFilesRead(a: Attachments, attempt: int, accepted: int): bool =
  A::canConclude(a.reading, attempt) and 0 <= accepted and accepted <= a.selected

pure def filesRead(a: Attachments, attempt: int, accepted: int): Moved =
  val refused = a.selected - accepted
  val done = { ...a, reading: A::conclude(a.reading, true, true), selected: 0, refused: refused, room: a.room - accepted }
  { state: if (refused == 0) { ...done, open: false, query: "", folder: 0, rows: R::drop(a.rows), more: false } else done,
    out: List() }
```

### Each file is checked against its limits: an image is made to fit, audio and video never go, and the message's files fit together

An image may be picked up to 20 MiB. The chat copy must fit 240 KiB in
base64 so its data URL and envelope fit the phone's 256 KiB privacy check.
For larger images or unsupported formats (HEIC, TIFF, SVG), the phone
tries JPEG at longest edges of 2048, 1600, 1280, 1024, 768 and 512 px and
qualities of 0.85, 0.72 and 0.6, using the first copy that fits. The owner
reviews that copy. The original stays unchanged and historical images up
to 5 MiB in base64 still open. Any other file must fit 15 MiB in base64.
A name is 1 to 255 characters. The files of one message fit 19 MiB in
base64 together.

```quint
type FileKind = Image | Document | Media

pure val imageIntakeBytes = 20971520
pure val imageBase64Cap = 5242880
pure val chatImageBase64Cap = 245760
pure val fileBase64Cap = 15728640
pure val batchBase64Cap = 19922944
pure val nameLimit = 255

pure def rawCap(base64Cap: int): int = base64Cap / 4 * 3

pure def base64Of(bytes: int): int = (bytes + 2) / 3 * 4

pure def fits(kind: FileKind, bytes: int, nameLength: int): bool =
  kind != Media and nameLength >= 1 and nameLength <= nameLimit and bytes >= 1
    and (if (kind == Image) bytes <= imageIntakeBytes else bytes <= rawCap(fileBase64Cap))

pure def reencoded(kind: FileKind, bytes: int, native: bool): bool = kind == Image and (not(native) or base64Of(bytes) > chatImageBase64Cap)

pure def batchFits(count: int, base64Total: int): bool = count >= 0 and count <= 4 and base64Total <= batchBase64Cap

pure val base64CapValues = Set(0, 4, 245760, 5242880, 15728640)
pure val bytesValues = Set(1, 3, 184320, 184321, 3932160, 20971521)
pure val nameLengthValues = Set(0, 1, 255, 256)
pure val base64TotalValues = Set(0, 19922944, 19922945)

pure def lawARawCapFitsItsBase64(base64Cap: int): bool = base64Cap >= 0 implies base64Of(rawCap(base64Cap)) <= base64Cap

pure def lawAFifthFileNeverFits(base64Total: int): bool = not(batchFits(5, base64Total))

pure def lawAudioAndVideoNeverGo(bytes: int, nameLength: int): bool = not(fits(Media, bytes, nameLength))
```

### A file refused for its type, name or size is never attached, and nothing beyond the room is

```quint
pure def stepARefusedFileIsNeverAttached(before: Attachments, via: str, after: Attachments): bool =
  via == "filesRead" implies (
    before.room - after.room == before.selected - after.refused
      and 0 <= before.room - after.room and before.room - after.room <= before.room
  )
```

### Cancel closes the picker, and files still being read are not attached

```quint
pure def canCancel(a: Attachments): bool = a.open

pure def cancel(a: Attachments): Attachments =
  { ...a, open: false, selected: 0, refused: 0, query: "", folder: 0, rows: R::drop(a.rows), more: false,
    reading: if (a.reading.outcome == A::Sent) A::conclude(a.reading, false, false) else a.reading }
```

### The choice stays within the room, and a closed picker holds nothing

```quint
pure def alwaysTheChoiceStaysWithinTheRoom(a: Attachments): bool =
  0 <= a.selected and a.selected <= a.room and a.refused >= 0
    and (not(a.open) implies (a.selected == 0 and a.rows.status != R::Loading and a.reading.outcome != A::Sent))
```

### Tickets never go back

```quint
pure def stepTicketsNeverGoBack(before: Attachments, via: str, after: Attachments): bool =
  after.rows.ticket >= before.rows.ticket and after.reading.id >= before.reading.id and after.visit >= before.visit
```

### Files can be listed a page at a time, refused, or need access

```quint
pure def sometimesMoreFilesAreListed(a: Attachments): bool = a.open and a.rows.status == R::Loaded and a.more

pure def sometimesAFolderFailsToOpen(a: Attachments): bool = a.open and a.rows.status == R::Failed

pure def sometimesAccessIsLeftToSettings(a: Attachments): bool = a.open and P::needsSettings(access(a.tab, a)) and a.tab == Documents

pure def sometimesAFileIsRefused(a: Attachments): bool = a.open and a.refused > 0
```

## Story: See what I sent

> As the owner, I want to open a photo I attached, before or after sending
> it, over the conversation, and close it where I was.

### A recorded attachment is read only for its verified owner, agent and exact message

A sent file kept on this installation belongs to the verified owner and
agent that received it, under its conversation, room and client send key.
A page can display it only on an unredacted user row that the agent
returned with that key. A row the pinned agent returns as
`[Private information removed]` can no longer open its local file, and
retiring the loaded copy closes its preview. The agent's owner, identity
and running epoch must agree across a lookup or send. The recorded key
leaves out the epoch so the same owner
can reopen the attachment after a restart. When the running epoch changes
or the agent leaves, already displayed copies and their previews are
dropped. An older local copy without verified identity is left in storage.

```quint
type ArchiveAuthority = { owner: str, agent: str, epoch: int }
type ArchiveAddress = { owner: str, agent: str, conversation: str, room: str, sendKey: str }

pure def archiveAddress(authority: ArchiveAuthority, conversationKey: str, roomKey: str, sendKey: str): ArchiveAddress =
  { owner: authority.owner, agent: authority.agent, conversation: conversationKey, room: roomKey, sendKey: sendKey }

pure def sameArchiveAuthority(captured: ArchiveAuthority, observed: ArchiveAuthority): bool =
  captured.owner != "" and captured.agent != "" and captured.epoch >= 0 and captured == observed

pure def archiveRowNamesFile(mine: bool, redacted: bool, sendKey: str): bool =
  mine and not(redacted) and sendKey != ""

pure def archiveReadAdmitted(captured: ArchiveAuthority, observed: ArchiveAuthority, mine: bool, redacted: bool, sendKey: str): bool =
  sameArchiveAuthority(captured, observed) and archiveRowNamesFile(mine, redacted, sendKey)

pure val capturedValues: Set[ArchiveAuthority] = Set(
  { owner: "alice", agent: "one", epoch: 1 },
  { owner: "alice", agent: "one", epoch: 2 },
  { owner: "bruno", agent: "one", epoch: 1 },
  { owner: "alice", agent: "two", epoch: 1 },
  { owner: "", agent: "one", epoch: 1 },
)

pure val observedValues = capturedValues

pure def lawAnArchiveReadNeedsTheSameOwnerAndAgent(captured: ArchiveAuthority, observed: ArchiveAuthority, mine: bool, redacted: bool, sendKey: str): bool =
  archiveReadAdmitted(captured, observed, mine, redacted, sendKey) implies captured.owner == observed.owner and captured.agent == observed.agent

pure def lawARestartInvalidatesAnInFlightArchiveRead(captured: ArchiveAuthority, observed: ArchiveAuthority, mine: bool, redacted: bool, sendKey: str): bool =
  captured.epoch != observed.epoch implies not(archiveReadAdmitted(captured, observed, mine, redacted, sendKey))

pure def lawARedactedRowNeverReopensItsFile(mine: bool, sendKey: str): bool =
  not(archiveRowNamesFile(mine, true, sendKey))
```

### An attachment opens in place over the conversation and closes back to it, never opening a view

```quint
pure def canPreview(a: Attachments, attachment: int): bool = attachment > 0 and a.preview == 0

pure def preview(a: Attachments, attachment: int): Attachments = { ...a, preview: attachment }

pure def canClosePreview(a: Attachments): bool = a.preview > 0

pure def closePreview(a: Attachments): Attachments = { ...a, preview: 0 }

pure def stepAPreviewAsksForNothing(before: Attachments, via: str, after: Attachments, out: List[Effect]): bool =
  after.preview != before.preview implies (out == List() and (via == "preview" or via == "closePreview"))
```

### An attachment can be open in place

```quint
pure def sometimesAnAttachmentIsOpen(a: Attachments): bool = a.preview > 0
```
