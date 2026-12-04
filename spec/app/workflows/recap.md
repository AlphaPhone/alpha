# Phone Messages for a recap

A communications recap the owner scheduled through Ask Alpha reads that
day's Phone Messages, the texts sent and received on this phone, only
after the owner approves it here. The approval is eliza's own review on
Android (`ElizaAgent.reviewScheduledMessages`, from
`spec/agent/schedule/triggers.md` in eliza): it shows the saved recap, its
schedule, its conversation and what is read, and only the owner's tap there
grants or stops the read. Alpha's Automations panel offers to open that
review on the recap in focus and says what it answered. The texts never
reach Alpha's page: the phone reads them for the agent, which checks the
grant again at each scheduled run. Where Alpha's apps run apart, the
Messages app, which holds the phone's SMS role, reads them for Alpha.

What the review answered is remembered only while Alpha runs. Whether a
grant is held is the agent's, which never tells the page.

## Story: Let a recap read my Phone Messages

> As the owner, I want my scheduled communications recap to read that
> day's texts only after I approve it on this phone, for a time I know,
> to be able to stop it, and to be told what happened.

### The panel holds the owner, the recap in focus, the one review asked of the phone and what it answered

A row is a recap Alpha can offer the review for when Alpha runs on a phone
with eliza's agent, the row is a communications recap program, it runs on a
repeating schedule, it is on, and it names the conversation its recap goes
to. An approval lasts 30 days from the tap that asked for it.

```quint
import attempt as A from "../../kit/attempt"

type Decision = Allow | Stop
type Outcome = NoOutcome | Allowed | Stopped | Changed | Unavailable | Dismissed | Unclear
type Asked = { row: int, revision: int, decision: Decision, until: int }
type Effect = PresentReview({ id: int, owner: int, row: int, revision: int, decision: Decision, grantExpiresAt: int })
type Recap = { owner: int, row: int, revision: int, offered: bool, review: A::Attempt, asked: Asked, outcome: Outcome }
type Moved = { state: Recap, out: List[Effect] }

pure val grantDays = 30
pure val dayMillis = 86400000
pure val nothingAsked: Asked = { row: 0, revision: 0, decision: Allow, until: 0 }

pure val initial: Recap = { owner: 0, row: 0, revision: 0, offered: false, review: A::plan(0), asked: nothingAsked, outcome: NoOutcome }

pure def recapOffered(phone: bool, recapProgram: bool, repeating: bool, on: bool, conversation: bool): bool =
  phone and recapProgram and repeating and on and conversation

pure val ownerValues = Set(0, 1, 2)
pure val rowValues = Set(0, 1, 2)
pure val revisionValues = Set(0, 1, 2)
pure val idValues = 1.to(20)
pure val nowValues = Set(-1, 0, 1000)
```

### The recap in focus is the Automations row as last read for the owner signed in

The row is told again whenever the list is read; a row that is no longer a
recap offers nothing.

```quint
pure def canShowRow(r: Recap, row: int, revision: int, offered: bool): bool =
  r.owner >= 1 and row >= 0 and revision >= 0 and (row != r.row or revision != r.revision or offered != r.offered)

pure def showRow(r: Recap, row: int, revision: int, offered: bool): Recap =
  { ...r, row: row, revision: revision, offered: offered and row >= 1 }
```

### Allowing or stopping asks the phone once for its review of the recap shown, while no other review is open

Allowing asks for 30 days from the tap, and says until when; stopping asks
no expiry. Once the phone confirms allowing or stopping the recap shown,
that same choice is not offered for it again until the other one is asked,
so an allowed recap offers Stop and a stopped one offers Allow.

```quint
pure def inFlight(r: Recap): bool = A::inFlight(r.review)

pure def grantFor(decision: Decision, now: int): int =
  if (decision == Allow) now + grantDays * dayMillis else 0

pure def confirmed(r: Recap, decision: Decision): bool =
  r.asked.row == r.row and r.asked.revision == r.revision and r.asked.decision == decision
    and (r.outcome == Allowed or r.outcome == Stopped)

pure def canAsk(r: Recap, decision: Decision, now: int): bool =
  r.owner >= 1 and r.offered and r.row >= 1 and not(inFlight(r)) and now >= 0 and not(confirmed(r, decision))

pure def ask(r: Recap, decision: Decision, now: int): Moved =
  val sent = A::dispatch(A::record(A::plan(r.review.id + 1)))
  { state: { ...r, review: sent, asked: { row: r.row, revision: r.revision, decision: decision, until: grantFor(decision, now) }, outcome: NoOutcome },
    out: List(PresentReview({ id: sent.id, owner: r.owner, row: r.row, revision: r.revision, decision: decision,
      grantExpiresAt: grantFor(decision, now) })) }
```

### The phone's answer to the open review says what happened: allowed, stopped, changed since it was read, unavailable, dismissed, or unclear

Only the answer naming the open review is taken, and allowed or stopped
only for what was asked. An answer that cannot be trusted leaves it unclear.

```quint
pure def answers(r: Recap, answer: Outcome): bool =
  answer != NoOutcome and (answer == Allowed implies r.asked.decision == Allow) and (answer == Stopped implies r.asked.decision == Stop)

pure def canAnswered(r: Recap, id: int, answer: Outcome): bool = A::canConclude(r.review, id) and answers(r, answer)

pure def answered(r: Recap, id: int, answer: Outcome): Recap =
  { ...r, review: A::conclude(r.review, answer == Allowed or answer == Stopped, answer != Unclear), outcome: answer }
```

### When another owner signs in, the recap is forgotten and a review still open is unclear

The phone's own review checks the owner again, so nothing it answers later
is taken.

```quint
pure def canOwnerChanged(r: Recap, owner: int): bool = owner != r.owner and owner >= 0

pure def ownerChanged(r: Recap, owner: int): Recap =
  { ...r, owner: owner, row: 0, revision: 0, offered: false, review: A::cutOff(r.review),
    outcome: if (inFlight(r)) Unclear else r.outcome }
```

### What is shown names only what the phone answered

Allowed or stopped shows only when the phone confirmed what was asked;
changed, unavailable or dismissed only when it refused; unclear only when
its answer cannot be known. The review is offered only for a recap row,
and only while an owner is signed in.

```quint
pure def alwaysTheOutcomeIsThePhonesAnswer(r: Recap): bool = and {
  r.review.id >= 0,
  (r.outcome == Allowed or r.outcome == Stopped) iff r.review.outcome == A::Confirmed,
  (r.outcome == Changed or r.outcome == Unavailable or r.outcome == Dismissed) iff r.review.outcome == A::Refused,
  (r.outcome == Unclear) iff r.review.outcome == A::Unknown,
  r.outcome == Allowed implies r.asked.decision == Allow,
  r.outcome == Stopped implies r.asked.decision == Stop,
  r.review.outcome != A::Recorded,
}

pure def alwaysOnlyARecapIsOffered(r: Recap): bool = r.offered implies (r.owner >= 1 and r.row >= 1)
```

### Each review comes from one tap, names the recap shown, and an approval lasts 30 days

Each tap on a recap row that is offered, while no review is open, sends
exactly one review to the phone, with the next review number. It names the
owner, the row and the revision shown, and the choice asked. Allowing
carries an expiry 30 days from the tap, the same date the panel says.
Stopping carries none. A choice the phone has already confirmed for the
recap shown is not offered again.

```quint
pure def stepOneReviewPerTap(before: Recap, via: str, after: Recap, out: List[Effect]): bool = and {
  out.length() <= 1,
  out.every(e => match e {
    | PresentReview(p) => and {
        via == "ask", before.offered, not(inFlight(before)),
        p.id == before.review.id + 1, p.id == after.review.id, after.review.outcome == A::Sent,
        p.owner == before.owner, p.row == before.row, p.revision == before.revision,
        p.decision == after.asked.decision, p.row == after.asked.row, p.revision == after.asked.revision,
        if (p.decision == Allow) p.grantExpiresAt > 0 else p.grantExpiresAt == 0, p.grantExpiresAt == after.asked.until,
      }
  }),
  after.review.id != before.review.id implies out.length() == 1,
}

pure def lawAnApprovalLastsThirtyDays(now: int): bool =
  now >= 0 implies (grantFor(Allow, now) == now + 2592000000 and grantFor(Stop, now) == 0)

pure def alwaysAConfirmedChoiceIsNotOfferedAgain(r: Recap): bool =
  Set(Allow, Stop).forall(decision => confirmed(r, decision) implies not(canAsk(r, decision, 0)))
```

### An open review ends

```quint
pure def leadsToAReviewEnds(r: Recap, later: Recap): bool = inFlight(r) implies not(inFlight(later))

pure val fair_answered = "weak"
```

### A recap can be allowed and stopped, the phone can answer that it changed or is unavailable, and a review can be dismissed or left unclear

```quint
pure def sometimesARecapIsAllowed(r: Recap): bool = r.outcome == Allowed and r.asked.row == r.row and r.offered

pure def sometimesARecapIsStopped(r: Recap): bool = r.outcome == Stopped

pure def sometimesTheRecapChanged(r: Recap): bool = r.outcome == Changed

pure def sometimesThePhoneCannotReview(r: Recap): bool = r.outcome == Unavailable

pure def sometimesAReviewIsDismissed(r: Recap): bool = r.outcome == Dismissed

pure def sometimesAReviewIsLeftUnclear(r: Recap): bool = r.outcome == Unclear and r.owner == 2

pure val eval_witness_sometimesARecapIsAllowed = (
  ("ownerChanged", 1),
  ("showRow", 1, 2, true),
  ("ask", Allow, 1000),
  ("answered", 1, Allowed),
)

pure val eval_witness_sometimesAReviewIsLeftUnclear = (
  ("ownerChanged", 1),
  ("showRow", 1, 2, true),
  ("ask", Stop, 0),
  ("ownerChanged", 2),
)
```
