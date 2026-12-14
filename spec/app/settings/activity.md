# Activity

Agent activity, under About ([Settings](./index.md)): Restart Alpha or Try
again when the agent needs the owner, and the actions the agent took or
proposed on the phone, where the owner declines a proposal or says whether
an action whose outcome the agent could not see really happened.

None of it is kept here. The account area owns the agent's connection as
the owner sees it (starting, ready, needing a restart or another try,
offline, not packaged with this build), its recovery with a bounded number
of starts, and Cancel while it is busy; the shell passes its state with each
event. The approvals area owns each phone action's custody and settles the
owner's word on it; this page reads its journal through the agent and
reads it again after each word. The conversations are Ask Alpha's and
sit above the phone actions, as Alpha's earlier build had them: New starts
one, History lists the saved ones, and each listed one is restored into
Ask Alpha. Export diagnostics is the [Developer](./developer.md) export.

## Story: Help the agent recover

> As the owner, I want to see when my agent needs me to restart it or try
> again, and to ask for that from here.

### Restart Alpha is offered only when the account area says the agent needs a restart, and Try again only when it needs another try

The account area carries it out and decides whether one more start is
allowed. Restart opens a review of the failed agent's [kept records](../account/records.md); the owner confirms the displayed count before archiving and the phone starts the agent only after confirming the exact archive.

Only the owner asks for a recovery, declines a proposal or marks an action;
the phone reports the agent's connection, answers each recovery and read,
and leaves the history; both read the journal again.

```quint
import read as R from "../../kit/read"
import timed as T from "./timed"

type Connection = Ready | Starting | NeedsRestart | NeedsRetry | Offline | Unpackaged
type Recovery = Restart | Retry
type Row = { proposal: str, title: str, detail: str, outcome: str, declinable: bool, unsettled: bool }
type WordResult = NoWord | WordTaken | WordUnconfirmed

type Activity = { connection: Connection, recovering: bool, journal: T::Timed, rows: List[Row], wordResult: WordResult }

type Effect =
  Recover({ how: Recovery })
  | ReadJournal({ reading: int })
  | Reject({ proposal: str, reading: int })
  | Reconcile({ proposal: str, happened: bool, reading: int })
type Sent = { state: Activity, out: List[Effect] }

type Sender = Owner | Phone

pure def owns(by: Sender): bool = by == Owner

pure def answers(by: Sender): bool = by == Phone

pure val initial: Activity = { connection: Offline, recovering: false, journal: T::unasked, rows: List(), wordResult: NoWord }

pure def needs(how: Recovery, connection: Connection): bool =
  if (how == Restart) connection == NeedsRestart else connection == NeedsRetry

pure def canRecover(s: Activity, how: Recovery, connection: Connection, by: Sender): bool = owns(by) and s.connection == connection and needs(how, connection) and not(s.recovering)

pure def recover(s: Activity, how: Recovery, connection: Connection, by: Sender): Sent = { state: { ...s, recovering: true }, out: List(Recover({ how: how })) }
```

### A recovery is asked once at a time and leaves the journal alone

The request is marked in flight until the host responds. Its response returns the last reported connection, or says the connection could not be read.

```quint
pure def canRecoveryReported(s: Activity, connection: Connection, by: Sender): bool = answers(by) and s.recovering

pure def recoveryReported(s: Activity, connection: Connection, by: Sender): Activity =
  { ...s, connection: if (s.connection == Starting or s.connection == NeedsRetry) connection else s.connection, recovering: false }


pure def isRecover(e: Effect): bool = match e { | Recover(r) => true | _ => false }

pure def stepARecoveryIsHandedOver(before: Activity, after: Activity, out: List[Effect]): bool =
  out.some(e => isRecover(e)) implies (after.recovering and after.journal == before.journal and after.rows == before.rows and out.length() == 1)
```

### Agent activity says whether the agent runs, is starting, needs the owner or is stopped

About opens Agent activity. The latest connection report decides whether
Agent activity shows phone actions or the recovery the agent needs. The
page shows actions while the agent is ready and offers a restart or another
try when the phone asks for one.

```quint
pure def canConnectionReported(s: Activity, connection: Connection, by: Sender): bool = answers(by) and s.connection != connection

pure def connectionReported(s: Activity, connection: Connection, by: Sender): Activity = { ...s, connection: connection }

type AgentWord = AgentRunning | AgentStarting | AgentNeedsYou | AgentStopped

pure def agentWord(connection: Connection): AgentWord =
  if (connection == NeedsRestart or connection == NeedsRetry) AgentNeedsYou
  else if (connection == Ready) AgentRunning
  else if (connection == Starting) AgentStarting
  else AgentStopped

pure def lawRunningOnlyWhileReady(connection: Connection): bool = (agentWord(connection) == AgentRunning) iff (connection == Ready)

pure def lawTheOwnerIsNeededExactlyWhenARecoveryIsOffered(connection: Connection): bool =
  (agentWord(connection) == AgentNeedsYou) iff (needs(Restart, connection) or needs(Retry, connection))
```

## Story: Answer for what the agent did on the phone

> As the owner, I want to see what the agent did or proposed on my phone,
> decline what I do not want, and settle what it could not confirm, with
> my answer recorded where the action is kept.

Activity holds the last read of the phone-action journal and the rows it
returned. Each row is an action as the approvals area recorded it, with whether it
can still be declined and whether its outcome is unsettled. Until the agent
is ready, the page says the actions load when it is; without an agent
packaged with this build, it says so.

### The journal is read only while the agent is ready, one read at a time, with ten seconds to answer

```quint
pure val readLimit = 10000
pure val atValues = Set(0, 4000, 20000)

pure def askJournal(at: int, s: Activity): Sent =
  val asking = T::ask(s.journal, at, readLimit)
  { state: { ...s, journal: asking, wordResult: NoWord }, out: List(ReadJournal({ reading: asking.read.ticket })) }

pure def canRefreshActions(s: Activity, at: int, connection: Connection, by: Sender): bool =
  s.connection == connection and connection == Ready and not(T::busy(s.journal))

pure def refreshActions(s: Activity, at: int, connection: Connection, by: Sender): Sent = askJournal(at, s)
```

### What is shown is what the journal held when last read; a read that fails or is not answered in time leaves it as it was and says so

```quint
pure val readingValues = Set(1, 2, 3)
pure val rowsValues = Set(
  List(),
  List({ proposal: "one", title: "Phone action", detail: "", outcome: "Waiting", declinable: true, unsettled: false }),
  List({ proposal: "one", title: "Phone action", detail: "", outcome: "Needs confirmation", declinable: false, unsettled: true }, { proposal: "two", title: "Phone action", detail: "", outcome: "Finished", declinable: false, unsettled: false }),
)

pure def canActionsRead(s: Activity, reading: int, ok: bool, rows: List[Row], result: WordResult, by: Sender): bool = answers(by) and T::canAnswer(s.journal, reading)

pure def actionsRead(s: Activity, reading: int, ok: bool, rows: List[Row], result: WordResult, by: Sender): Activity =
  if (ok) { ...s, journal: T::answer(s.journal, true), rows: rows, wordResult: result } else { ...s, journal: T::answer(s.journal, false), wordResult: result }

pure val nowValues = Set(0, 4000, 20000, 40000)

pure def canGiveUpOnActions(s: Activity, now: int, by: Sender): bool = answers(by) and T::canGiveUp(s.journal, now)

pure def giveUpOnActions(s: Activity, now: int, by: Sender): Activity = { ...s, journal: T::answer(s.journal, false) }

pure def stepTheActionsAreTheJournals(before: Activity, via: str, after: Activity): bool =
  after.rows != before.rows implies (via == "leaveHistory" or (via == "actionsRead" and after.journal.read.status == R::Loaded))
```

### Every read of the journal ends

```quint
pure def leadsToAReadEnds(s: Activity, later: Activity): bool = T::busy(s.journal) implies not(T::busy(later.journal))

pure val fair_giveUpOnActions = "weak"
```

### A proposal can be declined, and an unsettled action marked as happened or not, while the agent is ready, from a journal read and not being read again

The journal shows only actions for this phone's current enrollment. Each
row refers privately to the exact proposal read on that visit. Before
sending the owner's word, the phone checks that the same visit and read
are still active, the owner and enrollment still match, and the proposal
has one match by number with the same digest, state, expiry and execution
attempt. A replacement needs a fresh decision. Settling an uncertain
outcome also needs this phone's matching receipt.

The word goes to the approvals area under the proposal's own number. The
journal is read again and shows what the approvals area recorded.

```quint
pure val proposalValues = Set("one", "two")

pure def listed(s: Activity, proposal: str, declining: bool): bool =
  s.rows.some(r => r.proposal == proposal and (if (declining) r.declinable else r.unsettled))

pure def ready(s: Activity, connection: Connection): bool =
  s.connection == connection and connection == Ready and s.journal.read.status == R::Loaded

pure def canDecline(s: Activity, proposal: str, at: int, connection: Connection, by: Sender): bool =
  owns(by) and ready(s, connection) and listed(s, proposal, true)

pure def decline(s: Activity, proposal: str, at: int, connection: Connection, by: Sender): Sent =
  val again = askJournal(at, s)
  { state: again.state, out: List(Reject({ proposal: proposal, reading: again.state.journal.read.ticket })) }

pure def canReconcileAction(s: Activity, proposal: str, happened: bool, at: int, connection: Connection, by: Sender): bool =
  owns(by) and ready(s, connection) and listed(s, proposal, false)

pure def reconcileAction(s: Activity, proposal: str, happened: bool, at: int, connection: Connection, by: Sender): Sent =
  val again = askJournal(at, s)
  { state: again.state, out: List(Reconcile({ proposal: proposal, happened: happened, reading: again.state.journal.read.ticket })) }
```

### The owner's word goes only for an action shown that takes it, once, and is followed by reading the journal again

```quint
pure def isWord(e: Effect): bool = match e { | Reject(r) => true | Reconcile(r) => true | _ => false }

pure def stepAWordFitsTheActionShown(before: Activity, after: Activity, out: List[Effect]): bool =
  out.some(e => isWord(e)) implies
    (before.journal.read.status == R::Loaded and out.length() == 1 and T::busy(after.journal)
      and out.every(e => match e {
        | Reject(r) => listed(before, r.proposal, true) and r.reading == after.journal.read.ticket
        | Reconcile(r) => listed(before, r.proposal, false) and r.reading == after.journal.read.ticket
        | _ => false
      }))
```

### Leaving the history forgets the proposals and retires a read

Switching apps, opening full-screen Ask Alpha or covering the page with
a blocking panel ends the visit. The journal goes idle after a successful,
failed or unfinished read, keeping its ticket and forgetting its rows.
On returning while the agent is ready, the phone reads the journal
immediately under a new ticket. It reports an action decision the
agent did not confirm. A new read can never update a closed panel with
rows from an earlier visit.

```quint
pure def canLeaveHistory(s: Activity, by: Sender): bool = answers(by) and (s.journal.read.status != R::Idle or s.rows.length() > 0)

pure def leaveHistory(s: Activity, by: Sender): Activity =
  { ...s, journal: { read: R::drop(s.journal.read), due: 0 }, rows: List(), wordResult: NoWord }

pure def stepLeavingResetsTheJournal(before: Activity, via: str, after: Activity): bool =
  via == "leaveHistory" implies
    (after.journal.read.status == R::Idle and after.journal.read.ticket == before.journal.read.ticket
      and after.rows.length() == 0 and after.wordResult == NoWord)
```

### Nothing has been listed until the journal was read

```quint
pure def alwaysRowsComeFromARead(s: Activity): bool =
  s.journal.read.ticket >= 0 and (T::busy(s.journal) implies s.journal.read.ticket > 0)
    and (s.journal.read.ticket == 0 implies s.rows.length() == 0)
```

### A proposal can be waiting for the owner's word

```quint
pure def sometimesAProposalToDecline(s: Activity): bool = s.journal.read.status == R::Loaded and s.rows.some(r => r.declinable)
```

### An action can be waiting to be settled

```quint
pure def sometimesAnActionToSettle(s: Activity): bool = s.journal.read.status == R::Loaded and s.rows.some(r => r.unsettled)
```

### The journal can be read with nothing in it

```quint
pure def sometimesNothingListed(s: Activity): bool = s.journal.read.status == R::Loaded and s.rows.length() == 0
```

### A read of the journal can fail with older rows still shown

```quint
pure def sometimesAReadFailed(s: Activity): bool = s.journal.read.status == R::Failed and s.rows.length() > 0
```
