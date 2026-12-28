# Reply

One reply as Ask Alpha shows it while it is written and once it ends: the
label shown while the agent works, its one brief acknowledgment, the text
as it streams and the whole answer, the cards its lines become, its notices,
and why it did not finish. The [conversation](./index.md) says how the turn
ended; eliza's reply stream (`@elizaos/agent`) gives the text, the
planning label, the acknowledgment frame, each tool's label, the action
results and the last frame with its failure kind and fix, none of which is
restated here. Speaking the reply is the voice area's; the cue rules it
keeps are here, beside the reply they precede.

## Story: Hear a brief acknowledgment and still get the whole answer

> As the owner, while my agent works on something I want one short
> acknowledgment before the phone acts, and I still want the
> full answer afterwards. When I ask for an app, I'd like to hear “Sure”
> and see it open without hearing “Opening” after it is already there.

### A reply belongs to one turn, and shows its status, how much text is shown and spoken, whether that text is provisional, its acknowledgment and its final length

Lengths count UTF-16 units. A reply starts planning when its turn is
posted; every frame names the turn it belongs to, and a frame of another
turn is refused. It also holds how many steps the agent last listed for
its turn.

```quint
type Status = Idle | Planning | Streaming | Working | Settled | Interrupted | Ignored
type Reply = {
  turn: int, status: Status, shown: int, provisional: bool, spoken: int,
  acks: int, ackUnits: int, final: int, stopped: bool, steps: int,
}

pure val initial: Reply = {
  turn: 0, status: Idle, shown: 0, provisional: false, spoken: 0, acks: 0, ackUnits: 0, final: 0, stopped: false, steps: 0,
}

pure val ackLimit = 120

pure def live(r: Reply): bool = r.status == Planning or r.status == Streaming or r.status == Working

pure val turnValues = Set(1, 2)
pure val unitsValues = Set(0, 1, 120, 121, 400)
```

### A new turn starts its reply planning, and leaves the last one behind

```quint
pure def canBegin(r: Reply, turn: int): bool = turn > r.turn

pure def begin(r: Reply, turn: int): Reply = { ...initial, turn: turn, status: Planning }
```

### The planning label shows until the first settled text, and provisional text is neither shown nor spoken

The label is the newest of the stream's status and the label of the tool
it runs, naming the app it chose, except that once the acknowledgment is
taken it stays the label until the client narrates a later step or the resident sends settled text.
A narration names the completed or pending work and the step that is starting.
It replaces the activity label for that turn. Repetition leaves the same line
in place. A generic tool or status update cannot replace it. Only the final
reply enters the conversation history. Provisional text
may still be taken back: a tool call can replace it, and a check of the
reply can revise it after it was written. So it is never shown, and the
owner sees one reply that is never contradicted mid-turn (shown, it
visibly rewrote its first text in 10 of 130 gate turns). Settled text is
the reply the agent decided: it arrives as soon as the agent decides it,
after its tools and its check of the reply and ahead of the stored reply,
and it shows at once. Talk speaks the answer as it arrives, holding a
possible view-opening notice until it knows what opened. The stored reply,
announced ahead of its last frame, is settled text too. The current activity label clears when
settled text or the reply arrives. While a reply is still being written, with neither text
shown nor a label, it shows as replying, with the pulsing dots of a turn at
work; once it settles or ends the dots go, though the turn may still be
finishing.

```quint
pure def canToken(r: Reply, turn: int, units: int, provisional: bool): bool = live(r) and turn == r.turn and units >= 1

pure def token(r: Reply, turn: int, units: int, provisional: bool): Reply =
  { ...r, status: if (r.status == Working) Working else Streaming, shown: if (provisional) r.shown else units, provisional: provisional,
    spoken: if (provisional) r.spoken else units }

pure def stepProvisionalTextIsNotSpoken(before: Reply, via: str, after: Reply): bool =
  (via == "token" and after.provisional) implies after.spoken == before.spoken

pure def stepProvisionalTextIsNotShown(before: Reply, via: str, after: Reply): bool =
  (via == "token" and after.provisional) implies after.shown == before.shown

pure def sometimesProvisionalTextIsHeldBack(r: Reply): bool = r.status == Streaming and r.provisional and r.shown == 0

pure def sometimesSettledTextShowsBeforeTheReply(r: Reply): bool = r.status == Streaming and not(r.provisional) and r.shown > 0 and r.final == 0
```

### A turn accepts one brief acknowledgment before its first tool

For an explicit app-opening request, the phone matches the owner's words
against the views it offers and Home’s latest local list of unlocked installed
app labels, using the resident’s app matcher. Home’s labels stay on the
phone, and matching a label sends no launch instruction. Ask shows the
receipt while its draft or new conversation is being saved. Talk queues
the receipt before opening its conversation. For a direct built-in app
command the phone keeps this receipt as the answer and opens the app
afterward. This includes the local Phone and Messages access screens in
the Android launcher. For an agent turn a matching stream receipt leaves the same
acknowledgment in place. Otherwise the agent
can acknowledge the first admitted tool calls with its intended work.
The acknowledgment fits in 120 units. It replaces any provisional words
from the planner and leaves the agent's full reply to follow. Each turn accepts
one acknowledgment before the first tool. Later narrated steps come from progress snapshots and leave the acknowledgment count unchanged.

```quint
pure def canAcknowledge(r: Reply, turn: int, units: int): bool =
  (r.status == Planning or r.status == Streaming) and turn == r.turn and r.acks == 0 and units >= 1 and units <= ackLimit

pure def acknowledge(r: Reply, turn: int, units: int): Reply =
  { ...r, status: Working, acks: 1, ackUnits: units, shown: 0, provisional: false }

pure def canToolStarts(r: Reply, turn: int): bool = live(r) and turn == r.turn

pure def toolStarts(r: Reply, turn: int): Reply = { ...r, status: Working }

pure val rValues = Set({ ...initial, turn: 1, status: Planning }, { ...initial, turn: 1, status: Streaming, shown: 3 },
  { ...initial, turn: 1, status: Working, acks: 1, ackUnits: 20 })

pure def lawAToolNeverAcknowledges(r: Reply): bool =
  toolStarts(r, r.turn).acks == r.acks and toolStarts(r, r.turn).ackUnits == r.ackUnits

pure def lawASecondAcknowledgmentIsRefused(r: Reply, units: int): bool =
  r.acks == 1 implies not(canAcknowledge(r, r.turn, units))

pure def lawAnAcknowledgmentAfterAToolIsRefused(r: Reply, units: int): bool =
  not(canAcknowledge(toolStarts(r, r.turn), r.turn, units))

pure def lawTextBeforeTheFirstToolIsNeverAnAcknowledgment(units: int): bool =
  toolStarts(token(begin(initial, 1), 1, units, false), 1).acks == 0
```

### Each step the agent takes shows in the order it started, running until the agent says it was done, proposed or not done

A request of several parts runs several steps: "text Sam I'm late, move
my three o'clock and remind me to buy milk" is three. While the turn
works, the agent's stream tells the whole list of its steps so far each
time one starts or ends, each with the app it uses and whether it is
running, done, waiting for the owner's approval, or not done. The list
shows under the label at the foot of the conversation once the turn has
two steps, so the owner sees how far it has come ("2 of 3 done") and
which step did not work; one step shows as its label alone, as before.
Each list replaces the last: the stream tells a turn's lists in order, and
one can be shorter when the agent takes back a step that was only advice to
itself and tries again. A list of another turn is refused. The list shows
while the reply is being written, and goes once it ends: the stored reply
tells, part by part, what was done, what was found and what could not be
done, and a new turn starts with none.

```quint
pure def canShowSteps(r: Reply, turn: int, told: int): bool = live(r) and turn == r.turn and told >= 0

pure def showSteps(r: Reply, turn: int, told: int): Reply = { ...r, status: if (r.status == Planning) Working else r.status, steps: told }

pure val toldValues = Set(0, 1, 2, 5)

pure def lawANewTurnShowsNoSteps(r: Reply, turn: int): bool = canBegin(r, turn) implies begin(r, turn).steps == 0

pure def lawAListOfAnotherTurnIsRefused(r: Reply, turn: int, told: int): bool = turn != r.turn implies not(canShowSteps(r, turn, told))

pure def lawTheListShownIsTheLastTold(r: Reply, told: int): bool = canShowSteps(r, r.turn, told) implies showSteps(r, r.turn, told).steps == told

pure def listedSteps(r: Reply): int = if (live(r)) r.steps else 0

pure def lawAnEndedTurnShowsNoSteps(r: Reply): bool = not(live(r)) implies listedSteps(r) == 0

pure def sometimesSeveralStepsShow(r: Reply): bool = r.status == Working and r.steps >= 2
```

### The settled reply is the whole final answer, shown and spoken, never the acknowledgment

Talk delivers the whole answer. A notice whose only content is the
opening of a view is status, kept in the conversation. Talk handles
its delivery with the [view it describes](../voice/index.md).

```quint
pure def canDone(r: Reply, turn: int, units: int): bool = live(r) and turn == r.turn and units >= 0

pure def done(r: Reply, turn: int, units: int): Reply =
  { ...r, status: Settled, shown: units, final: units, spoken: units, provisional: false }

pure def alwaysAtMostOneBriefAcknowledgment(r: Reply): bool =
  r.acks >= 0 and r.acks <= 1 and r.ackUnits >= 0 and r.ackUnits <= ackLimit and (r.acks == 0 implies r.ackUnits == 0)

pure def alwaysASettledReplyIsWhole(r: Reply): bool =
  r.status == Settled implies (r.shown == r.final and r.spoken == r.final and not(r.provisional))

pure def stepAnAcknowledgmentNeverEndsTheTurn(before: Reply, via: str, after: Reply): bool =
  via == "acknowledge" implies after.status == Working

pure def sometimesAcknowledgedThenAnsweredInFull(r: Reply): bool = r.status == Settled and r.acks == 1 and r.final > ackLimit
```

### Spoken action feedback starts at once and gives way to the reply within 2.5 s

In Talk the first cue and each distinct narrated step are prepared as soon
as they arrive. The activity line follows the current announcement. When a
new step or a reply is ready, it supersedes unplayed progress. A cue is
audible only when the speaker reports playback. An audible cue can finish.
The initial acknowledgment can begin and finish after the next speech is
ready if Alpha recognized an app-opening request locally or the resident
reports a view-opening tool. The next speech waits at most 2.5 seconds for
either cue. Stopping, barge-in and leaving the turn cancel pending feedback.

```quint
type Cue = Preparing | Audible | Ended | Dropped

pure val cueBoundMs = 2500

pure def cueOnReply(cue: Cue, navigation: bool): Cue =
  if (cue == Preparing and not(navigation)) Dropped else cue

pure def replyWaitMs(cue: Cue, navigation: bool, leftMs: int): int = {
  val kept = cueOnReply(cue, navigation)
  if ((kept != Audible and kept != Preparing) or leftMs < 0) 0 else if (leftMs < cueBoundMs) leftMs else cueBoundMs
}

pure val leftMsValues = Set(-1, 0, 800, 2500, 6000)

pure def lawOnlyANavigationCueCanWaitBeforePlayback(navigation: bool): bool =
  (cueOnReply(Preparing, navigation) == Preparing) iff navigation

pure def lawAnAudibleCueFinishes(cue: Cue, navigation: bool): bool = cue == Audible implies cueOnReply(cue, navigation) == Audible

pure def lawAReadyReplyWaitsAtMostTheBound(cue: Cue, navigation: bool, leftMs: int): bool =
  replyWaitMs(cue, navigation, leftMs) >= 0 and replyWaitMs(cue, navigation, leftMs) <= cueBoundMs
```

### Talk gives a short acknowledgment time to play before a phone action

Once an action is ready, Talk waits only for the rest of the turn's first
acknowledgment. The phone can prepare the action and claim its destination
while the acknowledgment plays. Allow up to 750 ms from queuing it to
start playback. Once it starts, it can finish within the original 2.5 s
budget, measured from that same instant. A missing, muted, failed or
expired cue adds no wait and must never play behind the action. Stopping
or interrupting Talk retires the action with its turn. A cue never grants
permission to act.

```quint
pure val cueStartMs = 750

pure def actionWaitMs(cue: Cue, elapsedMs: int, muted: bool): int = {
  val bound = if (cue == Preparing) cueStartMs else cueBoundMs
  if (muted or (cue != Preparing and cue != Audible) or elapsedMs < 0 or elapsedMs >= bound) 0
  else bound - elapsedMs
}

pure val elapsedMsValues = Set(-1, 0, 300, 750, 900, 2500, 6000)

pure def lawAnActionWaitsOnlyForLiveFeedback(cue: Cue, elapsedMs: int, muted: bool): bool =
  (actionWaitMs(cue, elapsedMs, muted) > 0) iff
    (not(muted) and elapsedMs >= 0 and
      ((cue == Preparing and elapsedMs < cueStartMs) or (cue == Audible and elapsedMs < cueBoundMs)))

pure def lawAnActionNeverRestartsTheCueBudget(cue: Cue, elapsedMs: int, muted: bool): bool = {
  val wait = actionWaitMs(cue, elapsedMs, muted)
  wait >= 0 and (wait > 0 implies elapsedMs + wait <= cueBoundMs)
}
```

## Story: Understand why a reply did not finish

> As the owner, when a reply fails I want Alpha's own words for why, the
> one thing I can do about it, and how long to wait when the provider said,
> and what it had already said kept unless nothing was produced, so that I
> know whether to try again.

### A failure refused before any output replaces the streamed text; any other failure is added after it

A successful connection can still carry a failed turn. The standalone
Assistant and the overlay check both the envelope and its reply before
using any answer text. They show the reason without reading the failed
answer aloud or repeating the request. A verified receipt for a finished
action remains visible separately from the failure.

The kinds are a refused credential, spent credits, a limit reached, a
provider issue, a timeout, a missing capability, no provider, out of funds,
and any other failure; a stop reads as any other. Out of funds is Cloud
refusing the turn with its own code for an account with no plan allowance
and no credits left, which the agent has no funds to explain: it reads as
the one fixed line Alpha keeps for it, "Alpha Cloud couldn’t authorize
this reply.", the same line live, in a conversation read
again from history (the agent's history route, eliza's agent-host
conversation/history.vibe, keeps Cloud's code on the reply it stored),
for a Talk turn and for a Talk Cloud refuses to start or carry on, and it
is never spoken. Spent credits the agent reports
without that code keep their own words. Every kind but a timeout
and any other is refused before output. A reply the agent chose not to give
removes its bubble. Stop keeps what was shown, which is only settled text:
a reply stopped before any of its text settled keeps no bubble. The
conversation's check of a stopped reply owns the only notice. How such a
reply reads again from history is the rule below.

```quint
type Failure = CredentialInvalid | InsufficientCredits | LimitReached | ProviderIssue | TimedOut
  | MissingCapability | NoProvider | OutOfFunds | OtherFailure

pure def refusedBeforeOutput(kind: Failure): bool = kind != OtherFailure and kind != TimedOut

pure def canFailed(r: Reply, turn: int, kind: Failure): bool = live(r) and turn == r.turn

pure def failed(r: Reply, turn: int, kind: Failure): Reply =
  { ...r, status: Interrupted, shown: if (refusedBeforeOutput(kind)) 0 else r.shown, spoken: if (refusedBeforeOutput(kind)) 0 else r.spoken, provisional: false }

pure def canDecline(r: Reply, turn: int): bool = live(r) and turn == r.turn and r.shown == 0

pure def decline(r: Reply, turn: int): Reply = { ...r, status: Ignored }

pure def canStop(r: Reply, turn: int): bool = live(r) and turn == r.turn

pure def stop(r: Reply, turn: int): Reply = { ...r, status: Interrupted, stopped: true, provisional: false }

pure def stepStopKeepsWhatWasShown(before: Reply, via: str, after: Reply): bool = via == "stop" implies after.shown == before.shown

pure def alwaysLengthsAreNeverNegative(r: Reply): bool = r.shown >= 0 and r.spoken >= 0 and r.final >= 0 and r.turn >= 0

pure def stepAFrameOfAnotherTurnIsRefused(before: Reply, via: str, after: Reply): bool =
  via != "begin" implies after.turn == before.turn

pure def sometimesStoppedMidReply(r: Reply): bool = r.stopped and r.shown >= 1

pure def sometimesAReplyIsDeclined(r: Reply): bool = r.status == Ignored

pure def sometimesAFailureReplacesTheText(r: Reply): bool = r.status == Interrupted and not(r.stopped) and r.shown == 0 and r.acks == 1
```

### Read again from history, a reply the owner stopped here before any text settled keeps no bubble, any other stopped or dropped one only says it did not finish, and text that settled before a Stop stays

eliza stores a reply that ended early as aborted, with the text it had and
the cause of its end: `stop` when a Stop reached the turn first, and
`client_left` when the stream that carried it closed first. Alpha's own
Stop closes the reply's stream before it posts the Stop, so eliza names
that Stop `client_left` too, the same as a stream closed by the bridge's
time or idle limit, a lost connection, or a reload of Alpha. So Alpha
remembers, for as long as it runs, each turn the owner stopped and whether
any of its text had settled by then. Read again, an aborted reply whose
turn the owner stopped here before any text settled keeps no bubble: its
text was never shown, and the conversation's check owned the only notice.
One whose turn the owner stopped here after text settled keeps the text
eliza stored, which is that settled text, with the notice that it did not
finish (eliza may store a reply's settled text before it stores the
reply). Any other aborted reply with the cause `stop` or `client_left`
says only that it did not finish, never the text eliza stored, which was
never shown: a dropped stream, a Stop from another device, or the owner's
Stop before Alpha last started. The failure line is drawn in
place of an aborted reply's text. One the runtime ended or a restart cut
reads as before, its text with the notice.

```quint
type HistoryLine = NoBubble | NoticeOnly | TextAndNotice

pure def stoppedBeforeSettled(r: Reply): bool = r.stopped and r.shown == 0

pure def readAgainAborted(cause: str, stoppedHere: bool, settledHere: bool): HistoryLine =
  if (not(cause == "stop" or cause == "client_left")) TextAndNotice
  else if (not(stoppedHere)) NoticeOnly
  else if (settledHere) TextAndNotice
  else NoBubble

pure val causeValues = Set("stop", "client_left", "runtime", "restart", "")

pure def lawAStopOrDropNotSeenHereShowsOnlyTheNotice(cause: str, settledHere: bool): bool =
  (cause == "stop" or cause == "client_left") implies readAgainAborted(cause, false, settledHere) == NoticeOnly

pure def lawAnOwnerStopBeforeSettledTextKeepsNoBubble(cause: str): bool =
  (cause == "stop" or cause == "client_left") implies readAgainAborted(cause, true, false) == NoBubble

pure def lawTextThatSettledBeforeAStopStays(cause: str): bool = readAgainAborted(cause, true, true) == TextAndNotice

pure def lawOnlyAStopOrALeftStreamLosesItsText(cause: str, stoppedHere: bool, settledHere: bool): bool =
  readAgainAborted(cause, stoppedHere, settledHere) != TextAndNotice implies (cause == "stop" or cause == "client_left")

pure def lawSettledTextIsNeverRememberedAsUnsettled(r: Reply): bool = r.shown >= 1 implies not(stoppedBeforeSettled(r))
```

### Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined

eliza marks a failed step that its reply does not tell untold, with no
words for it (eliza's agent-host conversation planning): the step's
action result carries `untold`, and the reply's history row lists the
actions of those steps as `untold`. Alpha draws, for each such step in
order, its own notice that the step did not complete, in the conversation
under that reply, as a failed reply's notice is drawn, and never beside
the composer: live from the reply's action results, on the reply's body
and on its last frame alike, and read again from its history row, the
same way. A resend of a turn whose reply the agent already stored
answers with that reply's words alone and no action results, so when a
resent reply, or a reply with no words, answers no failure and no marked
step, Alpha takes its untold steps from the reply's history row, typed or
spoken, and shows the reply's words, if any, with those notices. A
streamed reply with words reads nothing more. When that read fails, Alpha
reads it once more; when that fails too, the reply shows without its
notices, and an empty one is declined, until the chat is read again. The notices
of a reply being written go when its text goes: when another message is
sent and when another chat is shown. A reply whose text is empty and that marks a step is answered:
its bubble is those notices, never an empty bubble, a failed reply or one
that did not finish. A reply whose text is empty and that marks nothing
is declined as before. The settled empty text replaces any provisional
text, which was never shown or spoken. Talk speaks the reply's text only,
so it says nothing of a notice, and an empty reply that marks a step
ends quietly.

```quint
type Ending = Answered | Declined

pure def replyEnding(units: int, untold: int): Ending = if (units == 0 and untold == 0) Declined else Answered

pure val untoldValues = Set(0, 1, 2)

pure def lawAnEmptyReplyThatMarksAStepIsAnswered(untold: int): bool = untold >= 1 implies replyEnding(0, untold) == Answered

pure def lawAnEmptyReplyThatMarksNothingIsDeclined(units: int): bool = replyEnding(units, 0) == Declined iff units == 0

pure def lawAReplyWithTextIsAnswered(units: int, untold: int): bool = units >= 1 implies replyEnding(units, untold) == Answered
```

### A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again

Out of funds always offers Manage plan, even if the agent suggested a
different fix. Otherwise sign in offers Sign in, funding offers Manage
plan, and retry offers Try
again, which puts the message back in the composer for the owner to send.
A reply that names no fix offers Manage plan only for spent credits or
out of funds. A limit reached answered live says "Try again in about …"
(seconds under 90, then minutes under 90, then hours); a reply read again
from history carries no wait and says to wait a moment. A failure shows
once: when the page showing holds the same reply read again with the same
failure, the live notice is left out unless it offers more than that reply
does: a live wait, or a fix that reply lacks, which is any fix but Manage
plan for spent credits or out of funds. The live notice, with
its Try again, goes when another message is sent, typed or spoken, and
when another chat is shown; the reply read again keeps its plain notice.
Nothing is sent again, bought or upgraded by itself.

In the separate Assistant and the sheet, Try again restores the failed
message, its original quote and its screenshots only to a free editor in
that conversation. It cannot replace a newer draft. Restoring the editor
does not send. Send with another screenshot is a new message, even if the
words match the failed turn. A missing conversation after posting never
redirects the message to another chat. If delivery is unknown, the owner
is told to check this chat. A Stop button belongs to one turn and a late
answer cannot replace its notice or end the next turn.

In the native overlay an answer can fail even when the screen was
available. Alpha names a provider, account or plan problem only when
the agent returned that reason. It never shows raw provider diagnostics.
When Alpha cannot confirm the resident agent supports screen context,
it explains that a named press or fill could not start. It can still
answer a local question about visible controls. If Android requires a
permission, Alpha shows the steps to grant it. A locked, private or
outdated screen gives no further detail.
If an action took effect before the reply was cut off, the owner sees
that it took effect. If a press or fill was dispatched and its outcome is
uncertain, Alpha asks the owner to check the app. An unconfirmed message
asks the owner to check the conversation. Neither offers immediate replay.
A screen read, proposal or approval alone never counts as dispatch.

```quint
type Fix = NoFix | SignInFix | FundingFix | RetryFix

pure def failedMessageRecallAllowed(refused: bool, sameTurn: bool, freeEditor: bool, knownOutcome: bool): bool =
  refused and sameTurn and freeEditor and knownOutcome

pure def lawUncertainOrStaleMessagesCannotDisplaceDrafts(refused: bool, sameTurn: bool, freeEditor: bool, knownOutcome: bool): bool =
  (not(knownOutcome) or not(sameTurn) or not(freeEditor) or not(refused)) implies
    not(failedMessageRecallAllowed(refused, sameTurn, freeEditor, knownOutcome))

pure def managesPlan(kind: Failure): bool = kind == InsufficientCredits or kind == OutOfFunds

pure def offeredFix(kind: Failure, fix: Fix): Fix =
  if (kind == OutOfFunds or (fix == NoFix and managesPlan(kind))) FundingFix else fix

pure def fixShown(fix: Fix, kind: Failure): bool = offeredFix(kind, fix) != NoFix

pure def lawOutOfFundsOnlyOffersFunding(fix: Fix): bool = offeredFix(OutOfFunds, fix) == FundingFix

pure def showsWait(kind: Failure, waitMs: int): bool = kind == LimitReached and waitMs >= 0

pure def waitSeconds(waitMs: int): int = if (waitMs <= 1000) 1 else (waitMs + 999) / 1000

pure val waitMsValues = Set(-1, 0, 999, 2400, 120000)

pure def lawOnlyARefusalManagesThePlan(kind: Failure): bool = managesPlan(kind) implies refusedBeforeOutput(kind)

pure def lawOnlyALimitShowsAWait(kind: Failure, waitMs: int): bool = showsWait(kind, waitMs) implies kind == LimitReached

pure def lawHistoryShowsNoWait(kind: Failure): bool = not(showsWait(kind, -1))

pure def lawAWaitIsAtLeastASecond(waitMs: int): bool = waitMs >= 0 implies waitSeconds(waitMs) >= 1

pure def liveAddsToHistory(kind: Failure, fix: Fix, waitMs: int): bool =
  showsWait(kind, waitMs) or offeredFix(kind, fix) != offeredFix(kind, NoFix)

pure def lawALiveWaitIsNeverLeftOut(fix: Fix, waitMs: int): bool =
  showsWait(LimitReached, waitMs) implies liveAddsToHistory(LimitReached, fix, waitMs)

pure def lawLiveOutOfFundsRepeatsItsReadAgainReply(waitMs: int): bool = not(liveAddsToHistory(OutOfFunds, FundingFix, waitMs))
```

### Out of funds is refused before any output, is never spoken, and offers only Manage plan

A reply read again from history is out of funds exactly when the agent
stored Cloud's code with its failure, whichever code it is, as a live reply is.
The stored failure kind on its own never names that outcome. An unknown
kind, including an out-of-funds label without the code, reads as a
generic failure.

```quint
pure def readAgain(stored: Failure, coded: bool): Failure = if (coded) OutOfFunds else stored

pure def historyFailure(stored: Failure, coded: bool): Failure =
  readAgain(if (stored == OutOfFunds) OtherFailure else stored, coded)

pure def lawOnlyCloudsCodeEstablishesOutOfFunds(stored: Failure, coded: bool): bool =
  (historyFailure(stored, coded) == OutOfFunds) == coded

pure def lawHistoryReadsCloudsCodeAsOutOfFunds(stored: Failure): bool = readAgain(stored, true) == OutOfFunds

pure def lawHistoryWithoutTheCodeKeepsItsKind(stored: Failure): bool = readAgain(stored, false) == stored

pure def lawOutOfFundsIsNeverSpokenAndManagesThePlan(r: Reply, turn: int): bool =
  canFailed(r, turn, OutOfFunds) implies (failed(r, turn, OutOfFunds).spoken == 0 and failed(r, turn, OutOfFunds).shown == 0 and fixShown(NoFix, OutOfFunds))
```

### A settled reply carries a plan card only to choose a plan, retry, sign in or check the provider; funding is offered only on a failure

```quint
type PlanAction = ChoosePlan | RetryCloud | SignIn | RecheckProvider | Funding

pure def onASettledReply(planned: PlanAction): bool = planned != Funding

pure def lawFundingIsNeverOnASettledReply(planned: PlanAction): bool = planned == Funding implies not(onASettledReply(planned))
```

## Story: Read a reply with its cards

> As the owner, I want a Maps, Calendar or email card in a reply and still
> read the answer to my follow-up question, and command output shown
> exactly as written, so that a card never eats the answer and a code block
> never turns into a button.

### A recognized tool block outside a fence becomes its card; inside a fence every line stays code

The shell reads the reply a line at a time and knows whether it is inside
a fence of three or more backticks or tildes. A recognized block is Maps
markup, a named choice, a workflow block, a Calendar approval of exactly its
approve and reject lines, or a calendar or email result. A Browser card
comes from a request to review a page, never from bracket text. Any other bracket
tag is never a card: outside a fence it reads as text. A form block, a
broken workflow block and a tool call the model wrote out as text in prose
(from `<tool_call>` or `<function=` to its closing tag, never inside inline
code) are hidden, never shown,
copied or spoken raw. A call still open is held back while the reply
streams, like any unclosed block, and a finished reply keeps it as text.
A named choice has its own opening and closing lines. A complete question
can offer several options, including the three actions on an Inbox thread.
Only a settled reply can offer buttons. Each answer goes through the
ordinary chat review rules. A choice never stands in for a confirmation
that needs the owner to review a new action. In native chat, a label
cannot turn a suggested answer into a request to read the screen, press
a control or fill a field. The phone checks this before taking the answer.

Nothing else is dropped, so the prose after a card is kept, and a reply
left with nothing to show leaves no bubble.

```quint
type CardOf = MapsCard | CalendarCard | EmailCard | WorkflowCard | ChoiceCard
type Line = Prose | FenceMark | Block({ card: CardOf }) | UnknownTag | FormBlock | BrokenBlock | ToolCallBlock
type Piece = Text | Code | Card({ card: CardOf }) | Hidden

pure def piece(line: Line, fenced: bool): Piece =
  if (line == FenceMark or fenced) Code
  else match line {
    | Block(b) => Card({ card: b.card })
    | FormBlock => Hidden
    | BrokenBlock => Hidden
    | ToolCallBlock => Hidden
    | _ => Text
  }

pure def isCard(p: Piece): bool = match p { | Card(c) => true | _ => false }

pure val lineValues = Set(Prose, FenceMark, UnknownTag, FormBlock, BrokenBlock, ToolCallBlock, Block({ card: MapsCard }), Block({ card: CalendarCard }))

pure def lawAFencedLineIsNeverACard(line: Line): bool = not(isCard(piece(line, true)))

pure def lawAnUnknownTagIsNeverACard(fenced: bool): bool = not(isCard(piece(UnknownTag, fenced)))

pure def lawABlockOutsideAFenceIsItsCard(card: CardOf): bool = piece(Block({ card: card }), false) == Card({ card: card })

pure def lawProseIsAlwaysShown(fenced: bool): bool = piece(Prose, fenced) != Hidden

pure def lawAWrittenToolCallIsNeverShown(line: Line): bool = line == ToolCallBlock implies piece(line, false) == Hidden
```

### At most five reply notices of at most 500 units reach the conversation, and only the latest system notice stays, until a real reply follows it

The agent stores a system notice (no model provider, a runtime error) as
its own text; the conversation recognizes that exact text and shows it as
one line in Alpha's words instead: "No AI provider · Open
Settings" for no provider; "Agent error · Send again" for a runtime error
that answered the owner's message, else "Agent degraded"; and both, "No AI
provider · Open Settings" over "Agent degraded", for the two together.

```quint
pure val noticeLimit = 5
pure val noticeLength = 500

pure def keptNotices(count: int): int = if (count < 0) 0 else if (count > noticeLimit) noticeLimit else count

pure def noticeFits(units: int): bool = units >= 1 and units <= noticeLength

pure def systemNoticeShown(latest: bool, replyAfter: bool): bool = latest and not(replyAfter)

pure val countValues = Set(-1, 0, 5, 6)

pure def lawNoMoreThanFiveNotices(count: int): bool = keptNotices(count) >= 0 and keptNotices(count) <= noticeLimit

pure def lawAReplyAfterASystemNoticeHidesIt(latest: bool): bool = not(systemNoticeShown(latest, true))
```

## Story: Read a reply as it was written

> As the owner, I want Alpha's bold words, lists, quotes, code and links
> drawn the way they read, never as raw asterisks and angle brackets, and
> only its plain words when I copy, quote, email or hear it.

### Prose is drawn with its Markdown: bold, italics, code, headings, lists and quotes; a link is a link only to an https address, and HTML reads as text

The marks are the model's, read from its words; a mark left open reads as
written, and a reply still being written holds back an unclosed mark on its
last line. A heading is drawn as a bold line. A link opens through the
phone's own link path, and a link to any other kind of address shows only
its words.

```quint
type Mark = Strong | Emphasis | InlineCode | HeadingLine | ListItem | QuoteLine | CodeBlock | Link({ https: bool }) | Html
type Drawn = Styled | Linked | AsText

pure def drawn(mark: Mark): Drawn = match mark {
  | Link(l) => if (l.https) Linked else AsText
  | Html => AsText
  | _ => Styled
}

pure val markValues = Set(Strong, Emphasis, InlineCode, HeadingLine, ListItem, QuoteLine, CodeBlock, Link({ https: true }), Link({ https: false }), Html)

pure def lawOnlyAnHttpsLinkIsALink(mark: Mark): bool = drawn(mark) == Linked iff mark == Link({ https: true })

pure def lawHtmlIsNeverDrawn(mark: Mark): bool = mark == Html implies drawn(mark) == AsText
```

### Copy, quote, read aloud, use in email and Talk take the reply's plain words, without its marks

Copied, quoted and emailed words keep a list item's number or bullet and a
link's address after its words; read aloud and Talk say a list item's
number and only a link's words.

```quint
type Use = Shown | Copied | Quoted | ReadAloud | Emailed | Spoken

pure def keepsMarks(use: Use): bool = use == Shown

pure val useValues = Set(Shown, Copied, Quoted, ReadAloud, Emailed, Spoken)

pure def lawOnlyTheShownReplyKeepsItsMarks(use: Use): bool = keepsMarks(use) iff use == Shown
```

### The agent's turn tag is never drawn, copied, quoted, emailed or spoken, and a reply still being written holds back what may become one

eliza asks the model to begin a reply that runs no tool with a turn tag,
`[answer]` or `[promise]`, and does not always take it out. Alpha takes
the exact lowercase tag, `[answer]`, `[promise]`, `<answer>` or
`<promise>`, out of the model's prose wherever it stands: at the start of
a line, inside one or at its end, with the spaces after it. Anything else
that looks like one is kept as written: another case (`Promise<Answer>`),
a closing tag, any text inside a code fence or inline code, and a link's
words (`[answer](https://example.com)`). A reply still being written
holds back an opening bracket at its end, or one followed by the start of
a tag (`[ans`, `<pro`), and a whole `[answer]` or `[promise]` at its end,
which may still become a link's words, until the next words decide; a
finished reply keeps such an ending as written. The owner's own words are
never read for it and keep every tag as written.

```quint
type Author = OwnerWrote | ModelWrote
type TagRun = OtherWords | TurnTag | TurnTagSoFar | TagAsCodeOrLink

pure def keptRun(words: TagRun, author: Author, writing: bool): bool =
  author == OwnerWrote or match words {
    | OtherWords => true
    | TurnTag => false
    | TurnTagSoFar => not(writing)
    | TagAsCodeOrLink => true
  }

pure val authorValues = Set(OwnerWrote, ModelWrote)
pure val wordsValues = Set(OtherWords, TurnTag, TurnTagSoFar, TagAsCodeOrLink)

pure def lawTheModelsTurnTagIsNeverKept(writing: bool): bool = not(keptRun(TurnTag, ModelWrote, writing))

pure def lawTheOwnersWordsAreKeptAsWritten(words: TagRun, writing: bool): bool = keptRun(words, OwnerWrote, writing)

pure def lawATagStillBeingWrittenWaits(author: Author): bool = keptRun(TurnTagSoFar, author, true) iff author == OwnerWrote

pure def lawCodeAndLinkWordsAreKept(author: Author, writing: bool): bool = keptRun(TagAsCodeOrLink, author, writing)

pure def lawAFinishedReplyKeepsAnUnfinishedTag(author: Author): bool = keptRun(TurnTagSoFar, author, false)
```

## Story: Know what my agent changed

> As the owner, I want to see what an action in a reply actually did, once,
> and never a failure in place of something that succeeded.

### An action's result in a turn is its latest receipt from that turn, and a success is never replaced by a later failure

A result is shown only once its journal entry and receipt settled, each
opens its own view, and one that could not reach the agent keeps its
result and says it is not synced yet.

A direct press or fill leaves the phone's result under that reply. Only a
confirmed action says it was pressed, filled or cleared. When that was
the only offer, its result replaces the proposal and Talk speaks the
result. A fill receipt names the field without repeating its value.

```quint
type Result = Pending | Succeeded | Failed

pure def merged(seen: Result, later: Result): Result = if (seen == Succeeded) Succeeded else later

pure val seenValues = Set(Pending, Succeeded, Failed)

pure def lawASuccessIsNeverReplaced(later: Result): bool = merged(Succeeded, later) == Succeeded

pure def lawALaterReceiptWinsOtherwise(seen: Result, later: Result): bool = seen != Succeeded implies merged(seen, later) == later
```

### A receipt's title says what its result proves: Completed only for a success, Not confirmed while it is unknown, Not completed for a failure

A result the agent cannot prove is unknown, never a failure: "I couldn't
confirm the result."

```quint
type ReceiptTitle = Completed | NotConfirmed | NotCompleted | NoTitle

pure def titleOf(result: Result): ReceiptTitle = if (result == Succeeded) Completed else if (result == Pending) NotConfirmed else NotCompleted

pure def lawOnlyASuccessIsCompleted(result: Result): bool = (titleOf(result) == Completed) iff (result == Succeeded)
```

### A reply cut off after an action took effect says it was done, or that it needs approval when all it did was ask for approval

It reads "Done · reply cut off", or "Needs your approval · reply cut off".

```quint
type CutOff = NotCutOff | DoneCutOff | NeedsApprovalCutOff

pure def cutOffOf(interrupted: bool, applied: int, approvals: int, effectBeforeFailure: bool): CutOff =
  if (not(interrupted)) NotCutOff
  else if (applied > 0 and applied == approvals) NeedsApprovalCutOff
  else if (applied > 0 or effectBeforeFailure) DoneCutOff
  else NotCutOff

pure val appliedValues = Set(0, 1, 2)
pure val approvalsValues = Set(0, 1)

pure def lawAnApprovalAskedIsNeverDone(approvals: int): bool = approvals >= 1 implies cutOffOf(true, approvals, approvals, false) == NeedsApprovalCutOff

pure def lawAFinishedReplyIsNeverCutOff(applied: int, approvals: int, before: bool): bool = cutOffOf(false, applied, approvals, before) == NotCutOff
```

### A receipt that could not reach the agent keeps its result and says it is not synced yet, until it is uploaded

The phone keeps it and a later sweep uploads it; the upload never runs the
action again. A capture the owner cancelled has nothing to sync.

```quint
pure def unsynced(uploaded: bool, captureCancelled: bool): bool = not(uploaded) and not(captureCancelled)

pure def lawAnUploadedReceiptIsSynced(cancelled: bool): bool = not(unsynced(true, cancelled))
```
