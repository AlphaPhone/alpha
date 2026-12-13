# Reminder alerts

The resident due-time alerting machine for Reminders. It schedules alerts for
dated reminders, rings a banner only once a reminder's due time arrives, lets
the owner complete, snooze (strictly into the future) or dismiss the exact
revision ringing, syncs each banner action once via the kit's
[attempt](../../kit/attempt.md), and re-arms waiting alerts after a restart.

## Story: Alert on due reminders and act from the banner

> As the owner, I want a reminder to alert me when it comes due even while I am
> in another app, never early, and to complete, snooze or dismiss it right from
> the banner without stale taps acting on an older revision.

In standalone Android Reminders, opening a banner checks the saved reminder,
source, revision and occurrence before switching lists or opening its editor.
A completion, snooze or dismissal from the shade takes precedence over an
older copy still visible in the app. A stale edit or delete refreshes the row,
keeps any draft and asks for review without sending a change. Editing the
same occurrence after it has fired retires its obsolete controls without
alerting again.

An Android wake-up checks the saved reminder in the phone's current time
zone. If the old wake-up arrives early, the phone waits for the new local
alert time. A snooze keeps its exact instant. When notifications become
available or an owner returns, Reminders uses the current saved rows.
Re-arming a waiting reminder leaves any banner just posted for it in place.
An earlier read cannot cancel or replace a newer snooze.

Standalone Reminders merges the latest saved rows and their acknowledged
versions together. A delayed snapshot cannot erase a newer confirmed banner
action. Deleting a list or clearing completed items checks the reviewed rows
again and saves the whole change before cancelling their alerts.

### Alerts tracks each scheduled reminder alert, which ringing alert currently occupies the banner, and the next attempt id

```quint
import attempt as A from "../../kit/attempt"

type AlertPhase = Scheduled | Ringing | Completed | Snoozed | Dismissed
type AlertEntry = {
  id: int,
  dueAt: int,
  revision: int,
  phase: AlertPhase,
  firedAt: int,
  snoozedUntil: int,
  requestedSnooze: int,
  requestedItemRevision: int,
  completed: bool,
  attempt: A::Attempt,
}
type AlertEffect =
  | RingBanner({ id: int, revision: int })
  | ClearBanner({ id: int })
  | SyncComplete({ id: int, attemptId: int })
  | SyncSnooze({ id: int, until: int, attemptId: int })
  | StoreCalendarSnooze({ id: int, itemRevision: int, until: int, attemptId: int })
  | SyncDismiss({ id: int, attemptId: int })
  | Arm({ id: int, at: int })
  | ArmCalendarSnooze({ id: int, at: int, itemRevision: int, attemptId: int })
type Alerts = { entries: List[AlertEntry], bannerId: int, nextAttempt: int }
type AlertMoved = { state: Alerts, out: List[AlertEffect] }

pure val blankEntry: AlertEntry = {
  id: 0, dueAt: 0, revision: 0, phase: Dismissed, firedAt: 0, snoozedUntil: 0, requestedSnooze: 0, requestedItemRevision: 0, completed: false, attempt: A::plan(0),
}

pure val initial: Alerts = { entries: List(), bannerId: 0, nextAttempt: 1 }

pure def hasEntry(entries: List[AlertEntry], id: int): bool = entries.some(e => e.id == id)

pure def entryOf(entries: List[AlertEntry], id: int): AlertEntry =
  entries.select(e => e.id == id).nthOr(0, blankEntry)

pure def putEntry(entries: List[AlertEntry], entry: AlertEntry): List[AlertEntry] =
  if (hasEntry(entries, entry.id)) entries.listMap(e => if (e.id == entry.id) entry else e)
  else entries.append(entry)

pure def isWaiting(e: AlertEntry): bool =
  (e.phase == Scheduled or e.phase == Snoozed) and not(e.completed)

pure def firstRingingId(entries: List[AlertEntry]): int =
  entries.select(e => e.phase == Ringing).nthOr(0, blankEntry).id

pure val idValues = Set(1, 2)
pure val dueAtValues = Set(100, 200)
pure val nowValues = Set(50, 100, 200)
pure val untilValues = Set(200, 300)
pure val revisionValues = Set(1, 2)
pure val itemRevisionValues = Set(1, 2)
pure val expectedRevisionValues = 1.to(20)
pure val attemptIdValues = 1.to(20)
```

### Scheduling arms a reminder for its due time (including already-due overdue reminders) and replaces any earlier schedule for that reminder

```quint
pure def canSchedule(s: Alerts, id: int, dueAt: int, revision: int, now: int): bool =
  id > 0 and dueAt > 0 and revision >= 1
    and (not(hasEntry(s.entries, id)) or (entryOf(s.entries, id).attempt.outcome != A::Sent and revision > entryOf(s.entries, id).revision))

pure def schedule(s: Alerts, id: int, dueAt: int, revision: int, now: int): AlertMoved =
  val entry: AlertEntry = {
    id: id, dueAt: dueAt, revision: revision, phase: Scheduled,
    firedAt: 0, snoozedUntil: 0, requestedSnooze: 0, requestedItemRevision: 0, completed: false, attempt: A::plan(0),
  }
  val updated = putEntry(s.entries, entry)
  val cleared = s.bannerId == id
  val nextBanner = if (cleared) firstRingingId(updated) else s.bannerId
  val clearOut = if (cleared) List(ClearBanner({ id: id })) else List()
  { state: { ...s, entries: updated, bannerId: nextBanner }, out: clearOut.append(Arm({ id: id, at: dueAt })) }
```

### Cancelling removes a scheduled or ringing alert and clears the banner if it was showing

```quint
pure def canCancelAlert(s: Alerts, id: int): bool =
  hasEntry(s.entries, id) and entryOf(s.entries, id).attempt.outcome != A::Sent

pure def cancelAlert(s: Alerts, id: int): AlertMoved =
  val remaining = s.entries.select(e => e.id != id)
  val cleared = s.bannerId == id
  val nextBanner = if (cleared) firstRingingId(remaining) else s.bannerId
  { state: { ...s, entries: remaining, bannerId: nextBanner },
    out: if (cleared) List(ClearBanner({ id: id })) else List() }
```

### An alert rings only once its due time has arrived and never for a completed reminder

```quint
pure def canFire(s: Alerts, id: int, now: int): bool =
  hasEntry(s.entries, id)
    and isWaiting(entryOf(s.entries, id))
    and entryOf(s.entries, id).requestedSnooze == 0
    and now >= entryOf(s.entries, id).dueAt

pure def fire(s: Alerts, id: int, now: int): AlertMoved =
  val cur = entryOf(s.entries, id)
  val ringing: AlertEntry = { ...cur, phase: Ringing, firedAt: now }
  val updated = putEntry(s.entries, ringing)
  { state: { ...s, entries: updated, bannerId: id }, out: List(RingBanner({ id: id, revision: cur.revision })) }
```

### Completing from the banner marks the exact ringing revision completed, clears the banner and syncs once

Completion retires this occurrence. For a repeating reminder the item stays
active. Scheduling the next occurrence uses a new revision and the first
alert after completion, following [Reminders](./index.md). A tap from the
previous occurrence cannot complete the new one.

```quint
pure def canCompleteFromBanner(s: Alerts, id: int, expectedRevision: int): bool =
  hasEntry(s.entries, id)
    and entryOf(s.entries, id).phase == Ringing
    and entryOf(s.entries, id).revision == expectedRevision
    and entryOf(s.entries, id).attempt.outcome != A::Sent

pure def completeFromBanner(s: Alerts, id: int, expectedRevision: int): AlertMoved =
  val cur = entryOf(s.entries, id)
  val attemptId = s.nextAttempt
  val done: AlertEntry = {
    ...cur, phase: Completed, completed: true, revision: cur.revision + 1,
    attempt: A::dispatch(A::record(A::plan(attemptId))),
  }
  val updated = putEntry(s.entries, done)
  val nextBanner = if (s.bannerId == id) firstRingingId(updated) else s.bannerId
  { state: { entries: updated, bannerId: nextBanner, nextAttempt: attemptId + 1 },
    out: List(ClearBanner({ id: id }), SyncComplete({ id: id, attemptId: attemptId })) }
```

### Snoozing from the banner moves the exact ringing revision strictly into the future, clears the banner, re-arms it and syncs once

```quint
pure def canSnoozeFromBanner(s: Alerts, id: int, expectedRevision: int, until: int, now: int): bool =
  hasEntry(s.entries, id)
    and entryOf(s.entries, id).phase == Ringing
    and entryOf(s.entries, id).revision == expectedRevision
    and entryOf(s.entries, id).attempt.outcome != A::Sent
    and until > now and until > entryOf(s.entries, id).firedAt

pure def snoozeFromBanner(s: Alerts, id: int, expectedRevision: int, until: int, now: int): AlertMoved =
  val cur = entryOf(s.entries, id)
  val attemptId = s.nextAttempt
  val snoozed: AlertEntry = {
    ...cur, phase: Snoozed, dueAt: until, snoozedUntil: until, revision: cur.revision + 1,
    attempt: A::dispatch(A::record(A::plan(attemptId))),
  }
  val updated = putEntry(s.entries, snoozed)
  val nextBanner = if (s.bannerId == id) firstRingingId(updated) else s.bannerId
  { state: { entries: updated, bannerId: nextBanner, nextAttempt: attemptId + 1 },
    out: List(ClearBanner({ id: id }), Arm({ id: id, at: until }), SyncSnooze({ id: id, until: until, attemptId: attemptId })) }
```

### Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved

Calendar can snooze an active reminder with an alert before it rings or
when its timer is missing. The original due time stays the same. The selected
reminder revision is reserved separately from the banner revision. Only the
same attempt for that reminder can arm the requested time, and only at the
next item revision. A decline names the reserved revision, or its successor
if the agent confirmed it but the phone could no longer apply it. A stale
answer leaves the live request and the banner alone.

In standalone Android, the owner chooses ten minutes on the open reminder.
Signed Calendar hands the selected id, revision and target time to signed
Reminders for the same session. Reminders checks its saved copy or reads
the missing item from the resident. It verifies the exact updated item and
saves it before scheduling an alert. A changed owner, changed row, expired
time or unverified answer cannot arm that alert. Calendar reads the result
back without issuing a second change.

```quint
pure def canSnoozeFromCalendar(s: Alerts, id: int, itemRevision: int, until: int, now: int): bool =
  id > 0 and itemRevision >= 1 and until > 0 and until > now
    and until > entryOf(s.entries, id).firedAt
    and entryOf(s.entries, id).attempt.outcome != A::Sent

pure def snoozeFromCalendar(s: Alerts, id: int, itemRevision: int, until: int, now: int): AlertMoved =
  val cur = entryOf(s.entries, id)
  val attemptId = s.nextAttempt
  val pending: AlertEntry = {
    ...cur, id: id, revision: if (cur.revision > 0) cur.revision else 1,
    requestedSnooze: until, requestedItemRevision: itemRevision,
    attempt: A::dispatch(A::record(A::plan(attemptId))),
  }
  { state: { ...s, entries: putEntry(s.entries, pending), nextAttempt: attemptId + 1 },
    out: List(StoreCalendarSnooze({ id: id, itemRevision: itemRevision, until: until, attemptId: attemptId })) }

pure def canCalendarSnoozeSaved(s: Alerts, id: int, attemptId: int, itemRevision: int, stored: bool, confirmed: bool, known: bool): bool =
  val cur = entryOf(s.entries, id)
  hasEntry(s.entries, id) and cur.requestedSnooze > 0 and cur.requestedItemRevision > 0
    and A::canConclude(cur.attempt, attemptId)
    and ((not(stored) and itemRevision == cur.requestedItemRevision)
      or ((stored or (confirmed and known)) and itemRevision == cur.requestedItemRevision + 1))

pure def calendarSnoozeSaved(s: Alerts, id: int, attemptId: int, itemRevision: int, stored: bool, confirmed: bool, known: bool): AlertMoved =
  val cur = entryOf(s.entries, id)
  val afterReceipt: AlertEntry = { ...cur, requestedSnooze: 0, requestedItemRevision: 0, attempt: A::conclude(cur.attempt, confirmed, known) }
  val snoozed: AlertEntry = {
    ...afterReceipt, phase: Snoozed, dueAt: cur.requestedSnooze, snoozedUntil: cur.requestedSnooze,
    revision: cur.revision + 1, completed: false,
  }
  val updated = putEntry(s.entries, if (stored) snoozed else afterReceipt)
  val cleared = stored and s.bannerId == id
  val nextBanner = if (cleared) firstRingingId(updated) else s.bannerId
  val clear = if (cleared) List(ClearBanner({ id: id })) else List()
  { state: { ...s, entries: updated, bannerId: nextBanner },
    out: if (stored) clear.append(ArmCalendarSnooze({ id: id, at: cur.requestedSnooze, itemRevision: cur.requestedItemRevision + 1, attemptId: attemptId })) else clear }
```

### Dismissing from the banner silences the exact ringing revision, clears the banner and syncs once

```quint
pure def canDismissFromBanner(s: Alerts, id: int, expectedRevision: int): bool =
  hasEntry(s.entries, id)
    and entryOf(s.entries, id).phase == Ringing
    and entryOf(s.entries, id).revision == expectedRevision
    and entryOf(s.entries, id).attempt.outcome != A::Sent

pure def dismissFromBanner(s: Alerts, id: int, expectedRevision: int): AlertMoved =
  val cur = entryOf(s.entries, id)
  val attemptId = s.nextAttempt
  val dismissed: AlertEntry = {
    ...cur, phase: Dismissed, revision: cur.revision + 1,
    attempt: A::dispatch(A::record(A::plan(attemptId))),
  }
  val updated = putEntry(s.entries, dismissed)
  val nextBanner = if (s.bannerId == id) firstRingingId(updated) else s.bannerId
  { state: { entries: updated, bannerId: nextBanner, nextAttempt: attemptId + 1 },
    out: List(ClearBanner({ id: id }), SyncDismiss({ id: id, attemptId: attemptId })) }
```

### Syncing a banner action concludes its exact attempt

```quint
pure def canSyncAnswered(s: Alerts, id: int, attemptId: int): bool =
  hasEntry(s.entries, id) and entryOf(s.entries, id).requestedSnooze == 0
    and A::canConclude(entryOf(s.entries, id).attempt, attemptId)

pure def syncAnswered(s: Alerts, id: int, attemptId: int, confirmed: bool, known: bool): Alerts =
  val cur = entryOf(s.entries, id)
  { ...s, entries: putEntry(s.entries, { ...cur, attempt: A::conclude(cur.attempt, confirmed, known) }) }
```

### Reopening after a restart re-arms every scheduled or snoozed alert and marks any in-flight sync unknown

A restart clears the pending snooze time and its reserved item revision
together. A request left by a version that did not keep that revision also
ends unknown. The previous schedule resumes without resending the change.

```quint
pure def reopen(s: Alerts): AlertMoved =
  val kept = s.entries.listMap(e =>
    if (e.attempt.outcome == A::Sent) { ...e, requestedSnooze: 0, requestedItemRevision: 0, attempt: A::conclude(e.attempt, false, false) } else e)
  val arms = kept.select(e => isWaiting(e)).listMap(e => Arm({ id: e.id, at: e.dueAt }))
  { state: { ...s, entries: kept }, out: arms }
```

### Every tracked alert has a unique positive id, never rings early, never rings while completed, and any snoozed alert is strictly in the future

Discovered by the proof: a pending calendar snooze is also strictly after the
alert's last firing time.

```quint
pure def validEntry(e: AlertEntry): bool =
  e.id > 0 and e.revision >= 1
    and (e.phase == Ringing implies (e.firedAt >= e.dueAt and not(e.completed)))
    and (e.phase == Snoozed implies (e.snoozedUntil > e.firedAt and e.dueAt == e.snoozedUntil and not(e.completed)))
    and (e.phase == Scheduled implies not(e.completed))
    and ((e.requestedSnooze == 0 and e.requestedItemRevision == 0)
      or (e.requestedSnooze > 0 and e.requestedSnooze > e.firedAt
        and e.requestedItemRevision > 0 and e.attempt.outcome == A::Sent))

pure def alwaysAlertsWellFormed(s: Alerts): bool =
  s.nextAttempt >= 1
    and s.entries.every(e => validEntry(e) and s.entries.select(f => f.id == e.id).length() == 1)

pure def alwaysBannerIsRinging(s: Alerts): bool =
  s.bannerId != 0 implies (hasEntry(s.entries, s.bannerId) and entryOf(s.entries, s.bannerId).phase == Ringing)
```

### Banner actions always clear the banner for that alert and bump its revision, and reopening re-arms waiting alerts with no attempt left sent

```quint
pure def stepBannerActionClearsBanner(before: Alerts, via: str, after: Alerts, out: List[AlertEffect]): bool =
  (via == "completeFromBanner" or via == "snoozeFromBanner" or via == "dismissFromBanner") implies (
    after.nextAttempt == before.nextAttempt + 1
      and out.some(e => match e {
        | ClearBanner(c) =>
            entryOf(before.entries, c.id).phase == Ringing
              and after.bannerId != c.id
              and entryOf(after.entries, c.id).revision == entryOf(before.entries, c.id).revision + 1
              and entryOf(after.entries, c.id).attempt.id == before.nextAttempt
              and entryOf(after.entries, c.id).attempt.outcome == A::Sent
        | _ => false
      }))

pure def stepReopenRearmsScheduled(before: Alerts, via: str, after: Alerts, out: List[AlertEffect]): bool =
  via == "reopen" implies (
    after.entries.every(e => e.attempt.outcome != A::Sent and e.requestedSnooze == 0 and e.requestedItemRevision == 0)
      and before.entries.every(e => isWaiting(e) implies out.some(fx => match fx { | Arm(a) => a.id == e.id and a.at == e.dueAt | _ => false })))
```

### Calendar arms only the time and next item revision reserved by the same attempt

```quint
pure def stepCalendarSnoozeRevision(before: Alerts, via: str, after: Alerts, out: List[AlertEffect]): bool =
  (via == "snoozeFromCalendar" implies out.some(fx => match fx {
    | StoreCalendarSnooze(req) =>
        entryOf(after.entries, req.id).requestedItemRevision == req.itemRevision
          and entryOf(after.entries, req.id).requestedSnooze == req.until
          and entryOf(after.entries, req.id).attempt.id == req.attemptId
    | _ => false
  }))
  and (via == "calendarSnoozeSaved" implies out.every(fx => match fx {
    | ArmCalendarSnooze(arm) =>
        entryOf(before.entries, arm.id).requestedItemRevision > 0
          and arm.itemRevision == entryOf(before.entries, arm.id).requestedItemRevision + 1
          and arm.at == entryOf(before.entries, arm.id).requestedSnooze
          and arm.attemptId == entryOf(before.entries, arm.id).attempt.id
          and entryOf(after.entries, arm.id).requestedItemRevision == 0
    | _ => true
  }))
```

### A ringing alert settles once acted on

```quint
pure def leadsToBannerSettles(s: Alerts, later: Alerts): bool =
  s.bannerId != 0 implies later.bannerId != s.bannerId

pure val fair_dismissFromBanner = "weak"
pure val fair_completeFromBanner = "weak"
pure val fair_syncAnswered = "weak"
pure val fair_calendarSnoozeSaved = "weak"
```

### An alert can ring, be completed, snoozed and ring again, or dismissed

```quint
pure def sometimesCompletedFromBanner(s: Alerts): bool = s.entries.some(e => e.phase == Completed and e.attempt.outcome == A::Confirmed)

pure def sometimesSnoozedFromBanner(s: Alerts): bool = s.entries.some(e => e.phase == Snoozed and e.snoozedUntil > 0)

pure def sometimesDismissedFromBanner(s: Alerts): bool = s.entries.some(e => e.phase == Dismissed)

pure def sometimesSnoozedFiresAgain(s: Alerts): bool = s.entries.some(e => e.phase == Ringing and e.snoozedUntil > 0)
```
