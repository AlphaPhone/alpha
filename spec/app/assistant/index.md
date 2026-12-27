# Assistant

Ask Alpha: the owner's conversation with the resident agent. This spec is
one turn of it: a message asked once, the reply that streams back, Stop
reply, what the agent is told about the screen, and a view the agent opens
for its reply. The rest of the area:

- [Chats](./chats.md): which conversation is showing, its history, new ones and forks
- [Composer](./composer.md): the draft, its attachments and the two-phase send
- [Attachments](./attachments.md): choosing files to attach, and seeing one sent
- [Search](./search.md): searching every conversation and opening a hit
- [Cards](./cards.md): what a reply carries, and each card's life
- [Dock](./dock.md): how a drag of Ask Alpha chooses a height, and the keyboard
- [Reply](./reply.md): a reply as it is written: its label, acknowledgment, cards, notices and failures
- [Turn context](./context.md): what a turn tells the agent besides the screen: location, Browser's page, Maps, the clock and capabilities
- [Entry](./entry.md): opening Ask Alpha from outside Alpha, and when that starts voice

Alpha shows the turn's status as pulsing dots or a shape at the foot of the
conversation, with the status as its accessible name. The agent's own label
stays visible, as does Check for reply where the owner must act. Why nothing
can be sent, a draft too long to send and a draft still opening are said
to a screen reader only, with Send disabled or the field closed. Attachment
errors appear below the conversation header. Draft notices that ask the
owner to act remain visible.

Speaking a turn and reading a reply aloud belong to the voice area, the
approval a proposal card asks for to the approvals area, and the height
Ask Alpha is raised to and every view it opens to the [shell](../shell/).

## Story: Ask Alpha something

> As the owner, I want what I ask to be handled exactly once, whether I
> typed it or tapped a suggestion, and to be told honestly how it ended.

### A conversation has at most one turn: a message sent once, and the reply to it

The send is an [attempt](../../kit/attempt.md): recorded while its
attachments are stored, sent, then confirmed once the agent is heard,
refused when nothing left the phone, or unknown. A message typed in the
composer comes under the composer's hold number. A prompt from a card or another app
has none and keeps its own reviewed files. A reply is silent, streaming, complete, stopped by
the owner or broken off.

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import shell as S from "../shell"
import settings as P from "../settings"
import composer as C from "./composer"

type Reply = Silent | Streaming | Complete | Stopped | Broken
type Bringing = BringsNothing | Brings({ view: S::View })
type Turn = { send: A::Attempt, hold: int, attachments: int, reply: Reply, stopping: bool, revision: int, brings: Bringing }

pure def quiet(ticket: int): Turn =
  { send: A::plan(ticket), hold: 0, attachments: 0, reply: Silent, stopping: false, revision: 0, brings: BringsNothing }

pure def unheard(t: Turn): bool = t.send.outcome == A::Recorded or t.send.outcome == A::Sent

pure def inFlight(t: Turn): bool = unheard(t) or t.reply == Streaming

pure def awaited(t: Turn): bool = inFlight(t) and not(t.stopping)

pure def ended(t: Turn): bool = A::ended(t.send) and t.reply != Streaming
```

### The conversation knows whether the agent can be reached and takes the screen, what the screen is, how a stopped reply was checked, and the view opened for a reply

The check of a stopped reply is under way while the agent is asked to abort
and while its one read is loading.

```quint
type Showing = Home | App({ view: S::View })
type Context = { showing: Showing, zone: str, day: int, selected: bool, sensitive: bool, section: P::Page, revision: int }
type Check = Unchecked | Aborting | Finished | StoppedForSure | NotRecorded | LookLater
type Conversation = {
  ready: bool, support: R::Read, observing: bool, turn: Turn, context: Context,
  check: Check, aborted: bool, recheck: R::Read, opening: A::Attempt,
}

pure val initial: Conversation = {
  ready: false, support: R::unread, observing: false, turn: quiet(0),
  context: { showing: Home, zone: "", day: 0, selected: false, sensitive: false, section: P::Top, revision: 0 },
  check: Unchecked, aborted: false, recheck: R::unread, opening: A::plan(0),
}

pure def reading(c: Conversation): bool = c.recheck.status == R::Loading

pure def pending(c: Conversation): bool = c.check == Aborting or reading(c)
```

### What a turn needs done outside comes back as an answer naming its ticket

Whether this agent takes the screen, a message's attachments stored, the
message posted with the screen it was asked from, a request taken back
from the bridge, the agent asked to abort its turn, one read of the
conversation, the composer told how its message left, a card told whether
its prompt was taken, the chats told how many more messages the agent now
keeps and to read again a reply that finished anyway, the composer told
what the read found, and a view opened for a reply with its result.

```quint
type Effect =
  | CheckSupport({ support: int })
  | Upload({ ticket: int, attachments: int })
  | Post({ ticket: int, told: bool, context: Context })
  | Withdraw({ ticket: int })
  | Abort({ turn: int })
  | ReadReply({ recheck: int })
  | Settle({ hold: int, sent: bool })
  | Prompted({ prompt: int, taken: bool })
  | Kept({ messages: int, attachments: int })
  | Reread({ turn: int, recheck: int })
  | Arrived({ recorded: bool })
  | Navigate({ turn: int, view: S::View, inside: bool })
  | NavigateHome({ turn: int })
  | NavigateFiles({ turn: int, source: List[S::View], panel: S::Detent, route: int })
  | Navigated({ turn: int, opened: bool })
type Moved = { state: Conversation, out: List[Effect] }

pure def post(ticket: int, c: Conversation): Effect = Post({ ticket: ticket, told: c.observing, context: c.context })

pure def leftAs(hold: int, sent: bool): Effect = Settle({ hold: hold, sent: sent })

pure def readReply(recheck: int): Effect = ReadReply({ recheck: recheck })

pure def kept(messages: int, t: Turn): Effect = Kept({ messages: messages, attachments: t.attachments })

pure def settles(before: Turn, after: Turn): List[Effect] =
  if (before.hold > 0 and unheard(before) and not(unheard(after)))
    List(leftAs(before.hold, after.send.outcome != A::Refused))
  else List()

pure def lost(t: Turn): Turn =
  if (t.send.outcome == A::Recorded) { ...t, send: A::conclude(t.send, false, true) }
  else if (t.send.outcome == A::Sent) { ...t, send: A::conclude(t.send, false, false), stopping: false }
  else if (t.reply == Streaming) { ...t, reply: Broken }
  else t
```

### What the simulator tries

Tickets as far as twenty events can count them, the first holds, prompts
and screen revisions, two days, and Home, Calendar, Notes, Contacts,
Messages and Phone. File counts reach one past the limit. Files continuations
try empty and occupied trails, low and open panels, and recent route numbers.

```quint
pure val ticketValues = Set(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
pure val holdValues = Set(0, 1, 2, 3)
pure val promptValues = Set(0, 1, 2)
pure val attachmentsValues = Set(0, 1, 2, 4, 5)
pure val revisionValues = Set(0, 1, 2, 3)
pure val dayValues = Set(0, 3)
pure val showingValues = Set(Home).union(Set(App({ view: S::Calendar }), App({ view: S::Notes }),
  App({ view: S::Contacts }), App({ view: S::Messages }), App({ view: S::Phone })))
pure val viewValues = Set(S::Calendar, S::Notes)
pure val sourceValues = Set(List(), List(S::Calendar), List(S::Notes), List(S::Notes, S::Calendar), List(S::Files))
pure val panelValues = Set(S::Bar, S::Sheet, S::Full)
pure val routeValues = Set(0, 1, 2, 3, 6)
pure val weight_supported = 4
pure val weight_uploaded = 4
pure val weight_hear = 8
pure val weight_finish = 8
pure val weight_refuse = 4
pure val weight_lose = 4
pure val weight_stop = 3
pure val weight_answerAbort = 8
pure val weight_reconcile = 8
pure val weight_navigated = 4
```

### The resident agent says whether it can be reached, and losing it ends the turn in flight honestly

A message whose attachments were still being stored never left. A message
nothing was heard of may or may not have arrived: its outcome is unknown. A
reply that was streaming is broken off. A check that was under way, or a
stop still waiting on the bridge, says to look later.

```quint
pure def canReach(c: Conversation, ready: bool): bool = ready != c.ready

pure def reach(c: Conversation, ready: bool): Moved =
  val support = R::ask(c.support)
  val turn = lost(c.turn)
  if (ready)
    { state: { ...c, ready: true, support: support, observing: false }, out: List(CheckSupport({ support: support.ticket })) }
  else
    { state: { ...c, ready: false, support: R::drop(c.support), observing: false, turn: turn,
        check: if (pending(c) or c.turn.stopping) LookLater else c.check, recheck: R::drop(c.recheck) },
      out: settles(c.turn, turn) }
```

### A restart or a reload ends the turn in flight as losing the agent does, and posts nothing again

Nothing asked before is asked again: the composer finds its message marked
as sending and offers it for review, and tickets carry on, so no answer to
what was asked before is taken after. A view being opened for a reply is
never opened again.

```quint
pure def restart(c: Conversation): Conversation =
  { ...c, ready: false, support: R::drop(c.support), observing: false, turn: lost(c.turn),
    check: if (pending(c) or c.turn.stopping) LookLater else c.check, recheck: R::drop(c.recheck),
    opening: if (c.opening.outcome == A::Sent) A::conclude(c.opening, false, false) else c.opening }

pure def stepARestartNeverPostsAgain(before: Conversation, via: str, after: Conversation): bool =
  via == "restart" implies
    (not(inFlight(after.turn)) and after.turn.send.id == before.turn.send.id and after.opening.outcome != A::Sent)
```

### The screen is told only to an agent that said, on this connection, that it takes it

If the agent confirms support while the phone prepares an ordinary
message, the phone can include the screen for that same turn and view.
It does not wait for the answer. If support is still unknown or the
agent declines, the phone sends the message without screen context.
A turn carrying a reviewed email or saved voice-note transcript checks
support before sending and is refused if the agent does not take optional
turn-context fields rather than concatenating untrusted data into the
owner's text (see [context](./context.md)). Only an agent within reach is
asked, and losing it forgets its answer.

```quint
pure def canSupported(c: Conversation, ticket: int): bool = R::canAnswer(c.support, ticket)

pure def supported(c: Conversation, ticket: int, ok: bool, takes: bool): Conversation =
  { ...c, support: R::answer(c.support, ok), observing: ok and takes }

pure def alwaysTheScreenIsToldOnlyToAnAgentThatTakesIt(c: Conversation): bool =
  (c.observing implies c.support.status == R::Loaded) and (c.support.status != R::Idle implies c.ready)
```

### A message is asked when the agent can be reached, the screen may be sent and no turn is in flight

Asking never looks at what the composer holds. A message with attachments
first has them stored. Phone, Messages and Contacts can send the attachments
reviewed for the current subject without taking anything from the ordinary
composer.

```quint
pure def askable(c: Conversation): bool = c.ready and not(c.context.sensitive) and not(inFlight(c.turn))

pure def fresh(c: Conversation, hold: int, prompt: int): bool =
  not(hold > 0 and prompt > 0) and (hold == 0 or hold != c.turn.hold)

pure def canAsk(c: Conversation, hold: int, prompt: int, attachments: int): bool =
  askable(c) and fresh(c, hold, prompt) and attachments >= 0 and (attachments == 0 or hold > 0)

pure def ask(c: Conversation, hold: int, prompt: int, attachments: int): Moved =
  val ticket = c.turn.send.id + 1
  val recorded = A::record(A::plan(ticket))
  val turn = { send: if (attachments > 0) recorded else A::dispatch(recorded), hold: hold, attachments: attachments,
    reply: Silent, stopping: false, revision: c.context.revision, brings: BringsNothing }
  val asked = { ...c, turn: turn, check: if (pending(c)) LookLater else Unchecked, recheck: R::drop(c.recheck) }
  { state: asked,
    out: (if (attachments > 0) List(Upload({ ticket: ticket, attachments: attachments })) else List(post(ticket, asked)))
      .concat(if (prompt > 0) List(Prompted({ prompt: prompt, taken: true })) else List()) }
```

### A selected Contact can send the files its owner reviewed for that Contact

The Contact keeps a separate draft. Confirming a choice only adds the files to
that Contact. Pressing Send starts the same attachment storage and turn as the
ordinary composer, with the Contact's current screen and its own prompt.

```quint
pure def selectedContact(c: Conversation): bool =
  val shown = c.context.showing
  c.context.selected and match shown { | Home => false | App(a) => a.view == S::Contacts }

pure def canAskContactFiles(c: Conversation, prompt: int, attachments: int): bool =
  askable(c) and selectedContact(c) and prompt > 0 and attachments > 0

pure def askContactFiles(c: Conversation, prompt: int, attachments: int): Moved = ask(c, 0, prompt, attachments)

pure def sometimesReviewedContactFilesWaitToBePosted(c: Conversation): bool =
  selectedContact(c) and c.turn.hold == 0 and c.turn.attachments > 0 and c.turn.send.outcome == A::Recorded
```

### A communications request can send only the screenshots reviewed for its current subject

In Phone, Messages and the Contacts list, taking a screenshot adds it to
the [request to Alpha](../phone/comms.md) for the subject on screen. The
owner can remove it before pressing Send. The shell checks the owner,
conversation, subject and screenshot source before offering the count with
the screen revision from the draft. A selected Contact keeps its own file
review. No screenshot starts a turn on its own or goes to the person.

```quint
pure def communicationsScreen(shown: Showing): bool =
  match shown { | Home => false | App(a) => S::commsView(a.view) }

pure def subjectScreenshots(c: Conversation, attachments: int, revision: int): bool =
  communicationsScreen(c.context.showing) and not(selectedContact(c)) and not(c.context.sensitive)
    and revision == c.context.revision and attachments > 0 and attachments <= C::maxFiles

pure def canAskSubjectScreenshots(c: Conversation, prompt: int, attachments: int, revision: int): bool =
  askable(c) and prompt > 0 and subjectScreenshots(c, attachments, revision)

pure def askSubjectScreenshots(c: Conversation, prompt: int, attachments: int, revision: int): Moved =
  ask(c, 0, prompt, attachments)

pure def sometimesReviewedSubjectScreenshotsWaitToBePosted(c: Conversation): bool =
  subjectScreenshots(c, c.turn.attachments, c.turn.revision) and c.turn.hold == 0 and c.turn.send.outcome == A::Recorded

pure val eval_witness_canAskSubjectScreenshots = (("reach", true),
  ("look", App({ view: S::Messages }), "", 0, true, false, P::Top), ("askSubjectScreenshots", 1, 1, 1))
```

### A message that cannot be asked is given back at once: a typed one to the composer, a card's prompt to its card

Nothing is posted; the owner sees the message back where it came from.

```quint
pure def canDecline(c: Conversation, hold: int, prompt: int): bool =
  (hold > 0 or prompt > 0) and fresh(c, hold, prompt) and not(askable(c))

pure def decline(c: Conversation, hold: int, prompt: int): Moved =
  { state: c, out: if (hold > 0) List(leftAs(hold, false)) else List(Prompted({ prompt: prompt, taken: false })) }
```

### Every message asked is posted exactly once, under a new ticket, whoever gave the text, with the screen showing and never a sensitive one

A prompt from a card or another app is posted like a typed one. A message
with attachments is posted once they are stored. Nothing else posts.

```quint
pure def startsMessage(via: str): bool =
  via == "ask" or via == "askContactFiles" or via == "askSubjectScreenshots"

pure def stepEveryMessageAskedIsPostedOnce(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Post(p) => (via == "ask" or via == "uploaded") and before.turn.send.outcome != A::Sent
        and after.turn.send.outcome == A::Sent and p.ticket == after.turn.send.id
        and p.context == after.context and p.told == after.observing and not(p.context.sensitive)
    | _ => true
  })
    and (startsMessage(via) implies after.turn.send.id == before.turn.send.id + 1)
```

### Every message and card prompt offered is taken or given back, once

```quint
pure def stepEveryAskIsAnswered(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Prompted(p) => (startsMessage(via) and p.taken) or (via == "decline" and not(p.taken) and after == before)
    | _ => true
  })
    and (via == "decline" implies (after == before and out.length() == 1))
```

### Stored attachments are posted with their message, and a message whose attachments could not be stored never left

```quint
pure def canUploaded(c: Conversation, ticket: int): bool = c.turn.send.outcome == A::Recorded and ticket == c.turn.send.id

pure def uploaded(c: Conversation, ticket: int, ok: bool): Moved =
  val sent = { ...c, turn: { ...c.turn, send: A::dispatch(c.turn.send) } }
  val refused = { ...c.turn, send: A::conclude(c.turn.send, false, true) }
  if (ok) { state: sent, out: List(post(ticket, sent)) }
  else { state: { ...c, turn: refused }, out: settles(c.turn, refused) }
```

### The first word of a reply shows that the agent has the message, and a withdrawal that came too late stops it there

If the owner had stopped the message and the bridge had already sent it,
the reply is stopped where it is, the agent is asked to abort, and the
reply is checked.

```quint
pure def canHear(c: Conversation, ticket: int): bool = A::canConclude(c.turn.send, ticket)

pure def hear(c: Conversation, ticket: int): Moved =
  val heard = { ...c.turn, send: A::conclude(c.turn.send, true, true), stopping: false }
  val stopped = { ...heard, reply: Stopped }
  val streaming = { ...heard, reply: Streaming }
  if (c.turn.stopping)
    { state: { ...c, turn: stopped, check: Aborting, aborted: false },
      out: settles(c.turn, stopped).append(kept(1, stopped)).append(Abort({ turn: ticket })) }
  else { state: { ...c, turn: streaming }, out: settles(c.turn, streaming).append(kept(1, streaming)) }
```

### A reply completes, streamed or all at once, even after the owner asked to stop it

```quint
pure def canFinish(c: Conversation, ticket: int): bool =
  ticket == c.turn.send.id and (c.turn.send.outcome == A::Sent or c.turn.reply == Streaming)

pure def finish(c: Conversation, ticket: int): Moved =
  val unheard = c.turn.send.outcome == A::Sent
  val turn = { ...c.turn, send: if (unheard) A::conclude(c.turn.send, true, true) else c.turn.send, reply: Complete, stopping: false }
  { state: { ...c, turn: turn },
    out: settles(c.turn, turn).append(if (unheard) kept(2, turn) else Kept({ messages: 1, attachments: 0 })) }
```

### An explicit voice mode command can answer on this phone

An explicit request to use local or cloud voice, typed by the current
owner or heard in their active Talk turn, is handled by Account. Both
turns require the current owner and a nonsensitive screen. A typed command
comes from the composer without an attachment, a quote or a card prompt.
Replies report what the area found or did. The command and its answer
appear on this phone in the open conversation.

The model covers only how a typed turn ends as a command: one held in the
composer, with no attachments and not being stopped, is finished under its
own ticket. Its send is confirmed, its reply is complete at once, and the
composer is told its message left; the chats are not told the agent keeps
another message. Whether the text is a voice mode command, who asked, a
Talk turn and a quote are the shell's to decide. The command leaves through
the same post as every message, and the shell keeps that post and the
answer from reaching the agent as conversation messages.

```quint
pure def canFinishCommand(c: Conversation, ticket: int): bool =
  A::canConclude(c.turn.send, ticket) and c.turn.hold > 0 and c.turn.attachments == 0
    and not(c.turn.stopping)

pure def finishCommand(c: Conversation, ticket: int): Moved =
  val turn = { ...c.turn, send: A::conclude(c.turn.send, true, true), reply: Complete }
  { state: { ...c, turn: turn }, out: settles(c.turn, turn) }
```

### A screen command from Messages, Phone or Contacts can finish on this phone

The [request beside the conversation](../phone/comms.md) has its own
subject and no hold on the ordinary composer. Only a current, unstopped
request with no attachments can finish as a screen command on the same
nonsensitive view. The shell checks the owner, conversation, subject and
request before acting. It honors the owner's screen sharing choice and
clears only the submitted request if its text still matches. The local
answer leaves the message draft and the agent's history alone.

```quint
pure def canFinishCommsCommand(c: Conversation, ticket: int): bool =
  A::canConclude(c.turn.send, ticket) and c.turn.hold == 0 and c.turn.attachments == 0
    and not(c.turn.stopping) and not(c.context.sensitive) and c.context.revision == c.turn.revision
    and communicationsScreen(c.context.showing)

pure def finishCommsCommand(c: Conversation, ticket: int): Moved = finishCommand(c, ticket)
```

### The agent keeps a message, and the attachments sent with it, only once the agent is heard

The reply that follows keeps no attachment of its own.

```quint
pure def stepAttachmentsShowOnlyWithAMessageTheAgentHas(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Kept(k) => after.turn.send.outcome == A::Confirmed and k.messages >= 1
        and (before.turn.send.outcome == A::Sent or before.turn.reply == Streaming)
        and k.attachments == (if (before.turn.send.outcome == A::Sent) after.turn.attachments else 0)
    | _ => true
  })
```

### A message the bridge says never left the phone was not sent

The bridge refuses before it dispatches, or confirms that a withdrawal
came first. The composer gets its text back.

```quint
pure def canRefuse(c: Conversation, ticket: int): bool = A::canConclude(c.turn.send, ticket)

pure def refuse(c: Conversation, ticket: int): Moved =
  val turn = { ...c.turn, send: A::conclude(c.turn.send, false, true), stopping: false }
  { state: { ...c, turn: turn }, out: settles(c.turn, turn) }
```

### A turn that fails or runs out of time ends as unknown before any reply, and as broken off after

The bridge bounds every sent turn by a time limit and an idle limit. If
the owner had stopped the turn, the agent may still have the message, so it
is asked to abort and the reply is checked.

```quint
pure def canLose(c: Conversation, ticket: int): bool =
  ticket == c.turn.send.id and (c.turn.send.outcome == A::Sent or c.turn.reply == Streaming)

pure def lose(c: Conversation, ticket: int): Moved =
  val turn = lost(c.turn)
  if (c.turn.stopping)
    { state: { ...c, turn: turn, check: Aborting, aborted: false }, out: settles(c.turn, turn).append(Abort({ turn: ticket })) }
  else { state: { ...c, turn: turn }, out: settles(c.turn, turn) }
```

### A reply belongs to a message the agent has

A phone-handled command likewise has a reply only when its area has handled
it under the current turn.

```quint
pure def alwaysAReplyBelongsToAMessageTheAgentHas(c: Conversation): bool =
  (c.turn.reply != Silent) == (c.turn.send.outcome == A::Confirmed)
```

### A reply is awaited only from an agent within reach

```quint
pure def alwaysAReplyIsAwaitedOnlyFromAnAgentInReach(c: Conversation): bool =
  inFlight(c.turn) implies c.ready
```

### Only the held composer, a selected Contact or screenshots reviewed for the current communications subject can start a message with attachments

```quint
pure def alwaysAttachmentCountsAreNonnegative(c: Conversation): bool = c.turn.attachments >= 0

pure def stepAttachmentsOnlyComeFromTheHeldComposerOrReviewedSubject(before: Conversation, via: str, after: Conversation): bool =
  (after.turn.send.id > before.turn.send.id and after.turn.attachments > 0) implies
    ((via == "ask" and after.turn.hold > 0) or
      (via == "askContactFiles" and after.turn.hold == 0 and selectedContact(before)) or
      (via == "askSubjectScreenshots" and after.turn.hold == 0 and
        subjectScreenshots(before, after.turn.attachments, after.turn.revision)))
```

### A turn that has ended keeps its outcome

No late answer, lost agent, restart or change of screen alters it: it stays
as it ended until it is left behind with its conversation.

```quint
pure def stepAnEndedTurnKeepsItsOutcome(before: Conversation, via: str, after: Conversation): bool =
  (ended(before.turn) and after.turn.send.id == before.turn.send.id) implies
    (after.turn == before.turn or after.turn == quiet(before.turn.send.id))
```

### Tickets never go back

```quint
pure def stepTicketsNeverGoBack(before: Conversation, via: str, after: Conversation): bool =
  after.turn.send.id >= before.turn.send.id and after.recheck.ticket >= before.recheck.ticket
    and after.context.revision >= before.context.revision and after.support.ticket >= before.support.ticket
    and after.opening.id >= before.opening.id
```

### The composer is told once how its message left: sent or possibly sent, or not sent

It is told when a typed message stops waiting to be heard of, and at no
other time, except that a restart leaves the composer to find its mark. A
message that could not be asked is told not sent at once. A prompt given
by a card or another app never writes to the composer.

```quint
pure def stepTheComposerIsToldOnceHowItsMessageLeft(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  val left = before.turn.hold > 0 and unheard(before.turn) and not(unheard(after.turn))
  val sent = after.turn.send.outcome != A::Refused
  out.every(e => match e {
    | Settle(x) => (left and x.hold == before.turn.hold and x.sent == sent)
        or (via == "decline" and not(x.sent) and x.hold > 0 and x.hold != before.turn.hold)
    | _ => true
  })
    and ((left and via != "restart") implies out.includes(leftAs(before.turn.hold, sent)))
```

### Every turn in flight ends

Storage always answers, and the bridge always gives a sent turn a last
word, if only that its time ran out.

```quint
pure def leadsToATurnInFlightEnds(c: Conversation, later: Conversation): bool =
  inFlight(c.turn) implies not(inFlight(later.turn))

pure val fair_uploaded = "weak"
pure val fair_lose = "weak"
```

### A reply can complete

```quint
pure def sometimesAReplyCompletes(c: Conversation): bool = c.turn.reply == Complete
```

### A prompt from a card or another app can be in flight

```quint
pure def sometimesAGivenPromptIsInFlight(c: Conversation): bool = inFlight(c.turn) and c.turn.hold == 0
```

### Attachments can be being stored before their message is posted

```quint
pure def sometimesAttachmentsAreStored(c: Conversation): bool = c.turn.send.outcome == A::Recorded
```

### A typed message can turn out never to have left the phone

```quint
pure def sometimesATypedMessageWasNotSent(c: Conversation): bool =
  c.turn.send.outcome == A::Refused and c.turn.hold > 0
```

### Whether a message arrived can stay unknown

```quint
pure def sometimesNobodyKnowsWhetherItArrived(c: Conversation): bool = c.turn.send.outcome == A::Unknown
```

### A reply can break off

```quint
pure def sometimesAReplyBreaksOff(c: Conversation): bool = c.turn.reply == Broken
```

### The agent can be away with a check left to do

```quint
pure def sometimesTheAgentIsAwayWithACheckToDo(c: Conversation): bool = not(c.ready) and c.check == LookLater
```

### Alpha asks the agent to warm up at launch, on return to the foreground, after a sign-in and when Ask Alpha is raised from its bar, only while the agent can answer, and shows nothing of it

The first reply after opening Alpha should come as fast as the second, so
Alpha asks the agent to warm its model (`POST /api/turns/warm`, eliza's
`spec/agent/conversation/planning.md`) when the owner may talk soon: when
Ask Alpha first loads at launch, each time Alpha returns to the
foreground, each time the phone's sign-in settles on an account, and each
time Ask Alpha leaves its bar for typing, the sheet or the full screen.
This warm-up is the only one that asks the agent: a spoken turn of the
enrolled phone is planned with the same tools as a typed one, so Talk's
own warm-up warms speech and its Cloud relay ([voice](../voice/index.md))
and leaves the agent to this one, and no other control asks for it.
Every trigger is gated alike: it asks only when the agent's status says it can answer
(signed in, or on a key of the owner's, and not blocked) and no sensitive
screen shows, where no message is sent either, and with the enrolled
device's headers, so the warm-up builds the tools this phone's turns are
offered; a warm-up that finds the device not yet enrolled shares the one
enrollment a message would wait for, never a second. The agent keeps the
warm-ups at least four minutes apart and pays for nothing more, so a
warm-up asked without this phone's headers would take that slot with a
prompt no turn of this phone sends. Each warm-up runs in the background
with a deadline covering the entire operation. Closing the runtime cancels
pending work, including waits for status and enrollment, so it cannot issue
a request through the next runtime. The screen never waits or shows a result
or error.

```quint
type WarmTrigger = Launched | Foreground | SignedIn | Raised
pure def raisedFromTheBar(before: S::Detent, after: S::Detent): bool = before == S::Bar and after != S::Bar
pure def asksWarmUp(trigger: WarmTrigger, canRespond: bool, sensitive: bool): bool = canRespond and not(sensitive)
pure def lawEveryTriggerIsGatedAlike(trigger: WarmTrigger, other: WarmTrigger, canRespond: bool, sensitive: bool): bool =
  asksWarmUp(trigger, canRespond, sensitive) iff asksWarmUp(other, canRespond, sensitive)
pure def lawAnAgentThatCannotAnswerIsNeverWarmed(trigger: WarmTrigger, sensitive: bool): bool = not(asksWarmUp(trigger, false, sensitive))
pure def lawNoWarmUpOverASensitiveScreen(trigger: WarmTrigger, canRespond: bool): bool = not(asksWarmUp(trigger, canRespond, true))
pure def lawEveryRaiseFromTheBarIsATrigger(after: S::Detent): bool = raisedFromTheBar(S::Bar, after) iff after != S::Bar
pure def lawMovingAboveTheBarIsNoTrigger(before: S::Detent, after: S::Detent): bool = before != S::Bar implies not(raisedFromTheBar(before, after))
```

## Story: Stop a reply

> As the owner, I want Stop reply to end the turn at once, to take back a
> message that has not left yet, and to learn with one look whether the
> reply finished anyway.

### Stop reply ends a streaming reply, and takes back a message nothing was heard of

A streaming reply stops where it is and the agent is asked to abort. A
message whose attachments are still being stored never leaves. A message
sent but not yet heard of is withdrawn from the bridge, and the turn waits
for the bridge to say whether it had left: never left, or the agent's
first word.

```quint
pure def halted(ticket: int, c: Conversation): Moved =
  val refused = { ...c.turn, send: A::conclude(c.turn.send, false, true) }
  if (c.turn.reply == Streaming)
    { state: { ...c, turn: { ...c.turn, reply: Stopped }, check: Aborting, aborted: false }, out: List(Abort({ turn: ticket })) }
  else if (c.turn.send.outcome == A::Recorded) { state: { ...c, turn: refused }, out: settles(c.turn, refused) }
  else { state: { ...c, turn: { ...c.turn, stopping: true } }, out: List(Withdraw({ ticket: ticket })) }

pure def canStop(c: Conversation): bool = awaited(c.turn)

pure def stop(c: Conversation): Moved = halted(c.turn.send.id, c)
```

### Only a message nothing was heard of is taken back, and only once

```quint
pure def alwaysOnlyAMessageNotHeardOfIsTakenBack(c: Conversation): bool =
  c.turn.stopping implies c.turn.send.outcome == A::Sent

pure def stepAMessageIsTakenBackOnce(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Withdraw(w) => w.ticket == after.turn.send.id and after.turn.stopping and not(before.turn.stopping)
    | _ => true
  })
```

### A stopped message that may have arrived is always checked, or the owner is told to look later

```quint
pure def stepAStoppedMessageIsChecked(before: Conversation, via: str, after: Conversation): bool =
  (before.turn.stopping and not(after.turn.stopping) and after.turn.send.outcome != A::Refused and after.turn.reply != Complete)
    implies (after.check == Aborting or after.check == LookLater)
```

### The agent's answer to the abort starts the one read of the conversation

```quint
pure def canAnswerAbort(c: Conversation, ticket: int): bool = c.check == Aborting and ticket == c.turn.send.id

pure def answerAbort(c: Conversation, ticket: int, confirmed: bool): Moved =
  val recheck = R::ask(c.recheck)
  { state: { ...c, check: Unchecked, aborted: confirmed, recheck: recheck }, out: List(readReply(recheck.ticket)) }
```

### The owner can check for a reply to a message whose turn has ended

After a restart or a reload the conversation may end on a message with no
reply, a message may have an unknown outcome, and the composer may hold a
message marked as sending: the same one read tells, with nothing aborted.

```quint
pure def canCheckForReply(c: Conversation): bool = c.ready and not(inFlight(c.turn)) and not(pending(c))

pure def checkForReply(c: Conversation): Moved =
  val recheck = R::ask(c.recheck)
  { state: { ...c, check: Unchecked, aborted: false, recheck: recheck }, out: List(readReply(recheck.ticket)) }
```

### The read says the reply finished anyway, was stopped for sure, was never recorded, or to look later

The read finds the exact owner's message by the send key in its original
conversation. Only the reply named in that turn's receipt shows that the
reply finished anyway. An adjacent reply without that evidence may belong
to another turn, such as a scheduled trigger. A missing reply or an exact
aborted reply counts as stopped only when the agent confirmed the abort.
A read that fails, an unmatched reply, or a bounded page that cannot settle
the check says to look later. A reply that finished anyway is read again
into the conversation showing, and the composer is told whether the message
was recorded.

```quint
type Found = Ended | Unended | Unrecorded | Unread
type HistoryAnswer = MissingReply | MatchedReply | MatchedAbort | UnknownReply
type HistoryEvidence = MissingMessage({ complete: bool }) | RecordedMessage({ answer: HistoryAnswer })
pure val evidenceValues = Set(
  MissingMessage({ complete: true }), MissingMessage({ complete: false }),
  RecordedMessage({ answer: MissingReply }), RecordedMessage({ answer: MatchedReply }),
  RecordedMessage({ answer: MatchedAbort }), RecordedMessage({ answer: UnknownReply }))
pure def observedHistory(evidence: HistoryEvidence): Found = match evidence {
  | MissingMessage(row) => if (row.complete) Unrecorded else Unread
  | RecordedMessage(row) =>
      if (row.answer == MatchedReply) Ended
      else if (row.answer == UnknownReply) Unread
      else Unended
}
pure def lawOnlyTheExactHistoryReplyFinishes(evidence: HistoryEvidence): bool =
  observedHistory(evidence) == Ended iff evidence == RecordedMessage({ answer: MatchedReply })

pure def canReconcile(c: Conversation, ticket: int): bool = R::canAnswer(c.recheck, ticket)

pure def reconcile(c: Conversation, ticket: int, found: Found): Moved =
  { state: { ...c, recheck: R::answer(c.recheck, found != Unread),
      check: if (found == Ended) Finished
        else if (found == Unrecorded) NotRecorded
        else if (found == Unended and c.aborted) StoppedForSure
        else LookLater },
    out: (if (found == Ended) List(Reread({ turn: c.turn.send.id, recheck: ticket })) else List())
      .concat(if (found == Unread) List() else List(Arrived({ recorded: found != Unrecorded }))) }
```

### A reply that finished anyway is read again only by a check that began after the last message was asked

Never while a new turn is in flight, so a newer reply is never replaced.

```quint
pure def stepAFinishedReplyIsReadAgainOnlyAfterItsTurn(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Reread(r) => via == "reconcile" and reading(before) and after.check == Finished
        and not(inFlight(after.turn)) and r.turn == after.turn.send.id and r.recheck == before.recheck.ticket
    | Arrived(a) => via == "reconcile" and reading(before) and a.recorded == (after.check != NotRecorded)
    | _ => true
  })
```

### A stopped reply is read once

One read is made as each check begins, and none at any other time.

```quint
pure def stepAStoppedReplyIsReadOnce(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  val begins = reading(after) and not(reading(before))
  out.every(e => match e { | ReadReply(r) => begins and r.recheck == after.recheck.ticket | _ => true })
    and (begins implies out.includes(readReply(after.recheck.ticket)) and after.recheck.ticket == before.recheck.ticket + 1)
    and (begins or after.recheck.ticket == before.recheck.ticket)
```

### The agent is asked to abort only as a check begins, and never while its read is loading

```quint
pure def stepTheAgentIsAskedToAbortAsACheckBegins(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Abort(a) => a.turn == after.turn.send.id and after.check == Aborting and before.check != Aborting
    | _ => true
  })

pure def alwaysAbortingIsNotReading(c: Conversation): bool = not(c.check == Aborting and reading(c))
```

### A stopped reply is checked only after its turn has ended, and a new message retires the check

```quint
pure def alwaysAReplyIsCheckedAfterItsTurnEnded(c: Conversation): bool =
  pending(c) implies not(inFlight(c.turn))
```

### A reply counts as stopped for sure only on the agent's word

```quint
pure def alwaysStoppedForSureIsTheAgentsWord(c: Conversation): bool =
  c.check == StoppedForSure implies c.aborted
```

### When another conversation is shown, the last turn stays behind with its own

A message spoken to Alpha in the conversation showing leaves the last
typed turn behind the same way, once that turn has ended: the
conversation has moved on, so Check for reply no longer offers to read
it.

```quint
pure def canLeave(c: Conversation): bool = not(inFlight(c.turn))

pure def leave(c: Conversation): Conversation =
  { ...c, turn: quiet(c.turn.send.id), check: Unchecked, recheck: R::drop(c.recheck) }
```

### A stop can be waiting on the bridge

```quint
pure def sometimesAStopWaitsOnTheBridge(c: Conversation): bool = c.turn.stopping
```

### A reply can be stopped

```quint
pure def sometimesAReplyIsStopped(c: Conversation): bool = c.turn.reply == Stopped
```

### A stopped reply can turn out to have finished anyway

```quint
pure def sometimesAStoppedReplyFinishedAnyway(c: Conversation): bool = c.check == Finished
```

### A reply can be stopped for sure

```quint
pure def sometimesAReplyIsStoppedForSure(c: Conversation): bool = c.check == StoppedForSure
```

### A message can turn out never to have been recorded

```quint
pure def sometimesAMessageWasNeverRecorded(c: Conversation): bool = c.check == NotRecorded
```

### A check can say to look later

```quint
pure def sometimesACheckSaysLookLater(c: Conversation): bool = c.check == LookLater
```

## Story: Tell the agent what I am looking at

> As the owner, I want the agent to know the view showing, what I have
> selected, my time zone and the day on my calendar, and never anything of
> a sensitive screen.

### The agent is told the view, the time zone, the day only from Calendar, and whether something is selected

The day comes with the phone's own calendar Calendar names for it, as the turn's `clientDevice.calendarAgendaSource`, and goes or stays with it. An ordinary Settings section supplies only its fixed [section name](../settings/index.md), and changing sections takes a new screen revision. A section name is kept only while Settings is the view; a sensitive section carries no selection.

```quint
pure def onCalendar(showing: Showing): bool =
  match showing {
    | App(a) => a.view == S::Calendar
    | _ => false
  }

pure def onSettings(showing: Showing): bool =
  match showing {
    | App(a) => a.view == S::Settings
    | _ => false
  }

pure def told(showing: Showing, zone: str, day: int, selected: bool, sensitive: bool, section: P::Page, revision: int): Context =
  val settings = onSettings(showing)
  val hidden = sensitive or (settings and (section == P::CarrierPage or section == P::PhonePage))
  val page = if (settings and not(hidden)) section else P::Top
  { showing: showing, zone: zone, day: if (hidden or not(onCalendar(showing)) or day < 0) 0 else day,
    selected: not(hidden) and (selected or P::selectionOf(page) != ""), sensitive: hidden, section: page, revision: revision }
```

### A sensitive screen says only that it is sensitive: no selection and no day

A sensitive screen is the passwords view, a password surface in Settings,
Settings' Carrier & SIM setup and Phone pages, a locked or secure screen, a
screen that is off, a hidden page, the agent connection dialog, and any
Telegram, Slack or Signal sign-in, verification code, two-factor password, QR
login, or OAuth consent screen.

```quint
pure def lawASensitiveScreenTellsNothingOfItself(showing: Showing, zone: str, day: int, selected: bool, sensitive: bool, section: P::Page, revision: int): bool =
  val t = told(showing, zone, day, selected, sensitive, section, revision)
  t.day >= 0 and (t.day > 0 implies onCalendar(t.showing)) and (t.sensitive implies (not(t.selected) and t.day == 0 and t.section == P::Top))
```

### A screen that changed takes a new revision and stops the turn in flight, unless the turn's own request brought it forward; an unchanged one is ignored

A reply is for the screen it was asked from. When that screen changes,
the turn is stopped as by Stop reply. A view the turn's own request brought
forward is the exception: while it shows, and is not sensitive, the turn
goes on for it as for the screen it was asked from, whatever that view
then shows. Any other screen still stops the turn.

```quint
pure def canLook(c: Conversation, showing: Showing, zone: str, day: int, selected: bool, sensitive: bool, section: P::Page): bool =
  told(showing, zone, day, selected, sensitive, section, c.context.revision) != c.context

pure def broughtBy(t: Turn, showing: Showing): bool =
  val brings = t.brings
  match brings {
    | Brings(b) => showing == App({ view: b.view })
    | BringsNothing => false
  }

pure def look(c: Conversation, showing: Showing, zone: str, day: int, selected: bool, sensitive: bool, section: P::Page): Moved =
  val seen = { ...c, context: told(showing, zone, day, selected, sensitive, section, c.context.revision + 1) }
  if (awaited(c.turn) and broughtBy(c.turn, showing) and not(seen.context.sensitive))
    { state: { ...seen, turn: { ...c.turn, revision: seen.context.revision } }, out: List() }
  else if (awaited(c.turn)) halted(c.turn.send.id, seen) else { state: seen, out: List() }

pure def stepAChangedScreenTakesTheNextRevision(before: Conversation, via: str, after: Conversation): bool =
  after.context != before.context implies (via == "look" and after.context.revision == before.context.revision + 1)

pure def stepOnlyTheViewATurnBroughtKeepsItThroughAChange(before: Conversation, via: str, after: Conversation): bool =
  (via == "look" and awaited(before.turn) and awaited(after.turn))
    implies (broughtBy(before.turn, after.context.showing) and not(after.context.sensitive))
```

### A turn's own request may bring one view forward while the turn is awaited

The agent's Maps request over eliza's relay brings Maps in front while its
turn runs ([Maps](../maps/index.md), "The agent may propose a route to a
place from coordinates, another place or the phone, which is put to the
owner when it arrives"). Any view may be brought this way. The phone tells
the conversation which view the turn is bringing before it moves the
screen, and only for the turn it is awaiting, never over a sensitive
screen. A turn brings one view: repeating a claim for that view keeps it,
and a claim for another view is refused.

```quint
pure def canBring(c: Conversation, ticket: int, view: S::View): bool =
  ticket == c.turn.send.id and awaited(c.turn) and not(c.context.sensitive)
    and (c.turn.brings == BringsNothing or c.turn.brings == Brings({ view: view }))

pure def bring(c: Conversation, ticket: int, view: S::View): Moved =
  { state: { ...c, turn: { ...c.turn, brings: Brings({ view: view }) } }, out: List() }

pure def sometimesATurnGoesOnOverTheViewItBrought(c: Conversation): bool =
  awaited(c.turn) and broughtBy(c.turn, c.context.showing) and c.context.revision > 1
```

### A reply is awaited only for the screen it was asked from

A reply is awaited only while the screen revision its turn follows still
shows. That is the screen it was asked from, until a view the turn's own
request brought forward shows and the turn follows that view instead. Any
other change of screen ends the wait, a return to the screen it was asked
from included.

```quint
pure def alwaysAReplyIsAwaitedForTheScreenItWasAskedFrom(c: Conversation): bool =
  awaited(c.turn) implies c.turn.revision == c.context.revision
```

### A sensitive screen is never sent, and no reply is awaited over one

```quint
pure def alwaysNoReplyIsAwaitedOverASensitiveScreen(c: Conversation): bool =
  c.context.sensitive implies not(awaited(c.turn))
```

### A screen can be sensitive

```quint
pure def sometimesTheScreenIsSensitive(c: Conversation): bool = c.context.sensitive
```

### The day on the calendar can be told to an agent that takes it

```quint
pure def sometimesTheDayIsTold(c: Conversation): bool = c.context.day > 0 and c.context.selected and c.observing
```

## Story: Let Alpha open what it is talking about

> As the owner, I want a reply that names a view to open it once, on the
> screen I asked from, and never over a sensitive screen.

### A complete reply may open one view, once, while the screen it was asked from still shows

The phone claims the agent's request once for the turn and asks the shell
to open the view, only while the screen the turn follows still shows
unchanged and is not sensitive. That is the screen it was asked from, or a
view the turn's own request brought forward and went on over ("A screen
that changed takes a new revision and stops the turn in flight, unless the
turn's own request brought it forward"). A request for an older turn is refused. A saved note the
agent opens is asked for as a page inside Notes (`inside`): a sheet over
Notes stays, and the full screen lowers so the note shows ([Shell](../shell/index.md),
"Agent navigation shows an admitted app or Home, lowering Ask Alpha only
where it would hide it"). One of Clock's tabs, World Clock, Alarms, Timers
or Stopwatch, opens Clock and then shows that tab, as a tap on it would; a
sheet open over Clock keeps its tab, and the agent is told the view did not
show. After a reply opens Reminders, its request for New Reminder keeps an
open new-reminder draft or starts a blank form where the owner can add one.
A saved reminder already being edited stays open, and the agent is told
its request did not open. [Reminder editor](../reminders/editor.md)

```quint
pure def canNavigate(c: Conversation, ticket: int, view: S::View, inside: bool): bool =
  ticket == c.turn.send.id and c.turn.reply == Complete and c.turn.revision == c.context.revision
    and not(c.context.sensitive) and c.opening.id < ticket

pure def navigate(c: Conversation, ticket: int, view: S::View, inside: bool): Moved =
  { state: { ...c, opening: A::dispatch(A::record(A::plan(ticket))) }, out: List(Navigate({ turn: ticket, view: view, inside: inside })) }
```

### A complete reply may take the owner Home, once, as it may open a view

The agent names Home as it names any view (`spec/agent/index.md`, "The
launch names Home and every Alpha app but Notes and Browser as a view the
agent may show, by the id the phone opens it by"). The phone claims it once for the
turn, on the same terms, and asks the shell to go Home.

```quint
pure def canNavigateHome(c: Conversation, ticket: int): bool =
  ticket == c.turn.send.id and c.turn.reply == Complete and c.turn.revision == c.context.revision
    and not(c.context.sensitive) and c.opening.id < ticket

pure def navigateHome(c: Conversation, ticket: int): Moved =
  { state: { ...c, opening: A::dispatch(A::record(A::plan(ticket))) }, out: List(NavigateHome({ turn: ticket })) }
```

### A turn tells the agent the views this screen can show, so a reply never promises one it cannot open

A view the shell does not have here never opens: Phone and Messages exist
only on an Alpha image, and Contacts only where that image admits it
([Shell](../shell/index.md), "Phone and Messages exist only on an Alpha
image, and Contacts only where that image admits it"). So each turn that
carries the view claim also names every app this shell has now, by the id
the agent declares each view by: an app is named exactly when the shell has
it here, so a browser preview names neither Messages nor Phone and an Alpha
image names Messages. Beside those apps the turn also sends the ids eliza's
`uiViews` declares for Home, Clock's four tabs, the New Reminder form, Files'
places, Photos' tabs and the account's sections (`spec/agent/views.md` in
eliza); this model covers neither those ids nor which apps they come with.
The agent refuses any other view before it replies, so on a
browser preview "open my messages" is answered that Messages can't open
here, instead of a promise that it is opening.

The owner can also name a built-in app directly. A plain command such as
“Open Notes” or “Switch to Clock” names one available app in full. On the
phone's own screen it gets a brief acknowledgment and uses the same move
as opening that app from Home, without waiting for a model. The command and
its acknowledgment stay together in this conversation on this phone.
A typed command finishes under its own composer ticket before the move.
Only the latest request can move the unchanged, nonsensitive screen.
The local Android launcher also handles “Open Messages” and “Open Phone”
when it can show only the access screen. Ask Alpha stays available there.
The access screen gives the agent no new views or phone data.

This shortcut needs a current owner, an observed screen and no pending
review, quote, attachment or card prompt. Installed app labels, a tab,
another instruction, or a request that needs interpretation stay with
the agent. Recognizing a name for a receipt alone never opens anything.

```quint
pure val everyView: List[S::View] = List(S::Phone, S::Messages, S::Inbox, S::Telegram, S::Slack, S::Signal, S::Calendar, S::Clock, S::Reminders,
  S::Browser, S::Camera, S::Photos, S::Maps, S::Notes, S::Contacts, S::Files, S::Drive, S::Workflows, S::Wallet, S::Settings)
pure def screenViews(image: bool, contacts: bool): List[S::View] =
  everyView.select(v => S::available({ ...S::initial, image: image, contacts: contacts }, v))
pure def lawAViewIsNamedExactlyWhenTheShellHasIt(image: bool, contacts: bool, view: S::View): bool =
  screenViews(image, contacts).includes(view) == S::available({ ...S::initial, image: image, contacts: contacts }, view)
pure def lawABrowserPreviewNamesNoMessages(contacts: bool): bool =
  not(screenViews(false, contacts).includes(S::Messages)) and not(screenViews(false, contacts).includes(S::Phone))
pure def lawAnImageNamesMessages(contacts: bool): bool = screenViews(true, contacts).includes(S::Messages)
```

### An explicit Files continuation opens only from the same app trail and Ask Alpha panel

The completed turn names its source trail and panel in the shell request.
It uses the same single opening ticket as any other completed reply.

```quint
pure def canNavigateFiles(c: Conversation, ticket: int, source: List[S::View], panel: S::Detent, route: int): bool =
  val showing = c.context.showing
  canNavigate(c, ticket, S::Files, false) and not(c.turn.stopping) and route >= 0
    and (panel == S::Sheet or panel == S::Full)
    and match showing {
      | Home => source.length() == 0
      | App(app) => app.view != S::Files and source.length() > 0
          and source.nthOr(source.length() - 1, app.view) == app.view
    }

pure def navigateFiles(c: Conversation, ticket: int, source: List[S::View], panel: S::Detent, route: int): Moved =
  { state: { ...c, opening: A::dispatch(A::record(A::plan(ticket))) },
    out: List(NavigateFiles({ turn: ticket, source: source, panel: panel, route: route })) }

pure val eval_witness_canNavigateFiles = (("reach", true), ("ask", 1, 0, 0), ("finish", 1),
  ("navigateFiles", 1, List(), S::Sheet, 1))
```

### The agent is told once whether the view opened

```quint
pure def canNavigated(c: Conversation, ticket: int): bool = A::canConclude(c.opening, ticket)

pure def navigated(c: Conversation, ticket: int, opened: bool): Moved =
  { state: { ...c, opening: A::conclude(c.opening, opened, true) }, out: List(Navigated({ turn: ticket, opened: opened })) }
```

### A view is opened at most once for each turn, and its result told once

```quint
pure def stepAViewIsOpenedOncePerTurn(before: Conversation, via: str, after: Conversation, out: List[Effect]): bool =
  out.every(e => match e {
    | Navigate(n) => before.opening.id < n.turn and n.turn == after.turn.send.id and after.opening.outcome == A::Sent
        and not(after.context.sensitive) and after.turn.revision == after.context.revision
    | NavigateHome(n) => before.opening.id < n.turn and n.turn == after.turn.send.id and after.opening.outcome == A::Sent
        and not(after.context.sensitive) and after.turn.revision == after.context.revision
    | NavigateFiles(n) => before.opening.id < n.turn and n.turn == after.turn.send.id and after.opening.outcome == A::Sent
        and not(after.turn.stopping) and not(after.context.sensitive) and after.turn.revision == after.context.revision
    | Navigated(r) => before.opening.outcome == A::Sent and r.turn == before.opening.id and after.opening.outcome != A::Sent
    | _ => true
  })
```

### A view can be opened for a reply

```quint
pure def sometimesAViewIsOpenedForAReply(c: Conversation): bool = c.opening.outcome == A::Confirmed
```

## Story: Close what Ask Alpha opened before leaving it

> As the owner, I want Back to close what I opened inside Ask Alpha, one
> thing at a time, before it lowers Ask Alpha.

### Back closes a review, then search, then a quote or an edit, one at a time; with none of them open Back is the shell's

```quint
type Opened = { review: bool, search: bool, aim: bool }

pure val oValues = Set({ review: true, search: true, aim: true }, { review: false, search: true, aim: true },
  { review: false, search: false, aim: true }, { review: false, search: false, aim: false }, { review: true, search: false, aim: false })

pure def takesBack(o: Opened): bool = o.review or o.search or o.aim

pure def backed(o: Opened): Opened =
  if (o.review) { ...o, review: false } else if (o.search) { ...o, search: false } else { ...o, aim: false }

pure def openings(o: Opened): int = (if (o.review) 1 else 0) + (if (o.search) 1 else 0) + (if (o.aim) 1 else 0)

pure def lawBackClosesOneThing(o: Opened): bool = takesBack(o) implies openings(backed(o)) == openings(o) - 1

pure def lawWithNothingOpenBackIsTheShells(o: Opened): bool = not(takesBack(o)) implies backed(o) == o

pure def lawAReviewClosesFirst(o: Opened): bool = o.review implies (not(backed(o).review) and backed(o).search == o.search and backed(o).aim == o.aim)
```
