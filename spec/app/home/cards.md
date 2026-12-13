# Home cards

Home shows a single row above the tiles. In order, it can show a running
timer, the agenda, Messages, Phone, Workflows, mail, Telegram, Slack,
Signal, the brief and the next alarm. Home reads
the agenda itself, from the phone's calendar and from the agent's calendar.
The agenda respects hidden calendars and includes saved reminders.
Other cards show what their own apps already hold, including unread mail,
chat summaries, waiting calls and messages, enabled workflows, the daily
brief, timers and alarms.
Each card shows only what was really read, says when that is not up to
date, and is not drawn when it has nothing to show. The
[launcher](./index.md) owns the tiles below and says whether the cards
are shown at all.

## Story: See my day at a glance

> As the owner, I want Home to show my next event, what waits for me and
> my latest brief, and never to show me something it did not read today
> as if it were current.

### Home keeps, for the phone's calendar and the agent's calendar, the last read, what it answered, the day of the items it gave, and when and for which day it was asked; and the owner's day

A calendar answers that it was read, that access is off, that it failed,
that this phone cannot reach it, or that no account is connected; a read
that gets no answer in time runs out. Days are the owner's civil dates,
counted in whole days in the phone's own time zone, as v121 counted them:
the shell tells Home the day, as it tells Calendar, and nothing in Home
turns a time into a day. Times are milliseconds, passed in by the shell.

```quint
import read as R from "../../kit/read"
import shell as S from "../shell"

type Source = Unanswered | Ready | Denied | Broken | Unavailable | NotConnected | TimedOut
type Origin = PhoneCalendar | AgentCalendar | Reminder
type Item = { id: int, origin: Origin, calendar: int, begin: int, end: int, allDay: bool, overdue: bool, done: bool }
type Feed = { read: R::Read, source: Source, day: int, items: List[Item], since: int, asked: int }
type Cards = { calendar: Feed, agent: Feed, today: int }
type CardVisit = BareCard | AdjacentCard({ kind: Kind, route: int }) | MailCardVisit({ route: int, beside: bool })
type Effect = ReadCalendar({ ticket: int }) | ReadAgentCalendar({ ticket: int }) | Go({ view: S::View, visit: CardVisit })
type Asked = { state: Cards, out: List[Effect] }

pure val patience = 30000

pure val unfed: Feed = { read: R::unread, source: Unanswered, day: 0, items: List(), since: 0, asked: 0 }

pure val initial: Cards = { calendar: unfed, agent: unfed, today: 0 }
```

### What the simulator tries

```quint
pure val nowValues = Set(0, 3600000, 86400000, 90000000, 180000000)
pure val ticketValues = Set(1, 2, 3, 4, 5, 6)
pure val itemsValues = Set(
  List(),
  List({ id: 1, origin: PhoneCalendar, calendar: 1, begin: 3600000, end: 7200000, allDay: false, overdue: false, done: false }),
  List({ id: 2, origin: PhoneCalendar, calendar: 2, begin: 0, end: 86400000, allDay: true, overdue: false, done: false },
    { id: 3, origin: AgentCalendar, calendar: 0, begin: 90000000, end: 93600000, allDay: false, overdue: false, done: false }))
pure val eventsValues = Set(
  List(),
  List({ id: 4, origin: AgentCalendar, calendar: 0, begin: 90000000, end: 93600000, allDay: false, overdue: false, done: false }))
pure val reminder: Item = { id: 5, origin: Reminder, calendar: 0, begin: 0, end: 0, allDay: false, overdue: true, done: false }
pure val quiet: Mail = { connected: false, unread: 0, rows: List(), current: false }
pure val quietMessaging: Messaging = { connected: false, unread: 0, mentions: 0, rows: List(), current: false }
pure val othersValues = Set(
  { image: false, reminders: List(), hidden: Set(), mail: quiet, telegram: quietMessaging, slack: quietMessaging, signal: quietMessaging,
    messages: List(), phone: List(),
    flows: { rows: List(), freshness: UpToDate }, brief: NoBrief, clock: NoClockNote },
  { image: false, reminders: List(), hidden: Set(), mail: quiet, telegram: quietMessaging, slack: quietMessaging, signal: quietMessaging,
    messages: List(), phone: List(),
    flows: { rows: List(), freshness: UpToDate }, brief: NoBrief, clock: NextAlarm },
  { image: true, reminders: List(reminder, { ...reminder, id: 6, done: true }), hidden: Set(2),
    mail: { connected: true, unread: 3, rows: List({ title: "Lunch", detail: "Ana" }), current: true },
    telegram: { connected: true, unread: 2, mentions: 1, rows: List({ title: "Alex", detail: "See you at 5" }), current: true },
    slack: { connected: true, unread: 4, mentions: 2, rows: List({ title: "#design", detail: "@you review?" }), current: false },
    signal: { connected: true, unread: 1, mentions: 0, rows: List({ title: "Sam", detail: "On my way" }), current: true },
    messages: List({ title: "Ana", detail: "On my way" }), phone: List({ title: "Ben", detail: "Missed call" }),
    flows: { rows: List({ title: "a", detail: "" }, { title: "b", detail: "" }, { title: "c", detail: "" }), freshness: Stale },
    brief: RunFailed, clock: ActiveTimer })
pure val cardsValues = Set(initial).union(Set({ ...initial, today: 1,
  calendar: { ...unfed, read: { status: R::Loaded, ticket: 1 }, source: Ready, day: 1,
    items: List({ id: 1, origin: PhoneCalendar, calendar: 2, begin: 90000000, end: 93600000, allDay: false, overdue: false, done: false }) } }))
pure val aValues = Set(
  { id: 1, origin: PhoneCalendar, calendar: 1, begin: 3600000, end: 7200000, allDay: false, overdue: false, done: false },
  { id: 2, origin: AgentCalendar, calendar: 0, begin: 3600000, end: 7200000, allDay: false, overdue: false, done: false },
  reminder)
pure val bValues = aValues
pure val flowsValues = Set(
  { rows: List(), freshness: UpToDate },
  { rows: List({ title: "a", detail: "" }), freshness: NotCurrent },
  { rows: List({ title: "a", detail: "" }, { title: "b", detail: "" }, { title: "c", detail: "" }), freshness: SomeUnavailable })
pure val dayValues = Set(0, 1, 2)
pure val todayValues = Set(0, 1, 2)
```

### What a calendar gave is current only if it was read for the owner's day

```quint
pure def fresh(f: Feed, today: int): bool = f.source == Ready and f.day == today

pure def behind(f: Feed, today: int): bool =
  f.source == Broken or f.source == Unavailable or f.source == TimedOut or (f.source == Ready and f.day != today)
```

### A read stays current through the day it was asked for, and goes stale when the next day begins

```quint
pure def lawAReadGoesStaleWhenItsDayEnds(day: int, today: int): bool =
  val f = { ...unfed, source: Ready, day: day }
  (fresh(f, today) iff today == day) and not(fresh(f, day + 1))
```

### When Home shows and when Alpha comes back to the front, Home asks again for every calendar not read today that is not already being read

```quint
pure def loading(f: Feed): bool = f.read.status == R::Loading

pure def needsReading(f: Feed, today: int): bool = not(loading(f)) and not(fresh(f, today))

pure def asking(f: Feed, now: int, day: int): Feed = { ...f, read: R::ask(f.read), since: now, asked: day }

pure def canLook(c: Cards, now: int): bool = needsReading(c.calendar, c.today) or needsReading(c.agent, c.today)

pure def look(c: Cards, now: int): Asked =
  val calendar = if (needsReading(c.calendar, c.today)) asking(c.calendar, now, c.today) else c.calendar
  val agent = if (needsReading(c.agent, c.today)) asking(c.agent, now, c.today) else c.agent
  { state: { calendar: calendar, agent: agent, today: c.today },
    out: (if (calendar != c.calendar) List(ReadCalendar({ ticket: calendar.read.ticket })) else List())
      .concat(if (agent != c.agent) List(ReadAgentCalendar({ ticket: agent.read.ticket })) else List()) }

pure def stepALookLeavesNoCalendarUnread(before: Cards, via: str, after: Cards): bool =
  via == "look" implies (
    (not(loading(before.calendar)) implies (loading(after.calendar) or (after.calendar.source == Ready and after.calendar.day == after.today)))
      and (not(loading(before.agent)) implies (loading(after.agent) or (after.agent.source == Ready and after.agent.day == after.today))))
```

### When the owner's day begins, Home counts the new day and asks both calendars for it, in place of any read still asked for an earlier day

The shell tells Home the day when it starts and at each midnight of the
phone's own time zone, so a phone west of UTC never counts tomorrow from
UTC's midnight, and one east of it never keeps yesterday after its own.

```quint
pure def canDayBegins(c: Cards, day: int): bool = day > c.today

pure def dayBegins(c: Cards, now: int, day: int): Asked =
  val calendar = asking(c.calendar, now, day)
  val agent = asking(c.agent, now, day)
  { state: { calendar: calendar, agent: agent, today: day },
    out: List(ReadCalendar({ ticket: calendar.read.ticket }), ReadAgentCalendar({ ticket: agent.read.ticket })) }

pure def stepANewDayIsReadForItself(before: Cards, via: str, after: Cards): bool =
  via == "dayBegins" implies (after.today > before.today and loading(after.calendar) and loading(after.agent)
    and after.calendar.asked == after.today and after.agent.asked == after.today)
```

### Each read is asked for under the next ticket, and only the newest ticket's answer is taken

```quint
pure def stepReadsAreTicketed(before: Cards, via: str, after: Cards, out: List[Effect]): bool =
  out.every(e => match e {
    | ReadCalendar(r) => r.ticket == after.calendar.read.ticket and r.ticket == before.calendar.read.ticket + 1
        and loading(after.calendar)
    | ReadAgentCalendar(r) => r.ticket == after.agent.read.ticket and r.ticket == before.agent.read.ticket + 1
        and loading(after.agent)
    | _ => true
  })
```

### An answer replaces what the calendar had; one whose access is off or has no account leaves nothing behind, and one that failed, could not reach it or ran out keeps what was read before, as not up to date

Each calendar gives only its own events, and an event is never overdue
or done; the items are dated by the day the read was asked for.

```quint
pure def keeps(source: Source): bool =
  source == Ready or source == Broken or source == Unavailable or source == TimedOut

pure def answer(f: Feed, source: Source, items: List[Item]): Feed =
  { ...f, read: R::answer(f.read, source == Ready), source: source,
    day: if (source == Ready) f.asked else f.day,
    items: if (source == Ready) items else if (keeps(source)) f.items else List() }

pure def own(items: List[Item], origin: Origin): bool = items.every(i => i.origin == origin and not(i.overdue) and not(i.done))

pure def canCalendarRead(c: Cards, ticket: int, source: Source, items: List[Item]): bool =
  R::canAnswer(c.calendar.read, ticket) and source != Unanswered and source != TimedOut and own(items, PhoneCalendar)

pure def calendarRead(c: Cards, ticket: int, source: Source, items: List[Item]): Cards =
  { ...c, calendar: answer(c.calendar, source, items) }

pure def canAgentRead(c: Cards, ticket: int, source: Source, events: List[Item]): bool =
  R::canAnswer(c.agent.read, ticket) and source != Unanswered and source != TimedOut and own(events, AgentCalendar)

pure def agentRead(c: Cards, ticket: int, source: Source, events: List[Item]): Cards =
  { ...c, agent: answer(c.agent, source, events) }
```

### A read that gets no answer in time runs out, and keeps what was read before as not up to date

```quint
pure def late(f: Feed, now: int): bool = loading(f) and now >= f.since + patience

pure def canRanOut(c: Cards, now: int): bool = late(c.calendar, now) or late(c.agent, now)

pure def ranOut(c: Cards, now: int): Cards =
  { ...c, calendar: if (late(c.calendar, now)) answer(c.calendar, TimedOut, List()) else c.calendar,
    agent: if (late(c.agent, now)) answer(c.agent, TimedOut, List()) else c.agent }
```

### Every read ends, as long as its calendar answers or time passes: it is answered, or it runs out

```quint
pure def leadsToEveryReadEnds(c: Cards, later: Cards): bool =
  (loading(c.calendar) implies not(loading(later.calendar) and later.calendar.read.ticket == c.calendar.read.ticket))
    and (loading(c.agent) implies not(loading(later.agent) and later.agent.read.ticket == c.agent.read.ticket))

pure val fair_ranOut = "weak"
pure val fair_calendarRead = "weak"
pure val fair_agentRead = "weak"
```

### A restart forgets every read and keeps its tickets rising, so nothing read before it is drawn after it; it counts the day the shell tells it, never an earlier one

```quint
pure def restart(c: Cards, day: int): Cards =
  { calendar: { ...unfed, read: { status: R::Idle, ticket: c.calendar.read.ticket } },
    agent: { ...unfed, read: { status: R::Idle, ticket: c.agent.read.ticket } }, today: if (day > c.today) day else c.today }

pure def stepTicketsOnlyRise(before: Cards, via: str, after: Cards): bool =
  after.calendar.read.ticket >= before.calendar.read.ticket and after.agent.read.ticket >= before.agent.read.ticket
    and after.today >= before.today
```

### Each calendar holds only its own events, nothing comes from a calendar that never answered, whose access is off or that is not connected, and no read is dated after the day Home last looked

Discovered by the proof: the day Home last looked is never before the
first day, or a restart would date its empty reads after it.

```quint
pure def alwaysEachCalendarHoldsOnlyWhatItAnswered(c: Cards): bool =
  own(c.calendar.items, PhoneCalendar) and own(c.agent.items, AgentCalendar)
    and (c.calendar.items.length() > 0 implies keeps(c.calendar.source))
    and (c.agent.items.length() > 0 implies keeps(c.agent.source))

pure def alwaysNoReadIsFromALaterDay(c: Cards): bool =
  c.today >= 0 and c.calendar.day <= c.today and c.agent.day <= c.today
    and c.calendar.asked <= c.today and c.agent.asked <= c.today
```

### A calendar is unanswered only before its first answer

```quint
pure def alwaysAnAnswerIsRemembered(c: Cards): bool =
  (c.calendar.source == Unanswered implies not(c.calendar.read.status == R::Loaded or c.calendar.read.status == R::Failed))
    and (c.agent.source == Unanswered implies not(c.agent.read.status == R::Loaded or c.agent.read.status == R::Failed))
```

### Both calendars can be read at once; access can be off, a calendar unreachable or not connected, and a read can run out

```quint
pure def sometimesBothAreRead(c: Cards): bool = loading(c.calendar) and loading(c.agent)

pure def sometimesCalendarAccessIsOff(c: Cards): bool = c.calendar.source == Denied

pure def sometimesACalendarIsUnreachable(c: Cards): bool = c.calendar.source == Unavailable or c.agent.source == Unavailable

pure def sometimesTheAgentsCalendarIsNotConnected(c: Cards): bool = c.agent.source == NotConnected

pure def sometimesAReadRunsOut(c: Cards): bool = c.calendar.source == TimedOut or c.agent.source == TimedOut
```

### A restart can forget what was read

```quint
pure def sometimesARestartForgetsTheReads(c: Cards): bool =
  c.calendar.read.status == R::Idle and c.calendar.read.ticket > 0
```

## Story: The agenda card

> As the owner, I want the agenda card to lead with what needs me first: an
> overdue reminder before anything else, and otherwise the next event that
> has not ended, and to say where it was read.

### The agenda draws on both calendars and the reminders saved on the phone, leaving out a calendar Calendar hides and a reminder already done

The reminders come from the area that keeps them, and which calendars are
hidden from Calendar's display settings: 0 hides the agent's calendar,
any other number one of the phone's. Every item names where it was
read.

```quint
type Row = { title: str, detail: str }
type Mail = { connected: bool, unread: int, rows: List[Row], current: bool }
type Messaging = { connected: bool, unread: int, mentions: int, rows: List[Row], current: bool }
type Freshness = UpToDate | NotCurrent | Stale | SomeUnavailable
type Flows = { rows: List[Row], freshness: Freshness }
type Outcome = NoBrief | Finished | RunFailed
type Others = {
  image: bool, reminders: List[Item], hidden: Set[int], mail: Mail, telegram: Messaging, slack: Messaging, signal: Messaging,
  messages: List[Row], phone: List[Row], flows: Flows, brief: Outcome, clock: ClockNote,
}

pure def hiddenItem(i: Item, o: Others): bool =
  (i.origin == PhoneCalendar and o.hidden.contains(i.calendar)) or (i.origin == AgentCalendar and o.hidden.contains(0))

pure def onCard(i: Item, o: Others): bool = not(i.done) and not(hiddenItem(i, o))

pure def candidates(c: Cards, o: Others): List[Item] =
  c.calendar.items.concat(c.agent.items).concat(o.reminders.select(r => r.origin == Reminder)).select(i => onCard(i, o))
```

### An item stays on the card until it ends: a timed item through its last minute, an all-day item until its day is over, an overdue reminder until it is handled

An all-day item's dates are the owner's civil dates: the shell passes
them in as the midnights of the phone's own time zone they begin and end
at, as v121 read them, so today's all-day event stays until the owner's
midnight wherever the phone is. A reminder with a date but no time
counts as all day. The morning alert leaves it on the card. Home checks
again at local midnight and when a snooze ends, even without a sync.

```quint
pure def ongoing(i: Item, now: int): bool = i.overdue or (if (i.allDay) i.end > now else i.end >= now)
```

### The card leads with an overdue reminder, then the item that begins first; of two alike, the first read

```quint
pure def precedes(a: Item, b: Item): bool =
  (a.overdue and not(b.overdue)) or (a.overdue == b.overdue and a.begin < b.begin)

pure def lead(items: List[Item], now: int): List[Item] =
  items.foldl(List(), (best, i) =>
    if (not(ongoing(i, now))) best
    else if (best.length() == 0) List(i)
    else if (precedes(i, best.nthOr(0, i))) List(i)
    else best)
```

### Of two items alike, the card leads with the one read first

```quint
pure def lawTiesGoToTheFirstRead(a: Item, b: Item, now: int): bool =
  (ongoing(a, now) and ongoing(b, now) and not(precedes(a, b)) and not(precedes(b, a)))
    implies lead(List(a, b), now) == List(a)
```

### Under an overdue reminder the card also names the next item that is not overdue, so the reminder never hides it

```quint
pure def following(items: List[Item], now: int): List[Item] =
  if (lead(items, now).every(i => i.overdue) and lead(items, now).length() > 0)
    lead(items.select(i => not(i.overdue)), now)
  else List()
```

### The item the card leads with is one it was given, has not ended, and nothing given comes before it

```quint
pure def lawTheLeadIsCurrentAndFirst(items: List[Item], now: int): bool =
  lead(items, now).every(l => items.includes(l) and ongoing(l, now)
    and items.every(i => not(ongoing(i, now) and precedes(i, l))))
```

### There is a lead item whenever any item has not ended

```quint
pure def lawAnItemThatHasNotEndedIsNeverHidden(items: List[Item], now: int): bool =
  items.some(i => ongoing(i, now)) iff lead(items, now).length() == 1
```

### The item named under an overdue reminder is never overdue itself

```quint
pure def lawTheFollowingItemIsNotOverdue(items: List[Item], now: int): bool =
  following(items, now).every(f => not(f.overdue) and ongoing(f, now) and items.includes(f))
```

### A hidden calendar's event and a reminder already done are never on the card

```quint
pure def lawTheCardShowsOnlyWhatMayBeOnIt(cards: Cards, now: int, others: Others): bool =
  lead(candidates(cards, others), now).every(i => not(i.done) and not(hiddenItem(i, others)))
```

### The agenda card shows its item current, marks it not up to date, or is not drawn

The card is not drawn when nothing ahead is left. An event is not up to
date when its calendar failed, could not be reached, ran out or answered
on an earlier day. A reminder is not up to date while either calendar is
behind, because an event of that calendar may come before it.

```quint
type Card = Hidden | Current | NotUpdated

pure def upToDate(c: Cards, origin: Origin): bool =
  if (origin == PhoneCalendar) fresh(c.calendar, c.today)
  else if (origin == AgentCalendar) fresh(c.agent, c.today)
  else not(behind(c.calendar, c.today)) and not(behind(c.agent, c.today))

pure def agendaCard(c: Cards, now: int, o: Others): Card =
  val first = lead(candidates(c, o), now)
  if (first.length() == 0) Hidden else if (first.every(i => upToDate(c, i.origin))) Current else NotUpdated
```

### An event is shown as current only when its calendar answered today

```quint
pure def lawAnEventIsCurrentOnlyFromTodaysRead(cards: Cards, now: int, others: Others): bool =
  agendaCard(cards, now, others) == Current implies lead(candidates(cards, others), now).every(i =>
    (i.origin == PhoneCalendar implies (cards.calendar.source == Ready and cards.calendar.day == cards.today))
      and (i.origin == AgentCalendar implies (cards.agent.source == Ready and cards.agent.day == cards.today)))
```

### An agenda read on an earlier day, or kept through a failed read, can be shown

```quint
pure def sometimesTheAgendaIsFromAnEarlierDay(c: Cards): bool =
  c.calendar.items.length() > 0 and c.calendar.day < c.today and not(loading(c.calendar))

pure def sometimesAnAgendaOutlivesAFailedRead(c: Cards): bool = c.calendar.items.length() > 0 and c.calendar.source == Broken
```

## Story: The other cards

> As the owner, I want Home to show what waits for me in Messages, Phone,
> mail and Workflows, and my latest brief, and to show nothing for what has
> nothing.

### The Messages and Phone cards show their waiting rows, only on an Alpha image, and are not drawn without a row

Each card shows how many wait as a badge on its app's icon and lists the
two newest rows, worded as v121 worded them (a number's new missed calls as
one "Missed" or "Missed · 2" row, an unheard voicemail as "Voicemail ·
0:42"), with when the newest came ("now", "11m", "6:30 PM", "Fri") beside
the first, measured against Alpha's latest time.

```quint
pure def callsCard(image: bool, rows: List[Row]): Card = if (image and rows.length() > 0) Current else Hidden
```

### The mail card shows the unread count, senders and subjects only, never a message body; marked not up to date when Inbox's page is not, and not drawn without an account or a row

What Inbox loaded is what the card shows: Home reads no mail of its own.
The unread count is a badge on the card's icon, with "+" when Inbox's page
did not see every message. Beside the first message the card says
"Updating…" while Inbox reads its page, and otherwise when Inbox read it
("10:24 PM", or "Wed, Nov 25 10:24 PM" for an earlier day), marked when it
is not up to date. Only when Inbox's last read or account check failed does
a line under the messages say "Open to retry · last updated 10:24 PM", as
the Sunday demo build said it (Alpha 45f6bed30,
`apps/app/src/ui/overview/daily-overview.ts:171-198`). The card's spoken
description says that, or "Updating email…", or else "Recent email" when
Inbox's page did not see every message, else the account it read, and when
it was read ("Updated 10:24 PM").

```quint
pure def mailCard(m: Mail): Card =
  if (not(m.connected) or m.rows.length() == 0) Hidden else if (m.current) Current else NotUpdated
```

### Telegram, Slack and Signal show unread counts and up to two previews only for connected accounts with unread rows, and label stale data

Home uses the chat summaries the owner’s apps supply. A card needs at
least one preview row even when it has an unread count. Telegram and Slack
use the secondary count for mentions. Signal uses it for message requests.
The view labels the count accordingly and withholds the previews from
screen context.

```quint
pure def messagingCard(m: Messaging): Card =
  if (not(m.connected) or m.unread <= 0 or m.rows.length() == 0) Hidden else if (m.current) Current else NotUpdated

pure val messagingValues = Set(
  quietMessaging,
  { connected: true, unread: 0, mentions: 0, rows: List({ title: "Alex", detail: "Hi" }), current: true },
  { connected: true, unread: 2, mentions: 1, rows: List({ title: "Alex", detail: "Hi" }), current: true },
  { connected: true, unread: 2, mentions: 0, rows: List({ title: "#general", detail: "Update" }), current: false })

pure def lawMessagingCardHidesWhenDisconnectedOrQuiet(messaging: Messaging): bool =
  (not(messaging.connected) or messaging.unread <= 0 or messaging.rows.length() == 0)
    implies messagingCard(messaging) == Hidden
```

### The Workflows card shows the first two enabled rows and how many more, marked when they are not current, stale or partly unavailable, and is not drawn without a row

The enabled rows are the agent's workflows that are active and not
removed and its prompts that are on, as Workflows read them from the
routes the agent serves (`GET /api/workflow/workflows` and
`GET /api/triggers`); a list only one of them answered is partly
unavailable.
While Workflows reads its list again, as on every return to Home, the
card keeps what the last answer said: up to date after a read that
succeeded, stale after one that failed. It is not current only before
any answer, so a return to Home never flashes a freshness mark (the v119
card had none, 45f6bed30 apps/app/src/prototype/automations-adapter.ts:202).

```quint
pure def flowRows(f: Flows): List[Row] = f.rows.foldl(List(), (l, r) => if (l.length() < 2) l.append(r) else l)

pure def moreFlows(f: Flows): int = if (f.rows.length() > 2) f.rows.length() - 2 else 0

pure def workflowsCard(f: Flows): Card =
  if (f.rows.length() == 0) Hidden else if (f.freshness == UpToDate) Current else NotUpdated

pure def lawTheWorkflowsCardShowsTwoAndCountsTheRest(flows: Flows): bool =
  flowRows(flows).length() <= 2 and flowRows(flows).length() + moreFlows(flows) == flows.rows.length()
```

### The brief card shows the brief kept for Home, or that its run failed, and is not drawn without one

Which brief is kept, and for which agent, is the digests area's.

```quint
type BriefCard = NoBriefCard | BriefShown | FailureShown

pure def briefCard(brief: Outcome): BriefCard =
  if (brief == Finished) BriefShown else if (brief == RunFailed) FailureShown else NoBriefCard
```

### Visible cards follow timer, agenda, Messages, Phone, Workflows, mail, Telegram, Slack, Signal, brief and next alarm order

```quint
type Kind = TimerCard | AgendaCard | MessagesCard | PhoneCard | MailCard | TelegramCard | SlackCard | SignalCard | BriefOfToday | WorkflowsCard | AlarmCard

pure val cardOrder: List[Kind] = List(
  TimerCard, AgendaCard, MessagesCard, PhoneCard, WorkflowsCard, MailCard, TelegramCard, SlackCard, SignalCard, BriefOfToday, AlarmCard)

pure def shownBeside(kind: Kind, flows: Flows, brief: Outcome): bool =
  if (kind == BriefOfToday) briefCard(brief) != NoBriefCard
  else kind == WorkflowsCard and workflowsCard(flows) != Hidden

pure def drawn(c: Cards, now: int, o: Others, kind: Kind): bool =
  if (kind == TimerCard) timerCard(o.clock) != Hidden
  else if (kind == AlarmCard) alarmCard(o.clock) != Hidden
  else if (kind == AgendaCard) agendaCard(c, now, o) != Hidden
  else if (kind == MessagesCard) callsCard(o.image, o.messages) != Hidden
  else if (kind == PhoneCard) callsCard(o.image, o.phone) != Hidden
  else if (kind == MailCard) mailCard(o.mail) != Hidden
  else if (kind == TelegramCard) messagingCard(o.telegram) != Hidden
  else if (kind == SlackCard) messagingCard(o.slack) != Hidden
  else if (kind == SignalCard) messagingCard(o.signal) != Hidden
  else shownBeside(kind, o.flows, o.brief)

pure def row(c: Cards, now: int, o: Others): List[Kind] = cardOrder.select(k => drawn(c, now, o, k))
```

## Story: See my running timer first

> As the owner, I want a timer I started to be the first card on Home while
> it counts down or rings, so I see what is left of it before anything else.

### Clock tells Home whether a timer is running or ringing, or else whether an alarm is set ahead; a timer that runs or rings is shown as the timer card, otherwise the next alarm as the alarm card, and neither is drawn when Clock has neither

A paused timer is not shown. Which timer and which alarm, the timer's name
and the time left on it, or that its time is up, and when the alarm rings,
are Clock's: Clock draws both cards in the row's card look, counts the time
left from the time the shell passes it, and opens itself at its timers or
its alarms when one is pressed. Stopping a ringing timer stays in Clock's
alert.

On a Home screen with the native Clock widget, each refresh shows the
first running or ringing timer in Clock's order. The time left or
“Time's up” comes before its name so a long name cannot hide the status.
The widget shows the next alarm only when no timer is running or ringing.
Saving a timer from Clock refreshes the placed widget without waiting for
the next regular update or rereading unrelated apps. A timer change
retires the old countdown and any earlier read. An unavailable timer
list says “Timers unavailable” until the next successful refresh.
Tapping the native widget opens Clock normally, preserving its choice
of tab and storage.

```quint
type ClockNote = NoClockNote | ActiveTimer | NextAlarm

pure def timerCard(clock: ClockNote): Card = if (clock == ActiveTimer) Current else Hidden

pure def alarmCard(clock: ClockNote): Card = if (clock == NextAlarm) Current else Hidden
```

### A running or ringing timer is always the first card, and the next alarm is never drawn beside it

```quint
pure def lawATimerIsTheFirstCard(cards: Cards, now: int, others: Others): bool =
  timerCard(others.clock) != Hidden implies
    (row(cards, now, others).nthOr(0, AgendaCard) == TimerCard and not(row(cards, now, others).includes(AlarmCard)))
```

## Story: Open my day from a card

> As the owner, I want a tap on a card to open the app it comes from.

### Cards open their own apps, including Signal, with Calendar for agenda, Inbox for mail and Workflows for the brief. Only agenda retries a failed calendar read

The shell opens the app. The timer and alarm cards are Clock's to open,
so Home opens neither. A tap on the agenda card asks the phone's calendar
again only when its last read failed, could not reach it or ran out, and
no read is under way; not when access is off or it has not answered. A
tap never asks the agent's calendar again.

On split Home the Comms widget combines unread counts. When one named
Telegram, Signal or Slack source accounts for the whole displayed count,
a tap opens that signed app. Neither the preview nor a chat address goes
with the tap. A partial count stays marked partial. Mixing sources,
showing a count without a name or losing the signed destination keeps
the usual fallback to Messages, then Phone, then Ask Alpha if available.
The next refresh replaces the destination along with the summary.
The Day widget opens Calendar even when a reminder leads. When Android
reports a change of date, time or time zone, the placed Day and Clock
widgets drop stale times and refresh in the current zone.

```quint
pure def opens(kind: Kind): S::View =
  if (kind == TimerCard or kind == AlarmCard) S::Clock
  else if (kind == AgendaCard) S::Calendar
  else if (kind == MessagesCard) S::Messages
  else if (kind == PhoneCard) S::Phone
  else if (kind == MailCard) S::Inbox
  else if (kind == TelegramCard) S::Telegram
  else if (kind == SlackCard) S::Slack
  else if (kind == SignalCard) S::Signal
  else S::Workflows

pure def lawSignalCardNeedsUnreadChatsAndOpensSignal(cards: Cards, now: int, others: Others): bool =
  (drawn(cards, now, others, SignalCard) iff (others.signal.connected and others.signal.unread > 0 and others.signal.rows.length() > 0))
    and opens(SignalCard) == S::Signal

pure def failed(f: Feed): bool = not(loading(f)) and (f.source == Broken or f.source == Unavailable or f.source == TimedOut)

pure def canOpenCard(c: Cards, kind: Kind): bool = kind != MailCard and kind != TimerCard and kind != AlarmCard

pure def openCard(c: Cards, kind: Kind, now: int): Asked =
  val retry = kind == AgendaCard and failed(c.calendar)
  val calendar = if (retry) asking(c.calendar, now, c.today) else c.calendar
  { state: { ...c, calendar: calendar },
    out: List(Go({ view: opens(kind), visit: BareCard })).concat(if (retry) List(ReadCalendar({ ticket: calendar.read.ticket })) else List()) }
```

### A Workflows or Brief card beside the landscape Ask sheet opens Workflows from the same Home visit

Only a card still drawn can open Workflows from the uncovered Home
pane, with no Apps drawer, open app or text Ask above it and Ask Alpha
resting at its sheet. This rule does not see Home editing; keeping cards
closed while Home is edited is Home's rule. The
phone's landscape geometry and the same Shell route must still admit
the request when the app opens. Workflows opens beside the sheet, as any
app the owner opens does. The card opens the view without running a
workflow or acknowledging a brief.

```quint
pure def canOpenCardBeside(c: Cards, kind: Kind, shell: S::Shell, landscapePhone: bool, shown: bool): bool =
  shown and (kind == WorkflowsCard or kind == BriefOfToday) and not(shell.drawer)
    and S::adjacentAskSheet(shell, landscapePhone) and S::canOpenView(shell, opens(kind))

pure def openCardBeside(c: Cards, kind: Kind, shell: S::Shell, landscapePhone: bool, shown: bool): Asked =
  { state: c, out: List(Go({ view: opens(kind), visit: AdjacentCard({ kind: kind, route: shell.route }) })) }

pure val shellValues = Set(S::initial, S::raise(S::initial, S::Sheet), { ...S::raise(S::initial, S::Sheet), drawer: true })
pure val eval_witness_canOpenCardBeside = ("openCardBeside", WorkflowsCard, S::raise(S::initial, S::Sheet), true, true)
```

### The unread mail card opens Inbox without a search or message open

The card must be shown and Shell must admit opening Inbox. From bare
Home, no layer may be raised. Beside Ask, the Apps drawer must be closed,
no app or text Ask open, and Ask Alpha resting at its sheet. This rule
does not check the phone's orientation: the shell offers the beside tap
only on a landscape phone. The tap asks for one Go to Inbox, naming the
Shell route and whether it came from beside Ask. On that visit Inbox, not
this rule, keeps its selected account and folder and starts with no
message open and no search.

```quint
pure def canOpenMailCard(c: Cards, shell: S::Shell, beside: bool, shown: bool): bool =
  shown and S::canOpenView(shell, S::Inbox)
    and (if (beside) not(shell.drawer) and S::adjacentAskSheet(shell, true) else S::layers(shell) == 0)

pure def openMailCard(c: Cards, shell: S::Shell, beside: bool, shown: bool): Asked =
  { state: c, out: List(Go({ view: S::Inbox, visit: MailCardVisit({ route: shell.route, beside: beside }) })) }

pure val eval_witness_canOpenMailCard = ("openMailCard", S::raise(S::initial, S::Sheet), true, true)
```

### A tap opens exactly one app, and asks a calendar again only after its read did not succeed

```quint
pure def isCardTap(via: str): bool = via == "openCard" or via == "openCardBeside" or via == "openMailCard"

pure def stepATapOpensOneApp(before: Cards, via: str, after: Cards, out: List[Effect]): bool =
  (out.select(e => match e { | Go(g) => true | _ => false }).length() == 1 iff isCardTap(via))
    and ((via == "openCard" and out.some(e => match e { | ReadCalendar(r) => true | _ => false })) implies failed(before.calendar))
```
