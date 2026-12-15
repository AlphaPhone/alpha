# Notes

The owner's notes, kept by the resident agent: the list with its folders and
pins, and what the agent may propose here. What [a note](./note.md) is,
[the notes from before](./previous.md) on this phone, writing one in
[the editor](./editor.md) with [its actions menu](./actions.md),
opening [a link note](./linkNote.md),
allowing [the microphone](./microphone.md), [recording](./recording.md) and
[using a voice note](./voice.md), [importing and exporting](./transfer.md), and
[Recently deleted](./trash.md) with
[finishing a voice note's deletion](./voiceDeletion.md) each have their own spec.

The list never changes a note itself. It writes one change at a time to the
agent's store, and every write in Notes names the revision it builds on, so
the store refuses one that another writer overtook. The list then reads the
store again, so what it shows is always what the store holds.

A note, a voice note, a link note, the notes from before and Recently deleted
each rise over the list, and the list stays
under them as it was, scrolled where the owner left it; Back takes the page
away at once. Before the list has first been read, Notes shows its header
over an empty list, never a blank screen.

## Story: See my notes

> As the owner, I want my notes listed with the pinned ones first, narrowed
> to a folder when I ask, my unsaved draft on top, and to be told plainly
> when they cannot be reached or there are none. From the lock screen
> I can start a quick note. I must unlock before the phone opens my
> notes, lists their contents or opens a previous draft.

### The list holds the owner it shows, the notes and folders it last read with the store's revision, the folder it is narrowed to, and the folder numbers that are gone

A note row says its revision, what kind of note it is, where it came from,
the source it points back to, its folder (none is 0) and whether it is
pinned. The folders have a revision of their own. The list remembers the
owner its last reading was asked for, whether the store changed while it
was busy, every folder number it saw removed, and the last turn of the
owner's for which the agent opened a note (none is 0).

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import review as V from "../../kit/review"
import note.* from "./note"

type Row = { id: int, revision: int, kind: Kind, origin: Origin, source: Source, folder: int, pinned: bool }
type Folder = { id: int, name: str }
type Op = Pin | Unpin | Move | AddFolder | RenameFolder | RemoveFolder | Create | Rewrite
type Change = { op: Op, note: int, base: int, folder: int, name: str, kind: Kind, origin: Origin, source: Source }
type Selection = NoSelection | Picking | Reviewing | Deleting
type SelectionResult = NotReported | MovedToTrash | RefusedSelection | UnknownSelection

type Notes = {
  owner: int, asked: int, read: R::Read, version: int, rows: List[Row], folders: List[Folder], shelf: int,
  filter: int, retired: List[int], again: bool, storage: bool,
  writing: A::Attempt, change: Change, wrote: int, fromProposal: bool,
  proposal: Change, proposed: bool, declined: bool, review: V::Review, agentTurn: int,
  selection: Selection, selected: List[int], selectionTurn: int, selectionResult: SelectionResult, removed: int,
}

pure val nothing: Change =
  { op: Pin, note: 0, base: 0, folder: 0, name: "", kind: Text, origin: Written, source: unlinked }

pure val initial: Notes = {
  owner: 0, asked: 0, read: R::unread, version: 0, rows: List(), folders: List(), shelf: 0,
  filter: 0, retired: List(), again: false, storage: true,
  writing: A::plan(0), change: nothing, wrote: 0, fromProposal: false,
  proposal: nothing, proposed: false, declined: false, review: V::unreviewed, agentTurn: 0,
  selection: NoSelection, selected: List(), selectionTurn: 0, selectionResult: NotReported, removed: 0,
}

pure def hasNote(rows: List[Row], id: int): bool = rows.some(r => r.id == id)
pure def hasFolder(folders: List[Folder], id: int): bool = folders.some(f => f.id == id)
pure def nameTaken(folders: List[Folder], name: str): bool = folders.some(f => f.name == name)
pure def writing(s: Notes): bool = A::inFlight(s.writing)
```

### What the list asks of the world

To read the owner's notes, to write one change to the owner's store, to
open a note the list shows, to send the owner to the account area to
connect the agent's notes, and to tell the agent that the note it named for
a request did not open. After the owner confirms a selection, the list
also asks Recently deleted to move the reviewed notes, identifying the
owner, list revision and selection turn.

```quint
type Effect =
  | Lists({ ticket: int, owner: int })
  | Writes({ ticket: int, owner: int, change: Change })
  | Shows({ row: Row, by: Actor, req: Request })
  | OpensAccount
  | NotOpened({ turn: int })
  | DeletesSelection({ turn: int, owner: int, revision: int, ids: List[int] })
type Moved = { state: Notes, out: List[Effect] }
```

### What the simulator tries

```quint
pure val goodRow: Row =
  { id: 1, revision: 1, kind: Text, origin: Written, source: unlinked, folder: 1, pinned: false }
pure val voiceRow: Row =
  { id: 2, revision: 2, kind: Voice, origin: Recorded, source: { tie: AudioLink, id: 3, mark: 0 }, folder: 0, pinned: true }
pure val rowsValues = Set(
  List(),
  List(goodRow, voiceRow),
  List(goodRow, goodRow),
  List({ ...goodRow, folder: 9 }, voiceRow),
  List(goodRow, { ...voiceRow, source: { tie: NoLink, id: 1, mark: 0 } }),
)
pure val foldersValues = Set(
  List({ id: 1, name: "a" }), List({ id: 1, name: "a" }, { id: 2, name: "b" }),
  List({ id: 1, name: "a" }, { id: 2, name: "a" }), List({ id: 1, name: "a" }, { id: 1, name: "a" }),
)
pure val cValues = Set(
  { ...nothing, note: 1, base: 1 },
  { ...nothing, op: Unpin, note: 2, base: 2 },
  { ...nothing, op: Move, note: 1, base: 1, folder: 0 },
  { ...nothing, op: AddFolder, name: "b", base: 1 },
  { ...nothing, op: AddFolder, name: "a", base: 1 },
  { ...nothing, op: RenameFolder, folder: 1, name: "b", base: 1 },
  { ...nothing, op: RemoveFolder, folder: 1, base: 1 },
  { ...nothing, op: Create, origin: FromPage, source: { tie: PageLink, id: 2, mark: 3 } },
  { ...nothing, op: Create, origin: Scanned, source: { tie: FileLink, id: 1, mark: 0 } },
  { ...nothing, op: Create, origin: Recorded, kind: Voice, source: { tie: AudioLink, id: 3, mark: 0 } },
  { ...nothing, op: Create },
  { ...nothing, op: Rewrite, note: 1, base: 1 },
  { ...nothing, op: Rewrite, note: 1, base: 2 },
)
pure val folderValues = Set(0, 1, 2)
pure val shelfValues = Set(1, 2)
pure val versionValues = Set(1, 2)
pure val ownerValues = Set(1, 2)
pure val idValues = Set(1, 2, 5)
pure val draftValues = Set(0, 1)
pure val ticketValues = Set(1, 2, 3, 4)
pure val weight_listed = 6
pure val weight_change = 5
pure val weight_changeWritten = 3
pure val weight_propose = 3
pure val weight_showProposal = 3
pure val weight_approve = 3
pure val weight_agentOpen = 3
```

### Opening Notes, or trying again, reads the owner's notes

Notes coming back in front of the owner reads them as well, at once, and
again every half minute while it stays there: when the phone wakes on it,
and when its own task comes back to the front over Home, the list shows a
note the agent made or changed elsewhere meanwhile, without waiting.
If the resident was starting and Notes could not identify its owner, the
resident becoming ready retries the existing read on that same visible visit.

In standalone Notes the regular half-minute reads wait while another
window has input focus. This keeps an open Notes menu in place while
the owner types a request in Ask Alpha. A read that actually replaces
a menu item still retires the earlier press.

While the same owner’s last successful empty list refreshes, its empty-state
buttons stay mounted but disabled. A pending screen press can use the same
button once the unchanged list returns. A failure, owner change or different
note or folder revision invalidates the previous target.

```quint
pure def canRefresh(s: Notes): bool = isOwner(s.owner)

pure def refresh(s: Notes): Moved =
  val read = R::ask(s.read)
  { state: { ...s, read: read, asked: s.owner }, out: List(Lists({ ticket: read.ticket, owner: s.owner })) }
```

### Only the phone answers a reading, only the newest reading is taken, and only a well-formed one no older than the one shown

A reading is well formed when every folder and every note has its own
number above 0, no two folders share a name, no folder bears a number the
list saw removed, and every note's source is sound. Even identical copies
of a row or folder count as duplicates. The list and note revisions are
positive. The folder revision starts at zero before the first folder change.
Anything else, like a reading that fails, leaves the owner's notes
unavailable: no notes, no folders, and Try again. A reading of an older
revision of the store than the one shown is not shown: the list keeps what
it shows and reads again. A folder that is gone no longer narrows the list,
and its number is remembered as removed. A proposal on show must be shown
again over what was read. A change the store made while the list was busy
is read now.

```quint
pure def wellFormed(rows: List[Row], folders: List[Folder]): bool =
  folders.every(f => f.id > 0 and folders.select(g => f.name == g.name or f.id == g.id).length() == 1)
    and rows.every(r => r.id > 0 and r.revision > 0 and sound(r.source)
      and (r.folder == 0 or hasFolder(folders, r.folder))
      and rows.select(q => q.id == r.id).length() == 1)

pure def unretired(folders: List[Folder], retired: List[int]): bool = folders.every(f => not(retired.includes(f.id)))

pure def canListed(s: Notes, ticket: int, by: Actor): bool = by == Phone and R::canAnswer(s.read, ticket)

pure def listed(s: Notes, ticket: int, ok: bool, version: int, rows: List[Row], folders: List[Folder], shelf: int, by: Actor): Moved =
  val tidy = tidied(rows, folders)
  val stale = ok and version > 0 and version < s.version
  val good = ok and version > 0 and shelf >= 0 and not(stale) and wellFormed(tidy, folders) and unretired(folders, s.retired)
  val keptFolders = if (good) folders else List()
  val narrowed = if (hasFolder(keptFolders, s.filter)) s.filter else 0
  val gone = if (good) s.folders.select(f => not(hasFolder(folders, f.id))).listMap(f => f.id) else List()
  val read = R::answer(s.read, good)
  val unchanged = good and version == s.version and shelf == s.shelf and tidy == s.rows
    and folders == s.folders and narrowed == s.filter
  val shown = { ...s, read: read, rows: if (good) tidy else List(), folders: keptFolders, shelf: if (good) shelf else s.shelf,
    version: if (good) version else s.version, retired: s.retired.concat(gone),
    filter: narrowed, review: V::revise(s.review), again: false,
    selection: if (s.selection == Reviewing and not(unchanged)) Picking else s.selection,
    selected: if (s.selection == Deleting) s.selected else s.selected.select(id =>
      good and tidy.some(row => row.id == id and (narrowed == 0 or narrowed == row.folder))) }
  if (stale) { state: { ...s, read: R::ask(s.read) }, out: List(Lists({ ticket: s.read.ticket + 1, owner: s.owner })) }
  else if (s.again) { state: { ...shown, read: R::ask(read) }, out: List(Lists({ ticket: read.ticket + 1, owner: s.owner })) }
  else { state: shown, out: List() }
```

### A note whose folder is gone, like one recovered after its folder was removed, is listed in no folder

One such note never makes the whole reading fail.

```quint
pure def tidied(rows: List[Row], folders: List[Folder]): List[Row] =
  rows.listMap(r => if (r.folder == 0 or hasFolder(folders, r.folder)) r else { ...r, folder: 0 })
```

### Renaming a folder keeps its notes in it

A note names its folder by number, never by name, so the reading after a
rename finds every note where it was.

```quint
pure def renamed(folders: List[Folder], id: int, name: str): List[Folder] =
  folders.listMap(f => if (f.id == id) { ...f, name: name } else f)

pure def lawRenamingKeepsEveryNoteInItsFolder(rows: List[Row], folders: List[Folder], folder: int, name: str): bool =
  tidied(rows, renamed(folders, folder, name)) == tidied(rows, folders)
```

### A removed folder's number never names a folder shown again

So a note filed in a removed folder never turns up in a newer folder that
reused its number.

```quint
pure def alwaysARemovedFolderStaysGone(s: Notes): bool = unretired(s.folders, s.retired)

pure def stepRemovedFoldersAreRemembered(before: Notes, via: str, after: Notes): bool =
  before.retired.every(f => after.retired.includes(f)) or via == "ownerChanged"
```

### The store says when it changed, and the list reads it again, once, when it is free

A save in the editor, a deletion, a recovery, a new voice note or the agent's
own change all reach the list this way.

```quint
pure def canStoreChanged(s: Notes, by: Actor): bool = by == Phone and isOwner(s.owner) and s.read.status != R::Idle

pure def storeChanged(s: Notes, by: Actor): Moved =
  if (s.read.status == R::Loading or writing(s)) { state: { ...s, again: true }, out: List() }
  else refresh(s)
```

### A change made elsewhere is waited for only while the list is reading or writing

```quint
pure def alwaysALaterReadingIsOwed(s: Notes): bool = s.again implies (s.read.status == R::Loading or writing(s))
```

### What is shown is never older than what was shown before it

```quint
pure def stepTheListNeverGoesBack(before: Notes, via: str, after: Notes): bool =
  after.version >= before.version or via == "ownerChanged"
```

### Pinned notes come first, then the rest, narrowed to the chosen folder

```quint
pure def inView(s: Notes, r: Row): bool = s.filter == 0 or r.folder == s.filter

pure def ordered(rows: List[Row]): List[Row] = rows.select(r => r.pinned).concat(rows.select(r => not(r.pinned)))

pure def shown(s: Notes): List[Row] = ordered(s.rows.select(r => inView(s, r)))

pure val blankRow: Row = { ...goodRow, id: 0, revision: 0, folder: 0 }

pure def lawAPinnedNoteLeads(rows: List[Row]): bool =
  rows.some(r => r.pinned) implies ordered(rows).nthOr(0, blankRow).pinned
```

### A draft that waits in the editor is shown at the top of the list, marked unsaved, with Reopen and Discard

The editor says which note's draft waits unsaved (none is 0), or that a new
note's does ([Note editor](./editor.md), "The owner reopens the draft that
waits, a new note's too"). It is shown first whatever the folder, so the
owner never loses track of a draft that keeps New note and Record voice
note waiting.

```quint
type Line = { row: Row, unsaved: bool }

pure def lines(s: Notes, draft: int, fresh: bool): List[Line] =
  val top = if (fresh) List({ row: blankRow, unsaved: true })
    else if (draft > 0 and hasNote(s.rows, draft)) List({ row: rowOf(s, draft), unsaved: true })
    else List()
  top.concat(shown(s).select(r => r.id != draft or fresh).listMap(r => { row: r, unsaved: false }))

pure def lawAWaitingDraftLeads(s: Notes, draft: int, fresh: bool): bool =
  (fresh or (draft > 0 and hasNote(s.rows, draft)))
    implies lines(s, draft, fresh).nthOr(0, { row: blankRow, unsaved: false }).unsaved
```

### The owner narrows the list to a folder, and clears the filter

In standalone Notes, Ask Alpha can press Clear filter on the current folder
chip while the list is settled. The unfiltered rows appear on the same shelf
from the same reading. The offer withholds the folder name and note rows.

```quint
pure def canFilterBy(s: Notes, folder: int): bool =
  s.selection == NoSelection and folder != s.filter and folder != 0 and hasFolder(s.folders, folder)

pure def filterBy(s: Notes, folder: int): Notes = { ...s, filter: folder }

pure def canClearFilter(s: Notes): bool = s.selection == NoSelection and s.filter != 0

pure def clearFilter(s: Notes): Notes = { ...s, filter: 0 }
```

### While the notes are unavailable, no note or folder is shown, and Connect sends the owner to the account area when it is the agent's notes that are not connected

Old notes and folders never stay on screen after a reading that failed or a
restart. While the list is read again, it keeps showing the last good
reading. The account area says whether connecting would help.

```quint
pure def alwaysOnlyAGoodReadingIsShown(s: Notes): bool =
  (s.read.status == R::Failed or s.read.status == R::Idle) implies (s.rows == List() and s.folders == List())

pure def canConnect(s: Notes, unconnected: bool, by: Actor): bool =
  by == Owner and s.read.status == R::Failed and unconnected

pure def connect(s: Notes, unconnected: bool, by: Actor): Moved = { state: s, out: List(OpensAccount) }
```

### Every note is in a folder that exists, or in none, and folders and notes are each numbered once

```quint
pure def alwaysFoldersAreSound(s: Notes): bool =
  wellFormed(s.rows, s.folders) and (s.read.status == R::Loaded implies (s.version > 0 and s.shelf >= 0))
```

### The list is narrowed only to a folder that exists

```quint
pure def alwaysTheFilterNamesAFolder(s: Notes): bool = s.filter == 0 or hasFolder(s.folders, s.filter)
```

### The list changes only by reading the store, a restart, or another owner taking the phone

```quint
pure def stepOnlyAReadingChangesTheList(before: Notes, via: str, after: Notes): bool =
  ((after.rows != before.rows or after.folders != before.folders)
    implies (via == "listed" or via == "restart" or via == "ownerChanged"))
    and ((via == "listed" and before.selection == Reviewing and after.selection == Reviewing)
      implies (before.rows == after.rows and before.folders == after.folders and before.version == after.version
        and before.shelf == after.shelf and before.filter == after.filter))
```

### Notes can be loading, listed with a pinned one, narrowed, narrowed to nothing, empty, unavailable, read again after a change elsewhere, and lose a folder

```quint
pure def sometimesPinnedAndNarrowed(s: Notes): bool = s.rows.some(r => r.pinned) and s.filter != 0

pure def sometimesNoMatches(s: Notes): bool = s.filter != 0 and s.rows != List() and shown(s) == List()

pure def sometimesNoNotes(s: Notes): bool = s.read.status == R::Loaded and s.rows == List()

pure def sometimesLoading(s: Notes): bool = s.read.status == R::Loading and s.rows == List() and s.read.ticket > 1

pure def sometimesUnavailable(s: Notes): bool = s.read.status == R::Failed

pure def sometimesReadAgain(s: Notes): bool = s.again and s.read.status == R::Loading

pure def sometimesAFolderRemoved(s: Notes): bool = s.retired != List() and s.read.status == R::Loaded
```

## Story: Open a note

> As the owner, I want a note I tap to open as the list shows it, in the
> view its kind needs.

In standalone Notes I can also ask Alpha to open a fully visible row by its
position, counted from one in the current folder view with pinned notes first.
Every listed note counts. Only saved text notes and checklists with content
and no web source, and saved voice notes, offer that action. A link or linked
note remains mine to open. The offer identifies no title, content or stored
note ID. A change of owner, read, shelf, filter, position or revision retires
the offer. Alpha checks the opened editor or voice view against the saved row.

### The owner opens a note the list shows, when nothing else of Notes is open, and it opens as listed

The list hands the row it shows, at the revision and with the source it
read, to the view that opens it, in the name of whoever opened it. A note
the agent opens from another folder than the one the list is narrowed to
is handed over as read, and the list stops narrowing, so it lists that note
when the owner comes back to it.

```quint
pure def canOpenRow(s: Notes, id: int, covered: bool, by: Actor): bool =
  s.selection == NoSelection and mayOpen(covered, by) and id > 0 and shown(s).some(r => r.id == id)

pure def shownRow(s: Notes, id: int): Row = shown(s).select(r => r.id == id).nthOr(0, blankRow)

pure def openRow(s: Notes, id: int, covered: bool, by: Actor): Moved =
  { state: s, out: List(Shows({ row: shownRow(s, id), by: by, req: noRequest })) }

pure def stepANoteOpensAsListed(before: Notes, via: str, after: Notes, out: List[Effect]): bool =
  out.every(e => match e {
    | Shows(x) => x.row.id > 0
        and (shown(before).includes(x.row) or (via == "agentOpen" and before.rows.includes(x.row) and shown(after).includes(x.row)))
    | _ => true
  })
```

### The agent opens the one note the owner named, as the list last read it, once for the owner's current request, and is told whether it opened

The model names the note in answer to the owner's request now, and the
phone says which request of the owner's that is, whether the screen it was
asked from is sensitive, and whether a draft waits unsaved (A note, "Only
the owner opens a dialog or a question in Notes; a note is opened by the
owner, or by the agent for the one the owner just named; and nothing opens
while anything else of Notes is open"). The note opens as the list last
read it, in whichever folder it is, as the owner's tap would open it; a
note in another folder than the one the list is narrowed to clears the
filter, so the list shows it behind the note: a note the owner names
opens whatever folder they chose. A link note opens only in its dialog, which is
the owner's alone, so the agent cannot open one. A refusal is told at once;
an open is told only once the editor or the voice note holds the note, and
a note named that is already the one open is open, so nothing opens again.
Nothing else is said.

```quint
pure def canAgentOpen(s: Notes, id: int, covered: bool, req: Request, by: Actor): bool =
  by == Agent and isOwner(s.owner) and req.turn > 0 and req.opened == s.agentTurn

pure def agentOpens(s: Notes, id: int, covered: bool, req: Request, by: Actor): bool =
  s.selection == NoSelection and mayOpenNote(covered, by, req) and id > 0 and hasNote(s.rows, id) and viewFor(rowOf(s, id).kind) != Visiting

pure def agentOpen(s: Notes, id: int, covered: bool, req: Request, by: Actor): Moved =
  if (agentOpens(s, id, covered, req, by))
    { state: { ...s, agentTurn: req.turn, filter: if (inView(s, rowOf(s, id))) s.filter else 0 },
      out: List(Shows({ row: rowOf(s, id), by: by, req: req })) }
  else { state: s, out: List(NotOpened({ turn: req.turn })) }
```

### The agent opens at most one note for each request of the owner's, only for the request that is current, and never over anything of Notes

```quint
pure def stepTheAgentOpensOnceForTheCurrentTurn(before: Notes, via: str, after: Notes, out: List[Effect]): bool =
  out.every(e => match e {
    | NotOpened(o) => via == "agentOpen" and after.agentTurn == before.agentTurn and after.filter == before.filter
    | Shows(x) => (via == "openRow" and x.by == Owner)
        or (via == "agentOpen" and x.by == Agent and x.req.turn > before.agentTurn and after.agentTurn == x.req.turn)
    | _ => true
  })
    and (after.agentTurn >= before.agentTurn or via == "ownerChanged" or via == "restart")
```

### The agent can open the note the owner named

```quint
pure def sometimesTheAgentOpenedTheNoteNamed(s: Notes): bool = s.agentTurn > 1 and s.read.status == R::Loaded
```

### A voice note opens only as a voice note, a link note only in its dialog, and text and checklists only in the editor

```quint
type View = Editing | Listening | Visiting

pure def viewFor(kind: Kind): View = if (kind == Voice) Listening else if (kind == Link) Visiting else Editing

pure def lawEachKindHasItsView(kind: Kind): bool =
  ((viewFor(kind) == Listening) iff (kind == Voice)) and ((viewFor(kind) == Visiting) iff (kind == Link))
```

## Story: Organise my notes

> As the owner, I want to pin, move and file my notes, and to keep as a note
> what another app hands me, with each change written once, over the
> revision I saw, and never at odds with my folders.

In standalone Notes, Ask Alpha can use Notes options to open Rename folder
for the folder the owner selected. It can fill Folder name in that draft
and cancel to the same selected folder. The offer carries only the public
labels. The owner still decides whether to save a rename or delete a folder.
An update to the rows of the same Notes list keeps its observed Notes options
button usable. Leaving the list, changing the filtered folder or changing
the owner or folder shelf retires the offer.
When a read removes New folder from the open menu, its next appearance
requires a fresh observation before Ask Alpha can press it.

### A change makes sense only for the notes and folders as they are, and names the revision it builds on

Pinning needs an unpinned note and unpinning a pinned one. A note moves to a
folder that exists, or to none, and not where it already is. A new or
renamed folder needs a name no folder has. A folder removed must exist; the
store moves its notes to no folder. A change to a note names the note's
revision, and a change to the folders the folders' revision, as read; the
store refuses one whose revision is no longer the newest. A new note carries
the source it was made from (A note, "A note made from a scan, a page or a
recording carries the source it was made from"). A rewrite is of a text note
or a checklist.

```quint
pure def rowOf(s: Notes, id: int): Row = s.rows.select(r => r.id == id).nthOr(0, blankRow)

pure def valid(s: Notes, c: Change): bool =
  val row = rowOf(s, c.note)
  val onNote = hasNote(s.rows, c.note) and c.base == row.revision
  val onShelf = c.base == s.shelf
  if (c.op == Pin) onNote and not(row.pinned)
  else if (c.op == Unpin) onNote and row.pinned
  else if (c.op == Move) onNote and (c.folder == 0 or hasFolder(s.folders, c.folder)) and row.folder != c.folder
  else if (c.op == AddFolder) onShelf and c.name != "" and not(nameTaken(s.folders, c.name))
  else if (c.op == RenameFolder) onShelf and hasFolder(s.folders, c.folder) and c.name != "" and not(nameTaken(s.folders, c.name))
  else if (c.op == RemoveFolder) onShelf and hasFolder(s.folders, c.folder)
  else if (c.op == Create)
    c.base == 0 and fits(c.origin, c.kind, c.source) and (c.folder == 0 or hasFolder(s.folders, c.folder))
  else onNote and (row.kind == Text or row.kind == Checklist)
```

### Changes need the owner's notes read, storage working, no other change of the list being written, and nothing of Notes over the list

While the notes from before, a note, a dialog or a question is open over
the list, nothing is written from it. The store receives the exact change.
The receipt keeps its operation and numbers, omitting the folder name.

```quint
pure def mayWrite(s: Notes, covered: bool): bool =
  not(covered) and s.read.status == R::Loaded and s.storage and not(writing(s)) and isOwner(s.owner)

pure def written(c: Change, proposed: bool, s: Notes): Moved =
  val attempt = A::dispatch(A::record(A::plan(s.writing.id + 1)))
  { state: { ...s, writing: attempt, change: { ...c, name: "" }, wrote: s.owner, fromProposal: proposed },
    out: List(Writes({ ticket: attempt.id, owner: s.owner, change: c })) }
```

### A change written down is sent at once

Discovered by the proof: without it, a change written down and not yet sent
would outlive a restart or another owner taking the phone as one still on
its way.

```quint
pure def alwaysAChangeIsSentOnceWrittenDown(s: Notes): bool = s.writing.outcome != A::Recorded
```

### The owner changes a note or a folder, and keeps as a note what another app hands over

A scan from Camera, a page from Browser, or an audio file Files asks Notes
to transcribe becomes a note that carries its source. The owner's own
written notes come from the editor, and imported text files from
[importing](./transfer.md).

```quint
pure def canChange(s: Notes, c: Change, covered: bool, by: Actor): bool =
  by == Owner and s.selection == NoSelection and mayWrite(s, covered) and valid(s, c) and (c.op == Create implies derived(c.origin))

pure def change(s: Notes, c: Change, covered: bool, by: Actor): Moved = written(c, false, s)
```

### A change ends as the store says, and the list is read again whatever the answer

A change the store refused, because its revision was overtaken, changes
nothing. An answer that never comes, or comes too garbled to trust, leaves
the change unknown: it is not sent again, and the list shows what the store
holds.

```quint
pure def canChangeWritten(s: Notes, ticket: int, by: Actor): bool = by == Phone and A::canConclude(s.writing, ticket)

pure def changeWritten(s: Notes, ticket: int, ok: bool, known: bool, by: Actor): Moved =
  val read = R::ask(s.read)
  { state: { ...s, writing: A::conclude(s.writing, ok, known), read: read, asked: s.owner, again: false },
    out: List(Lists({ ticket: read.ticket, owner: s.owner })) }
```

### The agent reports whether its storage works

```quint
pure def canStorageReported(s: Notes, by: Actor): bool = by == Phone

pure def storageReported(s: Notes, ok: bool, by: Actor): Notes = { ...s, storage: ok }
```

### Nothing new can be made while the notes are unavailable or storage has failed

New note, Import text note and Record voice note ask the list this before
they start. A draft or a recording that a restart left unfinished is offered
first, by the editor and the recorder, before anything new is begun.

```quint
pure def readyForNew(s: Notes): bool = s.selection == NoSelection and s.read.status == R::Loaded and s.storage and isOwner(s.owner)
```

### One change is written at a time, under a number never used before, for the owner it was made for, and only as it makes sense

```quint
pure def stepOneSoundChangeAtATime(before: Notes, via: str, after: Notes, out: List[Effect]): bool =
  out.every(e => match e {
    | Writes(w) => not(writing(before)) and valid(before, w.change) and w.ticket == before.writing.id + 1
        and before.storage and before.read.status == R::Loaded and w.owner == before.owner and isOwner(w.owner)
        and after.change.name == "" and after.wrote == w.owner
    | _ => true
  })
```

### A change whose outcome is unknown is never written again

```quint
pure def stepAnUnknownChangeStaysUnknown(before: Notes, via: str, after: Notes): bool =
  after.writing.id >= before.writing.id
    and ((before.writing.outcome == A::Unknown and after.writing.id == before.writing.id)
      implies after.writing.outcome == A::Unknown)
```

### A change being written ends

```quint
pure def leadsToAChangeEnds(s: Notes, later: Notes): bool = writing(s) implies not(writing(later))

pure val fair_changeWritten = "weak"
```

### A change can be written, refused as overtaken, and its outcome can be unknown

```quint
pure def sometimesChanged(s: Notes): bool = s.writing.outcome == A::Confirmed and s.change.op == Move

pure def sometimesOvertaken(s: Notes): bool = s.writing.outcome == A::Refused and s.change.op == Rewrite

pure def sometimesUnknown(s: Notes): bool = s.writing.outcome == A::Unknown

pure def sometimesStorageFailed(s: Notes): bool = not(s.storage) and s.read.status == R::Loaded

pure def sometimesKeptFromAnotherApp(s: Notes): bool =
  s.writing.outcome == A::Confirmed and s.change.op == Create and s.change.origin == Scanned and not(s.fromProposal)
```

## Story: Let the agent suggest changes to my notes

> As the owner, I want the resident agent to suggest how to organise my
> notes or what to write, but never to change anything I have not seen and
> approved.

### The agent proposes a change, one at a time, and only one that makes sense

A note it makes from a scan, a page or a recording carries its source; it
never imports a file. Each turn the owner sends from a screen that is not
sensitive tells the agent the owner's folders, by id and name, as the phone
keeps them then, so the agent names a folder only as the phone has it: it
moves a saved note into one, or out of its folder, by that name, and asks
the phone to make a folder only by this proposal, which the owner approves.

```quint
pure def canPropose(s: Notes, c: Change, by: Actor): bool =
  by == Agent and not(s.proposed) and s.read.status == R::Loaded and valid(s, c)
    and (c.op == Create implies c.origin != Imported)

pure def propose(s: Notes, c: Change, by: Actor): Notes =
  { ...s, proposal: c, proposed: true, declined: false, review: V::revise(V::dismiss(s.review)) }
```

### The owner is shown the proposal over the notes as they are now, when nothing else of Notes is open

A move or a new folder the owner approved on Ask Alpha's card while a saved
note is open with nothing unsaved closes that note first, so the list is
free; a note with unsaved words stays open, nothing is written, and the
agent is told nothing changed.

```quint
pure def canShowProposal(s: Notes, covered: bool, by: Actor): bool =
  s.selection == NoSelection and mayOpen(covered, by) and s.proposed and not(s.review.showing)

pure def showProposal(s: Notes, covered: bool, by: Actor): Notes = { ...s, review: V::present(s.review) }
```

### Only the owner approves a proposal, and only as it was shown and still makes sense

Approving writes it as the owner's own change, over the revision the
proposal named. A reading since it was shown means it must be shown again.
The proposal on show is what covers the list then.

```quint
pure def canApprove(s: Notes, by: Actor): bool =
  by == Owner and s.proposed and V::canConfirm(s.review) and mayWrite(s, false) and valid(s, s.proposal)

pure def approve(s: Notes, by: Actor): Moved =
  written(s.proposal, true, { ...s, proposed: false, proposal: nothing, review: V::confirm(s.review) })
```

### Only the owner declines a proposal, and the agent may then propose again

```quint
pure def canDecline(s: Notes, by: Actor): bool = by == Owner and s.proposed

pure def decline(s: Notes, by: Actor): Notes = { ...s, proposed: false, declined: true, review: V::dismiss(s.review) }
```

### The agent changes nothing without the owner's approval

Nothing is written but by the owner's own change or an approved proposal,
always in the owner's name, and an approved proposal is written exactly as
it was shown.

```quint
pure def stepTheAgentOnlyProposes(before: Notes, via: str, after: Notes, out: List[Effect]): bool =
  out.every(e => match e {
    | Writes(w) => via == "change"
        or (via == "approve" and before.proposed and V::canConfirm(before.review) and w.change == before.proposal)
    | _ => true
  })
```

### A proposal waits only while it is still to be decided

```quint
pure def alwaysAShownProposalIsPending(s: Notes): bool =
  (s.review.showing implies s.proposed) and not(s.declined and s.proposed)
```

### A proposal can go stale, be approved, and be declined

```quint
pure def sometimesAProposalWentStale(s: Notes): bool = s.proposed and s.review.showing and not(V::canConfirm(s.review))

pure def sometimesAProposalApproved(s: Notes): bool = s.fromProposal and s.change.origin == FromPage

pure def sometimesAProposalDeclined(s: Notes): bool = s.declined and s.read.status == R::Loaded
```

## Story: Select and delete notes

> As the owner, I want to select several notes from the list and move
> them to Recently deleted together after reviewing my selection.

In Launcher and standalone Notes, Ask Alpha can press Select in Notes
options and Done while choosing notes. Both controls keep the same loaded
shelf, folder, and rows. A change in selected notes retires Done until the
current selection is offered again, even when the number selected is the
same. Ask Alpha sees the Select notes title or visible count and the Done
control in Launcher, and the fixed Select notes title and Done control in
standalone Notes. Note names, previews, and deletion controls stay private.
When the owner reviews a selection in standalone Notes, Ask Alpha sees
only **Review selection** and **Cancel**. Cancel returns to the same shelf
with the same notes selected. A closed or replaced review cannot be used
again. Only the owner can confirm deletion.

### The owner selects from the visible list and reviews the selection before deleting

Back or Cancel dismisses the review. Done leaves selection. If the rows,
folders, filter or either revision change before confirmation, the question
closes and the owner can review the notes still shown. This includes a
folder rename while the note revision stays the same.

```quint
pure def canBeginSelection(s: Notes, covered: bool, by: Actor): bool =
  by == Owner and mayWrite(s, covered) and not(s.review.showing) and s.selection == NoSelection and shown(s) != List()

pure def beginSelection(s: Notes, covered: bool, by: Actor): Notes =
  { ...s, selection: Picking, selected: List(), selectionResult: NotReported, removed: 0 }

pure def canToggleSelection(s: Notes, id: int, by: Actor): bool =
  by == Owner and s.selection == Picking and s.read.status == R::Loaded and shown(s).some(r => r.id == id)

pure def toggleSelection(s: Notes, id: int, by: Actor): Notes =
  { ...s, selected: if (s.selected.includes(id)) s.selected.select(other => other != id) else s.selected.append(id) }

pure def canReviewSelection(s: Notes, available: bool, by: Actor): bool =
  by == Owner and available and s.selection == Picking and mayWrite(s, false) and s.selected != List()
    and s.selected.every(id => shown(s).some(row => row.id == id))

pure def reviewSelection(s: Notes, available: bool, by: Actor): Notes = { ...s, selection: Reviewing }

pure def sometimesSelectionNeedsAnotherReview(s: Notes): bool =
  s.selection == Picking and s.selected == List(1) and s.shelf == 2 and s.version == 1 and s.read.ticket == 2

pure val eval_witness_sometimesSelectionNeedsAnotherReview = (
  ("ownerChanged", 1, Phone), ("refresh", Owner),
  ("listed", 1, true, 1, List(goodRow), List({ id: 1, name: "a" }), 1, Phone),
  ("beginSelection", false, Owner), ("toggleSelection", 1, Owner), ("reviewSelection", true, Owner),
  ("refresh", Owner),
  ("listed", 2, true, 1, List(goodRow), List({ id: 1, name: "b" }), 2, Phone))
```

### Confirmation moves only the reviewed notes to Recently deleted and stops if a deletion is refused or unknown

Each note is handed to Recently deleted in turn. A partial result reports
how many were confirmed and keeps the remaining selection available for
a fresh review. The owner cannot change the selection during the move.
When the phone can bind the confirmed moves to exact Trash entries, one
Undo is offered through the shared [toast](../notices/toasts.md).

```quint
pure def canDeleteSelection(s: Notes, available: bool, by: Actor): bool =
  by == Owner and available and s.selection == Reviewing and mayWrite(s, false) and s.selected != List()
    and s.selected.every(id => shown(s).some(row => row.id == id))

pure def deleteSelection(s: Notes, available: bool, by: Actor): Moved =
  val turn = s.selectionTurn + 1
  { state: { ...s, selection: Deleting, selectionTurn: turn, selectionResult: NotReported, removed: 0 },
    out: List(DeletesSelection({ turn: turn, owner: s.owner, revision: s.version, ids: s.selected })) }

pure def canSelectionDeleted(s: Notes, turn: int, removedIds: List[int], by: Actor): bool =
  by == Phone and s.selection == Deleting and turn == s.selectionTurn and
    removedIds.every(id => s.selected.includes(id))

pure val eval_witness_canSelectionDeleted = (
  ("ownerChanged", 1, Phone), ("refresh", Owner),
  ("listed", 1, true, 1, List(goodRow, voiceRow), List({ id: 1, name: "a" }), 1, Phone),
  ("beginSelection", false, Owner), ("toggleSelection", 1, Owner),
  ("reviewSelection", true, Owner), ("deleteSelection", true, Owner),
  ("selectionDeleted", 1, List(1), true, Phone))

pure def selectionDeleted(s: Notes, turn: int, removedIds: List[int], known: bool, by: Actor): Moved =
  val left = s.selected.select(id => not(removedIds.includes(id)) and shown(s).some(row => row.id == id))
  val updated = { ...s, selection: if (left == List()) NoSelection else Picking, selected: left,
    removed: s.selected.select(id => removedIds.includes(id)).length(),
    selectionResult: if (s.selected.every(id => removedIds.includes(id))) MovedToTrash
      else if (known) RefusedSelection else UnknownSelection }
  if (updated.selectionResult == MovedToTrash) { state: updated, out: List() } else refresh(updated)

pure def stepOnlyReviewedNotesAreDeleted(before: Notes, via: str, after: Notes, out: List[Effect]): bool =
  out.every(e => match e {
    | DeletesSelection(x) => via == "deleteSelection" and before.selection == Reviewing and
        x.ids == before.selected and x.owner == before.owner and x.revision == before.version and
        x.turn == after.selectionTurn and after.selection == Deleting
    | _ => true
  })
```

## Story: Leave Notes and come back

> As the owner, I want Back to close the proposal on show, and leaving
> Notes to close it without losing it.

### Back in the list closes the proposal on show

Back also closes a selection review before it leaves selection. It waits
for a deletion already in progress.

```quint
pure def canBack(s: Notes): bool = s.review.showing or s.selection != NoSelection

pure def back(s: Notes): Notes =
  { ...s, review: V::dismiss(s.review),
    selection: if (s.selection == Reviewing) Picking else if (s.selection == Deleting) Deleting else NoSelection,
    selected: if (s.selection == Picking) List() else s.selected,
    selectionResult: if (s.selection == Picking) NotReported else s.selectionResult,
    removed: if (s.selection == Picking) 0 else s.removed }
```

### Leaving Notes closes the proposal and keeps it to decide later

```quint
pure def left(s: Notes): Notes = { ...s, review: V::dismiss(s.review), selection: NoSelection, selected: List(),
    selectionResult: NotReported, removed: 0 }

pure def stepLeavingKeepsTheProposal(before: Notes, via: str, after: Notes): bool =
  (via == "left" or via == "back")
    implies (after.proposed == before.proposed and after.proposal == before.proposal and not(after.review.showing))
```

## Story: Another owner never sees my notes

> As the owner, I want nothing of my notes shown to, or written for,
> whoever uses the phone after me.

### When another owner takes the phone, the list forgets everything shown, asked or proposed, and reads nothing until opened again

The account area says who owns the phone now. A change still on its way for
the owner before is cut off: its outcome is unknown, and it is never sent
again.

```quint
pure def canOwnerChanged(s: Notes, owner: int, by: Actor): bool = by == Phone and owner != s.owner and owner >= 0

pure def ownerChanged(s: Notes, owner: int, by: Actor): Notes =
  { ...s, owner: owner, asked: 0, read: R::drop(s.read), version: 0, rows: List(), folders: List(), shelf: 0, filter: 0,
    retired: List(), again: false, writing: A::cutOff(s.writing), change: nothing, wrote: 0, fromProposal: false,
    proposal: nothing, proposed: false, declined: false, review: V::dismiss(s.review), agentTurn: 0,
    selection: NoSelection, selected: List(), selectionResult: NotReported, removed: 0 }
```

### Everything shown, read or written belongs to the owner the phone has now

Whatever was read, or is being read, was asked for that owner.

```quint
pure def alwaysEverythingIsTheOwners(s: Notes): bool =
  ((s.rows != List() or s.folders != List() or s.proposed or s.read.status != R::Idle) implies s.asked == s.owner)
    and (writing(s) implies s.wrote == s.owner)
```

### No answer for the owner before is taken once another owner has the phone

```quint
pure def stepNoAnswerForAFormerOwner(before: Notes, via: str, after: Notes): bool =
  via == "ownerChanged" implies and {
    not(canListed(after, before.read.ticket, Phone)),
    not(canChangeWritten(after, before.writing.id, Phone)),
    not(writing(after)), after.wrote == 0, after.asked == 0,
  }
```

### Another owner's notes can replace mine

```quint
pure def sometimesAnotherOwnersNotes(s: Notes): bool = s.owner == 2 and s.asked == 2 and s.rows != List()
```

## Story: Come back after a restart

> As the owner, I want Notes after a restart to show what the store holds,
> and a change cut off to be reported, not repeated.

### Only the phone restarts Notes: a restart shows nothing old, takes no late answer, and leaves a change cut off unknown

The phone reads the list again and discards every selection and proposal.
Only the owner who started a change sees “Change unconfirmed” once their
list is available. The phone keeps the change receipt and its number, so
it can refuse late answers and never reuse the number. The restart record
excludes note rows, selections, folder names and proposals.

```quint
pure def canRestart(s: Notes, by: Actor): bool = by == Phone

pure def restart(s: Notes, by: Actor): Notes =
  { ...s, rows: List(), folders: List(), filter: 0, read: R::drop(s.read), again: false,
    proposal: nothing, proposed: false, declined: false, review: V::dismiss(s.review), writing: A::cutOff(s.writing),
    agentTurn: 0, selection: NoSelection, selected: List(), selectionResult: NotReported, removed: 0 }

pure def stepNoLateAnswerAfterRestart(before: Notes, via: str, after: Notes): bool =
  via == "restart" implies and {
    not(canListed(after, before.read.ticket, Phone)),
    not(canChangeWritten(after, before.writing.id, Phone)),
    writing(before) implies after.writing.outcome == A::Unknown,
    after.writing.id == before.writing.id and after.change == before.change,
    after.rows == List() and after.folders == List() and after.selected == List(),
    not(after.proposed) and after.proposal == nothing,
  }
```
