# Agent requests

What the agent may ask of the phone: a call, a text, or a contact changed
or deleted. A new contact the agent asks for opens Contacts' own form
instead, holding what the owner gave, for the owner to save there
([Contacts](./)). The agent names a contact by search text; the search runs
on the phone and the agent never receives the address book. A call or a
text may instead name a number the owner wrote in the request, and such a
number is never searched for. The owner
sees the exact number, or the contact before and after, on the phone and
approves each request; nothing happens without that. When a search for a call
or a text finds exactly one number and no more matched, that number is shown
for review at once; when several matched or more matched than are shown, the
owner picks the exact number first. A call the owner
approves is handed to the phone's dialer, as in [Phone](../phone/); a text is
sent once, as in [Sending](../messages/sending.md); a contact change is
written as in [Contacts](./). A text the agent only drafts is
[Alpha's suggestion](../messages/composer.md), which never sends. The agent is told only how its
request ended.

## Domain

### Who sends an event

The owner, the agent, and the phone answering what Alpha asked of it.

```quint
type Actor = Owner | Agent | Device
```

### What a request holds

One request at a time and its ticket: what was asked, how far it got, how many contacts
or numbers the search found, whether more matched than are shown, whether a call or a text
names a number the owner wrote rather than a contact, whether the number is an emergency number, the
exact number, text and contact the request acts on, the search, the review
shown to the owner, the action taken and how the request ended.

```quint
import read as R from "../../kit/read"
import review as V from "../../kit/review"
import attempt as A from "../../kit/attempt"

type Ask = Dial | Text | ChangeContact | DeleteContact
type Stage = Quiet | Looking | Choosing | Shown | Acting | Confirming | Ended
type Ending = Done | Declined | Withdrawn | NotFound | Unavailable | EmergencyRefused | NotWritten | Unchanged | NotDone | Unsure
type Request = {
  request: int, stage: Stage, ask: Ask, matches: int, more: bool, addressed: bool, emergency: bool,
  number: str, text: str, contact: str,
  lookup: R::Read, review: V::Review, attempt: A::Attempt, ending: Ending,
}

pure val initial: Request = {
  request: 0, stage: Quiet, ask: Dial, matches: 0, more: false, addressed: false, emergency: false,
  number: "", text: "", contact: "",
  lookup: R::unread, review: V::unreviewed, attempt: A::plan(0), ending: Done,
}
```

### What a request asks of the phone and tells the agent

A search of the contacts on the phone, the approved action under its
number (a handoff to the dialer, a text under its operation ID, or one write
naming the version of the contact the owner was shown), a read of the
phone's own send record for a text whose outcome is not yet known, and the
agent's answer.

```quint
type Effect =
  | Search({ ticket: int })
  | Act({ id: int, ask: Ask, number: str, text: str, contact: str })
  | ReadBack({ id: int })
  | Answer({ ending: Ending })

type Moved = { state: Request, out: List[Effect] }

pure def told(ending: Ending): List[Effect] = List(Answer({ ending: ending }))

pure def acting(id: int, r: Request): List[Effect] =
  List(Act({ id: id, ask: r.ask, number: r.number, text: r.text, contact: r.contact }))

pure def acts(out: List[Effect]): bool = out.some(e => match e { | Act(a) => true | _ => false })
```

### What the simulator tries

```quint
pure val ticketValues = Set(1, 2)
pure val requestValues = Set(1, 2, 3)
pure val shownValues = Set(1, 2, 3)
pure val idValues = Set(1, 2, 3)
pure val matchesValues = Set(-1, 0, 1, 2)
pure val numberValues = Set("", "+14155550100")
pure val textValues = Set("", "Running late")
pure val contactValues = Set("", "7")
pure val unitsValues = Set(0, 70, 71, 134, 135, 160, 161, 306, 307)
pure val weight_found = 3
pure val weight_approve = 3
```

## Story: Let the agent ask for a call or a contact change

> As the owner, I want the agent to ask for a call, a text or a change to my
> contacts by name, have the contact found on my phone, and see exactly
> what it would do.

### Only the agent asks, and only when no other request is open

A call or a text to a number is shown at once. A call or a text to a
contact, and a change or deletion first search the contacts
on the phone. A call to an emergency number is refused at once, with the
reason. Locking the phone leaves a request that is looking, offering a
choice or shown as it is: nothing but the events below ends it.

```quint
pure def open(r: Request): bool = r.stage != Quiet and r.stage != Ended

pure def finish(ending: Ending, r: Request): Moved =
  { state: { ...r, stage: Ended, ending: ending }, out: told(ending) }

pure def anew(v: V::Review): V::Review = V::present(V::revise(v))

pure def canAsked(r: Request, ask: Ask, byName: bool, emergency: bool, written: bool, pictures: bool, number: str, text: str, by: Actor): bool =
  by == Agent and not(open(r)) and (byName or not(reachesANumber(ask)) or number != "")

pure def reachesANumber(ask: Ask): bool = ask == Dial or ask == Text

pure def stepEveryNewRequestTakesANewTicket(before: Request, via: str, after: Request): bool =
  after.request == (if (via == "asked") before.request + 1 else before.request)

pure def asked(r: Request, ask: Ask, byName: bool, emergency: bool, written: bool, pictures: bool, number: str, text: str, by: Actor): Moved =
  val fresh = {
    ...r, request: r.request + 1, ask: ask, matches: 0, more: false, contact: "",
    number: if (reachesANumber(ask) and not(byName)) number else "", text: if (ask == Text) text else "",
    addressed: reachesANumber(ask) and not(byName), emergency: ask == Dial and emergency and not(byName),
  }
  val lookup = R::ask(r.lookup)
  if (fresh.emergency) finish(EmergencyRefused, fresh)
  else if (reachesANumber(ask) and not(byName) and not(written)) finish(NotWritten, fresh)
  else if (ask == Text and pictures) finish(Unavailable, fresh)
  else if (reachesANumber(ask) and not(byName)) { state: { ...fresh, stage: Shown, matches: 1, review: anew(r.review) }, out: List() }
  else { state: { ...fresh, stage: Looking, lookup: lookup }, out: List(Search({ ticket: lookup.ticket })) }
```

### A call or a text to a number reaches only a number the owner wrote

The agent may name a number only when the owner wrote that number in the
request; any other number, such as one taken from a message's body or
written in place of a contact, ends the request at once, saying the number
is not one the owner wrote. A call to an emergency number is refused as an
emergency call first, whether or not the owner wrote it. A number is never
searched for.

```quint
pure def alwaysOnlyANumberIsRefusedAsNotWritten(r: Request): bool =
  (r.stage == Ended and r.ending == NotWritten) implies reachesANumber(r.ask)

pure def sometimesNotWritten(r: Request): bool = r.stage == Ended and r.ending == NotWritten and r.ask == Text
```

### A text with pictures the agent asks for answers that it is unavailable

Only the owner sends pictures, from the composer.

```quint
pure def sometimesPicturesUnavailable(r: Request): bool = r.stage == Ended and r.ending == Unavailable and r.ask == Text and r.lookup.ticket == 0
```

### Only the phone answers the newest search, and the request goes on by what it found

For a call or a text, the search finds numbers: each number of each
matching contact is one choice. When none matched, the request ends as not
found; when exactly one matched and no more matched, that number is shown for
review at once (unless it is an emergency call, which is refused at once);
when several matched or more matched than are shown, the owner picks the exact
number first. For a change or a deletion it finds contacts: none ends the
request, one (with no more matching) is shown, and several or more are offered
for the owner to choose. A change that would leave the one contact found as it
is ends at once, since it is never offered. A failed search ends the request as unavailable.

```quint
pure def canFound(r: Request, ticket: int, matches: int, more: bool, contact: str, number: str, by: Actor): bool =
  by == Device and r.stage == Looking and R::canAnswer(r.lookup, ticket) and matches >= 0
    and ((matches == 1 and not(more)) implies (contact != "" and (reachesANumber(r.ask) implies number != "")))

pure def found(r: Request, ticket: int, ok: bool, matches: int, more: bool, unchanged: bool, emergency: bool, contact: str, number: str, by: Actor): Moved =
  val sole = ok and matches == 1 and not(more)
  val searched = {
    ...r, lookup: R::answer(r.lookup, ok), matches: matches, more: ok and more and matches >= 1,
    contact: if (sole) contact else "",
    number: if (sole and reachesANumber(r.ask)) number else "",
    emergency: sole and r.ask == Dial and emergency,
  }
  if (not(ok)) finish(Unavailable, searched)
  else if (matches == 0) finish(NotFound, searched)
  else if (matches >= 2 or more) { state: { ...searched, stage: Choosing }, out: List() }
  else if (searched.emergency) finish(EmergencyRefused, searched)
  else if (r.ask == ChangeContact and unchanged) finish(Unchanged, searched)
  else { state: { ...searched, stage: Shown, review: anew(r.review) }, out: List() }
```

### The owner picks the exact number or the one contact, and that one is shown

A call to a number the phone judges an emergency number is refused with
the reason. A change that would leave the chosen contact as it is ends at
once.

```quint
pure def canChoose(r: Request, request: int, number: str, contact: str, emergency: bool, unchanged: bool, by: Actor): bool =
  by == Owner and request == r.request and r.stage == Choosing and contact != "" and (reachesANumber(r.ask) iff number != "")

pure def choose(r: Request, request: int, number: str, contact: str, emergency: bool, unchanged: bool, by: Actor): Moved =
  val chosen = { ...r, number: number, contact: contact, emergency: r.ask == Dial and emergency }
  if (chosen.emergency) finish(EmergencyRefused, chosen)
  else if (r.ask == ChangeContact and unchanged) finish(Unchanged, chosen)
  else { state: { ...chosen, stage: Shown, matches: 1, review: anew(r.review) }, out: List() }
```

### A change that would leave the contact as it is is never offered

```quint
pure def alwaysAnUnchangedContactIsNeverOffered(r: Request): bool =
  (r.stage == Ended and r.ending == Unchanged) implies (r.ask == ChangeContact and not(r.review.showing))
```

### A change is shown line by line, and a removed value never reads as kept

Each number and address of the contact is a line of its own, never cut
short, that says in words what the change does to it: Remove, with the value
struck through; Add, with the value in bold; or Keep. A deletion reads the
contact first and shows each of its lines as Remove. A new name also shows
"Rename from" with the old name. A new number that is already saved under
another contact's name shows that contact's name beside it. The phone looks
a name up in at most ten contacts; that limit is the phone's, not the
model's. When a search that succeeded and found at least one reports that
more matched, the review says so.

```quint
type LineChange = RemoveLine | AddLine | KeepLine

pure val maxMatches = 10

pure def lineChange(before: bool, after: bool): LineChange =
  if (before and not(after)) RemoveLine else if (after and not(before)) AddLine else KeepLine

pure def lawARemovedValueNeverReadsAsKept(before: bool, after: bool): bool =
  (before and not(after)) iff lineChange(before, after) == RemoveLine

pure def alwaysAShownRequestNamesWhatItActsOn(r: Request): bool =
  (r.stage == Shown or r.stage == Acting or r.stage == Confirming) implies
    ((reachesANumber(r.ask) implies r.number != "") and ((r.ask == ChangeContact or r.ask == DeleteContact) implies r.contact != ""))

pure def alwaysMoreMatchedOnlyAfterASearch(r: Request): bool =
  r.more implies (r.lookup.status == R::Loaded and r.matches >= 1)
```

### A text's review says when it likely goes as several linked texts

Android divides a long text itself. A text all in the GSM alphabet fits 160
characters in one text and 153 in each part once it is divided, a character
of the alphabet's extension costing two; any other text fits 70 UTF-16
units, and 67 in each part. A text that fits in one says nothing; a longer
one reads "It likely goes as N linked texts", worded as likely since a
carrier's settings can change the count (AC-20).

```quint
pure val gsmSingle = 160
pure val gsmPart = 153
pure val wideSingle = 70
pure val widePart = 67

pure def likelyParts(units: int, gsm: bool): int =
  val single = if (gsm) gsmSingle else wideSingle
  val part = if (gsm) gsmPart else widePart
  if (units <= single) 1 else (units + part - 1) / part

pure def lawATextThatFitsOneSaysNothing(units: int, gsm: bool): bool =
  (units <= (if (gsm) gsmSingle else wideSingle)) iff likelyParts(units, gsm) == 1

pure def lawALongerTextNeverReadsAsFewerParts(units: int, gsm: bool): bool =
  likelyParts(units + 1, gsm) >= likelyParts(units, gsm)
```

### A request is shown only for exactly one number or contact, and a choice is offered only when several or more matched

```quint
pure def alwaysOnlyOneIsShown(r: Request): bool =
  ((r.stage == Shown or r.stage == Acting or r.stage == Confirming) implies r.matches == 1)
    and (r.stage == Choosing implies (r.matches >= 2 or (r.matches == 1 and r.more)))
    and ((r.stage == Shown) == r.review.showing)
```

### A request can be shown, offered as a choice, find nothing, or fail to search

```quint
pure def sometimesChoosing(r: Request): bool = r.stage == Choosing and r.ask == ChangeContact
pure def sometimesTheOnlyNumberIsShown(r: Request): bool = r.stage == Shown and r.ask == Text and not(r.addressed) and r.matches == 1
pure def sometimesMultipleNumbersAreChosen(r: Request): bool = r.stage == Choosing and r.ask == Text and r.matches >= 2
pure def sometimesMoreMatched(r: Request): bool = r.stage == Choosing and r.more
pure def sometimesUnchanged(r: Request): bool = r.ending == Unchanged
pure def sometimesShownCall(r: Request): bool = r.stage == Shown and r.ask == Dial and r.lookup.status == R::Loaded
pure def sometimesNotFound(r: Request): bool = r.stage == Ended and r.ending == NotFound
pure def sometimesUnavailable(r: Request): bool = r.stage == Ended and r.ending == Unavailable
```

## Story: Approve what the agent asked

> As the owner, I want nothing to happen until I approve exactly what I was
> shown, and never a call to an emergency number by the agent.

### The contact can change on the phone while it is shown, and then the owner sees it again before approving

```quint
pure def canChanged(r: Request, by: Actor): bool = by == Device and r.stage == Shown

pure def changed(r: Request, by: Actor): Request = { ...r, review: V::revise(r.review) }

pure def canShowAgain(r: Request, request: int, by: Actor): bool = by == Owner and request == r.request and r.stage == Shown and not(V::canConfirm(r.review))

pure def showAgain(r: Request, request: int, by: Actor): Request = { ...r, review: V::present(r.review) }
```

### Only the owner approves, only what is shown as it is now, and only when the phone has ruled out an emergency call

`clear` is Phone's fact that no call which may be an emergency call is
live. The approval names the request ticket and the revision of the card it
was drawn on, so a previous card cannot approve a later request. Approving
acts once, under the next number. The owner approves by touch on the shown
review or during Talk via a structured `DECIDE_PENDING_REVIEW` decision
against a review already pending before the turn; the owner's words are
never matched against a phrase regex, and a proposal created in the same
turn can never self-approve. When several numbers or more match a contact,
the owner picks the exact number from the phone's verified contact list
before sending.

```quint
pure def canApprove(r: Request, request: int, shown: int, clear: bool, by: Actor): bool =
  by == Owner and request == r.request and shown == r.review.shown and r.stage == Shown and V::canConfirm(r.review) and clear

pure def approve(r: Request, request: int, shown: int, clear: bool, by: Actor): Moved =
  val attempt = A::dispatch(A::record(A::plan(r.attempt.id + 1)))
  { state: { ...r, stage: Acting, review: V::confirm(r.review), attempt: attempt }, out: acting(attempt.id, r) }
```

### The owner can decline, and a review Alpha stops showing is withdrawn

```quint
pure def canDecline(r: Request, request: int, by: Actor): bool = by == Owner and request == r.request and (r.stage == Choosing or r.stage == Shown)

pure def decline(r: Request, request: int, by: Actor): Moved = finish(Declined, { ...r, review: V::dismiss(r.review) })

pure def canWithdraw(r: Request, request: int, by: Actor): bool = by == Device and request == r.request and (r.stage == Looking or r.stage == Choosing or r.stage == Shown)

pure def withdraw(r: Request, request: int, by: Actor): Moved = finish(Withdrawn, { ...r, review: V::dismiss(r.review) })
```

### A text's review shows the recipient and body with separate Send and Decline controls

A text is reviewed in one compact card showing Review SMS, who the text
goes to, the text exactly as it will be sent, and the SIM it goes from
when the phone has more than one active SIM, with separate Decline and
Send controls in its footer. Pressing Send approves by touch, held to
every rule of an approval above, and pressing Decline declines. Each
control takes a tap only while its event is allowed, so while the decision
is being made both controls stay shown and neither can be pressed.

```quint
type ReviewRow = TextRow | KeepRow

pure def rowApproves(row: ReviewRow): bool = row == TextRow

pure def rowTakesTheTap(row: ReviewRow, r: Request, clear: bool): bool =
  r.ask == Text and (if (rowApproves(row)) canApprove(r, r.request, r.review.shown, clear, Owner) else canDecline(r, r.request, Owner))

pure def lawOnlyTheTextRowApproves(row: ReviewRow): bool = rowApproves(row) iff row != KeepRow
```

### A direct call or text can show a number the owner wrote without a contact search

A call to a number the owner wrote names it at once too; a call or a text
to a contact names its sole unambiguous number at once for review, or only once
the owner picks it when several or more matched.

```quint
pure def alwaysAnAddressedRequestReachesANumber(r: Request): bool = r.addressed implies reachesANumber(r.ask)
pure def sometimesAnAddressedText(r: Request): bool = r.stage == Shown and r.ask == Text and r.addressed
```

### Nothing is done but what the owner approved, as it was shown, once

```quint
pure def stepOnlyApprovedRequestsAct(before: Request, via: str, after: Request, out: List[Effect]): bool =
  acts(out) implies (via == "approve" and before.stage == Shown and V::canConfirm(before.review)
    and out == acting(before.attempt.id + 1, before))

pure def lawAPreviousCardCannotApprove(r: Request): bool =
  not(canApprove(r, r.request - 1, r.review.shown, true, Owner))
    and not(canApprove(r, r.request, r.review.shown - 1, true, Owner))
```

### The agent never calls an emergency number, and is told why

```quint
pure def alwaysNoEmergencyCallByTheAgent(r: Request): bool =
  (r.emergency implies r.ask == Dial) and (r.emergency iff (r.stage == Ended and r.ending == EmergencyRefused))

pure def stepTheRefusalIsExplained(before: Request, via: str, after: Request, out: List[Effect]): bool =
  (after.stage == Ended and before.stage != Ended) implies out == told(after.ending)
```

### An action is in hand only after an approval, and its number is never reused

```quint
pure def alwaysTheActionIsWellFormed(r: Request): bool =
  r.attempt.id >= 0 and r.attempt.outcome != A::Recorded
    and (r.attempt.id == 0 implies r.attempt.outcome == A::Planned)
    and ((r.stage == Acting or r.stage == Confirming) implies r.attempt.outcome == A::Sent)
    and (r.attempt.outcome == A::Sent implies (r.stage == Acting or r.stage == Confirming))
    and (r.stage == Confirming implies r.ask == Text)
```

### A request can be approved, declined, refused as an emergency call, or seen again after a change

```quint
pure def sometimesChangedWhileShown(r: Request): bool = r.stage == Shown and not(V::canConfirm(r.review))
pure def sometimesActing(r: Request): bool = r.stage == Acting and r.ask == DeleteContact
pure def sometimesDeclined(r: Request): bool = r.ending == Declined and r.matches >= 2
pure def sometimesEmergencyRefused(r: Request): bool = r.ending == EmergencyRefused and r.lookup.status == R::Loaded
```

## Story: Learn how the request ended

> As the owner, I want the agent told whether what I approved happened, and
> never to have it done twice when Alpha cannot tell.

### Only the phone answers the action, and the request ends as that answer says

A call whose answer was lost, or a write whose answer was lost, ends as
unknown and is never repeated by this request. A text Android only
submitted is watched for its final record, up to six reads half a second
apart. A text whose outcome is still unknown, or whose answer was lost, is
settled only by the phone's own send record for its operation ID: read
back once, it ends as sent, not sent, or unknown, and nothing is sent
again. A contact deletion that Android queues waits for that deletion's
receipt before Alpha reports whether it happened.

A change or deletion of a contact reaches the phone as a request once the
owner approved its card in Ask Alpha, which names the contact as the owner
said it and what was asked. The phone then finds the contact and shows the
exact change over whatever is in front, and the agent is answered as that
request ended: saved or deleted when done; not found; unchanged, where the
contact already held those details; cancelled, where the owner declined or
left the review unanswered for two minutes, after which it is withdrawn;
failed where the phone refused the write; unavailable where the search
failed; and unsure where Alpha cannot tell. An unsure answer carries no
outcome, so the action stays unsettled in the agent's history and is never
repeated.

```quint
pure def canActed(r: Request, id: int, by: Actor): bool = by == Device and r.stage == Acting and A::canConclude(r.attempt, id)

pure def concluded(done: bool, known: bool, r: Request): Moved =
  val attempt = A::conclude(r.attempt, done, known)
  finish(if (attempt.outcome == A::Confirmed) Done else if (attempt.outcome == A::Refused) NotDone else Unsure, { ...r, attempt: attempt })

pure def acted(r: Request, id: int, done: bool, known: bool, by: Actor): Moved =
  if (r.ask == Text and not(known)) { state: { ...r, stage: Confirming }, out: List(ReadBack({ id: r.attempt.id })) }
  else concluded(done, known, r)

pure def canAnswerLost(r: Request, by: Actor): bool = by == Device and r.stage == Acting and r.attempt.outcome == A::Sent

pure def answerLost(r: Request, by: Actor): Moved = acted(r, r.attempt.id, false, false, by)

pure def canReadBack(r: Request, id: int, by: Actor): bool = by == Device and r.stage == Confirming and A::canConclude(r.attempt, id)

pure def readBack(r: Request, id: int, wasSent: bool, known: bool, by: Actor): Moved = concluded(wasSent, known, r)

pure def canReadBackLost(r: Request, by: Actor): bool = by == Device and r.stage == Confirming

pure def readBackLost(r: Request, by: Actor): Moved = concluded(false, false, r)
```

### A text whose outcome is unknown is read back, never sent again

```quint
pure def stepAnUnknownTextIsReadBack(before: Request, via: str, after: Request, out: List[Effect]): bool =
  (after.stage == Confirming and before.stage != Confirming) implies (before.ask == Text and out == List(ReadBack({ id: before.attempt.id })))

pure def sometimesReadBack(r: Request): bool = r.stage == Confirming
pure def sometimesReadBackSent(r: Request): bool = r.ending == Done and r.ask == Text and r.attempt.outcome == A::Confirmed and r.addressed
```

### An approved action ends

It ends with the phone's answer, or as unknown when Alpha stops waiting
for one.

```quint
pure def leadsToAnActionEnds(r: Request, later: Request): bool = (r.stage == Acting or r.stage == Confirming) implies later.stage == Ended

pure val fair_acted = "weak"
pure val fair_answerLost = "weak"
pure val fair_readBack = "weak"
pure val fair_readBackLost = "weak"
```

### A request can end done, failed or unknown

```quint
pure def sometimesDone(r: Request): bool = r.ending == Done and r.ask == Dial
pure def sometimesTextSent(r: Request): bool = r.ending == Done and r.ask == Text and r.lookup.status == R::Loaded
pure def sometimesUnknown(r: Request): bool = r.ending == Unsure and r.ask == ChangeContact
```

## Story: Let the agent read what I have open

> As the owner, I want the agent to read only what I have open on the
> phone, to name the sender of my latest text by its number and never its
> words, and to open the keypad or my contacts for me without doing
> anything there.

### The agent reads only the conversation, voicemail or contact open on screen, as the phone last read it

A read shares the open conversation's last twenty messages, the open
voicemail with the transcript made of it, or the open contact's name,
numbers and addresses. With nothing open, or with what is open not yet
read, the agent is told none is selected, except in one case: when the
owner typed the request and the agent proposes a read of a conversation or
voicemail with none of that kind open, the owner sees a card saying to open
one first, which they can only decline, and the agent is told it was
declined. A read asks the phone nothing new and changes nothing. The agent may also open the keypad filled in with
a number, as a number handed to [Phone](../phone/), or Contacts on a
search, learning only whether a contact matched: only the owner's tap then
calls or changes anything. The keypad, empty or filled in, and the new-contact
form the owner asked for open at once, with no card to approve in Ask Alpha,
once the reply that offered them is complete; placing a call keeps its card.
The recent texts the owner asks Alpha about are [Messages](../messages/)'
own read, which needs nothing open.

```quint
type Opened = NothingOpen | OpenUnread | OpenRead
type Shared = SharesIt | NoneSelected

pure def readOf(opened: Opened): Shared = if (opened == OpenRead) SharesIt else NoneSelected

pure def lawOnlyWhatIsOpenAndReadIsShared(opened: Opened): bool = (readOf(opened) == SharesIt) iff (opened == OpenRead)
```

### The latest text's sender is named by its number alone, and the whole number only where the agent asked for it

The phone reads the newest incoming text's address, never its words: the
last four digits, or the whole number and its conversation when the agent
asked for it, so a reply can be drafted to that sender. No text, a sender
that is not a number, and a failed read are each said as such. Its review
card says in plain words what it reads, the last four digits or the phone
number of the latest incoming text, and never names the conversation's
internal identifier.

```quint
type SenderSaid = WholeNumber | LastFour | NoText | NotANumber | ReadFailed

pure def senderSaid(read: bool, texts: bool, dialable: bool, whole: bool): SenderSaid =
  if (not(read)) ReadFailed else if (not(texts)) NoText else if (not(dialable)) NotANumber
  else if (whole) WholeNumber else LastFour

pure def lawTheWholeNumberOnlyWhenAsked(read: bool, texts: bool, dialable: bool, whole: bool): bool =
  (senderSaid(read, texts, dialable, whole) == WholeNumber) implies whole
```
