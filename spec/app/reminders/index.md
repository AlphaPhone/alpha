# Reminders

The owner's reminders: built-in smart lists (Today, Scheduled, All, Overdue,
Completed), custom lists with safe deletion (reassign to the default
Reminders list or cascade), reminder items (date, optional time, repeat,
priority, completion, snooze), search, filter, sort, a
five-second Undo window for both completion and deletion, and bidirectional
synchronization with the resident agent.

- [Editor](./editor.md): creating and editing a reminder on a page of its own, with draft recovery
- [Alerts](./alerts.md): resident due-time alerting, snooze and banner actions
- [Recurrence](./recurrence.md): pure calendar advancement for daily, weekday, weekend, weekly, two-weekly, monthly, three-monthly, six-monthly and yearly repeats

## Story: Organize reminders across smart views and custom lists

> As the owner, I want to see my active reminders and add new ones right away
> without zero-count summary cards or empty list chrome, filter by non-empty
> smart views (Overdue, Today, Scheduled, All, Completed) when items exist, and
> optionally organize with custom lists with safe deletion.

The overview opens content-first: it shows an inline quick-add bar and the
owner's active reminders immediately, or a calm empty state when there are
none. Smart-view filters appear as a compact strip of non-zero pills only when
reminders exist — empty views with a count of zero are omitted rather than
rendered as zero-count cards. The search field appears when reminders exist or
a search is active. Custom lists are optional: when only the implicit default
Reminders list exists, no list section is shown (only a quiet **New list**
control); once the owner creates custom lists, a compact **Lists** section
appears below the reminders.

### Reminders holds the owner, sync read, write attempt, lists, items, active view, sort, filter, search, selection and a five-second Undo hold

List 1 is always the default non-deletable Reminders list. What a smart list
holds depends on the phone's clock, which the screen passes in: the civil
day, the minute of that day and the instant.

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import undo as U from "../../kit/undo"
import recurrence.* from "./recurrence"

type SmartView = TodayView | ScheduledView | AllView | OverdueView | CompletedView
type ActiveView = Overview | Smart({ view: SmartView }) | CustomList({ listId: int })
type SortKey = SortDue | SortPriority | SortTitle | SortCreated
type Priority = NoPriority | LowPriority | MediumPriority | HighPriority
type DeleteMode = ReassignToDefault | CascadeItems
type UndoKind = NoUndo | UndoComplete | UndoDelete

type ListEntry = { id: int, isDefault: bool, revision: int }
type ItemEntry = {
  id: int,
  listId: int,
  hasDue: bool,
  dueDay: int,
  hasDueTime: bool,
  dueMinute: int,
  repeat: Repeat,
  priority: Priority,
  completed: bool,
  snoozedUntil: int,
  revision: int,
}
type UndoSnapshot = {
  kind: UndoKind,
  itemId: int,
  prevCompleted: bool,
  prevDueDay: int,
  prevSnoozedUntil: int,
  attemptId: int,
}
type Filter = { showCompleted: bool, priority: Priority }
type Clock = { day: int, minute: int, at: int }
type ItemSpec = {
  listId: int,
  hasDue: bool,
  dueDay: int,
  hasDueTime: bool,
  dueMinute: int,
  repeat: Repeat,
  priority: Priority,
}

type Effect =
  | SyncFetch({ ticket: int })
  | WriteItem({ attemptId: int, itemId: int })
  | CommitDelete({ attemptId: int, itemId: int })
  | WriteList({ attemptId: int, listId: int })
  | WakeUndo({ at: int })

type Reminders = {
  owner: int,
  sync: R::Read,
  write: A::Attempt,
  lists: List[ListEntry],
  nextListId: int,
  items: List[ItemEntry],
  nextItemId: int,
  hiddenId: int,
  view: ActiveView,
  sort: SortKey,
  filter: Filter,
  searchOpen: bool,
  selectedId: int,
  undo: U::Undo,
  undoData: UndoSnapshot,
  front: bool,
  again: bool,
}
type Moved = { state: Reminders, out: List[Effect] }

pure val defaultListId = 1
pure val holdFor = 5000

pure val defaultList: ListEntry = { id: defaultListId, isDefault: true, revision: 1 }
pure val blankList: ListEntry = { id: 0, isDefault: false, revision: 0 }
pure val blankItem: ItemEntry = {
  id: 0, listId: defaultListId, hasDue: false, dueDay: 0, hasDueTime: false, dueMinute: 0,
  repeat: NoRepeat, priority: NoPriority, completed: false, snoozedUntil: 0, revision: 0,
}
pure val noUndoData: UndoSnapshot = {
  kind: NoUndo, itemId: 0, prevCompleted: false, prevDueDay: 0, prevSnoozedUntil: 0, attemptId: 0,
}
pure val defaultFilter: Filter = { showCompleted: false, priority: NoPriority }

pure val initial: Reminders = {
  owner: 1,
  sync: R::unread,
  write: A::plan(0),
  lists: List(defaultList),
  nextListId: 2,
  items: List(),
  nextItemId: 1,
  hiddenId: 0,
  view: Overview,
  sort: SortDue,
  filter: defaultFilter,
  searchOpen: false,
  selectedId: 0,
  undo: U::free,
  undoData: noUndoData,
  front: false,
  again: false,
}

pure def hasList(lists: List[ListEntry], id: int): bool = lists.some(l => l.id == id)
pure def listOf(lists: List[ListEntry], id: int): ListEntry = lists.select(l => l.id == id).nthOr(0, blankList)
pure def hasItem(items: List[ItemEntry], id: int): bool = items.some(it => it.id == id)
pure def itemOf(items: List[ItemEntry], id: int): ItemEntry = items.select(it => it.id == id).nthOr(0, blankItem)
pure def putItem(items: List[ItemEntry], entry: ItemEntry): List[ItemEntry] =
  items.listMap(it => if (it.id == entry.id) entry else it)

pure def visibleItems(s: Reminders): List[ItemEntry] = s.items.select(it => it.id != s.hiddenId)
pure def writing(s: Reminders): bool = s.write.outcome == A::Sent
pure def undoHeld(s: Reminders): bool = s.undo.holding == U::Held

pure def isOverdue(it: ItemEntry, clock: Clock): bool =
  not(it.completed) and it.hasDue and not(it.snoozedUntil > clock.at)
    and (it.dueDay < clock.day or (it.dueDay == clock.day and it.hasDueTime and it.dueMinute <= clock.minute))
pure def isToday(it: ItemEntry, clock: Clock): bool = not(it.completed) and it.hasDue and it.dueDay <= clock.day
pure def isScheduled(it: ItemEntry): bool = not(it.completed) and it.hasDue
pure def isActive(it: ItemEntry): bool = not(it.completed)

pure def inSmartView(it: ItemEntry, v: SmartView, clock: Clock): bool =
  match v {
    | OverdueView => isOverdue(it, clock)
    | TodayView => isToday(it, clock)
    | ScheduledView => isScheduled(it)
    | AllView => isActive(it)
    | CompletedView => it.completed
  }

pure def smartCount(items: List[ItemEntry], v: SmartView, clock: Clock): int =
  items.select(it => inSmartView(it, v, clock)).length()

pure val listIdValues = Set(1, 2, 3)
pure val targetListIdValues = Set(1, 2, 3)
pure val itemIdValues = Set(1, 2, 3)
pure val nextDueDayValues = Set(11, 12)
pure val atValues = Set(0, 1000, 5000)
pure val nowValues = Set(1000, 5000, 6000, 10000, 11000)
pure val ticketValues = Set(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
pure val attemptIdValues = Set(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)
pure val ownerValues = Set(1, 2)
pure val specValues: Set[ItemSpec] = Set(
  { listId: 1, hasDue: false, dueDay: 0, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: NoPriority },
  { listId: 1, hasDue: true, dueDay: 9, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: HighPriority },
  { listId: 1, hasDue: true, dueDay: 10, hasDueTime: true, dueMinute: 540, repeat: Daily, priority: MediumPriority },
  { listId: 2, hasDue: true, dueDay: 10, hasDueTime: false, dueMinute: 0, repeat: Weekdays, priority: LowPriority },
  { listId: 2, hasDue: true, dueDay: 11, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: HighPriority },
)
pure val criteriaValues = Set(defaultFilter, { showCompleted: true, priority: NoPriority }, { showCompleted: false, priority: HighPriority })
pure val syncedListsValues: Set[List[ListEntry]] = Set(
  List(defaultList),
  List(defaultList, { id: 2, isDefault: false, revision: 1 }),
)
pure val nextListIdValues = Set(2, 3)
pure val syncedItemsValues: Set[List[ItemEntry]] = Set(
  List(),
  List({ id: 1, listId: 1, hasDue: true, dueDay: 10, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: HighPriority, completed: false, snoozedUntil: 0, revision: 1 }),
  List({ id: 1, listId: 2, hasDue: false, dueDay: 0, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: NoPriority, completed: true, snoozedUntil: 0, revision: 2 }),
)
pure val nextItemIdValues = Set(1, 2)
```

### Switching smart views, custom lists, sort, filter, search and item selection keeps every reference valid

In standalone Reminders, Ask Alpha can open Today, Scheduled, All, Overdue
or Completed from the overview and press Back to return. It confirms the
requested view on the same mounted Reminders screen. The offer shares the
fixed names of smart lists and omits their counts, custom list names and
task details.

On the loaded standalone overview with an empty search, Ask Alpha can
press **Open list in position N** for a fully visible row in My Lists.
Positions count from the first row, including the default list. The press
checks the same overview, search revision, list and position and confirms
that the chosen list opened on that screen. Leaving the overview, changing
the search or replacing the lists retires the offer. Names, identifiers,
counts and the Manage buttons stay on the phone.

In a custom list or All, Ask Alpha can open Sort and filter
and pick a different sort by due date, priority, title or creation time, or
press Show completed or Hide completed. It can also choose a different
priority filter or return to All priorities. Each press confirms the changed
sort or filter on the same list after the menu closes and preserves the other
settings. The description names Sort and filter and marks the visible
current sort and priority as selected. Their rows describe what is already
in effect and carry no press handle. These local view preferences keep the
reminder records intact. Clear completed stays in the app.

In the standalone overview, Ask Alpha can fill Search reminders and press
the visible Clear button. It confirms the search after the current query's
results draw on the same loaded overview. Clear restores its smart lists.
At the 200-reminder limit, New reminder stays disabled. The standalone app
still offers search, Clear and fully visible results to Ask Alpha.
The query and matching reminders stay on the phone, with the reminder
records and schedules intact.

In the launcher and standalone app, a loaded search shows **Open reminder
in position N** for its fully visible results in sorted order. The press
checks the same query revision and the same saved reminder at that position,
even when another query would yield the same results. The query, result
contents, and their list names stay on the phone. **Back** from the saved
reminder confirms that the same search field and results are displayed again.

```quint
pure def canSelectSmartView(s: Reminders, view: SmartView): bool =
  s.view != Smart({ view: view })

pure def selectSmartView(s: Reminders, view: SmartView): Reminders =
  { ...s, view: Smart({ view: view }), selectedId: 0 }

pure def canSelectCustomList(s: Reminders, listId: int): bool =
  hasList(s.lists, listId) and s.view != CustomList({ listId: listId })

pure def selectCustomList(s: Reminders, listId: int): Reminders =
  { ...s, view: CustomList({ listId: listId }), selectedId: 0 }

pure def canShowLists(s: Reminders): bool = s.view != Overview

pure def showLists(s: Reminders): Reminders = { ...s, view: Overview, selectedId: 0 }

pure def canSetSort(s: Reminders, sort: SortKey): bool = sort != s.sort

pure def setSort(s: Reminders, sort: SortKey): Reminders = { ...s, sort: sort }

pure def canSetFilter(s: Reminders, criteria: Filter): bool = criteria != s.filter

pure def setFilter(s: Reminders, criteria: Filter): Reminders = { ...s, filter: criteria }

pure def canSetSearchOpen(s: Reminders, open: bool): bool = open != s.searchOpen

pure def setSearchOpen(s: Reminders, open: bool): Reminders = { ...s, searchOpen: open }

pure def canOpenItem(s: Reminders, itemId: int): bool =
  hasItem(s.items, itemId) and itemId != s.hiddenId and s.selectedId != itemId

pure def openItem(s: Reminders, itemId: int): Reminders = { ...s, selectedId: itemId }

pure def canCloseItem(s: Reminders): bool = s.selectedId != 0

pure def closeItem(s: Reminders): Reminders = { ...s, selectedId: 0 }

pure def canFrontChanged(s: Reminders, front: bool): bool = front != s.front

pure def frontChanged(s: Reminders, front: bool): Reminders =
  if (front) { ...s, front: true } else { ...s, front: false, view: Overview, searchOpen: false, selectedId: 0 }
```

### Back from an open list returns to the overview before leaving Reminders, and leaving the app resets the overview

```quint
pure def stepBackShowsLists(before: Reminders, via: str, after: Reminders): bool =
  via == "showLists" implies (before.view != Overview and after.view == Overview and after.selectedId == 0)

pure def stepLeavesOverview(before: Reminders, via: str, after: Reminders): bool =
  (via == "frontChanged" and not(after.front)) implies (after.view == Overview and not(after.searchOpen) and after.selectedId == 0)
```

### Creating, renaming and deleting custom lists protects the default Reminders list and keeps every item in a valid list

Deleting a custom list either reassigns its items to the default Reminders list
or cascades and deletes its items; it is refused while an Undo window is held so
a held item is never orphaned.

In the native Android app, Ask Alpha can press **New list** on the
overview and fill **List name** only in the new list form. It can name
the visible **New list** heading without reading the draft or other lists.
**Close list editor** always asks the owner to review the dismissal. Any
change to the name, color or icon invalidates that approval, as does
reopening the editor. Closing returns to the overview without a write.
Only the owner saves, edits an existing list or uses a list menu.
Screen readers identify the selected list color and icon by name in
separate groups.
With large type, list dialogs keep their action labels readable and
allow scrolling to both choices when deleting a list with reminders.

In the standalone Reminders app, Ask Alpha can press the current list
editor's close button while no save is underway. This dismisses the
unsubmitted draft and returns to the same lists or list view without
writing. A close request from an earlier editor cannot close its replacement.

In that editor, Ask Alpha can offer **Create list** or **Save list**. The
owner's review names exactly the new name, color and icon, along with the
original list during an edit. The approval applies only to the same mounted
draft while the Reminders view is current. An edit also requires the original
list's unchanged stored fields. A fresh read with the same fields still
represents the same list. Ask Alpha waits for the exact write to be confirmed
before closing the editor and confirming the change on the returned list view.

```quint
pure def canCreateList(s: Reminders): bool = not(writing(s)) and s.lists.length() < 32

pure def createList(s: Reminders): Moved =
  val id = s.nextListId
  val attemptId = s.write.id + 1
  val created: ListEntry = { id: id, isDefault: false, revision: 1 }
  { state: { ...s, lists: s.lists.append(created), nextListId: id + 1, write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteList({ attemptId: attemptId, listId: id })) }

pure def canRenameList(s: Reminders, listId: int): bool =
  not(writing(s)) and hasList(s.lists, listId)

pure def renameList(s: Reminders, listId: int): Moved =
  val attemptId = s.write.id + 1
  val updated = s.lists.listMap(l => if (l.id == listId) { ...l, revision: l.revision + 1 } else l)
  { state: { ...s, lists: updated, write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteList({ attemptId: attemptId, listId: listId })) }

pure def canDeleteList(s: Reminders, listId: int): bool =
  not(writing(s)) and not(undoHeld(s)) and listId != defaultListId
    and hasList(s.lists, listId) and not(listOf(s.lists, listId).isDefault)

pure def deleteList(s: Reminders, listId: int, mode: DeleteMode): Moved =
  val attemptId = s.write.id + 1
  val keptLists = s.lists.select(l => l.id != listId)
  val nextItems = match mode {
    | ReassignToDefault => s.items.listMap(it => if (it.listId == listId) { ...it, listId: defaultListId, revision: it.revision + 1 } else it)
    | CascadeItems => s.items.select(it => it.listId != listId)
  }
  val curView = s.view
  val nextView = match curView {
    | CustomList(c) => if (c.listId == listId) Overview else curView
    | _ => curView
  }
  val nextSelected = if (s.selectedId != 0 and hasItem(nextItems, s.selectedId)) s.selectedId else 0
  { state: { ...s, lists: keptLists, items: nextItems, view: nextView, selectedId: nextSelected,
             write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteList({ attemptId: attemptId, listId: listId })) }
```

## Story: Create, update, move, complete and delete reminders with Undo

> As the owner, I want to create and edit reminders with dates, times,
> repeats and priorities, have a dated reminder with no time come due in the
> morning, complete recurring reminders onto their next due date, and undo a
> completion or deletion within five seconds.

Signed native Reminders offers its visible smart views, search, list sort
and priority filters. The owner reviews the proposed text before Ask Alpha
fills **New reminder...** on a list or **Title** or **Notes** on an open
draft, including an empty field. The same list or draft must show the exact
new text. **Search reminders** needs no draft review.

The native quick reminder card reports the visible **Today** and
**Tomorrow** controls as on or off. Only one override can be on. After
review, pressing the active day restores the list default. Pressing the
other day selects it instead. Ask Alpha confirms the change on the same
card, list and local day with the title intact. Only the owner can add
or schedule the reminder.

In a new or edited reminder, the owner reviews a request to switch
**Date** or **Time** on or off. Ask Alpha can press a visible preset that
changes the draft. These presses apply only to the same visit and day.
Turning Date off also clears the draft's time, repeat and alert.
Ask Alpha can choose a fully visible Priority, Repeat or Alert option
and checks the setting when the same draft returns, even on the first edit.
In List, Ask Alpha can choose a fully visible list by position after review,
even without a date. The position counts from the start of this list picker.
Only the position is shared. Changing the lists or leaving the picker retires
the offer. Android date and time pickers stay with the owner. **Back** from
one of those pages returns to the same draft. **Back** from the form or
a list waits for the owner's review because it can discard edits. The
owner uses Reminders to add, save, complete or delete an item.

In standalone Reminders, screen readers announce each Date or Time row
and its pill as one labelled switch with its current value. They announce
which presets are selected and the checked state of each reminder and
subtask. Pressing a checkbox toggles only its own item without opening
the editor. In Priority, Repeat, Alert and List, each choice keeps its name
when selected and reports its selection independently of the check mark.
A long list name leaves its field label visible. Back and forward arrows
follow the reading direction, and Save and Delete fit the owner's text size.

### Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time

On an ordinary open list in the standalone Reminders renderer, Ask Alpha
can fill Quick add reminder and use its Today and Tomorrow controls.
A fill confirms the same mounted list and local draft. Its entered title stays private. The
owner creates the reminder with Add or Enter.

```quint
pure def validTiming(hasDue: bool, hasDueTime: bool, dueMinute: int, repeat: Repeat): bool =
  (hasDueTime implies (hasDue and dueMinute >= 0 and dueMinute < 1440))
    and (repeat != NoRepeat implies hasDue)

pure def canCreateItem(s: Reminders, spec: ItemSpec): bool =
  not(writing(s)) and s.items.length() < 200 and hasList(s.lists, spec.listId)
    and validTiming(spec.hasDue, spec.hasDueTime, spec.dueMinute, spec.repeat)

pure def createItem(s: Reminders, spec: ItemSpec): Moved =
  val id = s.nextItemId
  val attemptId = s.write.id + 1
  val created: ItemEntry = {
    id: id, listId: spec.listId, hasDue: spec.hasDue, dueDay: if (spec.hasDue) spec.dueDay else 0,
    hasDueTime: spec.hasDueTime, dueMinute: if (spec.hasDueTime) spec.dueMinute else 0,
    repeat: spec.repeat, priority: spec.priority, completed: false, snoozedUntil: 0, revision: 1,
  }
  { state: { ...s, items: s.items.append(created), nextItemId: id + 1, write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteItem({ attemptId: attemptId, itemId: id })) }

pure def canUpdateItem(s: Reminders, itemId: int, spec: ItemSpec): bool =
  not(writing(s)) and hasItem(s.items, itemId) and itemId != s.hiddenId
    and hasList(s.lists, spec.listId) and validTiming(spec.hasDue, spec.hasDueTime, spec.dueMinute, spec.repeat)

pure def updateItem(s: Reminders, itemId: int, spec: ItemSpec): Moved =
  val cur = itemOf(s.items, itemId)
  val attemptId = s.write.id + 1
  val updated: ItemEntry = {
    ...cur, listId: spec.listId, hasDue: spec.hasDue, dueDay: if (spec.hasDue) spec.dueDay else 0,
    hasDueTime: spec.hasDueTime, dueMinute: if (spec.hasDueTime) spec.dueMinute else 0,
    repeat: spec.repeat, priority: spec.priority, revision: cur.revision + 1,
  }
  { state: { ...s, items: putItem(s.items, updated), write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteItem({ attemptId: attemptId, itemId: itemId })) }

pure def canMoveItem(s: Reminders, itemId: int, targetListId: int): bool =
  not(writing(s)) and hasItem(s.items, itemId) and itemId != s.hiddenId
    and hasList(s.lists, targetListId) and itemOf(s.items, itemId).listId != targetListId

pure def moveItem(s: Reminders, itemId: int, targetListId: int): Moved =
  val cur = itemOf(s.items, itemId)
  val attemptId = s.write.id + 1
  val updated: ItemEntry = { ...cur, listId: targetListId, revision: cur.revision + 1 }
  { state: { ...s, items: putItem(s.items, updated), write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteItem({ attemptId: attemptId, itemId: itemId })) }

pure def canClearCompleted(s: Reminders): bool =
  not(writing(s)) and not(undoHeld(s)) and s.items.some(it => it.completed)

pure def clearCompleted(s: Reminders): Moved =
  val attemptId = s.write.id + 1
  val remaining = s.items.select(it => not(it.completed))
  val nextSelected = if (s.selectedId != 0 and hasItem(remaining, s.selectedId)) s.selectedId else 0
  { state: { ...s, items: remaining, selectedId: nextSelected, write: A::dispatch(A::record(A::plan(attemptId))) },
    out: List(WriteItem({ attemptId: attemptId, itemId: 0 })) }
```

### A dated reminder with no time comes due at nine in the morning of its date

Its alert, when it has one, rings then, and its alert lead time counts back
from then. Without a time, the reminder stays on the Home agenda as an
all-day item through its local date. It becomes overdue when the next
local day begins, or when a later snooze ends.

```quint
pure val morningMinute = 540

pure def dueMinuteOf(hasDueTime: bool, dueMinute: int): int =
  if (hasDueTime) dueMinute else morningMinute

pure def lawUntimedComesDueInTheMorning(hasDueTime: bool, dueMinute: int): bool =
  (hasDueTime implies (dueMinute >= 0 and dueMinute < 1440)) implies (
    dueMinuteOf(hasDueTime, dueMinute) >= 0 and dueMinuteOf(hasDueTime, dueMinute) < 1440
      and (not(hasDueTime) implies dueMinuteOf(hasDueTime, dueMinute) == morningMinute))
```

### Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day

An occurrence with a due time keeps the instant it was due and the instant it
was completed, even when the reminder repeats or reopens. Calendar shows the
last 32 actual completions for the selected reminder, oldest first. Undo
restores the preceding reminder and its history together. Older reminders
only show the completion information still present in their saved record.

Completing an uncompleted repeating reminder keeps it active on the next due day
whose alert is after completion. A repeating reminder with no alert advances
to its next future due time. Standalone Reminders applies the same rule to
completions from the app and from the banner, using the phone's time zone.
Each skipped month advances from the previous clamped date. Completing
a January 31 monthly repeat in early March of a non-leap year sets March 28
as the next due date. The next occurrence starts with unchecked subtasks.
Calendar shows how many elapsed repeat dates
were skipped with the occurrence that was completed. Undo keeps the prior
due day. Completing a one-off reminder marks it completed. Toggling a
completed reminder reopens it.

```quint
pure def canToggleComplete(s: Reminders, itemId: int, nextDueDay: int): bool =
  not(writing(s)) and not(undoHeld(s)) and hasItem(s.items, itemId) and itemId != s.hiddenId
    and ((not(itemOf(s.items, itemId).completed) and itemOf(s.items, itemId).repeat != NoRepeat)
      implies nextDueDay > itemOf(s.items, itemId).dueDay)

pure def toggleComplete(s: Reminders, itemId: int, nextDueDay: int, at: int): Moved =
  val cur = itemOf(s.items, itemId)
  val attemptId = s.write.id + 1
  val recurring = not(cur.completed) and cur.repeat != NoRepeat
  val updated: ItemEntry =
    if (recurring) { ...cur, dueDay: nextDueDay, snoozedUntil: 0, revision: cur.revision + 1 }
    else { ...cur, completed: not(cur.completed), snoozedUntil: 0, revision: cur.revision + 1 }
  val snap: UndoSnapshot = {
    kind: UndoComplete, itemId: itemId, prevCompleted: cur.completed,
    prevDueDay: cur.dueDay, prevSnoozedUntil: cur.snoozedUntil, attemptId: attemptId,
  }
  val heldUndo = U::hold(at, holdFor)
  if (not(cur.completed))
    { state: { ...s, items: putItem(s.items, updated), undo: heldUndo, undoData: snap,
               write: A::dispatch(A::record(A::plan(attemptId))) },
      out: List(WriteItem({ attemptId: attemptId, itemId: itemId }), WakeUndo({ at: heldUndo.until })) }
  else
    { state: { ...s, items: putItem(s.items, updated), write: A::dispatch(A::record(A::plan(attemptId))) },
      out: List(WriteItem({ attemptId: attemptId, itemId: itemId })) }
```

### The reviewed reopen from Calendar restores the same reminder without an alert

Calendar already wrote the selected resident revision. This updates the
list's projection where it knows that item, without sending a second write.

```quint
pure val dueMinuteValues = Set(0, 540, 1439)

pure def canAdoptReopened(s: Reminders, itemId: int, dueDay: int, dueMinute: int): bool =
  itemId != s.hiddenId and hasItem(s.items, itemId) and itemOf(s.items, itemId).completed
    and itemOf(s.items, itemId).repeat == NoRepeat and dueMinute >= 0 and dueMinute < 1440

pure def adoptReopened(s: Reminders, itemId: int, dueDay: int, dueMinute: int): Reminders =
  { ...s, items: s.items.listMap(row => if (row.id == itemId)
    { ...row, completed: false, hasDue: true, hasDueTime: true, dueDay: dueDay, dueMinute: dueMinute,
      snoozedUntil: 0, revision: row.revision + 1 } else row) }
```

### Deleting a reminder hides it immediately and holds it for five seconds before committing the deletion

When the hold ends, the launcher sends the delete attempt's key in the
`idempotencyKey` query parameter. The phone accepts a bodyless delete
with that query. Clear Completed gives each item its own key. Deleting
a list carries the list's key alongside the chosen `mode`. Undo during
the hold sends no delete.

```quint
pure def canDeleteItem(s: Reminders, itemId: int): bool =
  not(writing(s)) and not(undoHeld(s)) and hasItem(s.items, itemId) and itemId != s.hiddenId

pure def deleteItem(s: Reminders, itemId: int, at: int): Moved =
  val cur = itemOf(s.items, itemId)
  val heldUndo = U::hold(at, holdFor)
  val snap: UndoSnapshot = {
    kind: UndoDelete, itemId: itemId, prevCompleted: cur.completed,
    prevDueDay: cur.dueDay, prevSnoozedUntil: cur.snoozedUntil, attemptId: 0,
  }
  { state: { ...s, hiddenId: itemId, selectedId: if (s.selectedId == itemId) 0 else s.selectedId,
             undo: heldUndo, undoData: snap },
    out: List(WakeUndo({ at: heldUndo.until })) }
```

### Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state

Standalone Reminders shows dated completion history, including skipped dates,
in the reminder editor. It retains the last 32 occurrences in the selected
source's private database. Older rows keep their recorded completion time
without inventing past due dates. The original due instant excludes a snooze.

An in-app completion on the device or while offline holds the previous
occurrence and its history in that same source for five seconds. Reopening
the app or rotating the screen never restarts this time. An online completion
offers Undo only after the resident confirms the exact item and returns its
one-use identifier. Changing the item or the active signed session invalidates
the corresponding online offer. A refused or uncertain answer remains visible
until dismissed. An uncertain Undo is never sent again automatically.

```quint
pure def canUndoAction(s: Reminders, now: int): bool =
  U::canUndo(s.undo, now) and not(writing(s))

pure def undoAction(s: Reminders, now: int): Moved =
  val cur = itemOf(s.items, s.undoData.itemId)
  val attemptId = s.write.id + 1
  val restored: ItemEntry = {
    ...cur,
    completed: s.undoData.prevCompleted,
    dueDay: s.undoData.prevDueDay,
    snoozedUntil: s.undoData.prevSnoozedUntil,
    revision: cur.revision + 1,
  }
  if (s.undoData.kind == UndoDelete)
    { state: { ...s, hiddenId: 0, undo: U::undo(s.undo), undoData: noUndoData }, out: List() }
  else
    { state: { ...s, items: putItem(s.items, restored), undo: U::undo(s.undo), undoData: noUndoData,
               write: A::dispatch(A::record(A::plan(attemptId))) },
      out: List(WriteItem({ attemptId: attemptId, itemId: cur.id })) }
```

### Once the five-second window expires, a held deletion is committed and a held completion settles

```quint
pure def canExpireUndo(s: Reminders, now: int): bool =
  U::canRelease(s.undo, now) and not(writing(s))

pure def holdEnding(kind: UndoKind, s: Reminders): Moved =
  val target = s.hiddenId
  val attemptId = s.write.id + 1
  if (kind == UndoDelete)
    { state: { ...s, items: s.items.select(it => it.id != target), hiddenId: 0,
               undo: U::release(s.undo), undoData: noUndoData,
               write: A::dispatch(A::record(A::plan(attemptId))) },
      out: List(CommitDelete({ attemptId: attemptId, itemId: target })) }
  else
    { state: { ...s, undo: U::release(s.undo), undoData: noUndoData }, out: List() }

pure def expireUndo(s: Reminders, now: int): Moved = holdEnding(s.undoData.kind, s)
```

### A change the owner starts while an Undo is held ends the hold at once: a held deletion is committed and a held completion settles

The owner who checks off or deletes one reminder after another does not wait
five seconds between them: the next change ends the hold of the one before,
as its expiry would.

```quint
pure def canSettleUndo(s: Reminders): bool = undoHeld(s) and not(writing(s))

pure def settleUndo(s: Reminders): Moved = holdEnding(s.undoData.kind, s)
```

### Completing or deleting a reminder is offered while an Undo is held or a write is answered, as the change waits its turn

The owner can check off or delete the next reminder at once: the control is
offered whenever the change would be allowed in the state the reminders
reach once the write in flight is answered and the held Undo has ended.
Holding the change until then, and only then sending it, is the phone's:
these rules decide only when it is offered and, through the change's own
guard, when it is made.

```quint
pure def offersToggleComplete(s: Reminders, itemId: int, nextDueDay: int): bool =
  val ended = if (undoHeld(s)) holdEnding(s.undoData.kind, s).state else s
  canToggleComplete({ ...ended, write: A::conclude(ended.write, false, false) }, itemId, nextDueDay)

pure def offersDeleteItem(s: Reminders, itemId: int): bool =
  val ended = if (undoHeld(s)) holdEnding(s.undoData.kind, s).state else s
  canDeleteItem({ ...ended, write: A::conclude(ended.write, false, false) }, itemId)

pure def sometimesAnotherDeleteOfferedWhileHeld(s: Reminders): bool =
  undoHeld(s) and s.items.some(it => it.id != s.undoData.itemId and offersDeleteItem(s, it.id))
```

## Story: Sync with the resident agent and recover across restarts

> As the owner, I want my reminders to stay in sync with Alpha chat and to
> recover any in-progress sync or Undo hold after a restart without re-sending
> an uncertain write.

### Refreshing fetches under the next ticket, only the newest answer settles, and a change from chat refreshes once free

```quint
pure def canRefresh(s: Reminders): bool = s.sync.status != R::Loading

pure def refresh(s: Reminders): Moved =
  val nextSync = R::ask(s.sync)
  { state: { ...s, sync: nextSync, again: false }, out: List(SyncFetch({ ticket: nextSync.ticket })) }

pure def canSynced(s: Reminders, ticket: int): bool = R::canAnswer(s.sync, ticket)

pure def synced(s: Reminders, ticket: int, ok: bool): Moved =
  val nextSync = R::answer(s.sync, ok)
  val reread = R::ask(nextSync)
  if (s.again)
    { state: { ...s, sync: reread, again: false }, out: List(SyncFetch({ ticket: reread.ticket })) }
  else
    { state: { ...s, sync: nextSync }, out: List() }

pure def canAgentChanged(s: Reminders): bool = not(s.again)

pure def agentChanged(s: Reminders): Moved =
  if (s.sync.status == R::Loading or writing(s))
    { state: { ...s, again: true }, out: List() }
  else
    refresh(s)

pure def canApplySync(s: Reminders, syncedLists: List[ListEntry], nextListId: int, syncedItems: List[ItemEntry], nextItemId: int): bool =
  not(writing(s)) and not(undoHeld(s))
    and syncedLists.length() <= 32
    and hasList(syncedLists, defaultListId) and listOf(syncedLists, defaultListId).isDefault
    and nextListId > defaultListId
    and syncedLists.every(l => l.id >= 1 and l.id < nextListId and syncedLists.select(m => m.id == l.id).length() == 1)
    and syncedItems.length() <= 200
    and nextItemId >= 1
    and syncedItems.every(it => itemWellFormed(it, syncedLists, nextItemId) and syncedItems.select(o => o.id == it.id).length() == 1)

pure def applySync(s: Reminders, syncedLists: List[ListEntry], nextListId: int, syncedItems: List[ItemEntry], nextItemId: int): Reminders =
  val curView = s.view
  val keepCustom = match curView {
    | CustomList(c) => hasList(syncedLists, c.listId)
    | _ => true
  }
  val nextView = if (keepCustom) curView else Overview
  val nextSelected = if (s.selectedId != 0 and hasItem(syncedItems, s.selectedId)) s.selectedId else 0
  {
    ...s,
    lists: syncedLists,
    nextListId: nextListId,
    items: syncedItems,
    nextItemId: nextItemId,
    view: nextView,
    selectedId: nextSelected,
  }
```

### A write ends as the agent answered it, a completion the agent refused is put back and its Undo goes, and a write the agent did not confirm reads the agent's reminders again

A change shows at once, before the agent has answered it. When the agent
refused a completion whose Undo is still held, or it never left the phone,
Alpha puts the reminder back as it was, drops that Undo and says it could not
save it; any other change the agent refused is set right by the next read.
When Alpha cannot tell whether the agent kept a change, it says so. Either
way the next read shows what the agent holds, so a change is never shown as
saved and then silently gone.

```quint
pure def canWriteAnswered(s: Reminders, attemptId: int): bool = A::canConclude(s.write, attemptId)

pure def refusedCompletion(s: Reminders, attemptId: int, confirmed: bool, known: bool): bool =
  known and not(confirmed) and undoHeld(s) and s.undoData.kind == UndoComplete and s.undoData.attemptId == attemptId

pure def writeAnswered(s: Reminders, attemptId: int, confirmed: bool, known: bool): Moved =
  val nextWrite = A::conclude(s.write, confirmed, known)
  val cur = itemOf(s.items, s.undoData.itemId)
  val prior: ItemEntry = {
    ...cur, completed: s.undoData.prevCompleted, dueDay: s.undoData.prevDueDay,
    snoozedUntil: s.undoData.prevSnoozedUntil, revision: cur.revision + 1,
  }
  val kept = if (refusedCompletion(s, attemptId, confirmed, known))
    { ...s, items: putItem(s.items, prior), undo: U::undo(s.undo), undoData: noUndoData } else s
  val nextSync = R::ask(s.sync)
  val reread = s.again or not(confirmed)
  if (reread and s.sync.status != R::Loading)
    { state: { ...kept, write: nextWrite, sync: nextSync, again: false }, out: List(SyncFetch({ ticket: nextSync.ticket })) }
  else
    { state: { ...kept, write: nextWrite, again: reread }, out: List() }
```

### A reminder the agent holds is one the owner can complete, delete and undo, wherever it was made

A reminder made in chat, or before Alpha last opened, is held like one made
here: what the agent holds is taken under its number, with its list, and a
reminder the agent no longer holds is forgotten, however many it holds: the
cap on reminders made here does not drop one the agent already has. The
reminder an Undo holds is left as it is until the hold ends. A reminder
keeps its number when Alpha opens again, so a hold resumed after a restart
commits the reminder it held. A change made while an Undo is held ends that hold first, and one made while
a write is still answering waits for it, so two quick deletes both happen,
each with its own Undo.

```quint
pure def canTakeList(s: Reminders, listId: int): bool =
  listId > defaultListId and not(hasList(s.lists, listId)) and s.lists.length() < 32

pure def takeList(s: Reminders, listId: int): Reminders =
  { ...s, lists: s.lists.append({ id: listId, isDefault: false, revision: 1 }),
          nextListId: if (listId >= s.nextListId) listId + 1 else s.nextListId }

pure def heldBack(s: Reminders, itemId: int): bool =
  itemId == s.hiddenId or (undoHeld(s) and s.undoData.itemId == itemId)

pure def canTakeItem(s: Reminders, itemId: int, spec: ItemSpec, completed: bool): bool =
  itemId >= 1 and not(heldBack(s, itemId))
    and hasList(s.lists, spec.listId) and validTiming(spec.hasDue, spec.hasDueTime, spec.dueMinute, spec.repeat)

pure def takeItem(s: Reminders, itemId: int, spec: ItemSpec, completed: bool): Reminders =
  val prior = itemOf(s.items, itemId)
  val taken: ItemEntry = {
    id: itemId, listId: spec.listId, hasDue: spec.hasDue, dueDay: if (spec.hasDue) spec.dueDay else 0,
    hasDueTime: spec.hasDueTime, dueMinute: if (spec.hasDueTime) spec.dueMinute else 0,
    repeat: spec.repeat, priority: spec.priority, completed: completed,
    snoozedUntil: prior.snoozedUntil, revision: prior.revision + 1,
  }
  if (hasItem(s.items, itemId)) { ...s, items: putItem(s.items, taken) }
  else { ...s, items: s.items.append(taken), nextItemId: if (itemId >= s.nextItemId) itemId + 1 else s.nextItemId }

pure def canForgetItem(s: Reminders, itemId: int): bool = hasItem(s.items, itemId) and not(heldBack(s, itemId))

pure def forgetItem(s: Reminders, itemId: int): Reminders =
  { ...s, items: s.items.select(it => it.id != itemId), selectedId: if (s.selectedId == itemId) 0 else s.selectedId }
```

### Switching owners resets custom lists, items, selection and holds; reopening resumes pending reads and holds while settling any sent write as unknown

```quint
pure def canOwnerChanged(s: Reminders, owner: int): bool = owner > 0 and owner != s.owner

pure def ownerChanged(s: Reminders, owner: int): Reminders = {
  ...initial,
  owner: owner,
  sync: { status: R::Idle, ticket: s.sync.ticket },
  write: if (writing(s)) A::conclude(s.write, false, false) else s.write,
}

pure def reopen(s: Reminders): Moved =
  val settledWrite = if (writing(s)) A::conclude(s.write, false, false) else s.write
  val fetchOut = if (s.sync.status == R::Loading) List(SyncFetch({ ticket: s.sync.ticket })) else List()
  val wakeOut = if (undoHeld(s)) List(WakeUndo({ at: s.undo.until })) else List()
  { state: { ...s, front: false, view: Overview, searchOpen: false, selectedId: 0, write: settledWrite }, out: fetchOut.concat(wakeOut) }
```

### The default list always exists, every item belongs to a valid list, timing rules hold, and ids remain unique and below the next id

```quint
pure def itemWellFormed(it: ItemEntry, lists: List[ListEntry], nextItemId: int): bool =
  it.id >= 1 and it.id < nextItemId and hasList(lists, it.listId)
    and validTiming(it.hasDue, it.hasDueTime, it.dueMinute, it.repeat)

pure def alwaysDefaultListExists(s: Reminders): bool =
  hasList(s.lists, defaultListId) and listOf(s.lists, defaultListId).isDefault
    and s.nextListId > defaultListId
    and s.lists.every(l => l.id >= 1 and l.id < s.nextListId and s.lists.select(m => m.id == l.id).length() == 1)

pure def alwaysEveryItemWellFormed(s: Reminders): bool =
  s.nextItemId >= 1
    and s.items.every(it => itemWellFormed(it, s.lists, s.nextItemId) and s.items.select(o => o.id == it.id).length() == 1)

pure def alwaysSelectedItemExists(s: Reminders): bool =
  s.selectedId != 0 implies (hasItem(s.items, s.selectedId) and s.selectedId != s.hiddenId)

pure def alwaysHiddenExactlyWhileDeleteHeld(s: Reminders): bool =
  (s.hiddenId != 0 iff (undoHeld(s) and s.undoData.kind == UndoDelete))
    and (s.hiddenId != 0 implies (hasItem(s.items, s.hiddenId) and s.undoData.itemId == s.hiddenId))
    and (undoHeld(s) implies (s.undoData.kind != NoUndo and hasItem(s.items, s.undoData.itemId)))
    and (not(undoHeld(s)) implies s.undoData.kind == NoUndo)

pure def alwaysActiveCustomListExists(s: Reminders): bool =
  val curView = s.view
  match curView {
    | CustomList(c) => hasList(s.lists, c.listId)
    | _ => true
  }
```

### Smart-list counts stay mathematically consistent across Overdue, Today, Scheduled, All and Completed

A reminder is overdue once its due day has passed, or on its due day once
its due time has come, unless it is snoozed past now; it is in Today from its
due day on. At any time of day, the counts of any reminders stay consistent.

```quint
pure def lawSmartCountsConsistent(items: List[ItemEntry], clock: Clock): bool =
  smartCount(items, OverdueView, clock) <= smartCount(items, TodayView, clock)
    and smartCount(items, TodayView, clock) <= smartCount(items, ScheduledView, clock)
    and smartCount(items, ScheduledView, clock) <= smartCount(items, AllView, clock)
    and smartCount(items, AllView, clock) + smartCount(items, CompletedView, clock) == items.length()

pure val itemsValues: Set[List[ItemEntry]] = Set(
  List(),
  List(
    { id: 1, listId: 1, hasDue: true, dueDay: 10, hasDueTime: true, dueMinute: 540, repeat: NoRepeat, priority: NoPriority, completed: false, snoozedUntil: 0, revision: 1 },
    { id: 2, listId: 1, hasDue: true, dueDay: 9, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: NoPriority, completed: false, snoozedUntil: 7000, revision: 1 },
    { id: 3, listId: 1, hasDue: false, dueDay: 0, hasDueTime: false, dueMinute: 0, repeat: NoRepeat, priority: NoPriority, completed: true, snoozedUntil: 0, revision: 2 },
  ),
)
pure val clockValues: Set[Clock] = Set({ day: 9, minute: 600, at: 5000 }, { day: 10, minute: 480, at: 5000 }, { day: 10, minute: 600, at: 9000 })
```

### Deletions commit only when their Undo ends, on expiry or when the owner starts another change, Undo restores exact state, deleting a list keeps all remaining items valid, repeating completions advance their due day, and reopening leaves no write in flight

```quint
pure def stepDeleteOnlyOnExpire(before: Reminders, via: str, after: Reminders, out: List[Effect]): bool =
  out.some(e => match e { | CommitDelete(d) => true | _ => false }) implies
    ((via == "expireUndo" or via == "settleUndo") and before.undoData.kind == UndoDelete and after.write.outcome == A::Sent)

pure def stepUndoRestoresExactState(before: Reminders, via: str, after: Reminders): bool =
  via == "undoAction" implies (
    after.hiddenId == 0
      and (before.undoData.kind == UndoComplete implies (
        itemOf(after.items, before.undoData.itemId).completed == before.undoData.prevCompleted
          and itemOf(after.items, before.undoData.itemId).dueDay == before.undoData.prevDueDay)))

pure def stepDeleteListKeepsItemsValid(before: Reminders, via: str, after: Reminders): bool =
  via == "deleteList" implies after.items.every(it => hasList(after.lists, it.listId))

pure def stepNoSentWriteAfterRestart(before: Reminders, via: str, after: Reminders, out: List[Effect]): bool =
  via == "reopen" implies (
    not(writing(after))
      and (before.sync.status == R::Loading implies out.some(e => match e { | SyncFetch(f) => f.ticket == before.sync.ticket | _ => false }))
      and (undoHeld(before) implies out.some(e => match e { | WakeUndo(w) => w.at == before.undo.until | _ => false })))

pure def stepRecurringCompleteAdvancesDue(before: Reminders, via: str, after: Reminders): bool =
  (via == "toggleComplete" and after.undoData.kind == UndoComplete and itemOf(before.items, after.undoData.itemId).repeat != NoRepeat) implies
    (not(itemOf(after.items, after.undoData.itemId).completed)
      and itemOf(after.items, after.undoData.itemId).dueDay > itemOf(before.items, after.undoData.itemId).dueDay)
```

### Every sync, write and Undo hold eventually settles

```quint
pure def leadsToSyncEnds(s: Reminders, later: Reminders): bool =
  s.sync.status == R::Loading implies not(later.sync.status == R::Loading and later.sync.ticket == s.sync.ticket)

pure def leadsToWriteEnds(s: Reminders, later: Reminders): bool =
  writing(s) implies not(writing(later) and later.write.id == s.write.id)

pure def leadsToUndoSettles(s: Reminders, later: Reminders): bool =
  undoHeld(s) implies not(undoHeld(later) and later.undo.until == s.undo.until)

pure val fair_synced = "weak"
pure val fair_writeAnswered = "weak"
pure val fair_expireUndo = "weak"
```

### Key workflows are reachable: overdue reminders, recurring completion, undone delete, list deletion with reassign and cascade, sync failure and agent updates

```quint
pure def sometimesOverdue(s: Reminders): bool =
  visibleItems(s).some(it => isOverdue(it, { day: it.dueDay + 1, minute: 0, at: it.snoozedUntil }))

pure def sometimesRecurringCompleted(s: Reminders): bool =
  undoHeld(s) and s.undoData.kind == UndoComplete and itemOf(s.items, s.undoData.itemId).repeat != NoRepeat

pure def sometimesDeleteUndone(s: Reminders): bool =
  s.undo.holding == U::Undone and s.hiddenId == 0 and s.items.length() > 0

pure def sometimesListDeletedWithItems(s: Reminders): bool =
  s.nextListId >= 3 and s.lists.length() == 1 and s.items.length() > 0

pure def sometimesSyncFailed(s: Reminders): bool = s.sync.status == R::Failed

pure def sometimesAgentUpdated(s: Reminders): bool = s.again and s.sync.status == R::Loading
```
