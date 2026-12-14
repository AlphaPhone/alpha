# Session

The Alpha Cloud account signed in on this phone, held here and nowhere
else. [Sign-in](./signIn.md) hands over an account it verified; the
session stores it only once the [agent](./index.md) is held stopped,
signs out the same way, and ends the sign-in when Cloud refuses it.
Every other machine of the account takes the current sign-in from here
as an event parameter, `currentSignIn` below, and is reset when it changes.
The phone's secure store keeps the sign-in itself; the session only
keeps the account, its public native credential identifiers, the number of
the sign-in, when it ends and whether it created the account.

## Story: Hold the account signed in

> As the owner, I want one answer to who is signed in, changed only when
> the phone has stored, removed or read back my sign-in.

### The session holds the account signed in, the number of its sign-in, how it was made, when it ends and whether it is new, the read of the phone's store, the change in flight, the sign-out review and what to tell the owner

With the account it keeps the public identifiers of the native credential
that signed it in (`authority`, "" for none).

```quint
import read as R from "../../kit/read"
import review as V from "../../kit/review"
import outside as O from "./outside"

type Method = Email | Phone | Google
type Work = Resting | Holding | Storing | Leaving | Removing
type Ending = ByOwner | ByCloud
type Notice = Quiet | SignedOut | Ended
type Trouble = Fine | NotStored | NotSignedOut | NotRead | Unconfirmed
type Effect =
  HoldAgent | ReleaseAgent | StoreSignIn({ ticket: int, signIn: int }) | RemoveSignIn({ ticket: int }) | DropSignIn
  | ReadSignIn({ check: int }) | NewSignIn({ signIn: int })
type Session = {
  account: int, signIn: int, authority: str, how: Method, restored: bool, endsAt: int, created: bool,
  known: bool, store: R::Read,
  work: Work, deferred: bool, since: int, pending: int, pendingHow: Method, pendingCreated: bool, ending: Ending, ticket: int,
  leave: V::Review, notice: Notice, devices: bool, trouble: Trouble,
}
type Moved = { state: Session, out: List[Effect] }

pure val initial: Session = {
  account: 0, signIn: 0, authority: "", how: Email, restored: false, endsAt: 0, created: false,
  known: true, store: R::unread,
  work: Resting, deferred: false, since: 0, pending: 0, pendingHow: Email, pendingCreated: false, ending: ByOwner, ticket: 0,
  leave: V::unreviewed, notice: Quiet, devices: false, trouble: Fine,
}

pure val accountValues = Set(0, 1, 2)
pure val authorityValues = Set("", "first-native-sign-in", "replacement-native-sign-in")
pure val ticketValues = Set(1, 2, 3, 4)
pure val nowValues = Set(0, 500000, 5000000)
pure val endsAtValues = Set(1000000)
pure val weight_agentHeld = 10
pure val weight_signInStored = 10
pure val weight_signInRead = 10
```

### The current sign-in is its number while an account is known to be signed in, and none otherwise

```quint
pure def currentSignIn(s: Session): int = if (s.account > 0 and s.known) s.signIn else 0

pure def alwaysASignInIsNumbered(s: Session): bool =
  s.account >= 0 and s.signIn >= 0 and (s.account > 0 implies s.signIn > 0)
```

### A sign-out is never under way while the phone's store is being read

Discovered by the proof: without it, the store's answer could take the
account away from a sign-out in flight.

```quint
pure def alwaysNoSignOutWhileTheStoreIsRead(s: Session): bool =
  (s.work == Leaving or s.work == Removing) implies s.store.status != R::Loading
```

### A change in flight names the account it stores, or the account it removes, and only a hold waits for a turn

```quint
pure def alwaysAChangeNamesItsAccount(s: Session): bool = and {
  (s.work == Holding or s.work == Storing) iff s.pending > 0,
  (s.work == Leaving or s.work == Removing) implies s.account > 0,
  s.deferred implies (s.work == Holding or s.work == Leaving),
}
```

### Every request to the phone takes the next number, and sign-in numbers never go back

```quint
pure def ticketed(out: List[Effect]): bool =
  out.some(e => match e { | StoreSignIn(x) => true | RemoveSignIn(x) => true | _ => false })

pure def stepEveryRequestTakesTheNextNumber(before: Session, after: Session, out: List[Effect]): bool =
  out.every(e => match e {
    | StoreSignIn(x) => x.ticket == after.ticket and after.ticket == before.ticket + 1 and x.signIn == before.signIn + 1
    | RemoveSignIn(x) => x.ticket == after.ticket and after.ticket == before.ticket + 1
    | _ => true
  }) and (ticketed(out) or after.ticket == before.ticket)

pure def stepSignInNumbersNeverGoBack(before: Session, after: Session): bool = after.signIn >= before.signIn
```

## Story: Store a new sign-in

> As the owner, I want the account I signed in with stored only while the
> agent is stopped, never in the middle of a reply, and the agent started
> again on it.

### A verified sign-in waits for a turn in flight to end, then for the agent to be held, before the phone stores it

A sign-in made while another is held keeps the earlier one until the new
one is stored: this is how the owner renews. The assistant says whether a
turn is in flight.

```quint
pure def holding(busy: bool, now: int, s: Session): Moved =
  if (busy) { state: { ...s, deferred: true }, out: List() }
  else { state: { ...s, deferred: false, since: now }, out: List(HoldAgent) }

pure def canAdmit(s: Session, account: int, method: Method, created: bool): bool = account > 0 and s.work == Resting

pure def admit(s: Session, account: int, method: Method, created: bool, busy: bool, now: int): Moved =
  holding(busy, now, { ...s, work: Holding, pending: account, pendingHow: method, pendingCreated: created, trouble: Fine,
    leave: V::dismiss(V::revise(s.leave)) })

pure def canProceed(s: Session, busy: bool): bool = s.deferred and not(busy)

pure def proceed(s: Session, busy: bool, now: int): Moved = holding(busy, now, s)

pure def lawAHoldWaitsForATurnInFlight(account: int, now: int): bool =
  val waiting = admit(initial, account, Email, false, true, now)
  val going = proceed(waiting.state, false, now).out
  waiting.out.length() == 0 and not(canProceed(waiting.state, true)) and going.length() == 1 and holdsAgent(going)

pure def canAgentHeld(s: Session): bool = (s.work == Holding or s.work == Leaving) and not(s.deferred)

pure def agentHeld(s: Session, now: int): Moved =
  if (s.work == Holding)
    { state: { ...s, work: Storing, ticket: s.ticket + 1, since: now }, out: List(StoreSignIn({ ticket: s.ticket + 1, signIn: s.signIn + 1 })) }
  else { state: { ...s, work: Removing, ticket: s.ticket + 1, since: now }, out: List(RemoveSignIn({ ticket: s.ticket + 1 })) }
```

### A sign-in is stored or removed only once the agent is held for it, and every change lets the agent go when it ends

```quint
pure def stepASignInIsStoredOrRemovedOnlyOnceTheAgentIsHeld(before: Session, via: str, after: Session, out: List[Effect]): bool =
  out.every(e => match e {
    | StoreSignIn(x) => via == "agentHeld" and before.work == Holding
    | RemoveSignIn(x) => via == "agentHeld" and before.work == Leaving
    | _ => true
  })

pure def stepEveryChangeHoldsTheAgentFirst(before: Session, after: Session, out: List[Effect]): bool =
  (before.work == Resting and after.work != Resting)
    implies ((out.length() == 1 and holdsAgent(out)) or (after.deferred and out.length() == 0))

pure def holdsAgent(out: List[Effect]): bool = out.some(e => match e { | HoldAgent => true | _ => false })

pure def releases(out: List[Effect]): bool = out.some(e => match e { | ReleaseAgent => true | _ => false })

pure def stepTheAgentIsLetGoWhenAChangeEnds(before: Session, via: str, after: Session, out: List[Effect]): bool =
  (before.work != Resting and after.work == Resting and via != "restart" and via != "erase") implies releases(out)
```

### Only the phone's answer stores the sign-in; one it could not store leaves the earlier sign-in, and the owner is told

When the new sign-in replaces an earlier one that the phone could not
confirm as ended, the owner is told to check their devices.

```quint
pure def canSignInStored(s: Session, ticket: int): bool = s.work == Storing and ticket == s.ticket

pure def signInStored(s: Session, ticket: int, ok: bool, revoked: bool, endsAt: int, authority: str): Moved =
  if (ok)
    { state: { ...s, account: s.pending, signIn: s.signIn + 1, authority: authority, how: s.pendingHow, restored: false, endsAt: endsAt, created: s.pendingCreated,
        known: true, store: R::drop(s.store), work: Resting, pending: 0, notice: Quiet, devices: s.devices or (s.account > 0 and not(revoked)), leave: V::revise(s.leave) },
      out: List(ReleaseAgent, NewSignIn({ signIn: s.signIn + 1 })) }
  else { state: { ...s, work: Resting, pending: 0, trouble: NotStored }, out: List(ReleaseAgent) }
```

### A read of the phone's store asked before a sign-in was stored takes no answer after it

Found in review: the read answers with the account the phone held when it
was asked, so taking its answer would put the earlier account back over the
sign-in just stored.

```quint
pure def stepAStoredSignInRefusesAnEarlierRead(before: Session, via: str, after: Session): bool =
  (via == "signInStored" and after.signIn != before.signIn) implies after.store.status != R::Loading
```

### A change the agent or the phone never answers is given up after two minutes: the agent is let go, a sign-in not yet stored is dropped, and one the phone may have stored or removed is read back

A clock that went back gives it up too.

```quint
pure val holdLimit = 120000

pure def overdue(since: int, now: int): bool = now < since or now - since >= holdLimit

pure def canGiveUp(s: Session, now: int): bool = s.work != Resting and not(s.deferred) and overdue(s.since, now)

pure def giveUp(s: Session, now: int): Moved =
  val r = { ...s, work: Resting, pending: 0 }
  if (s.work == Holding) { state: { ...r, trouble: NotStored }, out: List(ReleaseAgent, DropSignIn) }
  else if (s.work == Leaving) { state: { ...r, trouble: NotSignedOut }, out: List(ReleaseAgent) }
  else { state: { ...r, trouble: Unconfirmed, store: R::ask(s.store) }, out: List(ReleaseAgent, ReadSignIn({ check: s.store.ticket + 1 })) }
```

### A change in flight always ends

```quint
pure def leadsToAChangeEnds(s: Session, later: Session): bool = s.work != Resting implies later.work == Resting

pure val fair_proceed = "weak"
pure val fair_giveUp = "weak"
```

### The account changes only on the phone's word, and every new sign-in is told to the rest of the account

```quint
pure def stepTheAccountChangesOnlyOnThePhonesWord(before: Session, via: str, after: Session): bool =
  (after.account != before.account or after.signIn != before.signIn or after.authority != before.authority or after.known != before.known)
    implies (via == "signInStored" or via == "signedOut" or via == "signInRead" or via == "erase")

pure def stepEveryNewSignInIsTold(before: Session, via: str, after: Session, out: List[Effect]): bool =
  (currentSignIn(after) != currentSignIn(before) and via != "erase")
    implies out.some(e => match e { | NewSignIn(n) => n.signIn == currentSignIn(after) | _ => false })
```

### An owner can sign in with a code

```quint
pure def sometimesSignedInWithACode(s: Session): bool = s.account > 0 and s.how == Email and not(s.restored)
```

### An owner can sign in with Google

```quint
pure def sometimesSignedInWithGoogle(s: Session): bool = s.account > 0 and s.how == Google and not(s.restored)
```

### A newly created account can be signed in, for startup to welcome

```quint
pure def canAcknowledgeCreated(s: Session): bool = s.created

pure def acknowledgeCreated(s: Session): Session = { ...s, created: false }

pure def sometimesANewAccountIsSignedIn(s: Session): bool = s.created and s.account > 0
```

### A sign-in the phone could not store can leave the owner signed out

```quint
pure def sometimesNotStored(s: Session): bool = s.trouble == NotStored and s.account == 0
```

### A renewal can wait for the agent while the earlier sign-in is kept

```quint
pure def sometimesRenewingKeepsTheAccount(s: Session): bool = s.work == Holding and s.account > 0 and not(s.deferred)
```

### A sign-in can wait for a reply to finish

```quint
pure def sometimesASignInWaitsForAReply(s: Session): bool = s.deferred and s.work == Holding
```

### A store the phone never answered can be read back

```quint
pure def sometimesAStoreIsReadBack(s: Session): bool = s.trouble == Unconfirmed and s.store.status == R::Loading
```

## Story: Sign out

> As the owner, I want to sign out only after confirming it for the
> account I was shown, and to be told when it is done. If the account
> changes while I review it, I want the old confirmation withdrawn.

### Sign-out is reviewed for the account signed in, with nothing else under way and the phone's store not being read

```quint
pure def steady(s: Session): bool = s.account > 0 and s.known and s.work == Resting and s.store.status != R::Loading

pure def canAskSignOut(s: Session): bool = steady(s) and not(s.leave.showing)

pure def askSignOut(s: Session): Session = { ...s, leave: V::present(s.leave) }

pure def canKeepSignedIn(s: Session): bool = s.leave.showing

pure def keepSignedIn(s: Session): Session = { ...s, leave: V::dismiss(s.leave) }

pure def alwaysSignOutIsReviewedOnlyWhileSignedIn(s: Session): bool =
  s.leave.showing implies (s.account > 0 and s.work == Resting)
```

### Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out

A sign-in the phone could not remove stays, and the owner is told.
Settings verifies the reviewed credential before and after holding the
agent. Core checks it again before requesting removal. Only an explicit
signed-out account confirms removal. An empty answer or an acknowledgement
alone cannot clear the session. Classic checks the organization, user and
credential again after the hold and sends the reviewed credential id to
Android for comparison at removal. A different credential for the same
account needs a new confirmation too. If removal fails, release the held
agent and check the phone again for a change that arrived during the hold.

```quint
pure def canConfirmSignOut(s: Session): bool = V::canConfirm(s.leave) and steady(s)

pure def confirmSignOut(s: Session, busy: bool, now: int): Moved =
  holding(busy, now, { ...s, leave: V::confirm(s.leave), work: Leaving, ending: ByOwner, trouble: Fine })

pure def canSignedOut(s: Session, ticket: int): bool = s.work == Removing and ticket == s.ticket

pure def signedOut(s: Session, ticket: int, removed: bool): Moved =
  if (removed)
    { state: { ...s, account: 0, authority: "", created: false, work: Resting, notice: if (s.ending == ByOwner) SignedOut else Ended, leave: V::revise(s.leave) },
      out: List(ReleaseAgent, NewSignIn({ signIn: 0 })) }
  else { state: { ...s, work: Resting, trouble: NotSignedOut }, out: List(ReleaseAgent) }
```

### A sign-in is removed only when the owner confirmed it or Cloud refused it

```quint
pure def stepASignInIsRemovedOnlyWhenConfirmedOrEnded(before: Session, via: str, after: Session): bool =
  (after.work == Leaving and before.work != Leaving)
    implies ((via == "confirmSignOut" and V::canConfirm(before.leave)) or via == "cloudRefused")
```

### The owner is told of a sign-out, and of an earlier sign-in that could not be confirmed as ended until they dismiss it, across restarts

```quint
pure def canDismissNotice(s: Session): bool = s.notice != Quiet

pure def dismissNotice(s: Session): Session = { ...s, notice: Quiet }

pure def canDismissDevices(s: Session): bool = s.devices

pure def dismissDevices(s: Session): Session = { ...s, devices: false }

pure def stepCheckDevicesStaysUntilDismissed(before: Session, via: str, after: Session): bool =
  before.devices implies (after.devices or via == "dismissDevices" or via == "erase")
```

### An owner can be signed out and told so

```quint
pure def sometimesSignedOutAndTold(s: Session): bool = s.account == 0 and s.notice == SignedOut
```

### A sign-out can fail and leave the owner signed in

```quint
pure def sometimesASignOutFails(s: Session): bool = s.trouble == NotSignedOut and s.account > 0
```

### An owner can be told to check their devices after a restart

```quint
pure def sometimesToldToCheckDevicesAfterARestart(s: Session): bool = s.devices and s.restored and s.account > 0
```

## Story: Renew my sign-in

> As the owner, I want to see in Account when my sign-in is about to
> end, renew it there, and have it ended only when Cloud itself refuses
> it.

### A sign-in near its end is shown in Account with Renew, and never as a Home notice

Renew opens [Sign-in](./signIn.md); the account stays signed in until the
new sign-in is stored.

```quint
pure val renewWindow = 259200000

pure def renewOffered(s: Session, now: int): bool = s.account > 0 and s.work == Resting and now >= s.endsAt - renewWindow

pure def onHome(s: Session): bool = s.notice != Quiet or s.devices

pure def lawANearEndIsShownInAccountNotOnHome(now: int): bool =
  val s = { ...initial, account: 1, signIn: 1, endsAt: now + 60 }
  renewOffered(s, now) and not(onHome(s)) and admit(s, 1, Email, false, false, now).state.account == 1
```

### Only Cloud refusing the sign-in itself ends it: a refusal by the agent or another service never does, and neither does the phone's clock

The plan sends a refusal only to the sign-in and credential it checked.
Cloud refuses an expired sign-in at the next check. Ending waits for a turn in flight,
holds the agent and removes the sign-in, and the owner is asked to sign
in again. While the phone's store is being read, the sign-in it will
report is not yet known, so nothing is removed; Cloud refuses it again at
the next check.

```quint
type Source = CloudSignIn | AgentRequest | OtherService

pure def canCloudRefused(s: Session, source: Source): bool = steady(s) and source == CloudSignIn

pure def cloudRefused(s: Session, source: Source, busy: bool, now: int): Moved =
  holding(busy, now, { ...s, work: Leaving, ending: ByCloud, leave: V::dismiss(s.leave), trouble: Fine })

pure def lawOnlyCloudRefusingTheSignInEndsIt(source: Source): bool =
  canCloudRefused({ ...initial, account: 1, signIn: 1 }, source) iff source == CloudSignIn
```

### An owner can be asked to sign in again after Cloud ended the sign-in

```quint
pure def sometimesEndedByCloud(s: Session): bool = s.account == 0 and s.notice == Ended
```

## Story: Use Alpha before signing in

> As the owner, I want Alpha usable without a sign-in when I bring my
> own key or keep the AI on the phone, never to be sent to the sign-in
> page just because the phone is offline or its store could not be read,
> and once I sign in to an account whose plan includes AI, Alpha Cloud to
> answer and speak unless I chose this phone.

### Alpha asks for a sign-in only when the phone has said none is saved and neither the owner's own key nor on-device AI is in use

The account is optional while the owner's own key is in use or the owner
chose to continue without an account, with the AI on the phone. Offline or
not, a saved sign-in is used as it is; reconnecting it only checks the plan
again ([Plan](./plan.md)) and never restarts the agent. [Sign-in](./signIn.md),
startup and the shell take this fact.

```quint
pure def signInRequired(s: Session, accountOptional: bool): bool =
  s.account == 0 and s.known and s.store.status != R::Loading and not(accountOptional)

pure def lawASavedSignInIsNeverAskedFor(accountOptional: bool): bool =
  not(signInRequired({ ...initial, account: 1, signIn: 1 }, accountOptional)) and (signInRequired(initial, accountOptional) iff not(accountOptional))
    and not(signInRequired({ ...initial, known: false }, accountOptional))
```

### Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it

The language model and the voice each run where they were last put: on
this phone, on Alpha Cloud, or, for the language model, with the owner's
own key. Continuing without an account, an earlier build, or a tool that
prepares the phone can leave either on the phone without the owner choosing
it. Once the phone has said an account is signed in and its [plan](./plan.md)
allows AI, Alpha moves each one the owner never chose from the phone to
Alpha Cloud, wherever the sign-in was made: at startup, in Account, outside
Alpha, or before this build was installed. A choice made in Account's AI
settings, or with the assistant's voice mode command, stays where the owner
put it, signed in or not, including a choice of On-Device made while it
already ran on the phone and one an earlier build stored from those
settings. A place stored by a tool that prepared the phone, or by
continuing without an account, is never the owner's choice, even after one
they made before. The owner's own key is never replaced. Signing
out moves nothing.

```quint
type AiPlace = OnPhone | InCloud | WithKey

pure val aiPlaces = Set(OnPhone, InCloud, WithKey)

pure def cloudOpen(s: Session, aiOn: bool): bool =
  currentSignIn(s) > 0 and s.store.status != R::Loading and aiOn

pure def followsAccount(stored: AiPlace, chosen: bool, open: bool): AiPlace =
  if (open and not(chosen) and stored == OnPhone) InCloud else stored

pure def lawSignedInRunsInCloudUnlessTheOwnerChose(stored: AiPlace, chosen: bool, open: bool): bool =
  val runs = followsAccount(stored, chosen, open)
  ((open and not(chosen)) implies runs != OnPhone)
    and ((chosen or not(open)) implies runs == stored)
    and ((runs == WithKey) iff (stored == WithKey))

pure def lawFollowingTheAccountAgainChangesNothing(stored: AiPlace, chosen: bool, open: bool): bool =
  followsAccount(followsAccount(stored, chosen, open), chosen, open) == followsAccount(stored, chosen, open)
```

## Story: Keep my sign-in across a restart

> As the owner, I want my sign-in, and what I still need to be told, to
> survive Alpha restarting, whatever was under way to end cleanly, and to
> be told, not signed out, when the phone cannot read my sign-in.

### A restart ends what was under way, keeps the notices, and reads the sign-in from the phone's store

Requests numbered before the restart are refused after it. The agent is
reopened with Alpha, so no hold is left to let go.

```quint
pure def restart(s: Session): Moved =
  { state: { ...s, work: Resting, deferred: false, pending: 0, leave: V::dismiss(V::revise(s.leave)), trouble: Fine, store: R::ask(s.store) },
    out: List(ReadSignIn({ check: s.store.ticket + 1 })) }
```

### A sign-in or sign-out the phone made outside Alpha is read back only while nothing is under way

The phone can sign in or out while Alpha runs: in its own settings, or a
sign-in that settled while Alpha was offline. Alpha reads the phone's store
again only while no change is under way or waiting and the store is not
already being read; only the store's answer then changes the account. What
Alpha last told the owner had gone wrong is about the sign-in the owner has
since changed, so it is cleared, as a restart clears it.

The phone notifies open pages of sign-out or expiry. A browser checks
again when another tab changes or clears the saved session. These
notifications carry no authority. Alpha checks the current sign-in
before adopting a change, waiting for an existing store read to settle.
An unreachable cloud cannot confirm a browser sign-out.

```quint
pure def canAdopt(s: Session): bool = s.work == Resting and s.store.status != R::Loading

pure def adopt(s: Session): Moved = { state: { ...s, trouble: Fine, store: R::ask(s.store) }, out: List(ReadSignIn({ check: s.store.ticket + 1 })) }
```

### Adopting a sign-in made outside Alpha never ends what is under way

Found on the phone: reading the phone's store the way a restart does, in
the middle of a sign-in, ended the sign-in without letting the agent go, so
the agent stayed held and Alpha could not be reached until it was opened
again.

```quint
pure def stepAdoptingNeverEndsWhatIsUnderWay(before: Session, via: str, after: Session): bool =
  via == "adopt" implies (before.work == Resting and after.work == before.work)
```

### The store's answer is the account signed in: the same native credential keeps its sign-in number, any other takes a new one, and a store that cannot be read leaves no sign-in in use until it is read again

The phone identifies a native sign-in by its organization, user and credential.
The session keeps these public identifiers together with its number. On a
cold start, the same credential keeps that number, and a different credential
takes the next number. An earlier record without the native credential cannot
establish the same sign-in. The session keeps the account and learns its
credential under the next number. Future reads of that credential keep it.

```quint
pure def canSignInRead(s: Session, ticket: int, account: int): bool =
  R::canAnswer(s.store, ticket) and account >= 0

pure def signInRead(s: Session, ticket: int, ok: bool, account: int, authority: str, endsAt: int): Moved =
  val same = account > 0 and account == s.account and authority != "" and authority == s.authority
  val r =
    if (not(ok)) { ...s, store: R::answer(s.store, false), known: false, trouble: NotRead }
    else { ...s, store: R::answer(s.store, true), known: true, account: account, authority: if (account > 0) authority else "",
      signIn: if (account > 0 and not(same)) s.signIn + 1 else s.signIn,
      restored: if (same) s.restored else account > 0, created: same and s.created,
      leave: if (same) s.leave else V::dismiss(V::revise(s.leave)),
      endsAt: if (account > 0) endsAt else 0, trouble: if (s.trouble == NotRead) Fine else s.trouble }
  { state: r, out: if (currentSignIn(r) != currentSignIn(s)) List(NewSignIn({ signIn: currentSignIn(r) })) else List() }

pure def lawOnlyTheSameCredentialKeepsTheSignIn(s: Session, account: int, authority: str): bool =
  val before = restart(s).state
  val after = signInRead(before, before.store.ticket, true, account, authority, 0).state
  account > 0 implies (after.authority == authority and
    after.signIn == (if (account == s.account and authority != "" and authority == s.authority) s.signIn else s.signIn + 1))

pure def canReadAgain(s: Session): bool = s.store.status == R::Failed and s.work == Resting

pure def readAgain(s: Session): Moved = { state: { ...s, store: R::ask(s.store) }, out: List(ReadSignIn({ check: s.store.ticket + 1 })) }
```

### A sign-in the phone stored before a restart is found after it

```quint
pure def sometimesSignedInAfterARestart(s: Session): bool = s.account > 0 and s.restored and s.known
```

### A sign-in the phone cannot read is said so and can be read again

```quint
pure def sometimesTheStoreCannotBeRead(s: Session): bool = s.trouble == NotRead and not(s.known) and s.account > 0
```

## Story: Erase Alpha

> As the owner, I want erasing Alpha to leave no sign-in behind.

### Erasing leaves no account, nothing under way and nothing to tell, and refuses every answer still in flight

```quint
pure def erase(s: Session): Session =
  { ...s, account: 0, authority: "", endsAt: 0, created: false, known: true, store: O::retire(s.store), work: Resting, deferred: false, pending: 0,
    notice: Quiet, devices: false, leave: V::dismiss(V::revise(s.leave)), trouble: Fine }

pure def stepErasingLeavesNoSignIn(before: Session, via: str, after: Session): bool =
  via == "erase" implies (after.account == 0 and after.authority == "" and after.work == Resting and not(onHome(after)) and not(after.created))
```
