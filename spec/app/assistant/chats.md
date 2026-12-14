# Chats

Which of the owner's conversations with Ask Alpha is showing: the history
of conversations, a new one, a fork from one of its messages with the way
back to the original, opening a conversation around a message that
[search](./search.md) found, and reading a message aloud. The turn of the
conversation showing is the [conversation's](./index.md); what to type in
it is the [composer's](./composer.md).

## Story: Find my conversations

> As the owner, I want to see my conversations, open any of them where I
> left it, start a new one, and find the one I was in after a restart.

### Chats know the conversations the agent listed, which one is showing, which one a fork came from, and the messages of the one showing

A conversation is named by the agent's number for it; none showing is 0.
Creating a conversation or a fork is an [attempt](../../kit/attempt.md)
under its own number, and a fork starts at one of the messages of the
conversation showing. A conversation made new here, not a fork, is known
to hold nothing until its first page answers. Chats also know the
messages whose map card opened Maps, and the questions of Alpha's that
were answered.

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"

type Chats = {
  list: R::Read, ids: List[int], chosen: int, origin: int,
  page: R::Read, around: int, messages: int,
  make: A::Attempt, forkAt: int, fresh: bool,
  mapped: Set[int], answered: Set[str],
}

pure val initial: Chats = {
  list: R::unread, ids: List(), chosen: 0, origin: 0,
  page: R::unread, around: 0, messages: 0,
  make: A::plan(0), forkAt: 0, fresh: false,
  mapped: Set(), answered: Set(),
}

pure def listedHas(conversation: int, c: Chats): bool = c.ids.includes(conversation)
```

### What chats need done outside comes back as an answer naming its ticket

The list of conversations read, to show or to learn whether one whose
page answered 404 is still there; a page of a conversation's messages read (around a message, or its latest), a
conversation created, a fork made from a message, and a message read aloud
by the voice area.

```quint
type Effect =
  | ReadList({ ticket: int })
  | ReadLatest({ page: int, conversation: int })
  | ReadPage({ conversation: int, around: int, ticket: int })
  | Create({ ticket: int })
  | Fork({ conversation: int, message: int, ticket: int })
  | Speak({ conversation: int, message: int })
type Moved = { state: Chats, out: List[Effect] }

pure def readPage(conversation: int, around: int, ticket: int): Effect =
  ReadPage({ conversation: conversation, around: around, ticket: ticket })

pure def shown(conversation: int, around: int, origin: int, c: Chats): Moved =
  val page = R::ask(c.page)
  { state: { ...c, chosen: conversation, around: around, origin: origin, page: page, messages: 0, fresh: false },
    out: List(readPage(conversation, around, page.ticket)) }

pure def making(c: Chats): bool = c.make.outcome == A::Sent

pure def unsure(c: Chats): bool = c.make.outcome == A::Unknown and c.list.status != R::Loaded

pure def asked(c: Chats): A::Attempt = A::dispatch(A::record(A::plan(c.make.id + 1)))
```

#### Whether the turn and the composer are free is this area's own composition

The shell passes, as `replying`, whether the conversation has a turn in
flight, and, as `holding`, whether the composer has a send in hand, an
attachment or quote waiting, or edits not yet saved. With no conversation
showing, what the composer holds moves into the conversation made for it
and does not count.

### What the simulator tries

```quint
pure val ticketValues = Set(1, 2, 3, 4, 5)
pure val conversationValues = Set(1, 2, 3, 4)
pure val messageValues = Set(1, 2)
pure val messagesValues = Set(0, 1, 3)
pure val aroundValues = Set(1, 2)
pure val weight_made = 3
pure val weight_paged = 3
pure val weight_listed = 3
```

### The list of conversations is read whenever it is shown

As in Alpha's Sunday v119 build (old-line Alpha 45f6bed30,
settings-adapter.ts:1038-1043), the owner lists the conversations, restores
one and starts a new one from Agent activity in Settings. History there reads
the list, and so does Ask Alpha's chats view as it opens Agent activity,
which then lists the conversations of that read until another is asked:
asked to show the owner's previous chats, the agent had no view of them and
listed the owner's Telegram chats instead. Ask Alpha's own
chat actions offer only Attach media and Search chat (template.html:59-67).
Once that menu closes, a + a touch opened keeps its focus with no ring, as
v119's + showed none; a + opened from the keyboard, or whose menu Escape
closed, keeps its ring, as v119's did.

```quint
pure def browse(c: Chats): Moved =
  val list = R::ask(c.list)
  { state: { ...c, list: list }, out: List(ReadList({ ticket: list.ticket })) }
```

### The newest list says which conversations there are, and a conversation no longer listed stops showing

Its page is left behind with it, so a read of it still loading, or waiting
on the list after a 404, never keeps the new chat loading.

```quint
pure def canListed(c: Chats, ticket: int, ids: List[int]): bool = R::canAnswer(c.list, ticket) and ids.every(i => i > 0)

pure def listed(c: Chats, ticket: int, ok: bool, ids: List[int]): Chats =
  val listing = if (ok) ids else c.ids
  val chosen = if (listing.includes(c.chosen)) c.chosen else 0
  val stays = chosen == c.chosen
  { ...c, list: R::answer(c.list, ok), ids: listing, chosen: chosen,
    origin: if (chosen > 0 and listing.includes(c.origin) and c.origin != chosen) c.origin else 0,
    page: if (stays) c.page else R::drop(c.page), around: if (stays) c.around else 0,
    messages: if (stays) c.messages else 0, fresh: stays and c.fresh }
```

### A new chat holds no conversation's page

```quint
pure def alwaysANewChatHoldsNoPage(c: Chats): bool = c.chosen == 0 implies c.page.status == R::Idle
```

### Another conversation is chosen only while the turn and the composer are free

Nothing is chosen while a conversation is being made.

```quint
pure def canChoose(c: Chats, conversation: int, replying: bool, holding: bool): bool =
  not(replying) and not(holding) and not(making(c)) and listedHas(conversation, c) and conversation != c.chosen

pure def choose(c: Chats, conversation: int, replying: bool, holding: bool): Moved = shown(conversation, 0, 0, c)
```

### A page of the conversation showing is taken only from the newest asking

```quint
pure def canPaged(c: Chats, ticket: int, messages: int): bool = R::canAnswer(c.page, ticket) and messages >= 0

pure def paged(c: Chats, ticket: int, ok: bool, messages: int): Chats =
  { ...c, page: R::answer(c.page, ok), messages: if (ok) messages else c.messages, fresh: false }
```

### Older or newer messages are read around a message of the conversation showing

Earlier and Later are offered when the resident confirms there are messages
past the current page in that direction. The page is centered on the loaded
server row at that edge. The number Alpha gives a message identifies it and
carries no information about its position in history. A new turn sent
while reading older history appears after Later; sending leaves the
older window in place.

```quint
pure def canScroll(c: Chats, around: int): bool =
  c.chosen > 0 and c.page.status == R::Loaded and 1 <= around and around <= c.messages and around != c.around

pure def scroll(c: Chats, around: int): Moved = shown(c.chosen, around, c.origin, c)
```

### The conversation keeps its newest message in view until the owner scrolls up from it

As in Alpha before VibeStack (v119, old-line Alpha 45f6bed30, model.js:5561,
:5579-5599), whether the conversation follows its end is judged against the
size it had when it was last seen: within 80 points of that end it follows,
so a reply arriving, the sheet growing or shrinking, or the conversation's
own move to its end never stops it. Only the owner scrolling up from the
end stops it, until they scroll back to it or send while the newest
messages show. A page of history or a search hit opens where it was read,
not at the end.

Each change to what the conversation shows is followed as it is drawn, as
v119 did after every update (model.js:5561-5576), not only when its size is
next measured: a finished reply put in place of its streamed words leaves
the conversation shorter for a moment, and that moment neither stops the
following nor moves the owner from where they were reading.

```quint
pure val followReach = 80

pure def followsEnd(seenHeight: int, seenView: int, top: int): bool = seenHeight - top - seenView < followReach

pure def sendResumesFollowing(newest: bool, priorSend: int, nextSend: int): bool = newest and nextSend > priorSend

pure def lawOnlyANewSendOnTheNewestPageResumesFollowing(priorSend: int, nextSend: int): bool =
  not(sendResumesFollowing(false, priorSend, nextSend)) and not(sendResumesFollowing(true, nextSend, nextSend))
    and (nextSend > priorSend implies sendResumesFollowing(true, priorSend, nextSend))

pure def lawArrivingTextNeverStopsFollowing(seenHeight: int, seenView: int, arrived: int): bool =
  val end = seenHeight - seenView
  arrived >= followReach implies (followsEnd(seenHeight, seenView, end) and not(followsEnd(seenHeight + arrived, seenView, end)))

pure def lawScrollingUpFromTheEndStopsFollowing(seenHeight: int, seenView: int, up: int): bool =
  up >= followReach implies not(followsEnd(seenHeight, seenView, seenHeight - seenView - up))
```

### A reply that finished after it was stopped is read again into the conversation showing

```quint
pure def canReread(c: Chats): bool = c.chosen > 0

pure def reread(c: Chats): Moved = shown(c.chosen, c.around, c.origin, c)
```

### Each message the agent keeps is counted in the conversation showing

```quint
pure def canKept(c: Chats, messages: int): bool = c.chosen > 0 and messages > 0

pure def kept(c: Chats, messages: int): Chats = { ...c, messages: c.messages + messages }
```

### The conversation showing, and the one a fork came from, are remembered through a restart and read again

What was asked before the restart is never taken after it. A conversation
that was being made may or may not exist: the list is read again before
another is asked for. Messages are numbered again after a restart, so
which map cards opened Maps and which questions were answered are
forgotten.

In the floating chat, resending an edit starts a separate conversation.
When editing the first turn leaves no earlier messages, the phone still
remembers the choice of a new conversation and any way back to the
original for that owner. If Core restarts or the send fails, the phone
does not save the failed text or retry it. The owner's next manual send
starts a new chat instead of going to the most recently active chat.

```quint
pure def restart(c: Chats): Moved =
  val rest = { ...c, list: R::drop(c.list), page: R::drop(c.page), forkAt: 0,
    make: if (making(c)) A::conclude(c.make, false, false) else c.make,
    mapped: Set(), answered: Set() }
  val listing = if (making(c)) browse(rest) else { state: rest, out: List() }
  val paging = shown(c.chosen, 0, c.origin, listing.state)
  if (c.chosen > 0) { state: paging.state, out: listing.out.concat(paging.out) } else listing
```

### A read of the latest messages answered 404 asks the agent's list whether the conversation is still there

The agent answers 404 when it has no such conversation, as after its store
was reset or the phone paired with another agent; but a 404 can also come
from a route or a proxy, so the answer alone never drops a conversation. As
in v121, the agent's list decides: it is read once, under the page's own
ticket and naming the conversation, while the page stays loading and
nothing is said. A newer asking of the page, or a restart, which reads the
page again, leaves that answer behind. A 404 to a read around a message
says only that the message is unknown, and like any other failed read
keeps the conversation showing, to be read again.

```quint
pure def canNotFound(c: Chats, ticket: int): bool = R::canAnswer(c.page, ticket) and c.around == 0 and c.chosen > 0

pure def notFound(c: Chats, ticket: int): Moved =
  { state: c, out: List(ReadLatest({ page: ticket, conversation: c.chosen })) }
```

### A conversation the list no longer has is forgotten, and the first it lists, the most recently used, shows in its place, or a new chat when there is none

The agent lists the conversation used most recently first, and its list
is taken as any newest list is. Only a list that does not have the
conversation forgets it, so the one that shows next is never the one that
went, and a conversation shows in its place at most once for each such
answer. A conversation the list still has, or a list that could not be
read, is a page that failed, to be read again on the owner's word: nothing
reads it again by itself. The shell passes, as `replying` and `holding`,
whether the turn and the composer are free, as when a conversation is
chosen; while either is not, or a conversation is being made, a new chat
shows instead. A draft written in the one that went stays in its slot on
the phone.

```quint
pure def canLatest(c: Chats, page: int, ids: List[int], conversation: int): bool =
  R::canAnswer(c.page, page) and c.chosen == conversation and conversation > 0 and ids.every(i => i > 0)

pure def latest(c: Chats, page: int, ok: bool, ids: List[int], conversation: int, replying: bool, holding: bool): Moved =
  val read = { ...listed(c, c.list.ticket, ok, ids), list: c.list }
  val left = { ...read, page: R::drop(c.page), around: 0, messages: 0 }
  if (not(ok) or ids.includes(conversation)) { state: { ...read, page: R::answer(c.page, false) }, out: List() }
  else if (ids.length() > 0 and not(making(c)) and not(replying) and not(holding)) shown(ids.head(), 0, 0, left)
  else { state: left, out: List() }

pure def stepAConversationThatWentIsNeverShownAgainAtOnce(before: Chats, via: str, after: Chats): bool =
  (via == "latest" and after.chosen != before.chosen) implies not(listedHas(before.chosen, after))

pure def stepAConversationThatAnswered404IsNotReadAgainByItself(before: Chats, via: str, after: Chats, out: List[Effect]): bool =
  (via == "notFound" or via == "latest") implies out.every(e => match e {
    | ReadPage(p) => p.conversation != before.chosen
    | _ => true
  })
```

### Another owner or agent session leaves every conversation behind

The list, the page and the conversation showing are dropped, and a
conversation being made for the last owner is never shown to the next.

```quint
pure def switchSession(c: Chats): Chats =
  { ...initial, list: R::drop(c.list), page: R::drop(c.page),
    make: if (making(c)) A::conclude(c.make, false, false) else c.make }

pure def stepAnotherSessionLeavesEverythingBehind(before: Chats, via: str, after: Chats): bool =
  via == "switchSession" implies (after.chosen == 0 and after.ids.length() == 0 and after.messages == 0 and not(making(after)))
```

### The conversation showing and the one a fork came from are always conversations the agent listed or made

```quint
pure def alwaysTheConversationShownIsKnown(c: Chats): bool =
  (c.chosen == 0 or listedHas(c.chosen, c)) and (c.origin == 0 or listedHas(c.origin, c))
    and (c.origin > 0 implies (c.chosen > 0 and c.origin != c.chosen))
    and c.ids.every(i => i > 0) and c.messages >= 0 and c.around >= 0
```

### A conversation newly showing is read at once

```quint
pure def stepAConversationShownIsRead(before: Chats, via: str, after: Chats, out: List[Effect]): bool =
  (after.chosen != before.chosen and after.chosen > 0)
    implies out.includes(readPage(after.chosen, after.around, after.page.ticket))
```

### Tickets never go back

```quint
pure def stepTicketsNeverGoBack(before: Chats, via: str, after: Chats): bool =
  after.list.ticket >= before.list.ticket and after.page.ticket >= before.page.ticket and after.make.id >= before.make.id
```

### A conversation can be empty, and the list can be empty

```quint
pure def sometimesAConversationIsEmpty(c: Chats): bool = c.chosen > 0 and c.page.status == R::Loaded and c.messages == 0

pure def sometimesThereAreNoConversations(c: Chats): bool = c.list.status == R::Loaded and c.ids.length() == 0
```

### A conversation's messages can fail to load

```quint
pure def sometimesAPageFailed(c: Chats): bool = c.chosen > 0 and c.page.status == R::Failed
```

### The list can fail to load

```quint
pure def sometimesTheListFailed(c: Chats): bool = c.list.status == R::Failed and c.ids.length() > 0
```

## Story: Start a conversation, or fork one

> As the owner, I want to start a new conversation, or take a conversation
> in another direction from one of its messages and come back to the
> original when I like.

### A new conversation is asked for once, and only once the list says whether the last one was made

```quint
pure def canStart(c: Chats, replying: bool, holding: bool): bool =
  not(replying) and not(holding) and not(making(c)) and not(unsure(c))

pure def start(c: Chats, replying: bool, holding: bool): Moved =
  val make = asked(c)
  { state: { ...c, make: make, forkAt: 0 }, out: List(Create({ ticket: make.id })) }
```

### A fork is asked for from a message of the conversation showing

```quint
pure def canFork(c: Chats, message: int, replying: bool, holding: bool): bool =
  not(replying) and not(holding) and not(making(c)) and not(unsure(c)) and c.chosen > 0 and 1 <= message and message <= c.messages

pure def fork(c: Chats, message: int, replying: bool, holding: bool): Moved =
  val make = asked(c)
  { state: { ...c, make: make, forkAt: message },
    out: List(Fork({ conversation: c.chosen, message: message, ticket: make.id })) }
```

### What was made shows under the agent's number for it, a fork with the way back to its original; when nobody knows, the list is read again

A list still being read when a conversation is made is read again, as
the next rule says.

```quint
pure def canMade(c: Chats, ticket: int, conversation: int): bool =
  A::canConclude(c.make, ticket) and conversation > 0 and conversation != c.chosen

pure def made(c: Chats, ticket: int, confirmed: bool, known: bool, conversation: int): Moved =
  val ended = { ...c, make: A::conclude(c.make, confirmed, known) }
  val read = shown(conversation, 0, if (c.forkAt > 0) c.chosen else 0, { ...ended, ids: c.ids.append(conversation) })
  val added = { ...read, state: { ...read.state, fresh: c.forkAt == 0 } }
  val again = browse(added.state)
  if (confirmed and known)
    if (c.list.status == R::Loading) { state: again.state, out: added.out.concat(again.out) } else added
  else if (not(known)) browse(ended)
  else { state: ended, out: List() }
```

### A conversation made new here shows what it holds while its page is read

As in v119 (45f6bed30 template.html:4721-4726), the first turn of a new
conversation stays in place: the message just sent, or in Talk what was
heard and the dots after it, never give way to loading rows while the page
of a conversation Alpha just made is read, since it holds nothing yet. A
fork, or a conversation already there, shows as loading until its page
answers.

```quint
pure def loading(c: Chats): bool = c.page.status == R::Loading and not(c.fresh)

pure def alwaysOnlyAConversationMadeNewHereIsFresh(c: Chats): bool =
  c.fresh implies (c.chosen > 0 and c.origin == 0)

pure def stepAConversationMadeNewNeverShowsLoading(before: Chats, via: str, after: Chats): bool =
  (via == "made" and after.chosen != before.chosen and before.forkAt == 0) implies not(loading(after))

pure def sometimesAConversationMadeNewShowsWhileRead(c: Chats): bool = c.fresh and c.page.status == R::Loading
```

### A list asked before a conversation was made is left behind, so its answer never takes that conversation away

The agent's answer to a list read asked before the conversation existed
cannot have it, so that read is left behind and the list is read again
from what the agent now has.

```quint
pure def stepAListAskedBeforeAConversationWasMadeIsLeftBehind(before: Chats, via: str, after: Chats): bool =
  (via == "made" and after.chosen != before.chosen and before.list.status == R::Loading)
    implies after.list.ticket > before.list.ticket
```

### Back to the original leaves the fork for the conversation it came from

```quint
pure def canReturnToOriginal(c: Chats, replying: bool, holding: bool): bool =
  not(replying) and not(holding) and not(making(c)) and c.origin > 0

pure def returnToOriginal(c: Chats, replying: bool, holding: bool): Moved = shown(c.origin, 0, 0, c)

pure val eval_witness_canReturnToOriginal = (
  "browse", ("listed", 1, true, List(1)), ("choose", 1, false, false), ("paged", 1, true, 1),
  ("fork", 1, false, false), ("made", 1, true, true, 2), ("paged", 2, true, 1),
  ("returnToOriginal", false, false)
)
```

### A conversation is asked for once, only while no other is being made, and never while it is unknown whether the last one was

```quint
pure def stepAConversationIsAskedForOnce(before: Chats, via: str, after: Chats, out: List[Effect]): bool =
  out.every(e => match e {
    | Create(x) => not(making(before)) and not(unsure(before)) and making(after) and x.ticket == after.make.id and after.forkAt == 0
    | Fork(f) => not(making(before)) and not(unsure(before)) and making(after) and f.ticket == after.make.id
        and f.conversation == before.chosen and 1 <= f.message and f.message <= before.messages
    | _ => true
  })
```

### A fork can be showing, with the way back

```quint
pure def sometimesAForkIsShowing(c: Chats): bool = c.origin > 0 and c.page.status == R::Loaded

pure val eval_witness_sometimesAForkIsShowing = (
  ("start", false, false), ("made", 1, true, true, 1), ("kept", 1),
  ("fork", 1, false, false), ("made", 2, true, true, 2), ("paged", 2, true, 1)
)
```

### Making a conversation can be refused, or stay unknown

```quint
pure def sometimesAMakeIsRefused(c: Chats): bool = c.make.outcome == A::Refused

pure def sometimesAMakeIsUnknown(c: Chats): bool = c.make.outcome == A::Unknown
```

## Story: Open a message that search found

> As the owner, I want a search hit to open its conversation at that
> message.

### A hit opens its conversation around its message, and another conversation only while the turn and the composer are free

Nothing to send or attached is carried into another conversation: the
owner sends or removes it first. A tapped chat notice opens the
conversation it names the same way, around the message it names, or
chooses it where it names no message; the agent's list is read first when
it has not named that conversation yet, so a conversation a scheduled
prompt just wrote in can open.

The separate Assistant reads the signed-in owner's list and the requested
page without sending a message. The conversation must occur once in the
list. If the notice names a message, it must occur once in the page. An
account change, a newer request, leaving the screen or a changed composer
retires the read. A draft may stay on the same chat. Opening a different
chat waits for the owner to clear the composer.

The page may differ from the history kept on the phone. Editing and
resending from that page starts a separate conversation using only earlier
turns from the displayed history. It leaves the original history intact.
Removing the edit mark keeps the text, as in the
[composer](./composer.md).

```quint
pure def noticePageReady(sameVisit: bool, ready: bool, choices: int, named: bool, matches: int): bool =
  sameVisit and ready and choices == 1 and (not(named) or matches == 1)

pure def lawAStaleNoticeReadNeverTakesOver(ready: bool, choices: int, named: bool, matches: int): bool =
  not(noticePageReady(false, ready, choices, named, matches))

pure def lawANamedMessageMustBeUnambiguous(sameVisit: bool, ready: bool, choices: int, matches: int): bool =
  noticePageReady(sameVisit, ready, choices, true, matches) implies (choices == 1 and matches == 1)

pure def canOpenHit(c: Chats, conversation: int, message: int, replying: bool, holding: bool): bool =
  not(making(c)) and listedHas(conversation, c) and message >= 1
    and (conversation == c.chosen or (not(replying) and not(holding)))

pure def openHit(c: Chats, conversation: int, message: int, replying: bool, holding: bool): Moved =
  shown(conversation, message, if (conversation == c.chosen) c.origin else 0, c)
```

### A conversation can show around a message

```quint
pure def sometimesAConversationShowsAroundAMessage(c: Chats): bool = c.around > 0 and c.page.status == R::Loaded
```

## Story: Hear a message

> As the owner, I want any message of Alpha's in the conversation to be
> read aloud on request; the voice area reads it.

### Read aloud hands a message of Alpha's in the conversation showing to the voice area

The message's actions stay open when choosing Read aloud. While the voice
area is reading that message, its reading control shows a stop icon and
is named “Stop reading”. It stops only that reading.

```quint
pure def canReadAloud(c: Chats, message: int, mine: bool): bool =
  not(mine) and c.chosen > 0 and 1 <= message and message <= c.messages

pure def readAloud(c: Chats, message: int, mine: bool): Moved =
  { state: c, out: List(Speak({ conversation: c.chosen, message: message })) }

pure def stepOnlyAMessageOfTheConversationShowingIsReadAloud(before: Chats, via: str, after: Chats, out: List[Effect]): bool =
  out.every(e => match e {
    | Speak(s) => via == "readAloud" and s.conversation == before.chosen and s.conversation > 0
        and 1 <= s.message and s.message <= before.messages
    | _ => true
  })
```

## Story: Reuse words from a message

> As the owner, I want to copy a recorded message and review Alpha's
> answer before using it in an email draft.

### A message's words can be selected without opening its actions

Dragging the text can select words across consecutive messages. A tap or a
half-second hold opens the actions on the current message. Moving a finger
before the hold scrolls normally. Moving after the hold closes the actions
and extends the selection from the held word. The keyboard can open and
close the same actions. Links keep their own action.

```quint
pure val messageActionHoldMillis = 500
```

### Only text in the recorded message showing can be copied; only an answer from Alpha can be offered to Inbox

Copy takes the owner's words or the readable text of Alpha's reply. An
answer with no readable words has no Copy action. The action confirms a
write in place. If Android reports a failure, the owner can retry without
losing the message. A pending confirmation cannot close a different menu.
Holding the bubble's message input offers Paste when the clipboard has
content, including in an empty draft. A deliberate Paste inserts text at
the selection. It never sends a message. The edit menu belongs to the
current draft and closes when the sheet loses focus or changes chats.

The offer carries text only. Inbox displays it with its destination
before the owner chooses whether it goes into a draft.

```quint
pure def copyableText(recorded: bool, blank: bool): bool = recorded and not(blank)

pure def textForEmail(recorded: bool, blank: bool, mine: bool): bool = copyableText(recorded, blank) and not(mine)

pure def lawOnlyRecordedTextCanBeReused(blank: bool, mine: bool): bool =
  not(copyableText(false, blank)) and not(textForEmail(false, blank, mine)) and not(textForEmail(true, blank, true))
```

## Story: Act on Alpha's newest answer

> As the owner, I want a map card in Alpha's newest answer to open Maps,
> and a question it asks me with a choice of answers to be answered by a
> tap, each once, even when Ask Alpha closes and opens again.

### A map card opens Maps once for the message it is in

The shell offers it only on Alpha's newest message while no turn is in
flight, and opens Maps once this is taken.

```quint
pure def canOpenedMaps(c: Chats, message: int): bool = message > 0 and not(c.mapped.contains(message))

pure def openedMaps(c: Chats, message: int): Chats = { ...c, mapped: c.mapped.union(Set(message)) }

pure def sometimesAMapCardOpenedMaps(c: Chats): bool = c.mapped.size() > 0
```

### A question of Alpha's is answered once, and again only when its answer could not be sent

Only the last recorded message in the current conversation, with no
later page, can offer a choice. It must be from Alpha. The question has
one nonempty name, including its scope when given. Different questions
about the same Inbox item can share an item number. Each question has
at least two distinct answers. Every row has one nonempty value and one
label. Repeated values, labels that differ only in case, malformed rows
and repeated question names in the same message make a choice ambiguous.
The phone offers only unambiguous choices. A native chat cannot offer a
choice whose value would start a local screen read or a phone action.
The owner can still ask for those actions directly.
A tap sends only the value Alpha offered under that label. The phone
checks the same owner, session, conversation, page, message and choice
again at the tap. Leaving and returning retires the old controls.

A choice waits while the owner has a draft, quote, edit, attachment,
review, recording or another turn in hand. It cannot use or clear that
work. The phone takes the question by name once for this visit, across
chat closes and reopens. It gives it back only if it knows the answer
could not be sent. Losing the reply after sending is not a refusal.

```quint
pure val questionValues = Set("", "share", "lunch")

pure def replyChoiceReady(newest: bool, sameVisit: bool, composerFree: bool, canAsk: bool, voiceFree: bool): bool =
  newest and sameVisit and composerFree and canAsk and voiceFree

pure def lawReplyChoiceNeedsCurrentAnswer(newest: bool, sameVisit: bool): bool =
  replyChoiceReady(newest, sameVisit, true, true, true) == (newest and sameVisit)

pure def lawReplyChoiceLeavesOtherWorkAlone(composerFree: bool, canAsk: bool, voiceFree: bool): bool =
  replyChoiceReady(true, true, composerFree, canAsk, voiceFree) == (composerFree and canAsk and voiceFree)

pure def canAnswerQuestion(c: Chats, question: str): bool = question != "" and not(c.answered.contains(question))

pure def answerQuestion(c: Chats, question: str): Chats = { ...c, answered: c.answered.union(Set(question)) }

pure def canUnanswered(c: Chats, question: str): bool = c.answered.contains(question)

pure def unanswered(c: Chats, question: str): Chats = { ...c, answered: c.answered.exclude(Set(question)) }

pure def sometimesAQuestionWasAnswered(c: Chats): bool = c.answered.size() > 0
```
