# Saved imported notes

The archived device notes stored on this phone, with their deleted entries:
read on their own, shown over [the list](./index.md) on request, and never
changed.

## Story: Look at saved imported notes

> As the owner, I want to see the archived device notes on this phone,
> those in their deleted list too, without risk of changing them.

When Saved notes cannot load, Ask Alpha can describe the failure and
press the visible Try again. It confirms only a matching read that returns
to the same Saved notes list. Archived notes and deleted entries
stay private. Return to Notes also works from the failed view.

### Saved imported notes hold the owner, whether the phone has any, whether they are showing, their reading, the notes and deleted notes read, and the one open

```quint
import read as R from "../../kit/read"
import note.* from "./note"

type SavedImport = { id: int, kind: Kind }
type SavedNotes = {
  owner: int, asked: int, available: bool, showing: bool, read: R::Read, notes: List[SavedImport], binned: List[SavedImport], selected: int,
}

pure val initial: SavedNotes = {
  owner: 0, asked: 0, available: false, showing: false, read: R::unread, notes: List(), binned: List(), selected: 0,
}

pure def has(notes: List[SavedImport], id: int): bool = notes.some(n => n.id == id)
```

### What saved imported notes ask of the phone

```quint
type Effect = ListsSavedNotes({ ticket: int, owner: int })
type Moved = { state: SavedNotes, out: List[Effect] }
```

### What the simulator tries

```quint
pure val notesValues = Set(List(), List({ id: 5, kind: Text }))
pure val binnedValues = Set(List(), List({ id: 6, kind: Checklist }))
pure val idValues = Set(5, 6, 7)
pure val ownerValues = Set(0, 1, 2)
pure val ticketValues = Set(1, 2, 3, 4)
```

### The phone says whether there are saved imported notes, and only then is Saved notes offered

```quint
pure def canSavedNotesFound(p: SavedNotes, by: Actor): bool = by == Phone and isOwner(p.owner)

pure def savedNotesFound(p: SavedNotes, present: bool, by: Actor): SavedNotes = { ...p, available: present }
```

### On this phone, Saved notes reads the archived notes and their deleted entries when nothing else of Notes is open, Try again reads them again, and Return to Notes leaves them

Only the newest reading of them is taken, and only while they are showing.

```quint
pure def reading(owner: int, p: SavedNotes): Moved =
  val read = R::ask(p.read)
  { state: { ...p, showing: true, read: read, asked: owner, selected: 0 }, out: List(ListsSavedNotes({ ticket: read.ticket, owner: owner })) }

pure def canShow(p: SavedNotes, covered: bool, by: Actor): bool = mayOpen(covered, by) and not(p.showing) and p.available and isOwner(p.owner)

pure def show(p: SavedNotes, covered: bool, by: Actor): Moved = reading(p.owner, p)

pure def canRetry(p: SavedNotes, by: Actor): bool = by == Owner and p.showing and p.read.status == R::Failed

pure def retry(p: SavedNotes, by: Actor): Moved = reading(p.owner, p)

pure def canListed(p: SavedNotes, ticket: int, by: Actor): bool = by == Phone and p.showing and R::canAnswer(p.read, ticket)

pure def listed(p: SavedNotes, ticket: int, ok: bool, notes: List[SavedImport], binned: List[SavedImport], by: Actor): SavedNotes =
  { ...p, read: R::answer(p.read, ok), notes: if (ok) notes else List(), binned: if (ok) binned else List() }

pure def shut(owner: int, p: SavedNotes): SavedNotes = { ...p, owner: owner, showing: false, read: R::drop(p.read), notes: List(), binned: List(), selected: 0 }

pure def canBackToNotes(p: SavedNotes): bool = p.showing and p.selected == 0

pure def backToNotes(p: SavedNotes): SavedNotes = shut(p.owner, p)
```

### A saved imported note opens to be read, and nothing in it can be changed

Saved imported notes are only read: nothing here writes to any store.

```quint
pure def canOpenSavedImport(p: SavedNotes, id: int): bool = p.showing and p.selected == 0 and id > 0 and (has(p.notes, id) or has(p.binned, id))

pure def openSavedImport(p: SavedNotes, id: int): SavedNotes = { ...p, selected: id }

pure def canCloseSavedImport(p: SavedNotes): bool = p.selected != 0

pure def closeSavedImport(p: SavedNotes): SavedNotes = { ...p, selected: 0 }

pure def alwaysAnOpenSavedImportIsListed(p: SavedNotes): bool = p.selected != 0 implies (has(p.notes, p.selected) or has(p.binned, p.selected))
```

### Saved imported notes are held only from a reading of them that succeeded, and only while showing

Discovered by the proof: without it, a reading of saved imported notes
could arrive while one of them was open, and leave it open but no longer
listed.

```quint
pure def alwaysSavedImportsComeFromAGoodReading(p: SavedNotes): bool =
  (p.read.status != R::Loaded implies (p.notes == List() and p.binned == List() and p.selected == 0))
    and (not(p.showing) implies (p.notes == List() and p.binned == List() and p.read.status == R::Idle))
    and ((p.showing or p.read.status != R::Idle) implies (isOwner(p.owner) and p.asked == p.owner))
```

### Saved imported notes can be shown, opened, empty, and fail to be read

```quint
pure def sometimesShown(p: SavedNotes): bool = p.showing and p.notes.length() > 0 and p.binned.length() > 0

pure def sometimesASavedImportOpen(p: SavedNotes): bool = p.selected != 0 and has(p.binned, p.selected)

pure def sometimesEmpty(p: SavedNotes): bool = p.showing and p.read.status == R::Loaded and p.notes == List() and p.binned == List()

pure def sometimesFailed(p: SavedNotes): bool = p.showing and p.read.status == R::Failed
```

## Story: Leave saved imported notes

> As the owner, I want Back to close the open saved imported note, then the
> saved imported notes list, and nothing of them kept for whoever uses the
> phone after me.

In Launcher and standalone Notes, Ask Alpha can press the visible
Saved notes menu item. The receipt confirms the matching library read
on that visit. After it loads, Ask Alpha can describe Saved notes and
press Return to Notes. After the owner opens a saved note, Ask Alpha can
press Back to saved notes. Each return confirms its original list has
come back to the front. Screen offers use public labels and withhold
the archived rows, note titles, and contents. The owner can still open and read
the individual notes.

### Back closes the saved imported note that is open, then saved imported notes; leaving Notes closes both

```quint
pure def canBack(p: SavedNotes): bool = p.showing

pure def back(p: SavedNotes): SavedNotes = if (p.selected != 0) { ...p, selected: 0 } else shut(p.owner, p)

pure def left(p: SavedNotes): SavedNotes = shut(p.owner, p)

pure def stepBackClosesOneLayer(before: SavedNotes, via: str, after: SavedNotes): bool =
  (via == "back" implies (if (before.selected != 0) after.showing and after.selected == 0 else not(after.showing)))
    and (via == "left" implies not(after.showing))
```

### When another owner takes the phone or the phone restarts, saved imported notes close and no late reading is taken

```quint
pure def canOwnerChanged(p: SavedNotes, owner: int, by: Actor): bool = by == Phone and owner != p.owner and owner >= 0

pure def ownerChanged(p: SavedNotes, owner: int, by: Actor): SavedNotes = { ...shut(owner, p), available: false }

pure def canRestart(p: SavedNotes, by: Actor): bool = by == Phone

pure def restart(p: SavedNotes, by: Actor): SavedNotes = shut(p.owner, p)

pure def stepNoLateReading(before: SavedNotes, via: str, after: SavedNotes): bool =
  (via == "ownerChanged" or via == "restart") implies not(canListed(after, before.read.ticket, Phone))
```
