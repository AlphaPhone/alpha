# Note editor

Writing a text note or a checklist. The editor holds one draft, kept on the
phone within a second of being typed, and saves it over the revision it was
opened at, one save at a time. When someone else saved the note meanwhile,
or deleted it, the owner chooses what to keep. Deleting the open note goes through
[Recently deleted](./trash.md) and is answered here. The rules of the draft
itself are [the kit's](../../kit/draft.md); the list that opens the editor
is [Notes](./index.md); sharing and the note's source are
[the actions menu](./actions.md) and [a link note](./linkNote.md).

## Story: Write a note

> As the owner, I want to start a note or open one, type or tick items, and
> have it saved without my words ever being lost, saved twice, or saved
> over someone else's.

### The editor holds the owner, the note it is writing, its kind, its draft, the number of its last request, and the source the note links to

A new note has no number until its first save creates it; until then it
has a creation number of its own, issued once, so that a save repeated
after a restart creates it once. A new note is made in the folder the list
was narrowed to. The editor also remembers whether the last save failed,
whether the note was deleted meanwhile, whether the phone could store, or
read back, the draft, how a deletion of the note was answered, whether
the owner asked to share the note once the save on its way lands,
whether the owner asked to delete it once that save lands, whether
the owner asked to pin or unpin it once that save lands, and when the phone
keeps the draft next.

```quint
import draft as D from "../../kit/draft"
import note.* from "./note"

type Pinning = Unasked | ToPin | ToUnpin

type Editor = {
  owner: int, note: int, fresh: bool, made: int, issued: int, folder: int, kind: Kind, draft: D::Draft,
  showing: bool, ticket: int, failed: bool, gone: bool, full: bool, unreadable: bool, link: Source,
  deleting: bool, told: Told, rescued: bool, dropping: bool, asked: bool, binning: bool,
  pinning: Pinning, keepAt: int,
}

pure val initial: Editor = {
  owner: 0, note: 0, fresh: false, made: 0, issued: 0, folder: 0, kind: Text, draft: D::blank,
  showing: false, ticket: 0, failed: false, gone: false, full: false, unreadable: false, link: unlinked,
  deleting: false, told: NotTold, rescued: false, dropping: false, asked: false, binning: false, pinning: Unasked, keepAt: 0,
}

pure def held(e: Editor): bool = e.note > 0 or e.fresh
pure def writable(kind: Kind): bool = kind == Text or kind == Checklist
pure def waiting(e: Editor): bool = held(e) and D::unsaved(e.draft)

pure def letGo(owner: int, e: Editor): Editor =
  { ...e, owner: owner, note: 0, fresh: false, made: 0, folder: 0, draft: D::blank, showing: false, failed: false,
    gone: false, full: false, unreadable: false, link: unlinked, deleting: false, told: NotTold, rescued: false,
    dropping: false, asked: false, binning: false, pinning: Unasked, keepAt: 0 }
```

### What the editor asks of the world

To save the draft over the revision it builds on (a new note's number is 0,
and its creation number says which new note it is), to keep the draft on
the phone for its owner, and to hand the open note, at the revision saved,
to Recently deleted.

```quint
type Effect =
  | Saves({ ticket: int, owner: int, note: int, made: int, base: int, kind: Kind, folder: int })
  | Deletes({ ticket: int, owner: int, note: int, revision: int })
  | Keeps({ owner: int })
type Moved = { state: Editor, out: List[Effect] }
```

### What the simulator tries

```quint
pure val idValues = Set(1, 2)
pure val noteValues = Set(0, 1)
pure val madeValues = Set(0, 1)
pure val revisionValues = Set(1, 3)
pure val latestValues = Set(1, 2, 4)
pure val baseValues = Set(0, 1)
pure val editsValues = Set(1, 2)
pure val folderValues = Set(0, 2)
pure val ownerValues = Set(0, 1, 2)
pure val ticketValues = Set(1, 2, 3, 4, 5, 6)
pure val weight_saved = 3
pure val weight_edit = 3
pure val weight_deleted = 3
pure val nowValues = Set(0, 1000, 2500)
```

### The owner opens a note, or starts a new one, and the agent opens the one note the owner just named, only when no unsaved draft waits and nothing else of Notes is open; the agent's note may take the place of a saved one

A draft left unsaved, by closing, a failed save or a restart, is offered
first, and nothing else opens until it is saved or discarded. A note opens
as the list shows it, at its revision and with its source (Notes, "The
owner opens a note the list shows, when nothing else of Notes is open, and
it opens as listed"). The agent opens only the one note the owner just named, as
Notes lets it (Notes, "The agent opens the one note the owner named, as the
list last read it, once for the owner's current request, and is told
whether it opened"); an owner's tap carries no request. The agent's note may take
the place of a note open with nothing unsaved and no deletion on its way,
which then closes as Close closes a saved note; nothing of the owner's is
lost. A new note needs the
owner's notes available (Notes,
"Nothing new can be made while the notes are unavailable or storage has
failed"), and is made in the folder the list is narrowed to (none is 0).
When the owner types “Open Notes and press New note”, the launcher first
opens Notes. Only that request can then press the enabled New note button
in the newly visible list, once. It leaves the blank editor for the owner
and never replaces a draft. Ask before Alpha acts stays as the owner set it.
A new note starts with its title blank under the placeholder Title, so the
owner types a title without first erasing one. Only when the owner pins or
shares a new note with nothing typed is it saved under a title of the
phone's: New note, or, when a note or a note in Recently deleted is already
titled New note, or New note and a number, the next number up, so the next
is New note 2. Every title the owner typed is left as it is.

```quint
pure def free(e: Editor): bool = not(e.showing) and not(waiting(e)) and isOwner(e.owner)

pure def replaceable(e: Editor, by: Actor): bool =
  by == Agent and e.showing and not(waiting(e)) and not(e.deleting) and not(e.dropping) and isOwner(e.owner)

pure def canOpenNote(e: Editor, id: int, revision: int, kind: Kind, link: Source, covered: bool, req: Request, by: Actor): bool =
  mayOpenNote(covered, by, req) and (free(e) or replaceable(e, by)) and id > 0 and revision > 0 and writable(kind) and sound(link) and link.tie != AudioLink

pure def openNote(e: Editor, id: int, revision: int, kind: Kind, link: Source, covered: bool, req: Request, by: Actor): Editor =
  { ...letGo(e.owner, e), note: id, kind: kind, draft: { ...D::blank, base: revision }, showing: true, link: link }

pure def canNewNote(e: Editor, kind: Kind, available: bool, folder: int, covered: bool, by: Actor): bool =
  mayOpen(covered, by) and free(e) and available and writable(kind) and folder >= 0

pure def newNote(e: Editor, kind: Kind, available: bool, folder: int, covered: bool, by: Actor): Editor =
  { ...letGo(e.owner, e), fresh: true, made: e.issued + 1, issued: e.issued + 1, folder: folder, kind: kind, showing: true }
```

### The owner reopens the draft that waits, a new note's too

The list shows it at its top ([Notes](./index.md), "A draft that waits in
the editor is shown at the top of the list, marked unsaved, with Reopen and
Discard").

```quint
pure def canReopenDraft(e: Editor, covered: bool, by: Actor): bool =
  mayOpen(covered, by) and not(e.showing) and waiting(e) and not(e.unreadable)

pure def reopenDraft(e: Editor, covered: bool, by: Actor): Editor = { ...e, showing: true }
```

### The owner types, adds or ticks an item, and the phone keeps the draft within a second, and at once when the note closes, Notes is left or Alpha goes to the background

Each change is counted at once. The phone stores the draft once the first
change it does not hold yet is a second old (`keepWithin`, in
milliseconds), so while the owner types it stores the draft at most once a
second, and a pause stores what was typed: the editor holds when that is
(`keepAt`, by Alpha's time, 0 while no keep waits), set by the first change
after the last keep and never put off by a later one; when that time comes
the phone is asked to keep the draft, if it holds one it has not saved, and
the next change sets the time again. This timed keep is the only one the
editor asks for: closing the note, leaving Notes, a restart and another
owner taking the phone cancel the keep that waits and ask for nothing.
Alpha's shell stores the draft at once when the note closes, when Notes is
left, when Alpha goes to the background, and before another owner takes
the phone, so only a phone that goes down without warning loses what was
typed in its last second. The phone says whether it could store the draft,
after a timed keep or one of these, and the editor takes that while it
holds a readable draft with unsaved changes. While it cannot, because its
storage is full, the owner is told, and the draft is stored again the next
time the phone keeps it. A save that lands stores nothing on the phone: it
clears the warning when it leaves nothing unsaved. Nothing is typed into a note
on its way to Recently deleted. Switching between text and a checklist
counts as an edit and is kept and saved the same way.

Ask Alpha can fill the visible New item field of the current saved
checklist in standalone Notes. It uses the same pending text as owner
typing, without adding or saving the item. The owner's Add item, Done,
Back and format controls keep their existing behavior.
Ask Alpha can replace the saved checklist's Title after the owner approves
that value. The same title field shows the replacement while the items and
pending New item remain as they were. The normal writer keeps the edit.
An existing checklist Item field can also be replaced with owner approval.
The screen distinguishes repeated Item labels by their order without giving
away their text. Filling one preserves its tick, every other row and the pending item.

While a previously saved, unlinked checklist is saving, its fields remain
available for that exact draft and save. Title and Item still require review
of the replacement. Ask Alpha can fill an empty New item locally. The first
change retires the old offer, even if the same words come back. No approval
carries over when the save finishes. A later edit belongs to the next save.
No press is offered during this write, and converting a text note into a
checklist must finish saving before the fields become available.

Check item and Uncheck item identify the row by its position. An approved toggle
changes only that item’s tick and the normal writer keeps the change.
Ask Alpha can press Add item after the owner approves the exact pending text
on that saved checklist. Only the owner’s local review shows the checklist
title and pending text. The same editor shows one new unticked row and an empty
New item field. The ordinary writer saves the edit on its own schedule.
In an embedded Notes editor the generic screen bridge can describe Add item.
The agent press uses the exact review in the Notes APK. The owner can tap Add
item in the editor.
The checklist's More button opens the same Note actions menu as a saved
text note, with the pending item still in the field. Ask Alpha can describe
the menu title and press Share note to open the same saved note’s preview.
Ask Alpha can press Done in a saved text note or checklist after the owner
approves that exact press. The saved checklist also offers its Back to notes
button with the same approval requirement. Both controls keep the editor's
normal close behavior, including adding a pending nonblank item before closing.
After approval, Turn into text on a saved checklist shows the item texts in
order in the same note, followed by its pending nonblank item. The normal
format change replaces the checklist rows and keeps the new draft for saving.
Turn into checklist on an eligible saved text note prepares a local owner
review showing every proposed unchecked item in order. It explains that
blank lines produce no item and lines over 500 characters are shortened.
The approved button draws exactly those items in the same note. When a
complete preview cannot fit, the owner can still use the editor’s Format button.

```quint
pure val keepWithin: int = 1000

pure def canEdit(e: Editor, by: Actor): bool = by == Owner and e.showing and not(e.deleting)

pure def keepBy(e: Editor, now: int): int = if (e.keepAt > 0) e.keepAt else if (now > 0) now + keepWithin else keepWithin

pure def edit(e: Editor, now: int, by: Actor): Editor = { ...e, draft: D::edit(e.draft), keepAt: keepBy(e, now) }

pure def canFormatNote(e: Editor, kind: Kind, by: Actor): bool =
  canEdit(e, by) and writable(kind) and kind != e.kind

pure def formatNote(e: Editor, kind: Kind, now: int, by: Actor): Editor =
  { ...edit(e, now, by), kind: kind }

pure def canKeepDue(e: Editor, now: int, by: Actor): bool = by == Phone and e.keepAt > 0 and now >= e.keepAt

pure def keepDue(e: Editor, now: int, by: Actor): Moved =
  { state: { ...e, keepAt: 0 }, out: if (canDraftKept(e, Phone)) List(Keeps({ owner: e.owner })) else List() }

pure def canDraftKept(e: Editor, by: Actor): bool =
  by == Phone and held(e) and D::unsaved(e.draft) and not(e.unreadable)

pure def draftKept(e: Editor, ok: bool, by: Actor): Editor = { ...e, full: not(ok) }

pure def alwaysAFullStoreLeavesTheDraftUnsaved(e: Editor): bool = e.full implies D::unsaved(e.draft)

pure def stepAChangeIsKeptByTheTimeItsFirstSet(before: Editor, via: str, after: Editor): bool =
  (via == "edit" or via == "formatNote" or via == "pinNew")
    implies (after.keepAt > 0 and (before.keepAt > 0 implies after.keepAt == before.keepAt))

pure def stepTheDraftIsKeptOnlyOnceItsTimeHasCome(before: Editor, via: str, after: Editor, out: List[Effect]): bool =
  out.every(fx => match fx {
    | Keeps(k) => via == "keepDue" and before.keepAt > 0 and after.keepAt == 0 and D::unsaved(before.draft) and k.owner == before.owner
    | _ => true
  })

pure def sometimesAKeepWaits(e: Editor): bool = e.keepAt > 0 and e.showing
```

### A save carries the revision the draft builds on, its creation number and folder, and only one save runs at a time

The owner saves, or the phone saves as the owner pauses; the agent never
does. A note deleted meanwhile, or a draft the phone could not read back,
is not saved.

```quint
pure def canSave(e: Editor, by: Actor): bool =
  by != Agent and held(e) and D::canSave(e.draft) and not(e.gone) and not(e.unreadable) and isOwner(e.owner)

pure def save(e: Editor, by: Actor): Moved =
  { state: { ...e, draft: D::save(e.draft), ticket: e.ticket + 1 },
    out: List(Saves({ ticket: e.ticket + 1, owner: e.owner, note: e.note, made: e.made, base: e.draft.base,
      kind: e.kind, folder: e.folder })) }
```

### A save lands, finds a newer revision, finds the note deleted, or fails, and only the phone's answer to the last save counts

A save that lands takes the revision the store gave it, and a new note takes
the number the store gave it. The store keeps one note per creation number,
so a new note's save sent again is answered with the note the first one
made. One that finds a newer revision saved meanwhile stops, for the owner
to choose. One that finds the note deleted keeps the draft, unsaved, and
never brings the note back. One that fails keeps the draft, unsaved, and
says so.

```quint
type Verdict = Landed | Collided | Gone | Failed

pure def canSaved(e: Editor, ticket: int, verdict: Verdict, revision: int, id: int, by: Actor): bool =
  by == Phone and ticket == e.ticket and D::canLand(e.draft)
    and (verdict == Landed implies (revision > e.draft.base and (e.fresh implies id > 0)))
    and (verdict == Collided implies (not(e.fresh) and revision > e.draft.base))
    and (verdict == Gone implies not(e.fresh))

pure def saved(e: Editor, ticket: int, verdict: Verdict, revision: int, id: int, by: Actor): Editor =
  val landed = { ...D::land(e.draft), base: revision }
  if (verdict == Landed)
    { ...e, draft: landed, failed: false, note: if (e.fresh) id else e.note, fresh: false, made: 0, folder: 0,
      full: e.full and D::unsaved(landed), keepAt: if (D::unsaved(landed)) e.keepAt else 0 }
  else if (verdict == Collided) { ...e, draft: D::collide(e.draft, revision), failed: false, asked: false, binning: false, pinning: Unasked }
  else if (verdict == Gone) { ...e, draft: D::interrupt(e.draft), gone: true, failed: false, asked: false, binning: false, pinning: Unasked }
  else { ...e, draft: D::interrupt(e.draft), failed: true, asked: false, binning: false, pinning: Unasked }
```

### When a save found a newer revision, only the owner chooses whose to keep

Keeping mine saves the draft over the revision now held; taking the saved
one drops the draft's edits. A new note has no saved version to take.

```quint
pure def canKeepMine(e: Editor, by: Actor): bool = by == Owner and D::canChoose(e.draft) and not(e.unreadable)

pure def keepMine(e: Editor, by: Actor): Editor = { ...e, draft: D::keepMine(e.draft) }

pure def canTakeSaved(e: Editor, by: Actor): bool =
  by == Owner and D::canChoose(e.draft) and not(e.unreadable) and not(e.gone) and not(e.fresh)

pure def takeSaved(e: Editor, by: Actor): Editor = { ...e, draft: D::takeSaved(e.draft), full: false, keepAt: 0 }
```

### When the note was deleted meanwhile, only the owner keeps the draft as a new note or discards it

Kept as a new note, it takes a new creation number, and a conflict over the
deleted note is settled as the owner's own.

```quint
pure def canKeepAsNew(e: Editor, by: Actor): bool = by == Owner and e.gone and not(e.unreadable)

pure def keepAsNew(e: Editor, by: Actor): Editor =
  val mine = if (D::canChoose(e.draft)) D::keepMine(e.draft) else e.draft
  { ...e, note: 0, fresh: true, made: e.issued + 1, issued: e.issued + 1, gone: false, draft: { ...mine, base: 0 } }

pure def alwaysAGoneNoteIsAnUnsavedDraft(e: Editor): bool =
  e.gone implies (e.note > 0 and not(e.fresh) and D::unsaved(e.draft) and e.draft.sync != D::Saving)
```

### A new note has a creation number and no number, and never meets a conflict

```quint
pure def alwaysANewNoteHasACreationNumber(e: Editor): bool =
  ((e.made > 0) iff e.fresh) and (e.fresh implies (e.note == 0 and e.draft.sync != D::Conflicted))
    and e.made <= e.issued and e.issued >= 0 and (e.folder > 0 implies e.fresh) and e.folder >= 0
```

### The store says the open note changed or was removed: a note with no unsaved edits follows it, and a draft keeps its revision so its next save meets the change

Only the phone says so, about the open saved note, and only while no save
of it is on its way, which meets any change through its own answer, and
while its draft could be read back. A reading that the note is still there
must be about a revision newer than the one the draft builds on, with a
sound source that is not a recording: an older reading changes nothing. A
reading that the note was removed is taken whatever its revision. The note's source, which only
its own dialogs change, is taken as the store holds it. A deletion, or a pin,
the owner asked for once a save lands is forgotten when a saved note
follows a revision made elsewhere, which the owner never saw.

```quint
pure def canNoteRead(e: Editor, note: int, latest: int, present: bool, link: Source, by: Actor): bool =
  by == Phone and note > 0 and note == e.note and not(e.fresh) and e.draft.sync != D::Saving and not(e.unreadable)
    and (present implies (latest > e.draft.base and sound(link) and link.tie != AudioLink))

pure def noteRead(e: Editor, note: int, latest: int, present: bool, link: Source, by: Actor): Editor =
  if (D::unsaved(e.draft)) (if (present) { ...e, link: link } else { ...e, gone: true, asked: false, binning: false, pinning: Unasked })
  else if (present) { ...e, draft: { ...e.draft, base: latest }, link: link, binning: false, pinning: Unasked }
  else letGo(e.owner, e)
```

### The revision a draft builds on never goes back while the same note is held

So the owner's next save never collides with a revision they already had.
A new note is the same note only under the same creation number.

```quint
pure def stepTheBaseNeverGoesBack(before: Editor, via: str, after: Editor): bool =
  (held(before) and held(after) and after.note == before.note and after.fresh == before.fresh and after.made == before.made
    and via != "openNote" and via != "draftFound")
    implies after.draft.base >= before.draft.base
```

### Closing the editor keeps an unsaved draft for later, and lets go of a saved one

A new note with no title, no words and no items has nothing of the
owner's: it is never saved, and closing it lets it go as Discard does, so
no empty note is made and no draft of it waits. Pinning or sharing it from More makes it the owner's ("More over
a new note offers Share, Pin and Delete"), and then it is
saved. Closing forgets a share, a deletion or a pin the owner asked for.

```quint
pure def canClose(e: Editor): bool = e.showing and not(e.deleting)

pure def close(e: Editor): Editor = if (D::unsaved(e.draft)) { ...e, showing: false, asked: false, binning: false, pinning: Unasked, keepAt: 0 } else letGo(e.owner, e)
```

### Only the owner discards an unsaved draft, or a new note open in the editor, and never one being saved

Delete in More over a new note discards it this way, with nothing asked
first. When asked to discard this new note, Ask Alpha can show More
for that same draft. The guidance remains available after autosave in
the same editor. Closing the editor ends that permission, even if the
owner opens the same note again. Only the owner can choose Delete.

```quint
pure def canDiscardDraft(e: Editor, by: Actor): bool =
  by == Owner and (waiting(e) or (e.fresh and e.showing)) and e.draft.sync != D::Saving and not(e.unreadable)

pure def discardDraft(e: Editor, by: Actor): Editor = letGo(e.owner, e)
```

### A save in flight carries the draft's revision, creation number and folder, for the owner it was written by, and is the next save

So no save writes over a revision the draft did not build on, no save
recreates a deleted note, a new note is created once and in its folder, and
a late answer to an earlier save is refused.

```quint
pure def stepSavesBuildOnTheDraft(before: Editor, via: str, after: Editor, out: List[Effect]): bool =
  out.every(e => match e {
    | Saves(w) => before.draft.sync == D::Edited and w.base == before.draft.base and w.note == before.note
        and w.made == before.made and w.folder == before.folder and (w.note == 0 implies w.made > 0)
        and w.ticket == before.ticket + 1 and after.ticket == w.ticket
        and w.owner == before.owner and isOwner(w.owner) and not(before.gone)
    | _ => true
  })
```

### A new note keeps its creation number until it is saved

```quint
pure def stepACreationNumberIsKept(before: Editor, via: str, after: Editor): bool =
  (before.fresh and after.fresh and via != "newNote" and via != "draftFound") implies after.made == before.made
```

### A conflict is settled only by the owner's choice, by discarding or dropping the draft, or by another owner taking the phone

```quint
pure def stepOnlyTheOwnerSettlesAConflict(before: Editor, via: str, after: Editor): bool =
  (before.draft.sync == D::Conflicted and after.draft.sync != D::Conflicted)
    implies (via == "keepMine" or via == "takeSaved" or via == "keepAsNew" or via == "discardDraft"
      or via == "dropDraft" or via == "ownerChanged")
```

### Unsaved edits leave the editor only by the owner's choice, or for the phone to keep for their owner

They stop being unsaved only when a save carrying all of them lands, when
the owner takes the saved version, discards them or drops a draft that
could not be read, or when another owner takes the phone. The phone stores
each owner's draft apart as it is typed ("The owner types, adds or ticks an item, and the phone keeps the draft within a second, and at once when the note closes, Notes is left or Alpha goes to the background") and offers it back to
its owner ("The phone offers an owner the draft it kept for them"). While
unsaved, the edits counted are never fewer but by those choices.

```quint
pure def stepEditsAreNeverLost(before: Editor, via: str, after: Editor): bool =
  val chosen = via == "takeSaved" or via == "discardDraft" or via == "dropDraft" or via == "ownerChanged"
  ((D::unsaved(before.draft) and not(D::unsaved(after.draft)))
    implies ((via == "saved" and before.draft.carried == before.draft.edits) or chosen))
    and ((D::unsaved(before.draft) and held(before)) implies (after.draft.edits >= before.draft.edits or chosen))
```

### An unsaved draft always belongs to a note of an owner

```quint
pure def alwaysADraftHasItsNote(e: Editor): bool =
  ((D::unsaved(e.draft) or e.showing or e.unreadable) implies held(e)) and (held(e) implies isOwner(e.owner))
```

### Only a text note or a checklist is written here, linked to a document or a page at most

A voice note is changed only by [recording](./recording.md) and
[its transcript](./voice.md), and a link note by [its own dialog](./linkNote.md).

```quint
pure def alwaysOnlyTextIsWritten(e: Editor): bool =
  (held(e) implies writable(e.kind)) and sound(e.link) and e.link.tie != AudioLink
```

### A save being made ends

```quint
pure def leadsToASaveEnds(e: Editor, later: Editor): bool = e.draft.sync == D::Saving implies later.draft.sync != D::Saving

pure val fair_saved = "weak"
```

### A note can be saved, followed to a change made elsewhere, fail and keep the draft, meet a conflict, be found deleted, and be made in a folder

```quint
pure def sometimesSaved(e: Editor): bool = e.note > 0 and e.draft.sync == D::Kept and e.draft.base > 1 and e.ticket > 0

pure def sometimesFollowedAChange(e: Editor): bool = e.showing and e.draft.sync == D::Kept and e.draft.base == 4

pure def sometimesFailedAndKept(e: Editor): bool = e.failed and D::unsaved(e.draft)

pure def sometimesConflicted(e: Editor): bool = e.draft.sync == D::Conflicted and e.kind == Checklist

pure def sometimesGone(e: Editor): bool = e.gone and e.showing

pure def sometimesStorageFull(e: Editor): bool = e.full and e.showing

pure def sometimesANewNoteInAFolder(e: Editor): bool = e.fresh and e.folder > 0 and e.draft.sync == D::Saving
```

### More over a new note offers Share, Pin and Delete

More is drawn over every note, including a new one, and its menu
offers Share, Pin and Delete before the note's first save. Delete discards
the new note ("Only the owner discards an unsaved draft, or a new note open
in the editor, and never one being saved"). Pin or Unpin is part of the new
note's draft, allowed only while the new note is open and editable and no
save is on its way; it is kept on the phone and saved with its words as any
edit is ("The owner types, adds or ticks an item, and the phone keeps the draft within a second, and at once when the note closes, Notes is left or Alpha goes to the background"), and saved at once, so its first save makes the note
pinned. Share saves the draft first: asking counts as an
edit, the owner's save is sent at once, and once that save lands with
nothing left unsaved, the phone opens the actions menu over the saved note
with its share panel ([the actions menu](./actions.md), "The phone opens
the share the owner asked for on a new note, once its first save lands"),
where the text of the saved revision is reviewed as any other note's is.
Closing or discarding the note, deleting it, a save that does not land, a
restart or another owner taking the phone forgets the share asked for.

```quint
pure def canPinNew(e: Editor, by: Actor): bool =
  canEdit(e, by) and e.fresh and e.draft.sync != D::Saving and not(e.unreadable)

pure def pinNew(e: Editor, now: int, by: Actor): Editor =
  edit(e, now, by)

pure def stepPinningANewNoteLeavesItReadyToSave(before: Editor, via: str, after: Editor): bool =
  via == "pinNew" implies (before.fresh and before.draft.sync != D::Saving and after.fresh and canSave(after, Owner))

pure def canShareNew(e: Editor, by: Actor): bool =
  by == Owner and e.showing and e.fresh and not(e.asked) and not(e.unreadable)

pure def shareNew(e: Editor, now: int, by: Actor): Editor =
  if (D::unsaved(e.draft)) { ...e, asked: true } else { ...edit(e, now, by), asked: true }

pure def canShareShown(e: Editor, by: Actor): bool =
  by == Phone and e.asked and e.showing and not(e.fresh) and e.note > 0 and e.draft.sync == D::Kept and not(e.deleting)

pure def shareShown(e: Editor, by: Actor): Editor = { ...e, asked: false }

pure def alwaysAShareWaitsOnTheNoteShown(e: Editor): bool =
  e.asked implies (e.showing and held(e) and not(e.gone) and not(e.deleting) and not(e.unreadable))

pure def stepAShareIsAskedOnlyBeforeASaveLands(before: Editor, via: str, after: Editor): bool =
  (after.asked and not(before.asked))
    implies ((via == "shareNew" and before.fresh) or (via == "shareWhenSaved" and not(before.fresh) and D::unsaved(before.draft)))

pure def sometimesAShareWaitsOnTheFirstSave(e: Editor): bool = e.asked and e.fresh and e.draft.sync == D::Saving

pure def sometimesASharedNewNoteIsSaved(e: Editor): bool = e.asked and not(e.fresh) and e.note > 0 and e.draft.sync == D::Kept
```

### More over a saved note stays offered while an edit waits to be saved or a save is on its way, and its Share and Delete wait for the save to land, as v119's did

v119 drew More enabled over a saved note while the owner typed and while
the save was on its way; a Delete chosen then waited for the save, and the
follow-up save of edits typed meanwhile, to land before it deleted
(45f6bed30 canonical-notes-ui.ts, remove awaits settle). Here Delete, and
Share when the note has no source, are offered over a saved note whose
draft is edited or being saved, and not over one that met a conflict or
was found deleted meanwhile. Asking either sends the owner's save at once when the edit has
not gone yet. Nothing is shared or deleted before the save lands: once the
editor shows the note saved, with nothing left unsaved, the phone opens the
share over the saved revision ("More over a new note offers Share, Pin and
Delete") or hands the note, at the revision saved, to
Recently deleted as the owner's Delete does ("Only the owner deletes the
open note, only once everything typed is saved and no save is on its way,
and only when Recently deleted can take it"). The phone hands it over once
the list has read the store at the revision saved, so that Recently
deleted checks the very note the owner saw, and once Recently deleted has
no action of its own in flight. Delete needs Recently deleted able to take
it when asked and again then; if it cannot, the note stays open and says it
could not be deleted. Share is not offered again while a Share or a
Delete waits, and a Delete asked while a Share waits takes its place. A
save that does not land, closing or leaving the note, a restart or another
owner forgets what was asked. The saved note following a revision made
elsewhere forgets a Delete asked, but not a Share: the share then opens
over that newer revision.

```quint
pure def settling(e: Editor): bool = e.draft.sync == D::Edited or e.draft.sync == D::Saving

pure def canShareWhenSaved(e: Editor, by: Actor): bool =
  by == Owner and e.showing and not(e.fresh) and e.note > 0 and settling(e) and e.link.tie == NoLink
    and not(e.asked) and not(e.binning) and not(e.gone) and not(e.deleting) and not(e.unreadable)

pure def shareWhenSaved(e: Editor, by: Actor): Editor = { ...e, asked: true }

pure def canDeleteWhenSaved(e: Editor, ready: bool, by: Actor): bool =
  by == Owner and e.showing and not(e.fresh) and e.note > 0 and settling(e)
    and not(e.binning) and not(e.gone) and not(e.deleting) and not(e.unreadable) and ready

pure def deleteWhenSaved(e: Editor, ready: bool, by: Actor): Editor = { ...e, binning: true, asked: false, pinning: Unasked }

pure def canDeleteShown(e: Editor, ready: bool, by: Actor): bool =
  by == Phone and e.binning and e.showing and not(e.fresh) and e.note > 0 and e.draft.sync == D::Kept
    and not(e.gone) and not(e.deleting)

pure def deleteShown(e: Editor, ready: bool, by: Actor): Moved =
  if (ready) deleteNote(e, ready, Owner) else { state: { ...e, binning: false, pinning: Unasked, told: WasRefused }, out: List() }

pure def alwaysADeletionAskedWaitsOnTheSavedNoteShown(e: Editor): bool =
  e.binning implies (e.showing and not(e.fresh) and e.note > 0 and not(e.gone) and not(e.deleting) and not(e.unreadable)
    and not(e.asked) and e.draft.sync != D::Conflicted)

pure def stepADeletionIsAskedOnlyWhileASaveIsToLand(before: Editor, via: str, after: Editor): bool =
  (after.binning and not(before.binning)) implies (via == "deleteWhenSaved" and settling(before))

pure def sometimesADeletionWaitsOnASave(e: Editor): bool = e.binning and e.draft.sync == D::Saving

pure def sometimesAShareWaitsOnASavedNotesSave(e: Editor): bool = e.asked and not(e.fresh) and e.draft.sync == D::Saving
```

### Pin over a saved note stays offered while an edit waits to be saved or a save is on its way, and waits for the save to land, as v119's did

v119's More over a note it held offered Share, Pin and Delete, in that
order, whatever its save was doing, and its Pin wrote the flag over the
note at once (45f6bed30 model.js, pin through notesUpd). Here the menu over
a saved note keeps those three rows in place while it is open, so a save
landing under the owner's finger never turns one row into another. The
list takes a pin only over the revision it read, and never while a draft
waits to be saved ([Notes](./index.md), "Changes need the owner's notes
read, storage working, no other change of the list being written, and
nothing of Notes over the list"); so Pin or Unpin
asked over a saved note whose draft is edited or being saved, and not one
that met a conflict or was found deleted meanwhile, is remembered with the
flag the owner chose, and the owner's save is sent at once when the edit
has not gone yet. Once the editor shows the note saved, with nothing left
unsaved, and the list has read the store at the revision saved, the phone
hands the list that pin as the owner's own Pin would; a note already
pinned as asked needs nothing more. A Delete asked meanwhile takes its
place. A save that does not land, closing or leaving the note, a restart,
another owner, or the saved note following a revision made elsewhere
forgets the pin asked for; the failure is shown as the save's own.

```quint
pure def canPinWhenSaved(e: Editor, pinned: bool, by: Actor): bool =
  by == Owner and e.showing and not(e.fresh) and e.note > 0 and settling(e) and e.pinning == Unasked
    and not(e.binning) and not(e.gone) and not(e.deleting) and not(e.unreadable)

pure def pinWhenSaved(e: Editor, pinned: bool, by: Actor): Editor = { ...e, pinning: if (pinned) ToPin else ToUnpin }

pure def canPinShown(e: Editor, by: Actor): bool =
  by == Phone and e.pinning != Unasked and e.showing and not(e.fresh) and e.note > 0 and e.draft.sync == D::Kept
    and not(e.gone) and not(e.deleting)

pure def pinShown(e: Editor, by: Actor): Editor = { ...e, pinning: Unasked }

pure def alwaysAPinAskedWaitsOnTheSavedNoteShown(e: Editor): bool =
  e.pinning != Unasked implies (e.showing and not(e.fresh) and e.note > 0 and not(e.gone) and not(e.deleting)
    and not(e.unreadable) and not(e.binning) and e.draft.sync != D::Conflicted)

pure def stepAPinIsAskedOnlyWhileASaveIsToLand(before: Editor, via: str, after: Editor): bool =
  (after.pinning != Unasked and before.pinning == Unasked) implies (via == "pinWhenSaved" and settling(before))

pure def sometimesAPinWaitsOnASave(e: Editor): bool = e.pinning == ToPin and e.draft.sync == D::Saving

pure def sometimesAnUnpinWaitsOnASave(e: Editor): bool = e.pinning == ToUnpin and e.draft.sync == D::Edited
```

## Story: Delete the note I am writing

> As the owner, I want to delete the note I have open, without a save of it
> still on its way bringing it back, without losing words I have not saved,
> and to be told where I asked when it could not be deleted.

### Only the owner deletes the open note, only once everything typed is saved and no save is on its way, and only when Recently deleted can take it

Unsaved words are saved or discarded first. Recently deleted says whether it
can take a deletion now ([Recently deleted](./trash.md), "Only the owner
deletes a note, from the editor, and only when nothing else is being done;
deleting moves it to Recently deleted"). Deleting hands the note, at the
revision the owner saw, to Recently deleted under its own number, and the
note stays open, with nothing to type into, until Recently deleted answers.

```quint
pure def canDeleteNote(e: Editor, ready: bool, by: Actor): bool =
  by == Owner and e.showing and e.note > 0 and e.draft.sync == D::Kept and not(e.gone) and not(e.deleting) and ready

pure def deleteNote(e: Editor, ready: bool, by: Actor): Moved =
  { state: { ...e, deleting: true, told: NotTold, ticket: e.ticket + 1, asked: false, binning: false, pinning: Unasked },
    out: List(Deletes({ ticket: e.ticket + 1, owner: e.owner, note: e.note, revision: e.draft.base })) }
```

### A deletion ends as Recently deleted answers: the note closes once it is there, and otherwise stays open and says it was refused, could not be told, or found no room

Only the answer to this deletion counts. Leaving Notes, a restart,
another owner, or the phone saying the note was removed from the store
lets go of the note, and then the answer finds nothing to report to.

```quint
pure def canDeleted(e: Editor, ticket: int, binned: bool, told: Told, by: Actor): bool =
  by == Phone and e.deleting and ticket == e.ticket and (binned iff told == NotTold)

pure def deleted(e: Editor, ticket: int, binned: bool, told: Told, by: Actor): Editor =
  if (binned) letGo(e.owner, e) else { ...e, deleting: false, told: told }
```

### A note is deleted only when nothing of it is unsaved or being saved, at the revision saved, and stays open until Recently deleted answers

```quint
pure def stepDeletesOnlyASavedNote(before: Editor, via: str, after: Editor, out: List[Effect]): bool =
  out.every(e => match e {
    | Deletes(d) => before.draft.sync == D::Kept and d.note == before.note and d.note > 0
        and d.revision == before.draft.base and not(before.gone) and d.owner == before.owner
        and d.ticket == before.ticket + 1 and after.deleting and after.note == d.note and after.showing
    | _ => true
  })

pure def alwaysADeletionKeepsTheNoteOpen(e: Editor): bool =
  e.deleting implies (e.showing and e.note > 0 and e.draft.sync == D::Kept and not(e.gone) and e.told == NotTold)

pure def stepADeletedNoteClosesOnlyOnceBinned(before: Editor, via: str, after: Editor): bool =
  (before.deleting and not(held(after)))
    implies (via == "deleted" or via == "left" or via == "restart" or via == "ownerChanged" or via == "noteRead")
```

### A deletion can be under way, refused, unknown, and find Recently deleted full, with the note still open

```quint
pure def sometimesDeleting(e: Editor): bool = e.deleting

pure def sometimesDeletionRefused(e: Editor): bool = e.told == WasRefused and e.showing

pure def sometimesDeletionUnknown(e: Editor): bool = e.told == WasUnknown and e.showing

pure def sometimesNoRoomToDelete(e: Editor): bool = e.told == WasFull and e.showing
```

## Story: Keep my draft through a restart

> As the owner, I want what I typed to be there after the phone restarts,
> even if it was being saved when it went down, and never silently dropped
> when the phone cannot read it back.

### Only the phone restarts the editor: a restart keeps the draft, and a save cut off is saved again over the same revision

The editor is closed. A save whose answer was lost is unsaved again: saving
it again over the same revision finds the lost save if it landed, and the
owner chooses; a new note's is the same creation, which the store makes
once. The phone says whether it could read the draft back; a draft it could
not read, or whose last changes it could not store, is not opened for
editing, since what it holds may be older or garbled. What was typed in the
last second before the phone went down without warning was never stored
("The owner types, adds or ticks an item, and the phone keeps the draft within a second, and at once when the note closes, Notes is left or Alpha goes to the background"), and the draft comes back as the phone last stored it.

```quint
pure def canRestart(e: Editor, by: Actor): bool = by == Phone

pure def restart(e: Editor, readable: bool, by: Actor): Editor =
  if (D::unsaved(e.draft))
    { ...e, showing: false, full: false, unreadable: e.unreadable or not(readable) or e.full, asked: false, binning: false, pinning: Unasked, keepAt: 0,
      draft: if (e.draft.sync == D::Saving) D::interrupt(e.draft) else e.draft }
  else letGo(e.owner, e)

pure def stepARestartKeepsTheDraft(before: Editor, via: str, after: Editor): bool =
  (via == "restart" and D::unsaved(before.draft)) implies and {
    D::unsaved(after.draft), after.note == before.note, after.fresh == before.fresh, after.made == before.made,
    after.draft.base == before.draft.base, after.draft.edits == before.draft.edits,
  }
```

### A draft that could not be read back is saved out as a file through import and export, and dropped only after that or when the owner confirms losing it

The owner saves it out from [Import and export](./transfer.md), which says
here when the file was written. Until then, dropping it asks first. It
still holds the note's place: nothing new is begun over it.

```quint
pure def canDraftSavedOut(e: Editor, by: Actor): bool = by == Phone and e.unreadable and not(e.rescued)

pure def draftSavedOut(e: Editor, by: Actor): Editor = { ...e, rescued: true }

pure def canAskDrop(e: Editor, by: Actor): bool = by == Owner and e.unreadable and not(e.rescued) and not(e.dropping)

pure def askDrop(e: Editor, by: Actor): Editor = { ...e, dropping: true }

pure def canCancelDrop(e: Editor): bool = e.dropping

pure def cancelDrop(e: Editor): Editor = { ...e, dropping: false }

pure def canDropDraft(e: Editor, by: Actor): bool = by == Owner and e.unreadable and (e.rescued or e.dropping)

pure def dropDraft(e: Editor, by: Actor): Editor = letGo(e.owner, e)

pure def alwaysAnUnreadableDraftIsNotEdited(e: Editor): bool =
  (e.unreadable implies (D::unsaved(e.draft) and not(e.showing) and e.draft.sync != D::Saving))
    and ((e.rescued or e.dropping) implies e.unreadable)

pure def stepAnUnreadableDraftIsDroppedOnlyWhenSavedOutOrConfirmed(before: Editor, via: str, after: Editor): bool =
  (before.unreadable and not(after.unreadable))
    implies ((via == "dropDraft" and (before.rescued or before.dropping)) or via == "ownerChanged")
```

### A draft can wait to be recovered, a new note's too, be unreadable, saved out, and asked about before it is dropped

```quint
pure def sometimesWaitingAfterRestart(e: Editor): bool = waiting(e) and not(e.showing) and e.draft.base > 0 and not(e.unreadable)

pure def sometimesANewNoteWaits(e: Editor): bool = waiting(e) and e.fresh and not(e.showing)

pure def sometimesUnreadable(e: Editor): bool = e.unreadable and not(e.rescued)

pure def sometimesSavedOut(e: Editor): bool = e.unreadable and e.rescued

pure def sometimesAskedToDrop(e: Editor): bool = e.dropping
```

## Story: Another owner never sees my draft

> As the owner, I want my unsaved draft kept for me, and never shown to or
> saved by whoever uses the phone after me.

### When another owner takes the phone, the editor lets go of everything, and the phone keeps the draft it stored for its owner

A save on its way is no longer answered here.

```quint
pure def canOwnerChanged(e: Editor, owner: int, by: Actor): bool = by == Phone and owner != e.owner and owner >= 0

pure def ownerChanged(e: Editor, owner: int, by: Actor): Editor = letGo(owner, e)
```

### The phone offers an owner the draft it kept for them

A new note's draft comes back with its creation number and folder; one the
phone could not read comes back unreadable.

```quint
pure def canDraftFound(e: Editor, note: int, made: int, kind: Kind, base: int, edits: int, folder: int, link: Source, readable: bool, by: Actor): bool =
  by == Phone and not(held(e)) and not(e.showing) and isOwner(e.owner) and writable(kind) and edits > 0
    and note >= 0 and made >= 0 and ((note == 0) iff (base == 0)) and ((note == 0) iff (made > 0))
    and base >= 0 and folder >= 0 and (folder > 0 implies note == 0) and sound(link) and link.tie != AudioLink

pure def draftFound(e: Editor, note: int, made: int, kind: Kind, base: int, edits: int, folder: int, link: Source, readable: bool, by: Actor): Editor =
  { ...letGo(e.owner, e), note: note, fresh: note == 0, made: made, issued: if (made > e.issued) made else e.issued, folder: folder, kind: kind, link: link,
    unreadable: not(readable), draft: { sync: D::Edited, edits: edits, carried: 0, base: base } }
```

### No answer to a save or a deletion is taken after a restart or once another owner has the phone

```quint
pure def stepNoLateAnswer(before: Editor, via: str, after: Editor): bool =
  (via == "restart" or via == "ownerChanged")
    implies (after.draft.sync != D::Saving and not(after.deleting) and after.ticket == before.ticket)
```

### A draft kept for its owner can come back

```quint
pure def sometimesADraftCameBack(e: Editor): bool = waiting(e) and e.owner == 2 and e.draft.carried == 0 and e.draft.edits == 2
```

## Story: Leave the editor

> As the owner, I want Back and leaving Notes to close the note and keep
> what I typed.

The standalone editor's Back arrow points toward the start of the row,
on the right in a right-to-left layout.

### Back closes the note; leaving Notes closes it too, lets go of a note on its way to Recently deleted, and an unsaved draft waits

```quint
pure def canBack(e: Editor): bool = e.showing and not(e.deleting)

pure def back(e: Editor): Editor = close(e)

pure def left(e: Editor): Editor = if (e.deleting) letGo(e.owner, e) else close(e)

pure def stepLeavingKeepsTheDraft(before: Editor, via: str, after: Editor): bool =
  (via == "back" or via == "left") implies and {
    D::unsaved(before.draft) implies after.draft == before.draft,
    not(after.showing),
  }
```
