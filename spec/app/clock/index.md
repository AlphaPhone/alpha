# Clock

Alpha's built-in Clock: [World Clock](./world.md), [Alarms](./alarms.md),
[Timers](./timers.md) and [Stopwatch](./stopwatch.md), in that order.
The renderer opens on World, the first of its tabs. This spec covers
navigation between the four tabs, the editor or picker over them, Back
priority, and the ringing alert priority between alarms and timers. A new
timer is set on a page of its own that takes the whole screen, with Back at
the left of its header; the alarm editor and the city picker open over the
tabs.

In the renderer, alarms, timers and cities live with the resident agent.
The owner can also ask the agent to change them. Alpha reads them on launch,
when it comes back to the front, and after each Ask Alpha turn, typed or
spoken, that ran a Clock action, so a timer cancelled in chat or by Talk
leaves Home and Clock at once.

Before Clock has its first answer, it shows its row of tabs, never a blank
screen.

## Story: Move between Clock tabs and sheets

> As the owner, I want Clock to open on World Clock, switch cleanly between
> World Clock, Alarms, Timers and Stopwatch, open one editor at a time, and
> have Back close it before leaving Clock.

Signed native Clock restores its saved tab on an ordinary launch and
defaults to Alarms when none is saved. A request for a specific tab
opens that tab. Clock keeps device-only data separate from the active
account. The initial state below describes the renderer.

Returning from Home or rotating the phone keeps the unfinished alarm,
snooze choice, timer setup or Add city search in the same native Clock
task. A ringtone choice applies only to the alarm draft that opened the
picker. Changing storage or losing the selected account session ends
these visits. After the process ends, Clock restores saved records and
the selected tab for the storage it opens. Unfinished work stays in
memory only.

Ask Alpha names the current native tab or editor. **New alarm** opens a
draft even when the list is empty. Ask Alpha can open an existing alarm
for editing from its fully visible row. Before filling **Alarm label**
or **Timer label**, Ask Alpha
shows the proposed text for the owner's approval, even when the label is
empty. Ask Alpha can step the time in either draft. In an alarm draft it
can switch AM or PM, toggle vibration and choose a visible repeat preset.
The owner reviews **Cancel** before Ask Alpha discards an alarm draft.

Ask Alpha can open and search the native World Clock city picker and
press **Clear search** when drawn. Searching needs no draft review.
It can add a city by the position of its fully visible, enabled result.
Changing the query, picker, visible row or pinned order retires that offer,
as described in [World Clock](./world.md).
On Stopwatch it can start, pause, resume and record a lap. It confirms
the change on the mounted view, including the new lap row. Elapsed time
alone does not end the visit. Changing the stopwatch session, replacing
the saved alarm being edited or opening another layer ends the offer.
Starting a timer, saving an alarm and resetting the stopwatch stay with
the owner's Clock controls. A ringing alert withdraws
the offer.

### Clock holds its active tab, starting on World, the sheet showing over it, any ringing alarm or timer, and whether alert audio is active

An alarm and a timer are each named by an id of their own, so one is never
taken for the other.

```quint
type Tab = World | Alarms | Timers | Stopwatch
type AlarmId = int
type TimerId = int
type Sheet = NoSheet | NewAlarm | EditAlarm({ alarmId: AlarmId }) | NewTimer | AddCity
type AlertKind = NoAlert | AlarmRing({ id: AlarmId }) | TimerRing({ id: TimerId })
type ClockView = {
  tab: Tab, sheet: Sheet, ringingAlarm: AlarmId, ringingTimer: TimerId, soundOn: bool, muted: bool,
}

pure val initial: ClockView = {
  tab: World, sheet: NoSheet, ringingAlarm: 0, ringingTimer: 0, soundOn: false, muted: false,
}

pure val tabValues = Set(World, Alarms, Timers, Stopwatch)
pure val sheetValues = Set(NoSheet, NewAlarm, EditAlarm({ alarmId: 1 }), NewTimer, AddCity)
pure val alarmIdValues = Set(0, 1, 2)
pure val timerIdValues = Set(0, 1, 2)
```

### Switching tabs happens when no sheet is open

A completed Ask Alpha view for a Clock tab selects it under this rule.
When the Android system overlay opens the standalone Clock, the signed
handoff names the tab and Clock acknowledges opening it after selecting it.
Clock refuses an unknown route or a request while the alarm editor,
timer creator or city picker is open. It makes that decision before
switching from device storage to the account. The handoff must still
belong to the verified session when the account opens. Ringing alarms
and timers keep their own delivery path.

```quint
pure def canSelectTab(s: ClockView, tab: Tab): bool = s.sheet == NoSheet and tab != s.tab

pure def selectTab(s: ClockView, tab: Tab): ClockView = { ...s, tab: tab }
```

### One sheet opens at a time, and editing an alarm requires a positive alarm id

An alert covering the sheet also blocks its dismissal controls.

```quint
pure def validSheet(sheet: Sheet): bool = match sheet {
  | EditAlarm(e) => e.alarmId > 0
  | _ => true
}

pure def canOpenSheet(s: ClockView, sheet: Sheet): bool =
  s.sheet == NoSheet and sheet != NoSheet and validSheet(sheet)

pure def openSheet(s: ClockView, sheet: Sheet): ClockView = { ...s, sheet: sheet }

pure def hasAlert(alarmId: AlarmId, timerId: TimerId): bool = alarmId > 0 or timerId > 0

pure def canCloseSheet(s: ClockView): bool =
  s.sheet != NoSheet and not(hasAlert(s.ringingAlarm, s.ringingTimer))

pure def closeSheet(s: ClockView): ClockView = { ...s, sheet: NoSheet }
```

### Back closes an open sheet before leaving Clock

Back closes the visible sheet. While an alert covers it, Clock handles
Back without changing the alert, the sheet or its tab.

```quint
pure def canBack(s: ClockView): bool = s.sheet != NoSheet

pure def back(s: ClockView): ClockView =
  if (canCloseSheet(s)) closeSheet(s) else s

pure def stepBackClosesSheet(before: ClockView, via: str, after: ClockView): bool =
  (via == "back" or via == "closeSheet") implies (before.sheet != NoSheet and
    (if (hasAlert(before.ringingAlarm, before.ringingTimer)) after == before else after == { ...before, sheet: NoSheet }))
```

### An edit-alarm sheet always names a positive alarm id

```quint
pure def alwaysValidEditAlarmSheet(s: ClockView): bool = validSheet(s.sheet)
```

## Story: Hear and prioritize ringing alerts

> As the owner, I want a ringing alarm to take priority over a ringing timer,
> alert audio to play only while something is ringing and unmuted, and muting
> to silence only the current ring. Restarting the phone while an alarm is
> ringing should let it ring again if the deadline just passed.

On the split phone, restarting the phone or updating Clock restores an
enabled alarm due in the last ten minutes, including an interrupted ring
after a snooze. An older interrupted one-time alarm stays off. A repeating
alarm takes its next local occurrence.
A change of time zone preserves a snooze deadline. The phone checks the
current account before opening its alarm store. Device alarms work even
when the resident agent is stopped.

Android keeps the next enabled alarm and each running timer while Clock is closed.
Pausing, editing, deleting and dismissing update those native deadlines.
Android's next alarm shortcut opens only the enabled alarm's own Clock
store, with the same account check. Scheduling another alarm cannot
redirect the shortcut to another store.
Tapping a posted notification selects the matching ringing alert within its kind.
It opens that tab unless an editor or picker is already open in the same
store. Back cannot cancel an editor or picker hidden by a ring. It
returns on its original tab when the alerts settle.
If an alarm has priority, a tapped timer opens after the alarm settles.

In standalone Clock, **Dismiss** and **Snooze** for an alarm, or **Dismiss**
and **+1 min** for a timer, stay visible above Ask Alpha alongside **Mute**.
Each has its own touch target at least 48 dp wide and tall. On a short
screen the actions sit side by side. A long label scrolls with the time while
the actions stay in place, including with enlarged or right-to-left text.

**Mute** stops sound and vibration for the displayed occurrence and becomes
**Muted**. It leaves the saved sound and the other actions alone. A waiting
timer cannot take over a ringing alarm or make a muted alarm sound again.
When the alarm ends the next timer can sound even if the two share a numeric
ID. The phone verifies the current account and the stored occurrence before
presenting an alarm or playing its sound. A delayed start cannot revive a
dismissed occurrence or show another account's alert.

Clock has notifications enabled and allowed by default without asking the owner
for notification permission. Clock shows an indicator only when Android exact
alarm access limits delivery. Standalone Clock refreshes its exact alarm
access indicator on opening and returning from settings. Timer ticks and agent
reads keep that indicator without asking Android again. The scheduler checks
current access when it schedules an alert.
When the standalone Clock is installed, the launcher opens it. Its scheduler takes over after it has loaded the resident agent’s Clock snapshot.

### A ringing alarm takes priority over a ringing timer

```quint
pure def activeAlert(s: ClockView): AlertKind =
  if (s.ringingAlarm > 0) AlarmRing({ id: s.ringingAlarm })
  else if (s.ringingTimer > 0) TimerRing({ id: s.ringingTimer })
  else NoAlert

pure def lawAlarmRingPriority(s: ClockView, alarmId: AlarmId, timerId: TimerId): bool =
  alarmId > 0 implies activeAlert({ ...s, ringingAlarm: alarmId, ringingTimer: timerId }) == AlarmRing({ id: alarmId })
```

### Syncing ringing alerts updates playback and clears mute when a new ring starts or all rings end

```quint
pure def canSyncAlerts(s: ClockView, alarmId: AlarmId, timerId: TimerId): bool =
  alarmId >= 0 and timerId >= 0 and (alarmId != s.ringingAlarm or timerId != s.ringingTimer)

pure def syncAlerts(s: ClockView, alarmId: AlarmId, timerId: TimerId): ClockView =
  val ringing = hasAlert(alarmId, timerId)
  val updated = { ...s, ringingAlarm: alarmId, ringingTimer: timerId }
  val nextMuted = ringing and s.muted and activeAlert(updated) == activeAlert(s)
  { ...updated, muted: nextMuted, soundOn: ringing and not(nextMuted) }

pure def lawWaitingTimerDoesNotWakeMutedAlarm(s: ClockView, timerId: TimerId): bool =
  (s.ringingAlarm > 0 and s.muted and timerId >= 0) implies
    syncAlerts(s, s.ringingAlarm, timerId).muted

pure def lawTimerTakingOverFromAlarmStartsAudible(s: ClockView, timerId: TimerId): bool =
  (s.ringingAlarm > 0 and timerId > 0) implies
    syncAlerts(s, 0, timerId).soundOn
```

### Muting silences alert audio while keeping the alert visible

```quint
pure def canMuteAlert(s: ClockView): bool = hasAlert(s.ringingAlarm, s.ringingTimer) and not(s.muted)

pure def muteAlert(s: ClockView): ClockView = { ...s, muted: true, soundOn: false }
```

### Alert ids are never negative, and audio or mute state holds only while an alert is ringing

```quint
pure def alwaysValidAlertIds(s: ClockView): bool = s.ringingAlarm >= 0 and s.ringingTimer >= 0

pure def alwaysSoundOnlyWhenRinging(s: ClockView): bool =
  s.soundOn implies (hasAlert(s.ringingAlarm, s.ringingTimer) and not(s.muted))

pure def alwaysMutedOnlyWhenRinging(s: ClockView): bool =
  s.muted implies hasAlert(s.ringingAlarm, s.ringingTimer)
```

### Every tab, sheet, ringing priority, and muted state is reachable

```quint
pure def sometimesWorldTab(s: ClockView): bool = s.tab == World

pure def sometimesEditingAlarm(s: ClockView): bool =
  val sh = s.sheet
  match sh {
    | EditAlarm(e) => e.alarmId > 0
    | _ => false
  }

pure def sometimesAlarmPriorityOverTimer(s: ClockView): bool =
  s.ringingAlarm > 0 and s.ringingTimer > 0 and activeAlert(s) == AlarmRing({ id: s.ringingAlarm })

pure def sometimesMutedAlert(s: ClockView): bool = s.muted and not(s.soundOn)
```
