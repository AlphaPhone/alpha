# Builder

Writing a workflow on the phone, new or one already saved: its name, its
typed [Steps](./steps.md), when it runs, then a review and one save on the
agent. The draft is kept on the phone in the signed-in owner's own slot as
it is written, so it survives a restart, and a save in flight keeps it
locked until the agent's answer, or its record, says what became of it. A
draft the agent writes from a description is [Generate](./generate.md).

The draft is a [Draft](../../kit/draft.md); the save is a
[Request](./request.md); when it runs is a [Schedule](./schedule.md);
reading the phone's calendars needs the calendar
[Permission](../../kit/permission.md). Whether a run of the workflow is
unfinished is a fact of [Runs](./runs.md), and who is signed in a fact of
the account area, each passed in with the event that needs it. On the
agent's side a save is eliza's `workflow/authoring` admission; the agent
refuses a save of a version that is no longer the newest.

## Story: Write a workflow step by step

> As the owner, I want to name a workflow and build it from typed steps
> the agent offers, each later step working on what an earlier one gave,
> choosing notes and calendars from what my phone holds.

In the launcher and standalone Workflows, Ask Alpha can press **Step** in
a blank editor and choose **Calendar** when the phone offers it, or fill
**Step** with **Calendar** directly. Ask Alpha cannot switch into or out of Calendar
while sources load or a prior run-day selection or day count remains.
Switching steps cannot discard existing input, request calendar access
or start loading calendars. Once the owner has
loaded calendars on a phone that supports dates relative to a run,
Ask Alpha can press **Date range** to inspect the choices or fill it
with **Fixed dates** or **From the run day**. The same editor shows **From**
and **Until** or **Days**. Choosing a range mode reads no events and
neither adds the step nor saves or runs the workflow.

In standalone Workflows, Ask Alpha can open Add to Workflows, expand More
options, and open Steps. It can fill the draft Name and Text for the
Supplied text step and add it through the visible form. With an earlier step
in the same draft, it can choose Compose text in an empty Step editor, fill
Prefix and Suffix, and press Add step using the current Input from selection.
With at least two earlier steps, it can press **Input from** and choose a
visible step or fill the field with the displayed step number. This also
works in both editors for Check for text, Draft with Alpha, Save a note,
Notify me and Read aloud. The editor shows the selection before confirming it.
An owner edit ends an earlier offer. Choosing an input keeps it in the
editor and does not add, save or run a step.

In both the launcher and standalone Workflows, after the owner chooses
Check for text, Draft with Alpha, Save a note or
Notify me with an earlier step as input, Ask Alpha can fill the visible
Text, Instructions, Note title or Notification title in that editor.
After the owner loads calendars, it can fill Days from 1 to 7 or enter
From and Until in either order. It can clear either date to replace a
range. Each date must be valid in the workflow's time zone and the
completed range must cover 1 to 7 local days. These fills keep the
values private, read no events and never submit the step. In standalone
Workflows the owner presses Add step for these operations. Changing the
source, operation, range mode or draft invalidates the previous offer
for every picker and field, including Text, Prefix and Suffix, even if
the owner changes it back.

When the owner opens Input from, Ask Alpha can describe the picker and
press a visible Step option. The real picker closes and the same editor
shows the selected step. Closing or reopening the picker ends an offer.
When the owner opens Step, Ask Alpha describes the visible operations.
It can press Supplied text, Compose text or Calendar in the empty editable draft
when the Step field could select them. The same editor shows the chosen
operation after the picker closes. Editing the draft retires those presses.
Back keeps both steps in the local draft. The offer carries control names
only. Generation remains with the owner.

### The builder holds the owner, the workflow being written and its version, the agent's offer, the draft, its name, steps and schedule, the phone's list to choose from, the review and the save

```quint
import read as R from "../../kit/read"
import review as V from "../../kit/review"
import draft as D from "../../kit/draft"
import permission as P from "../../kit/permission"
import attempt as A from "../../kit/attempt"
import request as Q from "./request"
import steps as T from "./steps"
import schedule as S from "./schedule"

type Written = WriteLanded | WriteCollided | WriteFailed
type Effect =
  | ReadOffer({ ticket: int, workflow: int })
  | KeepDraft({ write: int, owner: int, retry: bool })
  | ReadChoices({ ticket: int, op: T::Operation })
  | AskCalendarAccess
  | OpenSettings
  | SaveWorkflow({ id: int, workflow: int, version: int, revision: int })
  | ReadSaveRecord({ ticket: int, id: int })
  | ReleaseSave({ owner: int, id: int })
type Builder = {
  owner: int, open: bool, workflow: int, version: int, remoteOnly: bool,
  offer: R::Read, catalog: T::Offer, schedules: bool, generates: bool,
  draft: D::Draft, write: int, unwritable: bool,
  name: int, steps: List[T::Step], next: int, when: S::When,
  access: P::Permission, choices: R::Read, choosing: T::Operation,
  discarding: bool, review: V::Review, shown: int, save: Q::Request, saved: int,
}
type Moved = { state: Builder, out: List[Effect] }

pure val maxName = 80
pure val nothingOffered: T::Offer = { speaks: false, reminders: false, runDay: false }

pure val initial: Builder = {
  owner: 0, open: false, workflow: 0, version: 0, remoteOnly: false,
  offer: R::unread, catalog: nothingOffered, schedules: false, generates: false,
  draft: D::blank, write: 0, unwritable: false,
  name: 0, steps: List(), next: 1, when: { ...S::daily(0), preset: S::Manual },
  access: P::unasked, choices: R::unread, choosing: T::SuppliedText,
  discarding: false, review: V::unreviewed, shown: 0, save: Q::unasked, saved: 0,
}

pure val ticketValues = Set(1, 2, 3)
pure val idValues = Set(1, 2)
pure val writeValues = Set(1, 2)
pure val workflowValues = Set(0, 1, 2)
pure val versionValues = Set(0, 1, 2)
pure val ownerValues = Set(0, 1, 2)
pure val charsValues = Set(0, 1, 81)
pure val textValues = Set(0, 1, 4001)
pure val itemsValues = Set(0, 1, 17)
pure val sourceValues = Set(0, 1, 2)
pure val daysValues = Set(1, 8)
pure val dayValues = Set(0, 3, 7)
pure val hourValues = Set(7, 24)
pure val minuteValues = Set(0, 60)
pure val zoneValues = Set(0, 1)
pure val heldValues = Set(1, 2)
pure val whenValues = S::wValues.union(Set(
  S::daily(0),
  { ...S::daily(0), hour: 24 },
  S::pickPreset(S::daily(1), S::Manual),
  S::pickPreset(S::daily(1), S::Custom),
  { preset: S::Weekdays, days: Set(1, 2, 3, 4, 5), hour: 8, minute: 0, zone: 0 },
))
pure val opValues = Set(T::SuppliedText, T::CalendarRange, T::Contains, T::ReadAloud, T::SelectedNotes)
pure val stepsValues = Set(
  List(),
  List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }),
  List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 },
       { op: T::ReadAloud, id: 2, source: 1, text: 0, items: 0, span: T::FixedDates, days: 1 }),
)
pure val weight_saveUnanswered = 3
pure val weight_checkSave = 3
pure val weight_saveChecked = 3
pure val weight_reviewResend = 3
pure val weight_confirmResend = 3
```

### A new workflow is opened with an empty slot or the owner's kept draft, and a saved one only while no run of it is unfinished

A draft of another workflow, or one not yet kept, is never written over:
the owner discards it first. Choosing a schedule occupies the draft slot
even before the owner adds a name or step. Opening reads what this agent
offers and, for a saved workflow, the workflow as it is now.

From a saved workflow the owner can edit its steps while no run is
unfinished. The phone loads the current steps, name and schedule for
that workflow. The first edit or confirmed save keeps the draft with
the identity and version the owner opened. Saving updates that workflow
in place and turns it off until the owner turns it on again. The
review tells the owner this before confirmation. An edit never becomes
a new workflow, even if the original version no longer exists.

From that routine's details or finished run history, Ask Alpha can press
**Edit steps**. It reports success only when the editor has loaded that
owner's routine and version. Ask Alpha can fill **Name** in that local
draft and open or cancel its review. The standalone screen offers the
control labels without the routine name, identifiers or draft contents.
Closing the editor or changing owners or versions ends the offer. Only
the owner confirms a change to the saved workflow.

A different version makes a restored draft read-only. The owner can
check a pending save, release it after checking or discard an unlocked
draft. No review, confirmation or resend can write a stale draft.
Only a fresh read of the current version can start another edit.

Removing every step, clearing the name and selecting Manual still
leaves an edit of the original workflow. Until the owner discards or
saves it, reopening keeps the same version and another workflow cannot
use that slot. A failed first read leaves no draft behind.

If the owner closes the editor during dispatch, reopening waits for
the answer or the interruption. It cannot replace the record of a save
in flight. An unanswered save can still be reopened for checking.

```quint
pure def emptyDraft(b: Builder): bool =
  b.steps.length() == 0 and b.name == 0 and b.when.preset == S::Manual

pure def boundEdit(b: Builder): bool =
  b.workflow >= 1 and not(b.remoteOnly)

pure def slotFree(b: Builder, workflow: int): bool =
  b.workflow == workflow or (not(boundEdit(b)) and emptyDraft(b) and not(D::unsaved(b.draft)))

pure def canOpenBuilder(b: Builder, workflow: int, version: int, unfinished: bool): bool =
  not(b.open) and not(b.save.live) and b.owner >= 1 and workflow >= 0 and slotFree(b, workflow)
    and (workflow == 0 or (version >= 1 and not(unfinished)))

pure def openBuilder(b: Builder, workflow: int, version: int, unfinished: bool): Moved =
  val asked = R::ask(b.offer)
  { state: { ...b, open: true, workflow: workflow,
      remoteOnly: workflow >= 1 and not(boundEdit(b)), version:
      if (workflow == 0) 0 else if (boundEdit(b)) b.version else version,
      offer: asked },
    out: List(ReadOffer({ ticket: asked.ticket, workflow: workflow })) }

pure def lawReopeningAnEditKeepsItsTarget(b: Builder, workflow: int, version: int, unfinished: bool): bool =
  (boundEdit(b) and canOpenBuilder(b, workflow, version, unfinished)) implies and {
    workflow == b.workflow,
    openBuilder(b, workflow, version, unfinished).state.version == b.version,
    boundEdit(openBuilder(b, workflow, version, unfinished).state),
  }

pure def lawOpeningWaitsForDispatch(b: Builder, workflow: int, version: int, unfinished: bool): bool =
  b.save.live implies not(canOpenBuilder(b, workflow, version, unfinished))

pure def canOfferRead(b: Builder, ticket: int, steps: List[T::Step]): bool =
  R::canAnswer(b.offer, ticket) and T::shaped(steps)

pure def offerRead(b: Builder, ticket: int, ok: bool, speaks: bool, reminders: bool, runDay: bool, schedules: bool,
                   generates: bool, submitted: bool, stale: bool, fromRemote: bool, steps: List[T::Step], name: int, when: S::When): Builder =
  val read = { ...b, offer: R::answer(b.offer, ok and not(stale)), catalog: { speaks: ok and speaks, reminders: ok and reminders, runDay: ok and runDay },
    schedules: ok and schedules, generates: ok and generates }
  val loads = ok and not(Q::kept(b.save)) and not(boundEdit(b)) and not(D::unsaved(b.draft)) and emptyDraft(b) and 0 <= name and name <= maxName and S::wellFormed(when)
  val pending = submitted and name >= 1 and steps.length() >= 1 and Q::canFile(b.save)
  val held = if (pending) Q::lose(Q::send(Q::file(b.save))) else b.save
  if (loads) { ...read, remoteOnly: fromRemote and not(stale) and not(submitted) and b.workflow >= 1, save: held, steps: steps, name: name, when: when, next: steps.foldl(1, (n, s) => if (s.id >= n) s.id + 1 else n) } else read
```

### The draft changes only while the builder is open on the agent's offer, and never while its save is kept or its copy on the phone is in conflict

Every change is counted as an edit of the draft, and voids the review.

```quint
pure def unlocked(b: Builder): bool =
  b.open and b.offer.status == R::Loaded and not(Q::kept(b.save)) and b.draft.sync != D::Conflicted

pure def changed(draft: D::Draft, b: Builder): Builder =
  { ...b, draft: D::edit(draft), remoteOnly: false, review: V::dismiss(V::revise(b.review)), discarding: false }
```

### A draft name may be empty while editing; a saved workflow is named in 1 to 80 characters

```quint
pure def canRename(b: Builder, chars: int): bool = unlocked(b) and 0 <= chars and chars <= maxName

pure def rename(b: Builder, chars: int): Builder = changed(b.draft, { ...b, name: chars })
```

### A step is added at the end: a read first, an operation the agent offers, reading a step already there, within its limits, and choosing only from the phone's list

```quint
pure def newStep(b: Builder, op: T::Operation, source: int, text: int, items: int, span: T::Span, days: int): T::Step =
  { op: op, id: b.next, source: source, text: text, items: items, span: span, days: days }

pure def chosenFromList(b: Builder, op: T::Operation, items: int): bool =
  (op != T::SelectedNotes and op != T::CalendarRange) or items == 0
    or (b.choosing == op and b.choices.status == R::Loaded)

pure def canAddStep(b: Builder, op: T::Operation, source: int, text: int, items: int, span: T::Span, days: int): bool =
  val s = newStep(b, op, source, text, items, span, days)
  unlocked(b) and b.steps.length() < T::maxSteps and T::fits(s, b.catalog)
    and (b.steps.length() >= 1 or T::kindOf(op) == T::ReadStep)
    and (source == 0 or T::holds(b.steps, source)) and chosenFromList(b, op, items)

pure def addStep(b: Builder, op: T::Operation, source: int, text: int, items: int, span: T::Span, days: int): Builder =
  changed(b.draft, { ...b, steps: b.steps.append(newStep(b, op, source, text, items, span, days)), next: b.next + 1 })
```

### A step is removed from the end, so no step loses what it reads

If removing a step takes away the unfinished step's operation or its
chosen input, its fields clear. A prefix never becomes supplied text.
After reopening the draft, new steps take unused identifiers even if
the remaining steps have gaps in their numbering. Earlier references
keep pointing to the same input.

```quint
pure def canRemoveStep(b: Builder): bool = unlocked(b) and b.steps.length() >= 1

pure def removeStep(b: Builder): Builder = changed(b.draft, { ...b, steps: b.steps.removeAt(b.steps.length() - 1) })
```

### The phone's notes are listed to choose from, and its calendars only with calendar access, which is asked for once and afterwards changed in Settings

```quint
pure def canListChoices(b: Builder, op: T::Operation): bool =
  unlocked(b) and b.choices.status != R::Loading
    and (op == T::SelectedNotes or (op == T::CalendarRange and P::allows(b.access)))

pure def listChoices(b: Builder, op: T::Operation): Moved =
  val asked = R::ask(b.choices)
  { state: { ...b, choices: asked, choosing: op }, out: List(ReadChoices({ ticket: asked.ticket, op: op })) }

pure def canChoicesListed(b: Builder, ticket: int): bool = R::canAnswer(b.choices, ticket)

pure def choicesListed(b: Builder, ticket: int, ok: bool): Builder = { ...b, choices: R::answer(b.choices, ok) }

pure def canAskCalendarAccess(b: Builder): bool = b.open and P::canAsk(b.access)

pure def askCalendarAccess(b: Builder): Moved = { state: { ...b, access: P::ask(b.access) }, out: List(AskCalendarAccess) }

pure def calendarAccess(b: Builder, grant: P::Grant): Builder = { ...b, access: P::observe(b.access, grant) }

pure def canOpenSettings(b: Builder): bool = b.open and P::needsSettings(b.access)

pure def openSettings(b: Builder): Moved = { state: b, out: List(OpenSettings) }
```

### The draft always has at most 32 steps, a read first, each reading an earlier one within its limits, and a name of at most 80 characters

```quint
pure def alwaysTheDraftIsShaped(b: Builder): bool = and {
  T::shaped(b.steps), b.next >= 1, b.steps.every(s => s.id < b.next),
  0 <= b.name, b.name <= maxName, S::wellFormed(b.when),
  b.workflow >= 0, b.version >= 0, b.workflow >= 1 implies b.version >= 1, b.workflow == 0 implies b.version == 0,
  b.choices.status == R::Loading implies b.open,
}
```

### A workflow can be written, calendars can be refused and sent to Settings, and notes chosen

```quint
pure def sometimesAWorkflowIsWritten(b: Builder): bool =
  b.steps.length() >= 2 and b.name >= 1 and b.when.preset == S::Weekdays and not(D::unsaved(b.draft))

pure def sometimesCalendarsAreRefused(b: Builder): bool = b.access.grant == P::Denied and P::needsSettings(b.access)

pure def sometimesCalendarsAreLimited(b: Builder): bool = b.access.grant == P::Limited and b.choices.status == R::Loaded

pure def sometimesNotesAreChosen(b: Builder): bool = b.steps.some(s => s.op == T::SelectedNotes and s.items >= 1)
```

## Story: Choose when a workflow runs

> As the owner, I want to set when my workflow runs myself, only as the
> agent can run it, in the time zone I reviewed.

### A workflow runs by hand unless the owner sets a schedule the agent offers

Only the owner sets a schedule. A draft the agent writes never brings one.
If this agent no longer offers scheduled runs, a restored draft keeps
the days and time the owner chose. The owner can switch it to Manual
or wait for the offer to return. Until then the day, time and zone stay fixed.

The standalone Steps builder can offer the available preset choices,
the days of a Custom schedule and its Time field to Ask Alpha. A press
or fill changes the same owner's open draft. The Time receipt confirms
the machine's time and the value drawn in that field. Leaving the draft
retires the offer. The offer uses the fixed Time label and carries no
time value or time zone. Saving or running the workflow is a separate
owner action.

```quint
pure def canSetPreset(b: Builder, preset: S::Preset): bool =
  unlocked(b) and S::canPickPreset(b.when, preset) and (preset == S::Manual or b.schedules)

pure def setPreset(b: Builder, preset: S::Preset): Builder = changed(b.draft, { ...b, when: S::pickPreset(b.when, preset) })

pure def canToggleDay(b: Builder, day: int): bool = unlocked(b) and b.schedules and S::canToggleDay(b.when, day)

pure def toggleDay(b: Builder, day: int): Builder = changed(b.draft, { ...b, when: S::toggleDay(b.when, day) })

pure def canSetTime(b: Builder, hour: int, minute: int): bool = unlocked(b) and b.schedules and S::canSetTime(b.when, hour, minute)

pure def setTime(b: Builder, hour: int, minute: int): Builder = changed(b.draft, { ...b, when: S::setTime(b.when, hour, minute) })

pure def canSetZone(b: Builder, zone: int): bool = unlocked(b) and b.schedules and S::canSetZone(b.when, zone)

pure def setZone(b: Builder, zone: int): Builder = changed(b.draft, { ...b, when: S::setZone(b.when, zone) })
```

### A workflow can be set to run on the days chosen

```quint
pure def sometimesAWorkflowRunsOnChosenDays(b: Builder): bool = b.when.preset == S::Custom and b.when.days.size() >= 2
```

## Story: Use a draft the agent wrote

> As the owner, I want the steps the agent drafted to replace mine only
> when I use them, and only if I did not change my draft meanwhile.

### A drafted workflow replaces the steps only if the draft has not changed since it was asked for, and only with steps the agent offers

```quint
pure def canUseGenerated(b: Builder, steps: List[T::Step], baseline: int): bool =
  unlocked(b) and baseline == b.draft.edits and steps.length() >= 1 and T::wellFormed(steps, b.catalog)

pure def useGenerated(b: Builder, steps: List[T::Step], baseline: int): Builder =
  changed(b.draft, { ...b, steps: steps, next: steps.foldl(b.next, (n, s) => if (s.id >= n) s.id + 1 else n) })
```

### A drafted workflow is only used whole, on the draft it was asked for

```quint
pure def stepAGeneratedDraftIsUsedOnItsBaseline(before: Builder, via: str, after: Builder): bool =
  via == "useGenerated" implies (before.draft.edits + 1 == after.draft.edits and before.when.preset == after.when.preset)
```

### A drafted workflow can be used

```quint
pure def sometimesAGeneratedDraftIsUsed(b: Builder): bool = b.steps.length() >= 2 and b.steps.some(s => s.op == T::ReadAloud)
```

## Story: Keep the draft on the phone

> As the owner, I want what I am writing kept on my phone through a
> restart, told when it cannot be kept, and never silently written over by
> another window.

### The draft is kept on the phone after each change, one write at a time, and only the newest write's answer counts

A write that failed keeps the edits in memory and says so until it is
tried again. Reopening after a failed write keeps even an empty edit or
a confirmed discard in memory. It cannot reload the old copy over that
change. A failed read leaves the stored draft alone. While a save
is pending, another window cannot replace its draft, even at the same
revision. It keeps the newer edit in memory for retry.

When the phone reads a copy it cannot decode, the owner can choose
**Back up and keep draft**. Only that retry can replace the unreadable
copy. The phone keeps the original bytes under this owner and the digest
of that copy, verifies the backup and reads the original again. A pending
save, a failed check or different bytes prevent replacement. A readable
replacement is a conflict even if its revision starts over. The backup
stays on the phone and is never sent with a workflow.

```quint
pure def canKeepDraft(b: Builder): bool = D::canSave(b.draft) and b.owner >= 1

pure def keepDraft(b: Builder): Moved =
  { state: { ...b, draft: D::save(b.draft), write: b.write + 1, unwritable: false },
    out: List(KeepDraft({ write: b.write + 1, owner: b.owner, retry: b.unwritable })) }

pure def lawOnlyAFailedDraftWriteCanBeRetried(b: Builder): bool =
  canKeepDraft(b) implies keepDraft(b).out.every(e => match e {
    | KeepDraft(a) => a.retry == b.unwritable
    | _ => false
  })

pure def canDraftKept(b: Builder, write: int): bool = D::canLand(b.draft) and write == b.write

pure def draftKept(b: Builder, write: int, result: Written, held: int): Builder =
  if (result == WriteLanded) { ...b, draft: D::land(b.draft), unwritable: false }
  else if (result == WriteCollided) { ...b, draft: D::collide(b.draft, held), unwritable: false }
  else { ...b, draft: D::keepMine(b.draft), unwritable: true }
```

### When another window saved the draft meanwhile, the owner keeps theirs or takes the saved one

Taking the saved copy restores its name, steps and schedule together.
The unfinished step, source choices and prompt belong to the previous copy.

If the owner discards an edit just as another window keeps a newer
copy of that edit, the phone reports the conflict. Keeping the discard
requires that same target. Taking the saved edit leaves its copy on the
phone and closes the empty editor. The owner can resume the edit from
the original workflow. It can never fill a new workflow.

```quint
pure def canKeepMine(b: Builder): bool = D::canChoose(b.draft)

pure def keepMine(b: Builder): Builder = { ...b, draft: D::keepMine(b.draft) }

pure def canTakeSaved(b: Builder, steps: List[T::Step], name: int, when: S::When): bool =
  D::canChoose(b.draft) and not(Q::kept(b.save)) and T::shaped(steps) and 0 <= name and name <= maxName and S::wellFormed(when)

pure def takeSaved(b: Builder, steps: List[T::Step], name: int, when: S::When): Builder =
  { ...b, draft: D::takeSaved(b.draft), remoteOnly: false, steps: steps, name: name, when: when,
    discarding: false, choices: { ...b.choices, status: R::Idle },
    next: steps.foldl(b.next, (n, s) => if (s.id >= n) s.id + 1 else n),
    review: V::dismiss(V::revise(b.review)) }
```

### Discarding takes two taps, and clears the name, the steps, the schedule and which workflow the draft was for

A draft whose save is kept, or in conflict, cannot be discarded. A schedule
alone is enough to discard. The first tap keeps the fields intact. Confirmation clears the unfinished
step, its sources and the prompt as well. A fresh schedule starts at
the default time. An earlier field handle cannot edit the new draft.

```quint
pure def canDiscard(b: Builder): bool =
  b.open and not(Q::kept(b.save)) and b.draft.sync != D::Conflicted and (not(emptyDraft(b)) or b.workflow >= 1)

pure def discard(b: Builder): Builder =
  if (b.discarding) { ...changed(b.draft, b), steps: List(), name: 0, workflow: 0, version: 0,
    when: initial.when, choices: { ...b.choices, status: R::Idle } }
  else { ...b, discarding: true }
```

### Each write names its own number, and a write that failed can be told apart from a conflict

```quint
pure def alwaysAWriteIsNamed(b: Builder): bool = and {
  b.write >= 0, b.unwritable implies b.draft.sync == D::Edited,
}
```

### A write can fail and be tried again, and a draft can conflict with another window's

```quint
pure def sometimesAWriteFails(b: Builder): bool = b.unwritable and b.steps.length() >= 1

pure def sometimesTheDraftConflicts(b: Builder): bool = b.draft.sync == D::Conflicted and b.steps.length() >= 1
```

## Story: Save a workflow on the agent once

> As the owner, I want to see exactly what will be saved and confirm it,
> the agent to apply my save once, on the version I edited, and to be told
> when Alpha cannot tell whether it did.

When the kept workflow draft can be reviewed, Ask Alpha can press
Review workflow to open its normal save review. The agent can describe
that review by its fixed title and press Cancel to return to the same
kept draft. For a new manual or scheduled workflow made of supplied or composed text,
Ask Alpha can offer Save workflow for approval on the phone. That approval
names the exact kept draft, its trigger and the resident Workflows
destination. A scheduled trigger shows its selected days, local time and
time zone. The owner's save and resend dialogs show the same schedule.
The normal save is sent once, only from that same live review.
A missing answer leaves the save unconfirmed. The draft's name and schedule
stay private to the owner. Sending an unconfirmed request again remains
with the owner.

A save answer or receipt check clears only the copy sent. The phone
compares the held revision and the digest of the reviewed content before
removing the draft. A newer copy stays. Releasing a submission requires
the same receipt, even if another window used the same local number.

### Saving is reviewed on a named draft kept on the phone, with steps all offered, while no run of it is unfinished

```quint
pure def triggerOffered(b: Builder): bool = b.when.preset == S::Manual or b.schedules

pure def canReviewSave(b: Builder, unfinished: bool): bool =
  unlocked(b) and triggerOffered(b) and b.steps.length() >= 1 and b.name >= 1 and T::wellFormed(b.steps, b.catalog)
    and b.draft.sync == D::Kept and not(b.review.showing) and not(unfinished)

pure def reviewSave(b: Builder, unfinished: bool): Builder =
  { ...b, review: V::present(b.review), shown: b.draft.edits, discarding: false }

pure def canCancelSave(b: Builder): bool = b.review.showing

pure def cancelSave(b: Builder): Builder = { ...b, review: V::dismiss(b.review) }
```

### Confirming records the save of what was shown, on the version read, and sends it once

Before handing the save to the resident client, the phone reads back the
exact submission and checks the current agent, account and live review
again. A missing or replaced submission or a change of owner stops dispatch.
A late failure can leave only its own attempt unanswered.

```quint
pure def canConfirmSave(b: Builder, unfinished: bool): bool =
  b.offer.status == R::Loaded and V::canConfirm(b.review) and Q::canFile(b.save) and triggerOffered(b) and b.draft.sync == D::Kept and not(unfinished)

pure def confirmSave(b: Builder, unfinished: bool): Moved =
  val filed = Q::file(b.save)
  { state: { ...b, review: V::confirm(b.review), remoteOnly: false, save: Q::send(filed) },
    out: List(SaveWorkflow({ id: filed.attempt.id, workflow: b.workflow, version: b.version, revision: b.shown })) }
```

### A timed draft needs a current offer or an explicit switch to Manual before a new save

A missing offer blocks review and confirmation of a new timed save.
Switching to Manual keeps the name and steps. This leaves saved workflows
and the recovery of a save already sent alone.

```quint
pure def lawNoTimedEditsWithoutAnOffer(b: Builder, day: int, hour: int, minute: int, zone: int): bool =
  not(b.schedules) implies and {
    not(canToggleDay(b, day)),
    not(canSetTime(b, hour, minute)),
    not(canSetZone(b, zone)),
  }

pure def lawAnUnavailableScheduleHasAManualFallback(b: Builder, unfinished: bool): bool =
  (not(b.schedules) and b.when.preset != S::Manual) implies and {
    not(canReviewSave(b, unfinished)),
    not(canConfirmSave(b, unfinished)),
    unlocked(b) implies canSetPreset(b, S::Manual),
    unlocked(b) implies setPreset(b, S::Manual).when.preset == S::Manual,
    unlocked(b) implies setPreset(b, S::Manual).name == b.name,
    unlocked(b) implies setPreset(b, S::Manual).steps == b.steps,
  }
```

### The agent's answer settles the save: saved clears the draft, refused (a newer version, or an operation no longer offered) unlocks it

```quint
pure def canSaveAnswered(b: Builder, id: int): bool = Q::canAnswer(b.save, id)

pure def committed(save: Q::Request, b: Builder): Builder =
  { ...b, save: save, remoteOnly: false, steps: List(), name: 0, workflow: 0, version: 0, when: { ...b.when, preset: S::Manual, days: Set() },
    draft: { ...D::blank, edits: b.draft.edits + 1, carried: b.draft.edits + 1 }, unwritable: false,
    saved: b.saved + 1, open: false, choices: { ...b.choices, status: R::Idle }, review: V::dismiss(b.review) }

pure def saveAnswered(b: Builder, id: int, applied: bool): Builder =
  val answered = Q::answer(b.save, applied)
  if (applied and not(Q::kept(answered))) committed(answered, b) else { ...b, save: answered }
```

### A save with no answer stays kept, and is settled by the agent's record of it, or let go once checked

When the phone reopens a submitted draft, it treats the stored submission
as unanswered. **Check save** uses the original mutation, digest and compiler
revision. The local attempt number may change after a restart. Opening the
draft sends no save. Only the owner can release an unresolved save after
checking it, and releasing it clears only that owner's matching receipt.

When there is no record, the same save can be offered again only if
the compiler revision and the reviewed content still match. An edit
also requires the original workflow and version. A changed compiler,
a removed workflow or a changed version ends the offer. An unavailable
check or a different draft leaves the save unresolved.

```quint
pure def canSaveUnanswered(b: Builder, id: int): bool = Q::canAnswer(b.save, id)

pure def saveUnanswered(b: Builder, id: int): Builder = { ...b, save: Q::lose(b.save) }

pure def lawOnlyTheCurrentSaveCanLoseItsAnswer(b: Builder, id: int): bool =
  canSaveUnanswered(b, id) implies (b.save.live and b.save.attempt.id == id)

pure def canCheckSave(b: Builder): bool = Q::canCheck(b.save)

pure def checkSave(b: Builder): Moved =
  val asked = Q::check(b.save)
  { state: { ...b, save: asked }, out: List(ReadSaveRecord({ ticket: asked.record.ticket, id: asked.attempt.id })) }

pure def canSaveChecked(b: Builder, ticket: int): bool = Q::canChecked(b.save, ticket)

pure def saveChecked(b: Builder, ticket: int, ok: bool, found: bool, updated: bool): Builder =
  val after = Q::checked(b.save, ok, found, updated)
  if (ok and found) committed(after, b) else { ...b, save: after }

pure def canLetGo(b: Builder): bool = Q::canRelease(b.save) and not(b.review.showing)

pure def letGo(b: Builder): Moved =
  { state: { ...b, save: Q::release(b.save) },
    out: List(ReleaseSave({ owner: b.owner, id: b.save.attempt.id })) }
```

### A save offered again is confirmed again and sent under its own number

```quint
pure def canReviewResend(b: Builder): bool = b.open and b.offer.status == R::Loaded and Q::canResend(b.save) and not(b.review.showing)

pure def reviewResend(b: Builder): Builder = { ...b, review: V::present(b.review), shown: b.draft.edits }

pure def canConfirmResend(b: Builder): bool = b.offer.status == R::Loaded and V::canConfirm(b.review) and Q::canResend(b.save)

pure def lawAFailedOfferCannotAuthorizeASave(b: Builder, unfinished: bool): bool =
  b.offer.status == R::Failed implies and {
    not(canReviewSave(b, unfinished)), not(canConfirmSave(b, unfinished)),
    not(canReviewResend(b)), not(canConfirmResend(b)),
  }

pure def confirmResend(b: Builder): Moved =
  { state: { ...b, review: V::confirm(b.review), save: Q::resend(b.save) },
    out: List(SaveWorkflow({ id: b.save.attempt.id, workflow: b.workflow, version: b.version, revision: b.shown })) }

pure val eval_witness_canReviewResend = (
  ("ownerChanged", 1),
  ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false,
    List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("rename", 1),
  "keepDraft",
  ("draftKept", 1, WriteLanded, 1),
  ("reviewSave", false),
  ("confirmSave", false),
  ("saveUnanswered", 1),
  "checkSave",
  ("saveChecked", 1, true, false, false),
  "reviewResend",
)

pure val eval_witness_canConfirmResend = (
  ("ownerChanged", 1),
  ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false,
    List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("rename", 1),
  "keepDraft",
  ("draftKept", 1, WriteLanded, 1),
  ("reviewSave", false),
  ("confirmSave", false),
  ("saveUnanswered", 1),
  "checkSave",
  ("saveChecked", 1, true, false, false),
  "reviewResend",
  "confirmResend",
)
```

### The draft is never edited while its save is kept, and a save is kept honestly

Discovered by the proof: every save after the first has its own number;
without it, one save could be counted twice, and a review shown is always
of a named draft.

```quint
pure def alwaysAKeptSaveLocksTheDraft(b: Builder): bool = and {
  Q::sound(b.save), b.saved >= 0, b.saved <= b.save.attempt.id,
  (b.save.attempt.outcome == A::Planned) == (b.save.attempt.id == 0),
  (b.save.attempt.outcome != A::Confirmed and b.save.attempt.id >= 1) implies b.saved < b.save.attempt.id,
  Q::kept(b.save) implies (b.steps.length() >= 1 and b.name >= 1),
  b.review.showing implies (b.open and b.steps.length() >= 1 and b.name >= 1 and b.shown == b.draft.edits and b.save.attempt.outcome != A::Sent),
}

pure def stepAKeptSaveFreezesTheDraft(before: Builder, via: str, after: Builder): bool =
  (Q::kept(before.save) and Q::kept(after.save))
    implies (after.steps == before.steps and after.name == before.name and after.workflow == before.workflow and S::same(after.when, before.when)
      and after.draft.edits == before.draft.edits)
```

### Each save is applied at most once: a draft is cleared once per save the agent applied

A confirmed save clears the editor without scheduling a write of an empty
draft. The phone removes only the matching submission and the matching
draft revision and content. A different copy stays available on reopening.
If cleanup stopped after removing the draft, the phone checks the original
mutation with the agent before clearing the leftover submission. A failed
read, a missing confirmation or a replacement leaves the submission alone.

```quint
pure def stepASaveIsAppliedOnce(before: Builder, via: str, after: Builder): bool =
  after.saved != before.saved implies and {
    after.saved == before.saved + 1, after.save.attempt.outcome == A::Confirmed,
    after.draft.sync == D::Kept, not(after.unwritable),
    before.save.attempt.outcome == A::Sent, after.save.attempt.id == before.save.attempt.id,
  }
```

### The agent is asked to save only a confirmed review, of the draft as it was shown and the version read, once when first confirmed and once per confirmed resend

```quint
pure def stepASaveIsSentOnlyWhenConfirmed(before: Builder, via: str, after: Builder, out: List[Effect]): bool =
  out.every(e => match e {
    | SaveWorkflow(s) => s.id == after.save.attempt.id and after.save.live and V::canConfirm(before.review)
        and s.revision == before.draft.edits and s.workflow == before.workflow and s.version == before.version
        and (via == "confirmSave" or via == "confirmResend")
    | KeepDraft(k) => via == "keepDraft" and k.write == after.write and k.owner == after.owner
    | _ => true
  })
```

### A save can be applied, lost and found, offered again, or refused, and a saved workflow can be edited

```quint
pure def sometimesASaveIsApplied(b: Builder): bool = b.saved >= 1 and b.steps.length() == 0

pure def sometimesALostSaveIsFound(b: Builder): bool = b.saved >= 1 and b.save.record.status == R::Loaded

pure def sometimesASaveIsOfferedAgain(b: Builder): bool = b.save.offered and b.steps.length() >= 1

pure val eval_witness_sometimesASaveIsOfferedAgain = (
  ("ownerChanged", 1),
  ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false,
    List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("rename", 1),
  "keepDraft",
  ("draftKept", 1, WriteLanded, 1),
  ("reviewSave", false),
  ("confirmSave", false),
  ("saveUnanswered", 1),
  "checkSave",
  ("saveChecked", 1, true, false, false),
)

pure def sometimesASaveIsRefused(b: Builder): bool = b.save.attempt.outcome == A::Refused and not(b.save.offered) and b.steps.length() >= 1

pure def sometimesASavedWorkflowIsEdited(b: Builder): bool = b.workflow >= 1 and b.save.live and b.version >= 1

pure def sometimesASaveIsLetGo(b: Builder): bool = b.save.attempt.outcome == A::Unknown and b.steps.length() >= 1

pure val eval_witness_sometimesASaveIsApplied = (
  ("ownerChanged", 1), ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false, List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("reviewSave", false), ("confirmSave", false), ("saveAnswered", 1, true)
)

pure val eval_witness_sometimesALostSaveIsFound = (
  ("ownerChanged", 1), ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false, List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("reviewSave", false), ("confirmSave", false), ("saveUnanswered", 1), "checkSave", ("saveChecked", 1, true, true, false)
)

pure val eval_witness_sometimesASaveIsRefused = (
  ("ownerChanged", 1), ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false, List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("reviewSave", false), ("confirmSave", false), ("saveAnswered", 1, false)
)

pure val eval_witness_sometimesASavedWorkflowIsEdited = (
  ("ownerChanged", 1), ("openBuilder", 1, 1, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false, List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("reviewSave", false), ("confirmSave", false)
)

pure val eval_witness_canCancelSave = (
  ("ownerChanged", 1), ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false, List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("reviewSave", false), "cancelSave"
)

pure val eval_witness_sometimesASaveIsLetGo = (
  ("ownerChanged", 1),
  ("openBuilder", 0, 0, false),
  ("offerRead", 1, true, true, true, true, true, true, false, false, false,
    List({ op: T::SuppliedText, id: 1, source: 0, text: 5, items: 0, span: T::FixedDates, days: 1 }), 1, S::daily(0)),
  ("rename", 1),
  "keepDraft",
  ("draftKept", 1, WriteLanded, 1),
  ("reviewSave", false),
  ("confirmSave", false),
  ("saveUnanswered", 1),
  "checkSave",
  ("saveChecked", 1, false, false, false),
  "letGo",
)
```

## Story: Keep the builder to its owner and through a restart

> As the owner, I want my draft and a save on its way to survive Alpha
> restarting, and nothing of mine shown to whoever signs in next.

### A restart closes the builder and keeps the draft and its save

Closing the builder retires its outstanding reads. If the owner opened
a saved workflow and made no edit or submission, closing it or restarting
releases that view without occupying a draft slot. A restored draft or
a held save survives either event.

```quint
pure def untouchedView(b: Builder): bool =
  b.remoteOnly and not(Q::kept(b.save)) and b.draft.sync == D::Kept

pure def canCloseBuilder(b: Builder): bool = b.open

pure def closeBuilder(b: Builder): Builder =
  val closed = { ...b, open: false, offer: { ...b.offer, status: R::Idle },
    choices: { ...b.choices, status: R::Idle }, discarding: false, review: V::dismiss(b.review) }
  if (untouchedView(b)) { ...closed, workflow: 0, version: 0, remoteOnly: false,
    name: 0, steps: List(), when: initial.when } else closed

pure def restart(b: Builder): Builder = {
  ...closeBuilder(b),
  save: Q::restart(b.save), draft: if (b.draft.sync == D::Saving) D::keepMine(b.draft) else b.draft,
}
```

### When another owner signs in, the builder shows that owner's own slot, and a save of the previous owner is let go

The previous owner's draft stays in their slot on the phone.

```quint
pure def canOwnerChanged(b: Builder, owner: int): bool = owner != b.owner and owner >= 0

pure def ownerChanged(b: Builder, owner: int): Builder =
  { ...initial, owner: owner, write: b.write, save: Q::abandon(b.save), saved: b.saved,
    offer: { ...b.offer, status: R::Idle }, choices: { ...b.choices, status: R::Idle } }
```

### A kept save is let go only when the agent answered, its record was read, the owner let it go, or its owner signed out

```quint
pure def stepAKeptSaveIsLetGoOnlyWhenSettled(before: Builder, via: str, after: Builder): bool =
  (Q::kept(before.save) and not(Q::kept(after.save)))
    implies (via == "saveAnswered" or via == "saveChecked" or via == "letGo" or via == "ownerChanged")
```

### The draft's steps change only by the owner's own edits, a draft the owner used, a saved copy the owner took, the workflow loaded, or a save applied

Leaving an unedited remote view clears only the loaded steps. Local
edits and unresolved submissions keep their contents.

```quint
pure def stepStepsChangeOnlyByTheOwner(before: Builder, via: str, after: Builder): bool =
  after.steps != before.steps implies
    (via == "addStep" or via == "removeStep" or via == "useGenerated" or via == "takeSaved" or via == "discard"
      or via == "offerRead" or via == "saveAnswered" or via == "saveChecked" or via == "ownerChanged"
      or ((via == "closeBuilder" or via == "restart") and untouchedView(before) and emptyDraft(after) and after.workflow == 0))
```

## Story: Keep an imported workflow draft

> As the owner, I want an unsaved workflow draft held in the device import slot
> to appear when I next open a new workflow: once, never over a draft I wrote
> since, and never lost in the move.

### An imported workflow draft comes in once, only while none is kept, and its slot clears only after the kept draft reads back

The connection plugin's encrypted slot `workflow-draft:v1:` followed by the
SHA-256 of the JSON `[origin, owner, agent]` of the resident session may hold
one unsaved workflow draft per agent. When the draft builder opens on the
phone, that slot is read. A draft for this session whose steps parse as a phone
workflow is kept as the builder's draft only when the phone keeps no draft of
its own: a draft written since wins, and the imported draft waits in its slot
until none is kept. A name longer than the builder's 80 characters stays in
that import slot. A draft whose save was sent and not yet seen answered comes
in with that save kept under its own mutation id, so the first thing offered
is asking the agent for it, never a second save.
The phone writes and verifies that receipt before copying the submitted draft.
After an interruption it fills in only the missing half when the saved draft
matches byte for byte or the receipt matches the mutation, digest and compiler.
A failed read cannot establish an empty slot. Once the copy and any
submission read back, the phone records the digest of the original slot
for this owner. Only after that digest reads back can it clear the matching
slot. If clearing fails, the phone can retry cleanup without importing that
copy again, even after the owner saved it. Different contents need their
own check. An unreadable draft is never cleared.
The draft is taken in only while the agent's phone catalog can be read,
since a draft is kept with the compiler revision it is saved under. A development browser build
never holds an import slot, so nothing moves there.

```quint
type ImportedDraft = NoImportedDraft | UnreadableImportedDraft | ImportedDraftHeld | ImportedSaveSent

pure def importedDraftAccepted(imported: ImportedDraft, kept: bool, recorded: bool): bool =
  not(kept) and not(recorded) and (imported == ImportedDraftHeld or imported == ImportedSaveSent)

pure def importedDraftSlotClears(imported: ImportedDraft, readBack: bool): bool =
  (imported == ImportedDraftHeld or imported == ImportedSaveSent) and readBack

pure def importedSaveKept(imported: ImportedDraft, kept: bool, recorded: bool): bool =
  importedDraftAccepted(imported, kept, recorded) and imported == ImportedSaveSent

pure val importedValues = Set(NoImportedDraft, UnreadableImportedDraft, ImportedDraftHeld, ImportedSaveSent)
pure val readBackValues = Set(true, false)

pure def lawADraftWrittenSinceIsNeverReplaced(imported: ImportedDraft): bool =
  not(importedDraftAccepted(imported, true, false)) and not(importedDraftAccepted(imported, true, true))

pure def lawAnImportedDraftCannotReturnAfterSaving(imported: ImportedDraft): bool =
  not(importedDraftAccepted(imported, false, true)) and not(importedSaveKept(imported, false, true))

pure def lawAnUnreadableDraftStaysInItsSlot(readBack: bool): bool =
  not(importedDraftSlotClears(UnreadableImportedDraft, readBack))

pure def lawTheSlotClearsOnlyOnceTheDraftReadsBack(imported: ImportedDraft): bool =
  not(importedDraftSlotClears(imported, false))
```
