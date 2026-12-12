# Cards

A recording summary card carried by a reply from the agent: live until
withdrawn or saved, and inert after. One card's life is specified here.
Reading a message aloud belongs to the message, in [chats](./chats.md).

## Story: Keep a summary

> As the owner, I want to review a recording summary from a reply, save it
> to Notes once, and know whether it was saved.

### A card is a summary or plain text, and tracks its review and save attempt

A card that fails its checks is shown as plain text that offers nothing.
Saving a summary to Notes is an [attempt](../../kit/attempt.md).

```quint
import attempt as A from "../../kit/attempt"

type Kind = Summary | Plain
type Card = { kind: Kind, shown: bool, settled: bool, reviewing: bool, save: A::Attempt }
type Effect = SaveNote({ ticket: int })
type Moved = { state: Card, out: List[Effect] }

pure val initial: Card = {
  kind: Summary, shown: false, settled: false, reviewing: false, save: A::plan(0),
}

pure def nextTry(a: A::Attempt): A::Attempt = A::dispatch(A::record(if (a.outcome == A::Planned) A::plan(a.id + 1) else a))

pure def live(c: Card): bool = c.shown and not(c.settled)
```

### A phone step's result chip stands under the reply that offered it, and a reply that only offered the review gives way to it

Once the owner's decision has ended and the card has gone, its result chip
shows under the reply that offered the card, before any answer that
followed, and stays there for the rest of the conversation. A reply that
did nothing but offer that one review gives way to the chip; while the
card is still shown, or when the reply carried more than that one review,
the reply stays.

```quint
pure def offerShown(onlyOffered: bool, cardShown: bool, ended: bool): bool =
  not(onlyOffered and ended and not(cardShown))

pure def lawAShownReviewKeepsTheReplyThatOfferedIt(onlyOffered: bool, ended: bool): bool = offerShown(onlyOffered, true, ended)

pure def lawAReplyThatSaidMoreStays(cardShown: bool, ended: bool): bool = offerShown(false, cardShown, ended)

pure def lawAPendingReviewKeepsItsReply(onlyOffered: bool, cardShown: bool): bool = offerShown(onlyOffered, cardShown, false)
```

### A phone step's review is live only on the screen its reply was asked from, and once that screen changes an undecided one says it was withdrawn

A review card the agent offered is for the screen its reply was asked
from, as the reply is ([Ask Alpha](./index.md), "A reply is awaited only
for the screen it was asked from"). While that screen shows, the owner may
approve or decline it. Once the screen changes, whether the owner moved or
an approved card of the same reply brought its app to the front, a card
not yet decided stays under its reply, settled, offering nothing, and says
it was withdrawn because the screen changed, so ask again from this
screen. A card bound to the message that asked for it ends the same way
once the owner types a newer message, on the same screen too: it says it
was withdrawn because a newer message was sent. It is never dropped in
silence, neither when the next message is sent nor when its reply comes.
In the launcher, typing just “Press Approve” or “Approve it” while a
phone action awaits a decision leaves the card available to the owner.
Ask Alpha answers locally with a reminder to choose on the card. This
reminder sends no new message to the agent and makes no decision.
A withdrawn card stays out of later chat and voice requests.
A card that waits for its view to be built ("Open Files to review") or
whose decision is under way keeps to its own rule and is not shown as
withdrawn while its message is still the newest; an open-page card that
no message asked for stays live on its screen across later messages
("At most one pending open-page review waits in a conversation, and
asking for the same page again keeps its card").

```quint
type ReviewShown = ReviewLive | ReviewWithdrawn | ReviewSuperseded | ReviewHeld

pure def reviewShown(offeredFor: int, screen: int, newerSent: bool, waitsForView: bool, deciding: bool): ReviewShown =
  if (offeredFor == screen and not(newerSent)) ReviewLive
  else if (deciding or (waitsForView and not(newerSent))) ReviewHeld
  else if (offeredFor != screen) ReviewWithdrawn
  else ReviewSuperseded

pure def lawOnlyTheScreenItWasOfferedForKeepsAReviewLive(offeredFor: int, screen: int, newerSent: bool, waitsForView: bool, deciding: bool): bool =
  reviewShown(offeredFor, screen, newerSent, waitsForView, deciding) == ReviewLive implies (offeredFor == screen and not(newerSent))

pure def lawAnUndecidedReviewIsNeverDroppedInSilence(offeredFor: int, screen: int, newerSent: bool): bool =
  (offeredFor != screen or newerSent) implies
    (reviewShown(offeredFor, screen, newerSent, false, false) == ReviewWithdrawn or reviewShown(offeredFor, screen, newerSent, false, false) == ReviewSuperseded)

pure def lawAChangedScreenIsTheReasonGiven(offeredFor: int, screen: int, newerSent: bool): bool =
  offeredFor != screen implies reviewShown(offeredFor, screen, newerSent, false, false) == ReviewWithdrawn
```

### A pending phone-step review card stays anchored to the turn that offered it

A pending review card stands under the reply that offered it when that
reply is drawn, else under the assistant reply directly following the
request that asked for it, else under that request itself, and falls back
to the end of the transcript only when none of those rows is on the page.
Later messages therefore never push an earlier review card below them. An
email draft Alpha hands the owner stands the same way, under the reply that
drafted it or the request that asked for it; once it is opened in Inbox or
declined it stays with that turn and is never drawn at the end of the
transcript. Discovered on the owner's Pixel: drafts whose reply drew no row
stayed under every later message, "Opened in Inbox." and "Not sent." alike.

```quint
type ReviewAnchor = OfferReply | RequestReply | RequestMessage | TranscriptFoot

pure def reviewCardAnchor(offerReplyDrawn: bool, requestDrawn: bool, requestReplyDrawn: bool): ReviewAnchor =
  if (offerReplyDrawn) OfferReply
  else if (requestDrawn and requestReplyDrawn) RequestReply
  else if (requestDrawn) RequestMessage
  else TranscriptFoot

pure def lawADrawnTurnAlwaysAnchorsItsReviewCard(offerReplyDrawn: bool, requestDrawn: bool, requestReplyDrawn: bool): bool =
  (offerReplyDrawn or requestDrawn) implies reviewCardAnchor(offerReplyDrawn, requestDrawn, requestReplyDrawn) != TranscriptFoot

pure def draftDrawnAtFoot(pending: bool, anchored: bool): bool = pending and not(anchored)

pure def lawASettledDraftIsNeverDrawnAtTheFoot(anchored: bool): bool = not(draftDrawnAtFoot(false, anchored))

pure def lawAnAnchoredDraftIsNeverDrawnAtTheFoot(pending: bool): bool = not(draftDrawnAtFoot(pending, true))
```

### At most one pending open-page review waits in a conversation, and asking for the same page again keeps its card

When a pending open-page review is already waiting in the conversation, no
decision on it is in flight, and a later turn proposes the same canonical
page (ignoring case, a leading `www.`, or a trailing slash on the root
path), the existing card stays in place with a tap-Open prompt instead of
adding a second card. The shell decides whether two pages are the same.
When a later turn proposes a different page, the newer review replaces the
earlier unanswered open-page card. A card whose decision is already in
flight is never reused or replaced: a later proposal, even for the same
page, adds a card of its own.

```quint
type PageReviewChoice = AddPageCard | ReusePageCard | ReplacePageCard

pure def pageReviewChoice(hasPending: bool, deciding: bool, samePage: bool): PageReviewChoice =
  if (not(hasPending) or deciding) AddPageCard
  else if (samePage) ReusePageCard
  else ReplacePageCard

pure def lawSamePageReusesExistingCard(samePage: bool): bool =
  samePage implies pageReviewChoice(true, false, samePage) == ReusePageCard

pure def lawDifferentPageReplacesPendingCard(samePage: bool): bool =
  not(samePage) implies pageReviewChoice(true, false, samePage) == ReplacePageCard

pure def lawDecidingPageCardIsNeverReplaced(hasPending: bool, samePage: bool): bool =
  pageReviewChoice(hasPending, true, samePage) == AddPageCard
```

### What the simulator tries

```quint
pure val ticketValues = Set(1, 2, 3)
pure val kindValues = Set(Summary, Plain)
pure val weight_noteSaved = 3
```

### A card arrives with its reply; one that fails its checks is plain text that offers nothing

```quint
pure def canArrive(c: Card, kind: Kind, valid: bool): bool = not(c.shown) and kind != Plain

pure def arrive(c: Card, kind: Kind, valid: bool): Card =
  { ...c, kind: if (valid) kind else Plain, shown: true, settled: not(valid) }

pure def alwaysPlainTextOffersNothing(c: Card): bool = c.kind == Plain implies c.settled
```

### A card asks only for what its kind offers, and nothing before it is shown

```quint
pure def alwaysACardAsksOnlyWhatItsKindOffers(c: Card): bool =
  (not(c.shown) implies (not(c.settled) and not(c.reviewing) and c.save == A::plan(0)))
    and (c.save.id > 0 implies c.kind == Summary)
    and (c.reviewing implies (live(c) and c.kind == Summary and A::canRecord(c.save)))
    and c.save.id >= 0
```

### The owner reviews the summary before it can be saved

A final reply to an attached, saved recording transcript can offer a
review for the exact recording it answered. The summary starts with the
reply's words. Action items are separate words the owner can enter. The
owner can dismiss the review without writing anything, or save the
reviewed fields to the same recording if its source, revision and
conversation still match. A recording summary does not schedule a reminder.

```quint
pure def canReviewSummary(c: Card): bool = live(c) and c.kind == Summary and not(c.reviewing) and A::canRecord(c.save)

pure def reviewSummary(c: Card): Card = { ...c, reviewing: true }

pure def canDismissSummary(c: Card): bool = c.reviewing

pure def dismissSummary(c: Card): Card = { ...c, reviewing: false }

pure def canWithdrawSummary(c: Card): bool = canReviewSummary(c)

pure def withdrawSummary(c: Card): Card = { ...c, settled: true }
```

### Save to Notes saves the summary once, and tries again under its own number only when nothing was saved

```quint
pure def canSaveToNotes(c: Card): bool = c.reviewing and live(c) and c.kind == Summary and A::canRecord(c.save)

pure def saveToNotes(c: Card): Moved =
  val save = nextTry(c.save)
  { state: { ...c, save: save, reviewing: false }, out: List(SaveNote({ ticket: save.id })) }
```

### Notes says whether the summary was saved, or nobody can tell

```quint
pure def canNoteSaved(c: Card, ticket: int): bool = A::canConclude(c.save, ticket)

pure def noteSaved(c: Card, ticket: int, confirmed: bool, known: bool): Card =
  { ...c, save: A::conclude(c.save, confirmed, known) }
```

### A summary saved, or perhaps saved, is never saved again

```quint
pure def stepASummaryIsSavedOnce(before: Card, via: str, after: Card, out: List[Effect]): bool =
  ((before.save.outcome == A::Confirmed or before.save.outcome == A::Unknown) implies after.save == before.save)
    and out.every(e => match e {
      | SaveNote(n) => via == "saveToNotes" and before.reviewing and not(after.reviewing) and after.save.outcome == A::Sent and n.ticket == after.save.id
    })
```

### A settled card does nothing more and its kind never changes once shown

```quint
pure def stepASettledCardDoesNothingMore(before: Card, via: str, after: Card, out: List[Effect]): bool =
  (before.settled implies (after.settled and out == List()))
    and (before.shown implies (after.shown and after.kind == before.kind))
```

### A summary can be saved, refused, perhaps saved, withdrawn, or arrive as plain text

```quint
pure def sometimesASummaryIsSaved(c: Card): bool = c.save.outcome == A::Confirmed and c.save.id > 0

pure def sometimesASaveIsRefused(c: Card): bool = c.save.outcome == A::Refused

pure def sometimesASaveIsUnknown(c: Card): bool = c.save.outcome == A::Unknown

pure def sometimesASummaryIsWithdrawn(c: Card): bool = c.shown and c.settled and c.kind == Summary

pure def sometimesACardIsPlainText(c: Card): bool = c.kind == Plain
```
