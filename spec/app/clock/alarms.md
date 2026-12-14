# Alarms

Alpha's alarms: create, edit, toggle, delete with an Undo window, ring on time,
snooze, dismiss, auto-silence into a missed state, recover across restarts, and
sync with the resident agent.

## Story: Manage my alarms

> As the owner, I want to create, edit, enable, disable, and undoably delete
> alarms, with valid wall times, repeat days, and snooze durations.

In the launcher, Ask Alpha can press **Alarm sound** or **Snooze duration**
to open that chooser on the current draft. Filling either field with a
displayed choice selects it directly. Closing the chooser keeps the
current selection. None of these actions saves the alarm.

In the packaged Clock renderer, Ask Alpha can open Alarms and describe the new
draft by its fixed New alarm title. It can fill Alarm label, Alarm sound
and Snooze duration. It can also press either chooser in the new draft
to open its options, and select a visible option from the open sound or
snooze picker. A selection returns to the same draft and shows the chosen
value. **Close Alarm sound** and **Close Snooze duration** return to the
same draft with the original choice. Closing either picker retires its
controls, even if the owner opens it again. Ask Alpha can press the hour
and minute controls and switch AM or PM when the 12-hour control is shown.
The hour and minute wrap independently,
and the same draft must show the exact new time before a press is confirmed.
The draft also lets Ask Alpha toggle individual repeat days or apply
Weekdays, Weekends, Every day or One-time. Ask Alpha confirms the change
when the same draft shows the chosen preset or the new state of the day.
Any change to the selected days retires the earlier offer. Ask Alpha can also
toggle Vibrate and confirm the new setting in the same unsaved draft. This
choice changes the draft without vibrating the phone. Ask Alpha can cancel
the draft.
In native Android Clock, **Snooze duration** opens a chooser over the
unsaved alarm. It shows the selected duration among 5m, 10m, 15m, 20m and
30m. Back or **Close snooze duration** returns without changing the draft.
A choice confirms once that duration appears in the same editor. Closing
the chooser retires all its controls, even if reopened immediately.
**Mute alarm sound** sets the draft to Silent. The owner chooses a sound
in the system picker, previews the sound, saves the alarm and grants
permissions. Ask Alpha can open a saved alarm in native Clock. **Edit alarm**
opens the only saved alarm. With several alarms, **Edit alarm in row 2**
uses the position in the full list. Clock requires the same fully visible
row, clear of the dock, and confirms the editor for that saved revision.
The offer omits names, times and identifiers. Opening the editor leaves
the saved alarm and its schedule unchanged.

In the packaged Clock renderer, Ask Alpha can open a loaded, idle saved
alarm for editing from its fully visible row.
When more than one alarm is idle, use **Edit alarm in row 2** or the row's
position in the full displayed alarm order. A single idle alarm keeps
**Edit alarm**. Scrolling keeps the row numbers. Clock rechecks that the
same row is fully visible in the same position before opening it. The
offer keeps saved titles and times private. Clock confirms when the same
opening shows the selected saved revision, with the saved alarm unchanged.
On a loaded saved alarm that is neither ringing nor snoozed, Ask Alpha can
toggle Vibrate while the other draft fields match the saved alarm. It confirms
the new setting in the same mounted editor for the same saved revision.
While the other draft fields match the saved alarm, Ask Alpha can also use
the fully visible hour and minute buttons and the AM or PM button when
shown. It confirms after the same editor displays the requested step for
that saved revision. Each step retires the earlier offer. The owner can
discard or save these draft edits. Ask Alpha can press Cancel and return
to the same Alarms tab when all draft fields match the saved alarm. When
the editor has unsaved changes, Ask Alpha asks the owner to discard those
changes. Declining keeps the draft open. Approval applies only to that
mounted editor and its exact draft. Further editing or closing the editor
retires the approval. Clock confirms the return to Alarms with the same
saved alarm unchanged. The signed offer and the approval card keep the
alarm's title and field values private.

In the launcher and packaged Clock, Ask Alpha can fill **Alarm label**
on a loaded, idle saved alarm after the owner reviews the replacement.
The screen description leaves out both the saved label and the draft text.
The review shows the proposed text. An empty replacement asks explicitly
to clear the draft label. The replacement must fit the single-line
field's limit of 200 UTF-16 code units.
Approval covers the exact draft in that opening of the saved alarm.
Editing a field, even to change it back, or reopening the editor retires
the approval. Clock confirms the replacement only when the same field
and draft show the new text and the saved revision is unchanged. The
edit leaves every other setting, the saved alarm and its schedule alone.
The owner chooses whether to save a label change.

In the launcher and the packaged Clock renderer, Ask Alpha can save a
change to the time alone after the owner approves. The alarm must be off
and idle with no missed ring. Approval covers one exact draft and saved
revision. Editing again or opening another alarm retires it.
Clock confirms after reading the changed revision back
from its local storage and returning to Alarms. The saved alarm stays off
and has no scheduled ring. The review shows what Save does and keeps the
alarm's title and time private.

### Alarms are bounded and keep valid wall times, repeat masks, snooze lengths, and ringing phases

```quint
import undo as U from "../../kit/undo"

type Phase = Idle | Ringing | Snoozed
type Alarm = {
  id: int, hour: int, minute: int, daysMask: int, enabled: bool,
  snoozeMinutes: int, vibrate: bool, phase: Phase, fireAt: int,
  snoozeUntil: int, missed: bool, revision: int,
}
type Alarms = {
  issued: int, items: List[Alarm], hidden: Alarm, hasHidden: bool, undo: U::Undo,
}

pure val maxAlarms = 64
pure val undoWindow = 5000
pure val ringTimeout = 600000
pure val minSnooze = 1
pure val maxSnooze = 60

pure val noAlarm: Alarm = {
  id: 0, hour: 0, minute: 0, daysMask: 0, enabled: false,
  snoozeMinutes: defaultSnooze, vibrate: true, phase: Idle, fireAt: 0,
  snoozeUntil: 0, missed: false, revision: 0,
}

pure val initial: Alarms = {
  issued: 0, items: List(), hidden: noAlarm, hasHidden: false, undo: U::free,
}

pure def validWall(hour: int, minute: int, daysMask: int, snoozeMinutes: int): bool =
  0 <= hour and hour <= 23 and 0 <= minute and minute <= 59
    and 0 <= daysMask and daysMask <= 127
    and minSnooze <= snoozeMinutes and snoozeMinutes <= maxSnooze

pure def validAlarm(a: Alarm): bool =
  a.id > 0 and validWall(a.hour, a.minute, a.daysMask, a.snoozeMinutes)
    and a.fireAt >= 0 and a.snoozeUntil >= 0 and a.revision >= 0
    and (not(a.enabled) implies a.phase == Idle)
    and (a.phase == Snoozed implies a.snoozeUntil > 0)

pure def hasAlarm(items: List[Alarm], id: int): bool = items.some(a => a.id == id)

pure def uniqueIds(items: List[Alarm]): bool =
  items.every(a => items.select(b => b.id == a.id).length() == 1)

pure def alarmOf(items: List[Alarm], id: int): Alarm =
  items.select(a => a.id == id).nthOr(0, noAlarm)

pure def dueAtOf(a: Alarm): int =
  if (a.phase == Snoozed) a.snoozeUntil else a.fireAt

pure val idValues = Set(1, 2)
pure val hourValues = Set(6, 7)
pure val minuteValues = Set(0, 30)
pure val daysMaskValues = Set(0, 62)
pure val snoozeMinutesValues = Set(5, defaultSnooze)
pure val fireAtValues = Set(1000, 2000)
pure val nextFireAtValues = Set(700000, 900000)
pure val nowValues = Set(500, 1000, 2000, 6000, 7000, 602000)
pure val nextIssuedValues = Set(2, 3)
pure val syncedValues = Set(
  List(),
  List({ id: 1, hour: 7, minute: 30, daysMask: 62, enabled: true, snoozeMinutes: defaultSnooze, vibrate: true, phase: Idle, fireAt: 1000, snoozeUntil: 0, missed: false, revision: 1 })
)
```

### Ask Alpha can review a saved alarm only while it is idle and its settings are loaded

A saved alarm needs its own stored label and sound before Ask Alpha can
offer an edit. A stored empty label is valid. If either setting is
missing or the sound is unknown, Clock can show defaults. They do not
count as saved settings, even after a timestamp change or a restart.
If sync returns those defaults with the same alarm revision and
timestamp, Clock still treats the settings as incomplete. The owner
can save both fields by hand, even with the default values.
Losing the settings retires the offer, even if they return with the
same values.

```quint
pure val alarmLabelUnits = 200
pure def savedAlarmReady(phase: Phase, hasSettings: bool): bool =
  phase == Idle and hasSettings
pure def lawMissingSettingsRetireTheOffer(phase: Phase): bool =
  not(savedAlarmReady(phase, false))
pure def lawOnlyIdleAlarmsWithSettingsAreReady(phase: Phase): bool =
  savedAlarmReady(phase, true) == (phase == Idle)
```

### A new alarm snoozes for ten minutes until the owner picks another length

```quint
pure val defaultSnooze = 10
```

### Creating an alarm assigns the next id and schedules it enabled when under the limit

```quint
pure val weight_create = 4

pure def canCreate(s: Alarms, hour: int, minute: int, daysMask: int, snoozeMinutes: int, fireAt: int): bool =
  s.items.length() < maxAlarms and validWall(hour, minute, daysMask, snoozeMinutes) and fireAt > 0
    and (s.hasHidden implies s.hidden.id != s.issued + 1)

pure def create(s: Alarms, hour: int, minute: int, daysMask: int, snoozeMinutes: int, vibrate: bool, fireAt: int): Alarms =
  val nextId = s.issued + 1
  val created = {
    id: nextId, hour: hour, minute: minute, daysMask: daysMask, enabled: true,
    snoozeMinutes: snoozeMinutes, vibrate: vibrate, phase: Idle, fireAt: fireAt,
    snoozeUntil: 0, missed: false, revision: 1,
  }
  { ...s, issued: nextId, items: s.items.append(created) }
```

### Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision

Editing keeps the alarm's on or off setting. Standalone Clock shows that an
alarm which is off will stay off. Before Save or Delete, it checks that the
alarm in the list and in local storage still matches the one the owner
opened. If it changed, disappeared or cannot be written, Clock keeps the
draft open, explains the problem and leaves the schedule alone.

```quint
pure def canUpdate(s: Alarms, id: int, hour: int, minute: int, daysMask: int, snoozeMinutes: int, fireAt: int): bool =
  hasAlarm(s.items, id) and validWall(hour, minute, daysMask, snoozeMinutes) and fireAt >= 0

pure def update(s: Alarms, id: int, hour: int, minute: int, daysMask: int, snoozeMinutes: int, vibrate: bool, fireAt: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else { ...a, hour: hour, minute: minute, daysMask: daysMask, snoozeMinutes: snoozeMinutes,
        vibrate: vibrate, phase: Idle, fireAt: if (a.enabled) fireAt else 0, snoozeUntil: 0, missed: false,
        revision: a.revision + 1 }) }
```

### Toggling an alarm enables it for its next fire time or disables it cleanly to idle

```quint
pure def canToggle(s: Alarms, id: int, on: bool, fireAt: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).enabled != on and (on implies fireAt > 0)

pure def toggle(s: Alarms, id: int, on: bool, fireAt: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else { ...a, enabled: on, phase: Idle, fireAt: if (on) fireAt else 0,
        snoozeUntil: 0, missed: false, revision: a.revision + 1 }) }
```

### Deleting an alarm holds it for a five-second Undo window before committing removal

Deleting a second alarm while an earlier deletion is still held commits the earlier deletion and holds the newer one.

```quint
pure def canRequestDelete(s: Alarms, id: int, now: int): bool =
  hasAlarm(s.items, id) and now >= 0

pure def requestDelete(s: Alarms, id: int, now: int): Alarms =
  val target = alarmOf(s.items, id)
  { ...s, items: s.items.select(a => a.id != id), hidden: target, hasHidden: true, undo: U::hold(now, undoWindow) }

pure def canUndoDelete(s: Alarms, now: int): bool =
  s.hasHidden and U::canUndo(s.undo, now) and s.items.length() < maxAlarms and not(hasAlarm(s.items, s.hidden.id))

pure def undoDelete(s: Alarms, now: int): Alarms =
  { ...s, items: s.items.append(s.hidden), hidden: noAlarm, hasHidden: false, undo: U::undo(s.undo) }

pure def canCommitDelete(s: Alarms, now: int): bool =
  s.hasHidden and U::canRelease(s.undo, now)

pure def commitDelete(s: Alarms, now: int): Alarms =
  { ...s, hidden: noAlarm, hasHidden: false, undo: U::release(s.undo) }

pure def stepUndoRestoresDeleted(before: Alarms, via: str, after: Alarms): bool =
  via == "undoDelete" implies (before.hasHidden and not(after.hasHidden) and hasAlarm(after.items, before.hidden.id))
```

## Story: Ring, snooze, dismiss, and recover alarms

> As the owner, I want an enabled alarm to ring only at or after its due time,
> snooze for its configured duration, disable a one-off alarm on dismiss while
> advancing a repeating alarm, and surface missed alarms cleanly.

A notification acts only on the named occurrence in the active owner's
Clock. Snooze or Dismiss saves that decision and the pending sync together
before stopping the alert. If saving fails, the alert stays available.
An open Clock picks up the decision even offline, keeps an unfinished
edit and ignores an older reply for the previous occurrence.

### An enabled alarm rings only once its scheduled or snoozed time has come

```quint
pure val weight_trigger = 4

pure def canTrigger(s: Alarms, id: int, now: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).enabled and alarmOf(s.items, id).phase != Ringing
    and dueAtOf(alarmOf(s.items, id)) > 0 and now >= dueAtOf(alarmOf(s.items, id))

pure def trigger(s: Alarms, id: int, now: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else { ...a, phase: Ringing, fireAt: now, snoozeUntil: 0, missed: false }) }

pure def stepTriggerOnlyAtOrAfterDue(before: Alarms, via: str, after: Alarms): bool =
  via == "trigger" implies before.items.some(a => a.enabled and a.phase != Ringing and dueAtOf(a) > 0)
```

### Snoozing a ringing alarm schedules it for its snooze duration in the future

An Android request to snooze or dismiss must identify one eligible
occurrence. The label and time, when supplied, must both match. A
different alarm ringing does not substitute for the requested one.
Only a ringing alarm can be snoozed. Dismiss also works while snoozed.
Neither action consumes a future idle alarm.

```quint
pure val weight_snooze = 3

pure def canSnooze(s: Alarms, id: int, now: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).phase == Ringing and now > 0

pure def snooze(s: Alarms, id: int, now: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else { ...a, phase: Snoozed, snoozeUntil: now + a.snoozeMinutes * 60000, revision: a.revision + 1 }) }
```

### Dismissing disables a one-off alarm and advances a repeating alarm to its next occurrence

```quint
pure val weight_dismiss = 4

pure def canDismiss(s: Alarms, id: int, nextFireAt: int, now: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).phase != Idle and now >= 0
    and (alarmOf(s.items, id).daysMask > 0 implies nextFireAt > now)

pure def dismiss(s: Alarms, id: int, nextFireAt: int, now: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else if (a.daysMask == 0)
        { ...a, enabled: false, phase: Idle, fireAt: 0, snoozeUntil: 0, missed: false, revision: a.revision + 1 }
      else
        { ...a, enabled: true, phase: Idle, fireAt: nextFireAt, snoozeUntil: 0, missed: false, revision: a.revision + 1 }) }

pure def stepDismissOneOffDisables(before: Alarms, via: str, after: Alarms): bool =
  via == "dismiss" implies after.items.every(a =>
    (before.items.some(b => b.id == a.id and b.phase != Idle and b.daysMask == 0) and a.phase == Idle)
      implies not(a.enabled))
```

### A ringing alarm that goes unanswered for ten minutes auto-silences and is marked missed

```quint
pure val weight_autoSilence = 3

pure def canAutoSilence(s: Alarms, id: int, nextFireAt: int, now: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).phase == Ringing
    and now >= alarmOf(s.items, id).fireAt + ringTimeout
    and (alarmOf(s.items, id).daysMask > 0 implies nextFireAt > now)

pure def autoSilence(s: Alarms, id: int, nextFireAt: int, now: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else if (a.daysMask == 0)
        { ...a, enabled: false, phase: Idle, fireAt: 0, snoozeUntil: 0, missed: true, revision: a.revision + 1 }
      else
        { ...a, enabled: true, phase: Idle, fireAt: nextFireAt, snoozeUntil: 0, missed: true, revision: a.revision + 1 }) }

pure def canAckMissed(s: Alarms, id: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).missed

pure def ackMissed(s: Alarms, id: int): Alarms =
  { ...s, items: s.items.listMap(a => if (a.id != id) a else { ...a, missed: false }) }
```

### Reopening after a restart clears pending Undo and settles timed-out rings and missed alarms without double-firing

Timed-out repeating alarms settle to `Idle` with `fireAt: 0` so they never double-fire on restart; `reschedule` arms their next future fire time while preserving `missed`.

```quint
pure def timedOutAt(a: Alarm, now: int): bool =
  (a.phase == Ringing and now >= a.fireAt + ringTimeout)
    or (a.enabled and a.phase != Ringing and dueAtOf(a) > 0 and now >= dueAtOf(a) + ringTimeout)

pure def reopen(s: Alarms, now: int): Alarms =
  { ...s, hidden: noAlarm, hasHidden: false, undo: U::free,
    items: s.items.listMap(a =>
      if (timedOutAt(a, now))
        { ...a, enabled: a.daysMask > 0, phase: Idle, fireAt: 0, snoozeUntil: 0, missed: true }
      else a) }

pure def canReschedule(s: Alarms, id: int, nextFireAt: int, now: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).enabled and alarmOf(s.items, id).daysMask > 0
    and alarmOf(s.items, id).phase == Idle and alarmOf(s.items, id).fireAt == 0
    and now >= 0 and nextFireAt > now

pure def reschedule(s: Alarms, id: int, nextFireAt: int, now: int): Alarms =
  { ...s, items: s.items.listMap(a =>
      if (a.id != id) a
      else { ...a, fireAt: nextFireAt }) }
```

### An alarm waiting to ring moves to its wall time in the phone's new time zone

An alarm is set for a time of day. When the phone's time zone changes, or an
alarm arrives with a ring time worked out in another zone, the phone works its
next ring time out again where it now is. On a first upgrade with no previous
time zone to compare, the phone keeps the saved deadline. After that it
remembers its zone, including across a restart. Receiving the same schedule
again keeps its new local deadline. On the standalone phone, each owner's
Clock remembers the last time zone seen on a full read and checks it again
when Clock opens, Android restores alarms, or an alarm reaches its receiver.
Clock remembers the last zone change it saw on the phone, with its time and
no account details. If an owner's Clock was unavailable then, the next
verified check moves alarms that were still waiting at the change. A moved
deadline already reached follows the usual ring or missed rules. An alarm
already due at the change keeps its deadline. A notification action for a
single alarm cannot mark the rest as moved. An unchanged idle schedule from the
agent cannot undo a local move, silence the occurrence now ringing, or
revive a missed one-time alarm. A ringing or snoozed alarm
keeps its time, and one whose time has already come rings. A time of day the clocks skip
that night rings as much later as they skip, as Android's alarm scheduler and
the resident agent ring it.

```quint
pure def canRezone(s: Alarms, id: int, fireAt: int, now: int): bool =
  hasAlarm(s.items, id) and alarmOf(s.items, id).enabled and alarmOf(s.items, id).phase == Idle
    and now >= 0 and alarmOf(s.items, id).fireAt > now and fireAt > now
    and fireAt != alarmOf(s.items, id).fireAt

pure def rezone(s: Alarms, id: int, fireAt: int, now: int): Alarms =
  { ...s, items: s.items.listMap(a => if (a.id != id) a else { ...a, fireAt: fireAt }) }
```

### Syncing from the resident agent admits only valid, unique, bounded alarm lists

The phone waits to replace its alarm list from the resident agent while a
deletion is held for Undo. A malformed live alarm invalidates the
snapshot. Neither a read nor a write receipt may replace the owner's
schedule or clear a pending edit with such a snapshot. When an older
installation has no sync metadata, matching its saved alarms by their
original IDs keeps their scheduled times on the first sync.

```quint
pure def canApplySync(s: Alarms, synced: List[Alarm], nextIssued: int): bool =
  not(s.hasHidden) and synced.length() <= maxAlarms and synced.every(a => validAlarm(a)) and uniqueIds(synced)
    and nextIssued >= s.issued and synced.every(a => a.id <= nextIssued)

pure def applySync(s: Alarms, synced: List[Alarm], nextIssued: int): Alarms =
  { issued: nextIssued, items: synced, hidden: noAlarm, hasHidden: false, undo: U::free }
```

### A deletion on either side stays deleted through a sync, and the phone remembers the newest 128 deletions as the agent does

The phone merges the alarms and timers deleted on the phone with those the
agent deleted by the kit's merge rules (`spec/kit/merge.md`), the rules the
agent merges by, so what each sync carries stays small. The phone keeps the
agent's newest deletions ahead of older history and reserves room for its own
deletions that the agent has not acknowledged. An ordinary push carries only
those outstanding deletions, so an unrelated edit cannot displace the agent's
newer deletions with old history. If the agent sends a record the phone still
remembers deleting, the phone sends that deletion again. If the agent has lost its snapshot, the
phone also sends the deletions it remembers to restore it.

```quint
import merge as M from "../../kit/merge"

pure def deletionsToSend(phone: List[str], pending: List[str], records: List[str]): List[str] =
  M::remembered(phone.select(id => records.includes(id)), pending)

pure def sentDeletions(restore: bool, phone: List[str], pending: List[str]): List[str] =
  if (restore) phone else pending

pure def deletedAfterSync(phone: List[str], agent: List[str], pending: List[str]): List[str] =
  val history = phone.select(id => not(agent.includes(id))).concat(agent)
  M::remembered(history.select(id => not(pending.includes(id))), pending)
```

### Safety invariants hold in every reachable state

```quint
pure def alwaysValidAlarmTimes(s: Alarms): bool =
  s.issued >= 0 and s.items.every(a => validAlarm(a) and a.id <= s.issued)
    and (s.hasHidden implies (validAlarm(s.hidden) and s.hidden.id <= s.issued))

pure def alwaysUniqueIds(s: Alarms): bool =
  uniqueIds(s.items) and (s.hasHidden implies not(hasAlarm(s.items, s.hidden.id)))

pure def alwaysBoundedCount(s: Alarms): bool = s.items.length() <= maxAlarms

pure def alwaysDisabledAlarmNeverRings(s: Alarms): bool =
  s.items.every(a => not(a.enabled) implies a.phase == Idle)

pure def alwaysRingingOnlyWhenEnabled(s: Alarms): bool =
  s.items.every(a => a.phase == Ringing implies a.enabled)

pure def alwaysSnoozedHasFutureTarget(s: Alarms): bool =
  s.items.every(a => a.phase == Snoozed implies a.snoozeUntil > 0)
```

### Ringing, snoozing, missing, repeating dismissal, and undoable delete are reachable, and ringing settles

```quint
pure def sometimesRinging(s: Alarms): bool = s.items.some(a => a.phase == Ringing)

pure def sometimesSnoozed(s: Alarms): bool = s.items.some(a => a.phase == Snoozed)

pure def sometimesMissed(s: Alarms): bool = s.items.some(a => a.missed)

pure def sometimesRepeatingDismissed(s: Alarms): bool =
  s.items.some(a => a.daysMask > 0 and a.enabled and a.phase == Idle and a.revision >= 2)

pure def sometimesDeletedAndUndone(s: Alarms): bool = s.undo.holding == U::Undone and s.items.length() > 0

pure def leadsToRingingSettles(s: Alarms, later: Alarms): bool =
  s.items.some(a => a.phase == Ringing) implies later.items.every(a => a.phase != Ringing)

pure val fair_dismiss = "weak"
pure val fair_autoSilence = "weak"
```
