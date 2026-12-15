# Reminder editor

The page for creating a new reminder or editing an existing one, built on the
kit's [draft](../../kit/draft.md). It validates the title, notes, list choice,
date, optional time and optional repeat, opens each choice (repeat, alert, list
and priority) as a page of its own, enables Save only when the draft is both
valid and dirty, and recovers an unsaved draft after a restart.

## Story: Create and edit a reminder safely

> As the owner, I want the reminder editor to be a page of its own with Back
> in its header, to validate my title, date, time and repeat rule before
> saving, to open each choice as a page with Back, keep my unsaved edits across
> a restart, and handle conflicts without overwriting newer changes.

The standalone reminder editor keeps my changes through rotation and a
visit to Home. An explicit alert choice, including no alert, survives with
the draft. Returning under another account must never restore that draft.

### The editor holds whether it is open, which reminder it edits, which of its pages shows, its draft state, validity flags, list, date, time and repeat

Item id 0 is a new reminder; any positive id is an existing reminder. A
reminder and a list are each named by an id of their own, never taken for
the other. The editor shows its form, or one of the pages of choices it
opens from the form: repeat, alert, list or priority.

```quint
import draft as D from "../../kit/draft"

type ItemId = int

type ListId = int

type EditorPage = FormPage | RepeatPage | AlertPage | ListPage | PriorityPage

type Editor = {
  open: bool,
  itemId: ItemId,
  page: EditorPage,
  draft: D::Draft,
  titleValid: bool,
  notesValid: bool,
  listId: ListId,
  hasDueDate: bool,
  dueDay: int,
  hasDueTime: bool,
  dueMinute: int,
  hasRepeat: bool,
  savedCount: int,
}

pure val defaultListId: ListId = 1

pure val initial: Editor = {
  open: false,
  itemId: 0,
  page: FormPage,
  draft: D::blank,
  titleValid: false,
  notesValid: true,
  listId: defaultListId,
  hasDueDate: false,
  dueDay: 0,
  hasDueTime: false,
  dueMinute: 0,
  hasRepeat: false,
  savedCount: 0,
}

pure def valid(e: Editor): bool =
  e.titleValid and e.notesValid and e.listId >= 1
    and (e.hasDueTime implies e.hasDueDate)
    and (e.hasRepeat implies e.hasDueDate)
    and (e.hasDueTime implies (e.dueMinute >= 0 and e.dueMinute < 1440))

pure def dirty(e: Editor): bool = D::unsaved(e.draft)

pure val itemIdValues = Set(1, 2)
pure val listIdValues = Set(1, 2)
pure val dueDayValues = Set(0, 1, 2)
pure val dueMinuteValues = Set(0, 540, 900, 1439)
pure val baseValues = Set(1, 2)
pure val heldValues = Set(2, 3)
```

### Opening the editor for a new or existing reminder shows its form and resets its draft onto that item's base revision

The agent opens the same blank form when the owner asks it for a new
reminder and names nothing to save: its New Reminder view
(`spec/agent/index.md`, "The launch names Home and every Alpha app but Notes
and Browser as a view the agent may show, by the id the phone opens it by")
brings Reminders to the front and opens a new reminder in the default list,
where the owner's own New reminder would open one. It never takes the place
of an editor the owner has open on a saved reminder, and the agent is told
whether the blank form shows. When Reminders opens in its own app from the
Ask Alpha overlay, that app confirms the handoff only when the form opens.

In a loaded custom list, Smart view, or search, Ask Alpha can press **Open reminder
in position N** on a fully visible saved reminder. Positions count the rows
in their displayed order across groups, including rows outside the viewport.
The press checks that the row still holds that position after any sort, filter,
refresh, or due-time change and confirms when its saved revision draws in
the editor. Ask Alpha sees the position and the editor's field labels. Private
group names and saved titles, notes, dates, times, and list names stay on the
phone. **Back** returns to the same list or search without saving or completing the
reminder. The press leaves a Quick Add draft or selected date in place when
the owner has started one.

```quint
pure def canOpenNew(e: Editor, listId: ListId): bool = not(e.open) and listId >= 1

pure def openNew(e: Editor, listId: ListId): Editor = {
  ...initial,
  open: true,
  itemId: 0,
  page: FormPage,
  listId: listId,
  savedCount: e.savedCount,
}

pure def canOpenExisting(
  e: Editor, itemId: ItemId, base: int, listId: ListId,
  hasDueDate: bool, dueDay: int, hasDueTime: bool, dueMinute: int, hasRepeat: bool
): bool =
  not(e.open) and itemId > 0 and base >= 1 and listId >= 1
    and (hasDueTime implies hasDueDate)
    and (hasRepeat implies hasDueDate)
    and (hasDueTime implies (dueMinute >= 0 and dueMinute < 1440))

pure def openExisting(
  e: Editor, itemId: ItemId, base: int, listId: ListId,
  hasDueDate: bool, dueDay: int, hasDueTime: bool, dueMinute: int, hasRepeat: bool
): Editor = {
  open: true,
  itemId: itemId,
  page: FormPage,
  draft: { ...D::blank, base: base },
  titleValid: true,
  notesValid: true,
  listId: listId,
  hasDueDate: hasDueDate,
  dueDay: if (hasDueDate) dueDay else 0,
  hasDueTime: hasDueTime,
  dueMinute: if (hasDueTime) dueMinute else 0,
  hasRepeat: hasRepeat,
  savedCount: e.savedCount,
}
```

### Each choice opens from the form as a page of its own, Back returns to the form, and the repeat and alert pages need a date

In standalone Reminders, Ask Alpha can press New reminder, fill its labeled
fields, choose the fixed Repeat, Alert and Priority options, and go Back.
The selected option is confirmed by the form when it returns. In the
launcher and standalone List picker, Ask Alpha offers **Back** and
**Select list in position N** for fully visible choices among the first
32 rows, counting from the start of the picker. The owner reviews a
selection. The picker keeps names, identifiers and the current selection
private. Changing the owner, lists, draft or visit retires that offer.
Selecting the current list also returns to the form. Ask Alpha confirms
only when the same draft shows the chosen list. The owner uses Save
directly in the editor.

In the signed native app the same choices are available on fully visible
rows in a new or edited reminder. Choosing even the current option returns
to the form. Ask Alpha confirms only after that form shows the same draft
with the chosen setting. The offer includes neither the current selection
nor list names. The owner saves the reminder. Choosing a setting alone
never changes stored reminders or schedules an alert.

```quint
pure def canOpenPage(e: Editor, page: EditorPage): bool =
  e.open and e.page == FormPage and page != FormPage
    and ((page == RepeatPage or page == AlertPage) implies e.hasDueDate)

pure def openPage(e: Editor, page: EditorPage): Editor = { ...e, page: page }

pure def canClosePage(e: Editor): bool = e.open and e.page != FormPage

pure def closePage(e: Editor): Editor = { ...e, page: FormPage }
```

### Editing any field marks the draft edited and keeps the time and repeat dependent on a date

Turning off the date clears any time and repeat at once and returns to the
form. Turning on a time while there is no date turns the date on too, for the
day the phone passes in: today. Ask Alpha presses Time by name even when
the row shows the default time and can fill Due time once it appears.

```quint
pure def canEditTitle(e: Editor): bool = e.open

pure def editTitle(e: Editor, ok: bool): Editor =
  { ...e, titleValid: ok, draft: D::edit(e.draft) }

pure def canEditNotes(e: Editor): bool = e.open

pure def editNotes(e: Editor, ok: bool): Editor =
  { ...e, notesValid: ok, draft: D::edit(e.draft) }

pure def canEditDetails(e: Editor): bool = e.open

pure def editDetails(e: Editor): Editor =
  { ...e, draft: D::edit(e.draft) }

pure def canSetList(e: Editor, listId: ListId): bool = e.open and listId >= 1 and listId != e.listId

pure def setList(e: Editor, listId: ListId): Editor =
  { ...e, listId: listId, draft: D::edit(e.draft) }

pure def canToggleDueDate(e: Editor, on: bool): bool = e.open and on != e.hasDueDate

pure def toggleDueDate(e: Editor, on: bool, dueDay: int): Editor =
  if (on) { ...e, hasDueDate: true, dueDay: dueDay, draft: D::edit(e.draft) }
  else { ...e, hasDueDate: false, dueDay: 0, hasDueTime: false, dueMinute: 0, hasRepeat: false, page: FormPage, draft: D::edit(e.draft) }

pure def canSetDueDay(e: Editor, dueDay: int): bool = e.open and e.hasDueDate and dueDay != e.dueDay

pure def setDueDay(e: Editor, dueDay: int): Editor =
  { ...e, dueDay: dueDay, draft: D::edit(e.draft) }

pure def canToggleDueTime(e: Editor, on: bool): bool = e.open and on != e.hasDueTime

pure def toggleDueTime(e: Editor, on: bool, dueMinute: int, dueDay: int): Editor =
  val clamped = if (dueMinute >= 0 and dueMinute < 1440) dueMinute else 540
  if (on and e.hasDueDate) { ...e, hasDueTime: true, dueMinute: clamped, draft: D::edit(e.draft) }
  else if (on) { ...e, hasDueDate: true, dueDay: dueDay, hasDueTime: true, dueMinute: clamped, draft: D::edit(e.draft) }
  else { ...e, hasDueTime: false, dueMinute: 0, draft: D::edit(e.draft) }

pure def canSetDueMinute(e: Editor, dueMinute: int): bool =
  e.open and e.hasDueTime and dueMinute >= 0 and dueMinute < 1440 and dueMinute != e.dueMinute

pure def setDueMinute(e: Editor, dueMinute: int): Editor =
  { ...e, dueMinute: dueMinute, draft: D::edit(e.draft) }

pure def canToggleRepeat(e: Editor, on: bool): bool = e.open and e.hasDueDate and on != e.hasRepeat

pure def toggleRepeat(e: Editor, on: bool): Editor =
  { ...e, hasRepeat: on, draft: D::edit(e.draft) }
```

### Save is enabled only while open, valid and dirty, and resolves as landed or conflicted

On the form, Ask Alpha names Repeat, Alert, List and Priority separately
from their current choices. Saving through Ask Alpha asks the owner to
review the current draft. Editing the draft requires a fresh review before
saving.

```quint
pure val weight_save = 4
pure val weight_landed = 4
pure val weight_conflicted = 2

pure def canSave(e: Editor): bool = e.open and valid(e) and dirty(e) and D::canSave(e.draft)

pure def save(e: Editor): Editor = { ...e, draft: D::save(e.draft) }

pure def canLanded(e: Editor): bool = e.open and D::canLand(e.draft)

pure def landed(e: Editor): Editor =
  val after = D::land(e.draft)
  val stays = D::unsaved(after)
  { ...e, draft: after, open: stays, page: if (stays) e.page else FormPage, savedCount: e.savedCount + 1 }

pure def canConflicted(e: Editor, held: int): bool = e.open and D::canLand(e.draft) and held > e.draft.base

pure def conflicted(e: Editor, held: int): Editor =
  { ...e, draft: D::collide(e.draft, held) }

pure def canKeepMine(e: Editor): bool = e.open and D::canChoose(e.draft)

pure def keepMine(e: Editor): Editor = { ...e, draft: D::keepMine(e.draft) }

pure def canTakeSaved(e: Editor): bool = e.open and D::canChoose(e.draft)

pure def takeSaved(e: Editor): Editor = { ...e, draft: D::takeSaved(e.draft) }
```

### Closing discards the open editor from any of its pages, and reopening after a restart keeps an open unsaved draft editable

The agent's plain Reminders view shows the lists: it closes an editor open
on a draft holding no unsaved edits, such as a blank form the agent opened
earlier or one where the owner settled a conflict by taking the saved
version, and leaves one whose edits are unsaved, saving or in conflict open
for the owner, telling the agent that the lists do not show.

```quint
pure def canClose(e: Editor): bool = e.open and e.draft.sync != D::Saving

pure def close(e: Editor): Editor = { ...initial, savedCount: e.savedCount }

pure def givesWayToLists(e: Editor): bool = not(e.open) or (canClose(e) and not(dirty(e)))

pure def reopen(e: Editor): Editor =
  if (e.open) { ...e, draft: D::interrupt(e.draft) }
  else e
```

### The time and repeat always require a date, due minutes stay in range, the list id is valid, and the repeat and alert pages show only with a date

```quint
pure def alwaysDueTimeRequiresDueDate(e: Editor): bool = e.hasDueTime implies e.hasDueDate

pure def alwaysRepeatRequiresDueDate(e: Editor): bool = e.hasRepeat implies e.hasDueDate

pure def alwaysDueMinuteInRange(e: Editor): bool = e.hasDueTime implies (e.dueMinute >= 0 and e.dueMinute < 1440)

pure def alwaysDatePagesNeedDueDate(e: Editor): bool =
  (e.page == RepeatPage or e.page == AlertPage) implies (e.open and e.hasDueDate)

pure def alwaysClosedEditorShowsForm(e: Editor): bool = not(e.open) implies e.page == FormPage

pure def alwaysValidList(e: Editor): bool = e.listId >= 1

pure def alwaysClosedEditorIsClean(e: Editor): bool = not(e.open) implies not(dirty(e))
```

### Save runs only when the draft is open, valid and dirty

```quint
pure def stepSaveOnlyWhenValid(before: Editor, via: str, after: Editor): bool =
  via == "save" implies (before.open and valid(before) and dirty(before) and after.draft.sync == D::Saving)
```

### A save in flight ends as landed or conflicted

```quint
pure def leadsToSavingEnds(e: Editor, later: Editor): bool =
  e.draft.sync == D::Saving implies later.draft.sync != D::Saving

pure val fair_landed = "weak"
pure val fair_conflicted = "weak"
```

### An editor can save, hit a conflict, set a time with no date first, open the repeat page and recover an unsaved draft after a restart

```quint
pure def sometimesSaved(e: Editor): bool = e.savedCount > 0 and not(e.open)

pure def sometimesConflicted(e: Editor): bool = e.open and e.draft.sync == D::Conflicted

pure def sometimesRepeatPageOpen(e: Editor): bool = e.open and e.page == RepeatPage and e.hasDueTime

pure def sometimesDraftRecoveredAfterRestart(e: Editor): bool = e.open and e.draft.sync == D::Edited and e.draft.carried > 0
```
