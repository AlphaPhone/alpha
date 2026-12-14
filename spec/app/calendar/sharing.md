# Calendar sharing

What a reviewed read of the phone's calendar may tell the agent, and which
of its Calendar actions the phone offers it. eliza's agent runs each read
and checks what comes back; the approvals area decides whether it runs at
all. Calendar supplies the phone's side: the sheets the owner chooses on,
the read itself, and what Calendar says it shared. Each rule here is a
law on what those give.

## Story: Choose the calendars and see the answer before it is shared

> As the owner, I want to tick the calendars an availability check may
> read, see the exact answer, and never be shown as free when the phone
> could not tell.

### Nothing is ticked at first, and Check is offered for one to sixteen ticked calendars

Calendar names and accounts stay on the phone. The screen description
omits the calendar choices and the shown answer in either review placement.

```quint
pure val maxChosen = 16

pure def checkOffered(ticked: int): bool = ticked >= 1 and ticked <= maxChosen

pure def lawNothingTickedChecksNothing(ticked: int): bool = ticked <= 0 implies not(checkOffered(ticked))
```

### The phone can say the owner is free only when every calendar chosen lives on this phone

The freshness of a calendar synced from elsewhere cannot be told, so its
answer is unknown, never free.

```quint
type Answer = Free | Busy | Unknown

pure def availability(everyChosenIsLocal: bool, busyIntervals: int): Answer =
  if (not(everyChosenIsLocal)) Unknown else if (busyIntervals > 0) Busy else Free

pure def lawASyncedCalendarIsNeverFree(busyIntervals: int): bool = availability(false, busyIntervals) == Unknown

pure def lawABusyIntervalIsNeverFree(everyChosenIsLocal: bool, busyIntervals: int): bool =
  busyIntervals > 0 implies availability(everyChosenIsLocal, busyIntervals) != Free
```

### A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive

Anywhere else nothing is asked and nothing is read; Android's access is
asked next, and a refusal reads nothing. On the split phone, if Calendar
does not have read access, the owner can ask Android for read access alone.
This closes the review before the Android prompt opens. Even if access is
granted, the owner must ask again. A late grant never resumes the old request.

```quint
pure def availabilityAdmitted(homeOrCalendar: bool, sensitive: bool, shown: bool): bool = homeOrCalendar and not(sensitive) and shown

pure def splitSelectionAllowed(admitted: bool, alreadyGranted: bool, grantReturned: bool): bool =
  admitted and alreadyGranted and not(grantReturned)

pure def lawPermissionDoesNotResumeTheOldRequest(admitted: bool, alreadyGranted: bool): bool =
  not(splitSelectionAllowed(admitted, alreadyGranted, true)) and not(splitSelectionAllowed(admitted, false, false))

pure def lawElsewhereOrUnseenChecksNothing(sensitive: bool, shown: bool): bool =
  not(availabilityAdmitted(false, sensitive, shown)) and not(availabilityAdmitted(true, true, shown)) and not(availabilityAdmitted(true, sensitive, false))
```

### The sheet offers the phone's calendars with none ticked, reads only the ticked ones, and shares only a free or busy answer it showed

Check is the only way from the calendars to a read, the answer is shown
before Share, and Cancel, Back, Home or leaving Home and Calendar closes the
sheet with nothing shared.

On the split phone, Calendar shows the exact window in the phone's time
zone. A visit to another app, loss of focus, a change of owner or a
different request closes the review. The phone checks the selected local
calendars again on Share. Only the same answer for the same selection,
window and visit can go back. A changed source or answer, a failed check
or an expired request shares nothing. Alpha receives the count of selected
calendars, the window, the free or busy result, the clipped intervals with
their all-day and tentative flags and the number of transparent events
ignored. Names, account labels, titles, places, notes and guests stay on
the phone.

```quint
type Checking = Closed | Choosing | Reading | Answered | Sharing
type Availability = { checking: Checking, offered: Set[str], ticked: Set[str], answer: Answer }

pure val initial: Availability = { checking: Closed, offered: Set(), ticked: Set(), answer: Unknown }

pure val calendarValues = Set("a", "b", "c")
pure val calendarsValues = Set(Set(), Set("a"), Set("a", "b"))

pure def canShowCalendars(s: Availability, calendars: Set[str]): bool = s.checking == Closed and calendars.size() > 0

pure def showCalendars(s: Availability, calendars: Set[str]): Availability =
  { checking: Choosing, offered: calendars, ticked: Set(), answer: Unknown }

pure def canTick(s: Availability, calendar: str): bool =
  s.checking == Choosing and s.offered.contains(calendar)
    and (s.ticked.contains(calendar) or s.ticked.size() < maxChosen)

pure def tick(s: Availability, calendar: str): Availability =
  { ...s, ticked: if (s.ticked.contains(calendar)) s.ticked.exclude(Set(calendar)) else s.ticked.union(Set(calendar)) }

pure def canCheck(s: Availability): bool = s.checking == Choosing and checkOffered(s.ticked.size())

pure def check(s: Availability): Availability = { ...s, checking: Reading }

pure def canAnswered(s: Availability, answer: Answer): bool = s.checking == Reading and answer != Unknown

pure def answered(s: Availability, answer: Answer): Availability = { ...s, checking: Answered, answer: answer }

pure def canShare(s: Availability): bool = s.checking == Answered

pure def share(s: Availability): Availability = { ...s, checking: Sharing }

pure def canClose(s: Availability): bool = s.checking != Closed

pure def close(s: Availability): Availability = initial

pure def alwaysOnlyTickedOfferedCalendarsAreRead(s: Availability): bool =
  s.ticked.subseteq(s.offered) and s.ticked.size() <= maxChosen
    and ((s.checking == Reading or s.checking == Answered or s.checking == Sharing) implies checkOffered(s.ticked.size()))

pure def alwaysOnlyAFreeOrBusyAnswerIsShown(s: Availability): bool =
  (s.checking == Answered or s.checking == Sharing) iff s.answer != Unknown

pure def sometimesAnAnswerIsShared(s: Availability): bool = s.checking == Sharing

pure def shareReviewed(s: Availability, sameVisit: bool, sameSources: bool, sameAnswer: bool): bool =
  s.checking == Sharing and s.answer != Unknown and checkOffered(s.ticked.size())
    and sameVisit and sameSources and sameAnswer

pure def lawChangedReviewSharesNothing(s: Availability, sameVisit: bool, sameSources: bool, sameAnswer: bool): bool =
  (not(sameVisit) or not(sameSources) or not(sameAnswer)) implies
    not(shareReviewed(s, sameVisit, sameSources, sameAnswer))
```

## Story: Let a reviewed step read my phone's calendars for the range I approved

> As the owner, I want an approved step to read only the calendars and
> dates I reviewed, only titles and times, and nothing when the phone could
> not read them all.

### A range is read only while Calendar can be seen and Android lets it read the calendar

A hidden page, a locked screen, or access Android refused starts nothing.

```quint
pure def rangeAdmitted(shown: bool, access: bool): bool = shown and access

pure def lawUnseenOrRefusedReadsNothing(shown: bool, access: bool): bool =
  not(rangeAdmitted(false, access)) and not(rangeAdmitted(shown, false))
```

### Only a whole read within the step's limit is shared, with titles and times alone

A read the phone cut short or refused, more events than the step allows,
or a result eliza does not admit shares nothing. Places, notes and guests
never leave the phone.

```quint
type Range = Shared | TooMany | Incomplete | Unavailable | Unverified

pure def rangeOutcome(readOk: bool, whole: bool, events: int, maximum: int, admitted: bool): Range =
  if (not(readOk)) Unavailable
  else if (not(whole)) Incomplete
  else if (events > maximum) TooMany
  else if (not(admitted)) Unverified
  else Shared

pure val eventsValues = Set(0, 1, 201)
pure val maximumValues = Set(1, 200)

pure def lawACutShortReadSharesNothing(events: int, maximum: int, admitted: bool): bool =
  rangeOutcome(true, false, events, maximum, admitted) != Shared

pure def lawOverTheLimitSharesNothing(maximum: int, admitted: bool): bool =
  rangeOutcome(true, true, maximum + 1, maximum, admitted) != Shared
```

### An event is in the range when its time overlaps it; one without length when it begins inside

An all-day event's dates are taken as the same dates in the step's time
zone.

```quint
pure def overlaps(begins: int, ends: int, start: int, end: int): bool =
  if (begins == ends) begins >= start and begins < end else begins < end and ends > start

pure val beginsValues = Set(0, 5, 10)
pure val endsValues = Set(0, 5, 10)
pure val startValues = Set(5)
pure val endValues = Set(10)

pure def lawEndingAsTheRangeStartsIsOutside(begins: int): bool = begins < 5 implies not(overlaps(begins, 5, 5, 10))
```

## Story: Hear what is on my days, and change the event I pointed at, without a card

> As the owner, I want "what's on my calendar today?" answered from the calendars
> my phone shows and "what's next?" answered from my phone's own calendar as
> soon as I ask. When I say "change the 5pm event to 6pm", I want that event's
> form to open with the change filled in, so I can review it before saving.

### The days the owner asked about are read from the calendars Calendar shows, with titles and times alone

The agent's day read (`calendar_read_day`) names a first civil day and one
to thirty-one days. It runs with no card, as the owner's own message asked,
and only while Alpha can be seen. The phone reads its own calendar for
those days, and the agent's calendar feed too, which holds the connected
Google calendars Calendar shows beside the phone's, and tells the agent
the events of both that fall on those days, in time order, at most two
hundred: each title and its start and end, never places, notes or guests,
with the phone's zone and whether that is every event. It is every event
only when the phone's read was whole and the feed either says no account
is connected or gave the days whole; a feed that could not be read, or
gave the days only in part, leaves the answer short of every event. Where Android has not let Calendar read the phone's calendar, the
answer says so, and Ask Alpha tells the owner to give Calendar access;
nothing asks Android for it. A read the phone could not make tells the
agent nothing. Ask Alpha shows the agent's answer under the owner's
message. The agent's read of the next event (`calendar_read_next`) also
runs with no card, only while Alpha can be seen, and reads the phone's own
calendar alone, from now to the start of the thirtieth day after today: the
phone tells the agent the one event that is on, all day, or starts soonest
in that time, by its title and times alone, with the phone's zone, or that
there is none. A next read cannot say that Calendar lacks access, so there
it tells the agent nothing, as it does when the phone gave more events
than it reads at once.

```quint
type DayRead = DayShared | DayNeedsAccess | DayUnavailable

pure def dayRead(shown: bool, access: bool, readOk: bool): DayRead =
  if (not(shown)) DayUnavailable
  else if (not(access)) DayNeedsAccess
  else if (not(readOk)) DayUnavailable
  else DayShared

pure def lawAnUnseenPhoneSharesNoDay(access: bool, readOk: bool): bool =
  dayRead(false, access, readOk) == DayUnavailable

pure def lawADayIsSharedOnlyFromAReadThePhoneGave(shown: bool, access: bool, readOk: bool): bool =
  (dayRead(shown, access, readOk) == DayShared) iff (shown and access and readOk)

type FeedDay = NoAccountConnected | FeedWhole | FeedInPart | FeedUnread

pure def dayWhole(phoneWhole: bool, feed: FeedDay): bool =
  phoneWhole and (feed == NoAccountConnected or feed == FeedWhole)

pure def lawADayIsWholeOnlyWhenBothReadsAre(phoneWhole: bool, feed: FeedDay): bool =
  dayWhole(phoneWhole, feed) iff (phoneWhole and feed != FeedInPart and feed != FeedUnread)
```

### A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not

The agent's change (`calendar_edit_local`) says how the owner pointed at an
event (its title, its day, its start on the phone's clock) and what to
change (a new start, day, length, title, place or notes). When the owner
asks directly and the phone can confirm that request, the form itself
can serve as the review. Calendar reads the day given, or today, again from every source it
may read, and looks among the events it shows: on the day given, else on
the first day from today that has a match; starting at the time given;
titled exactly as given where any is, else holding those words. Every
event that matches counts, whether or not Calendar's form may change it.
Only when exactly one matches, and Calendar's own form may change it, does
it open in that form, in front beside Ask Alpha, holding the
change as its first edit: the event keeps its day, its length and every
other field unless the owner changed it, and an all-day event moves only
to another day. Nothing is saved until the owner saves the form. The agent
is told the form opened, with the event as found and as the form holds it;
or that no event matched; that several did, with the first five, even
when only one of them could be changed; that the one event is one Calendar's form cannot change (read-only, or one of the
phone's that repeats or lasts all day, which Android Calendar edits); that
another form or draft is in the way; or that Calendar may read no
calendar. Only then, with nothing opened, does Ask Alpha show the agent's
answer under the owner's message; a form that opened speaks for itself.

A timed draft needs one possible instant for each local time shown in the
editor. If a clock change skips a time or repeats it, Calendar leaves the
event alone. When the form appears, the events Calendar now shows must
still identify that same single event. If another match has arrived,
Calendar withdraws its untouched draft. An edit the owner made stays open.

```quint
type EditForm = FormOpened | NoEventMatches | SeveralEventsMatch | EventReadOnly | DraftInTheWay | CalendarNeedsAccess

pure def editForm(access: bool, draftKept: bool, matches: int, editable: bool): EditForm =
  if (not(access)) CalendarNeedsAccess
  else if (draftKept) DraftInTheWay
  else if (matches < 1) NoEventMatches
  else if (matches > 1) SeveralEventsMatch
  else if (not(editable)) EventReadOnly
  else FormOpened

pure val matchesValues = Set(-1, 0, 1, 2)

pure def lawOnlyOneChangeableMatchOpensItsForm(access: bool, draftKept: bool, matches: int, editable: bool): bool =
  (editForm(access, draftKept, matches, editable) == FormOpened) iff (access and not(draftKept) and matches == 1 and editable)

pure def lawADraftInTheWayIsNeverReplaced(access: bool, matches: int, editable: bool): bool =
  editForm(access, true, matches, editable) != FormOpened
```

### A late answer belongs to the message that asked for the edit

In the separate Assistant and Ask Alpha sheet, a direct request can skip
the card only for a single change the owner asked for in that visit. The
chat must have kept the owner's message and be able to receive the answer.
If Ask before acting is on, the owner wanted a review, or the chat cannot
verify direct input, the owner reviews the request first. A new request,
leaving the chat or changing accounts before the handoff retires the old
permission. Opening Calendar never grants permission to save.

Opening the editor can itself take focus away from chat. Once Calendar
has taken the approved request, only its own confirmed result can finish
that attempt. A form that opened needs no extra answer. Otherwise the
phone asks for one answer to that request. It checks the signed-in
owner, the running agent session, the calling app, the conversation and
both the submitted and recorded message identifiers. A missing, changed
or redacted question or answer cannot be used to add an answer.

Each routed question has space for one Calendar answer. If two or more
pending Calendar checks or edits compete to answer that same question,
the phone starts none of them. A proposal for a different question does
not interfere.

If the connection breaks while collecting an answer, the phone can ask
once more for the same answer with the identical completion request.
The owner, app, session, enrollment, question and permission must still
match, the phone must be unlocked, and the agent must still show that
exact operation, attempt and applied receipt within the time limit.
A refusal, a missing receipt or a changed result stops recovery. The
phone never repeats a Calendar operation, approval, claim or receipt to
obtain an answer. The agent can return the answer it already kept.

In the resident Ask Alpha dock, an availability check also needs the
same visible Home or signed Calendar window throughout review, until
Calendar takes the approved request. The dock always asks for review.
It checks the answer against both messages in the agent's history and
adds it once as plain text to the retained exchange. A collapsed dock
stays collapsed. A later question, draft or voice session stays as it
was. If the exchange is gone, the screen is protected or locked, or the
owner, session or conversation changed, the dock adds nothing. The
answer already saved by the agent stays in its original conversation.

On return to the same conversation, chat in the separate Assistant and
Ask Alpha activities checks the most recent twelve
eligible exchanges for a waiting answer. It stores the answer as plain
text under the original exchange, even if the owner has since asked
something else there. It leaves the current draft, voice, navigation and
any open review alone. Only the same saved answer can be acknowledged.
If acknowledgement was interrupted, confirming that saved answer again
adds no copy. No later answer can authorize another change.

```quint
type EditAccess = RetiredEdit | ReviewEdit | DirectEdit

pure def editAccess(sameVisit: bool, askedDirectly: bool, askFirst: bool, canReceive: bool): EditAccess =
  if (not(sameVisit)) RetiredEdit
  else if (askedDirectly and not(askFirst) and canReceive) DirectEdit
  else ReviewEdit

pure def lawLeavingRetiresTheEdit(askedDirectly: bool, askFirst: bool, canReceive: bool): bool =
  editAccess(false, askedDirectly, askFirst, canReceive) == RetiredEdit

pure def lawAskFirstStillNeedsReview(askedDirectly: bool, canReceive: bool): bool =
  editAccess(true, askedDirectly, true, canReceive) == ReviewEdit

pure def askForEditAnswer(form: EditForm, confirmedAttempt: bool, sameOwner: bool, canReceive: bool): bool =
  form != FormOpened and confirmedAttempt and sameOwner and canReceive

pure def lawAnOpenFormSpeaksForItself(confirmedAttempt: bool, sameOwner: bool, canReceive: bool): bool =
  not(askForEditAnswer(FormOpened, confirmedAttempt, sameOwner, canReceive))

pure def lawNoEditAnswerMovesBetweenOwners(form: EditForm, canReceive: bool): bool =
  not(askForEditAnswer(form, true, false, canReceive))

type EditExchange = UnverifiedExchange | WaitingForAnswer | SavedSameAnswer | DifferentAnswer
type EditDelivery = LeaveChatAlone | StoreUnderQuestion | AcknowledgeSavedAnswer

pure def deliverEdit(exchange: EditExchange, exactOrigin: bool, readable: bool): EditDelivery =
  if (not(exactOrigin and readable)) LeaveChatAlone
  else if (exchange == WaitingForAnswer) StoreUnderQuestion
  else if (exchange == SavedSameAnswer) AcknowledgeSavedAnswer
  else LeaveChatAlone

pure def lawOnlyAnExistingExactAnswerIsAcknowledged(exchange: EditExchange, exactOrigin: bool, readable: bool): bool =
  (deliverEdit(exchange, exactOrigin, readable) == AcknowledgeSavedAnswer) iff (exchange == SavedSameAnswer and exactOrigin and readable)

pure def lawAWaitingQuestionReceivesOneAnswer(exchange: EditExchange, exactOrigin: bool, readable: bool): bool =
  (deliverEdit(exchange, exactOrigin, readable) == StoreUnderQuestion) iff (exchange == WaitingForAnswer and exactOrigin and readable)
```

## Story: Be told plainly what the agent was shown of an event I named

> As the owner, I want the agent's reply about an event I named to say it
> was shared only when it was, and otherwise why not, and a change I named
> to touch only the event I have open.

### What Calendar tells the agent says shared exactly when the event was shared, and otherwise why not

The event must be open, unchanged since it was shown, and called what the
owner said; the owner can cancel the phone's Share review.

```quint
type Named = NamedShared | NotOpen | Changed | NameDiffers | Cancelled | NamedUnavailable
type Said = SaysShared | SaysOpenIt | SaysItChanged | SaysTheNameDiffers | SaysNotShared

pure def said(result: Named): Said =
  match result {
    | NamedShared => SaysShared
    | NotOpen => SaysOpenIt
    | Changed => SaysItChanged
    | NameDiffers => SaysTheNameDiffers
    | _ => SaysNotShared
  }

pure def lawSaysSharedOnlyWhenShared(result: Named): bool = (said(result) == SaysShared) iff (result == NamedShared)
```

### The phone's Share review is offered only for the event open on a Calendar screen that is not sensitive

```quint
pure def shareOffered(onCalendar: bool, sensitive: bool, selected: bool): bool = onCalendar and not(sensitive) and selected

pure def lawASensitiveScreenSharesNothing(onCalendar: bool, selected: bool): bool = not(shareOffered(onCalendar, true, selected))
```

### A change or deletion of an event the owner named is asked only for the open event, and only when its title is that name

Titles are compared trimmed, with runs of spaces folded and case folded;
the phone still checks the event's revision before anything is written.

```quint
pure def namedChangeAllowed(selected: bool, titleMatches: bool): bool = selected and titleMatches

pure def lawAnotherEventIsNeverChanged(selected: bool, titleMatches: bool): bool =
  not(namedChangeAllowed(selected, false)) and not(namedChangeAllowed(false, titleMatches))
```

### An event the owner named with nothing open is the one event Calendar shows under that title, opened before it is changed or deleted

"Delete the test event" with no event open in Calendar names it by its
title alone. Once the owner approves the card, Calendar comes to the front
and looks among the events it shows, from today on, for those titled
exactly that name (compared as above) on the first day that has any. The
one it finds opens, and the change or deletion then goes on as for an
event the owner opened, through the phone's own review. When none is
titled that name, the agent is told that no event matched and nothing
changes; when several are, it is told so and none opens. A deletion the
agent offered after reading a day the owner pointed at carries that day
and, unless the event is all day, its start: Calendar then looks only on
that day, at that start, so an earlier event of the same title is never
the one deleted, and the card names the day and time. An event already
open is used as it is, and only when its title is that name and, for such
a deletion, it is on that day at that start.

```quint
type NamedTarget = UseTheOpenEvent | OpenTheOneFound | NoneFound | SeveralFound

pure def namedTarget(eventOpen: bool, found: int): NamedTarget =
  if (eventOpen) UseTheOpenEvent else if (found <= 0) NoneFound else if (found == 1) OpenTheOneFound else SeveralFound

pure def lawOnlyTheOneEventFoundIsOpened(found: int): bool = (namedTarget(false, found) == OpenTheOneFound) iff (found == 1)

pure def lawAnOpenEventIsNeverReplaced(found: int): bool = namedTarget(true, found) == UseTheOpenEvent
```

## Story: Delete only after I said yes

> As the owner, I want a deletion the agent asked me about to go ahead only
> when my own reply was yes, and a no never to be overridden.

### Only the owner's first reply after the question counts, and only a yes or the event's whole title is a yes

A reply that asks something back is never a yes, and nothing the agent
plans afterwards can delete over a no.

```quint
type Reply = Yes | Title | No | Question | Other

pure def deleteConfirmed(firstReply: bool, reply: Reply, targetMatches: bool): bool =
  firstReply and (reply == Yes or reply == Title) and targetMatches

pure def lawANoNeverDeletes(firstReply: bool, targetMatches: bool): bool =
  not(deleteConfirmed(firstReply, No, targetMatches)) and not(deleteConfirmed(firstReply, Question, targetMatches))
```

## Story: Offer the agent only the Calendar actions this phone runs

> As the owner, I want the agent to ask only for the Calendar actions my
> phone can review and carry out, so it never offers one that would fail.

### A local event is always offered; every other action only when the agent offers it

The phone always advertises a local event, one the owner keeps on the
phone's own calendar. The agenda read is how the agent answers what is on
the day Calendar shows from the phone's own calendar, so the phone
advertises it whenever the agent offers it, and never otherwise, as it does
the next event and range reads. A new event the agent proposes opens
Calendar's own new-event form (`calendar.draft.v1`), advertised only when
the agent offers it, like the named target a named change needs. The day
read (`calendar.day-read.v1`) and the form of an event the owner asked to
change (`calendar.edit-draft.v1`) are not among the actions this rule
covers.

```quint
type Action = LocalEvent | AgendaRead | CreateOnPhone | NextRead | AvailabilityRead | NamedRead

pure def advertised(offer: Action, offered: bool): bool =
  offer == LocalEvent or offered

pure def lawNothingUnofferedIsAdvertised(offer: Action): bool =
  offer == LocalEvent or not(advertised(offer, false))
```
