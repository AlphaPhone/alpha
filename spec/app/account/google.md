# Google & email

The Google accounts the owner connected through Alpha Cloud, and what each
lets Alpha do with mail and Drive: read mail, modify it (label, archive,
mark read), send it, read Google Drive files, and edit or manage Drive.
Cloud holds the grants; this page holds what Cloud last read back
for the current sign-in, which [Session](./session.md) gives as `signIn`
and resets when it changes. Inbox, Calendar and Drive ask it what they may do;
what the agent itself may change is further limited by the owner's
switches in [Agent access to Google](./access.md).

## Story: See my Google accounts

> As the owner, I want to see each Google account I connected and what it
> allows, as Cloud reports it, and to be told whenever an account allows
> less than before.

### Google & email holds the accounts read back with what each allows, the read in flight, the browser visit, and a disconnect with its review and the account whose sync it paused

```quint
import read as R from "../../kit/read"
import review as V from "../../kit/review"
import outside as O from "./outside"

type Link = { id: int, read: bool, modify: bool, send: bool, driveRead: bool, driveWrite: bool }
type Work = Resting | Disconnecting | Confirming
type Note = Quiet | Denied | Failed | Narrowed | Disconnected | StillConnected | Unconfirmed | CutByRestart
type Google = {
  links: List[Link], list: R::Read, tab: O::Visit, resumedFor: int,
  work: Work, ticket: int, leaving: int, review: V::Review, gone: int, paused: int, note: Note,
}

pure val initial: Google = {
  links: List(), list: R::unread, tab: O::novisit, resumedFor: 0,
  work: Resting, ticket: 0, leaving: 0, review: V::unreviewed, gone: 0, paused: 0, note: Quiet,
}

pure val signInValues = Set(0, 1)
pure val ticketValues = Set(1, 2, 3, 4)
pure val tabValues = Set(1, 2)
pure val accountValues = Set(1, 2)
pure val nowValues = Set(0, 1000000)
pure val linksValues = Set(
  List(),
  List({ id: 1, read: true, modify: true, send: true, driveRead: true, driveWrite: true }),
  List({ id: 1, read: true, modify: false, send: false, driveRead: true, driveWrite: false }),
  List({ id: 1, read: false, modify: false, send: true, driveRead: false, driveWrite: false }),
  List({ id: 1, read: true, modify: true, send: true, driveRead: true, driveWrite: true }, { id: 2, read: true, modify: false, send: true, driveRead: true, driveWrite: false }),
  List({ id: 2, read: false, modify: true, send: false, driveRead: false, driveWrite: true }),
)
pure val weight_listed = 20
```

### What the page asks of the phone is a read of the accounts, a consent tab, a disconnect, to pause or resume an account's calendar sync, or to forget an account's mail

```quint
type Effect =
  ReadAccounts({ check: int }) | ReadAccountsForSignIn({ check: int, signIn: int })
  | OpenConsent({ tab: int, read: bool, modify: bool, send: bool, driveRead: bool, driveWrite: bool })
  | Disconnect({ ticket: int, account: int }) | PauseSync({ account: int }) | ResumeSync({ account: int }) | Forget({ account: int })
type Moved = { state: Google, out: List[Effect] }
```

### Modifying mail includes reading it, and writing Drive includes reading Drive

Cloud's readback is taken with that rule applied.

```quint
pure def shaped(l: Link): Link = { ...l, read: l.read or l.modify, driveRead: l.driveRead or l.driveWrite }

pure def lawModifyIncludesRead(id: int, read: bool, send: bool, driveRead: bool): bool =
  val s = shaped({ id: id, read: read, modify: true, send: send, driveRead: driveRead, driveWrite: true })
  s.read and s.driveRead

pure def alwaysModifyIncludesRead(g: Google): bool =
  g.links.every(l => (l.modify implies l.read) and (l.driveWrite implies l.driveRead) and l.id > 0)
```

### Inbox, Calendar and Drive may read, modify, send or write with an account only as far as its grant allows

```quint
pure def holds(links: List[Link], id: int): bool = links.some(l => l.id == id)

pure def readable(links: List[Link], id: int): bool = links.some(l => l.id == id and l.read)

pure def mayRead(g: Google, id: int): bool = readable(g.links, id)

pure def mayModify(g: Google, id: int): bool = g.links.some(l => l.id == id and l.modify)

pure def maySend(g: Google, id: int): bool = g.links.some(l => l.id == id and l.send)

pure def mayDriveRead(g: Google, id: int): bool = g.links.some(l => l.id == id and l.driveRead)

pure def mayDriveWrite(g: Google, id: int): bool = g.links.some(l => l.id == id and l.driveWrite)
```

### The accounts are read again on the owner's request, one read at a time, and only the newest read is taken

A restart, a new sign-in and a requested refresh send the sign-in number
with the read. If the phone replaces that sign-in before the read starts or
answers, the old read cannot load the replacement's accounts or forget its
mail. The phone must confirm the credential even for the same account.

```quint
pure def reading(work: Work, g: Google): Moved =
  { state: { ...g, work: work, list: R::ask(g.list) }, out: List(ReadAccounts({ check: g.list.ticket + 1 })) }

pure def readingForSignIn(g: Google, signIn: int): Moved =
  val pending = R::ask(g.list)
  { state: { ...g, work: Resting, list: pending }, out: List(ReadAccountsForSignIn({ check: pending.ticket, signIn: signIn })) }

pure def canRefresh(g: Google, signIn: int): bool = signIn > 0 and g.list.status != R::Loading and g.work == Resting

pure def refresh(g: Google, signIn: int): Moved = readingForSignIn(g, signIn)
```

### A readback replaces the accounts, says when one allows less than before, and forgets the mail of every account no longer listed or no longer readable

An account that a confirmed disconnect removed is said to be
disconnected; one still listed after a disconnect is said to be still
connected and its calendar sync resumes; a readback that failed, or that
lists an invalid or duplicate account ID, leaves a disconnect unconfirmed and the
accounts as they were. A readback that lists a new account, or an account
allowing more than before, shows that a connection went through after all,
so a connection said to be denied, failed or cut by a restart is no longer
said, and an open consent visit closes at once. Inbox takes `shrank` as the
fact that a grant was narrowed.

```quint
pure def covers(a: Link, b: Link): bool =
  (b.read implies a.read) and (b.modify implies a.modify) and (b.send implies a.send)
    and (b.driveRead implies a.driveRead) and (b.driveWrite implies a.driveWrite)

pure def shrank(before: List[Link], after: List[Link], except: int): bool =
  before.some(b => b.id != except and not(after.some(a => a.id == b.id and covers(a, b))))

pure def grew(before: List[Link], after: List[Link]): bool =
  after.some(a => not(before.some(b => b.id == a.id and covers(b, a))))

pure def attempt(note: Note): bool = note == Denied or note == Failed or note == CutByRestart

pure def unreadable(before: List[Link], after: List[Link]): List[Link] =
  before.select(b => not(holds(after, b.id)) or (b.read and not(readable(after, b.id))))

pure def forgotten(before: List[Link], after: List[Link]): List[Effect] =
  unreadable(before, after).listMap(b => Forget({ account: b.id }))

pure def canListed(g: Google, ticket: int): bool = R::canAnswer(g.list, ticket)

pure def listed(g: Google, ticket: int, ok: bool, links: List[Link]): Moved =
  val fresh = links.listMap(l => shaped(l))
  val confirming = g.work == Confirming
  val dropped = confirming and not(holds(fresh, g.leaving))
  val except = if (dropped) g.leaving else 0
  val resumes = g.paused > 0 and holds(fresh, g.paused)
  val connectedNow = g.tab.open and grew(g.links, fresh)
  if (not(ok) or not(links.every(l => l.id > 0 and links.select(other => other.id == l.id).length() == 1)))
    { state: { ...g, list: R::answer(g.list, false), work: Resting, leaving: if (confirming) 0 else g.leaving,
        note: if (confirming) Unconfirmed else g.note }, out: List() }
  else
    { state: { ...g, list: R::answer(g.list, true), links: fresh, tab: if (connectedNow) O::back(g.tab) else g.tab,
        work: Resting, leaving: if (confirming) 0 else g.leaving,
        review: if (fresh != g.links) V::revise(g.review) else g.review, paused: 0,
        gone: if (dropped) g.leaving else if (holds(fresh, g.gone)) 0 else g.gone,
        note: if (shrank(g.links, fresh, except)) Narrowed else if (dropped) Disconnected else if (confirming) StillConnected
          else if (attempt(g.note) and grew(g.links, fresh)) Quiet else g.note },
      out: forgotten(g.links, fresh).concat(if (resumes) List(ResumeSync({ account: g.paused })) else List()) }
```

### A readback that shows a new or broader Google grant closes an open consent visit

```quint
pure def stepConnectedGrantClosesVisit(before: Google, via: str, after: Google): bool =
  (via == "listed" and before.tab.open and grew(before.links, after.links)) implies not(after.tab.open)
```

### What an account allows never shrinks without the owner being told

```quint
pure def stepScopesNeverShrinkSilently(before: Google, via: str, after: Google): bool =
  (via == "listed" and shrank(before.links, after.links, if (after.note == Disconnected) after.gone else 0))
    implies after.note == Narrowed
```

### An account that leaves the list, or no longer allows reading, holds no mail

```quint
pure def forgets(out: List[Effect], id: int): bool = out.some(e => match e { | Forget(f) => f.account == id | _ => false })

pure def stepAnUnreadableAccountIsForgotten(before: Google, after: Google, out: List[Effect]): bool =
  before.links.every(b => (holds(after.links, b.id) and (b.read implies readable(after.links, b.id))) or forgets(out, b.id))
```

### The accounts change only by a readback, a new sign-in, signing out before a restart, or erasing Alpha

```quint
pure def stepOnlyAReadbackChangesTheAccounts(before: Google, via: str, after: Google): bool =
  after.links != before.links implies (via == "listed" or via == "reset" or via == "erase" or (via == "restart" and after.links == List()))
```

### Two accounts can be connected, one of them able to send

```quint
pure def sometimesTwoAccounts(g: Google): bool = g.links.length() == 2 and maySend(g, 2) and not(mayModify(g, 2))
```

### The owner can be told an account allows less than before

```quint
pure def sometimesNarrowed(g: Google): bool = g.note == Narrowed
```

### An account can stay listed after it stopped allowing reading, its mail forgotten

```quint
pure def sometimesListedButUnreadable(g: Google): bool = holds(g.links, 1) and not(mayRead(g, 1)) and g.note == Narrowed
```

## Story: Connect a Google account

> As the owner, I want to connect Google in a browser tab, choose what
> Alpha may do with my mail, and come back to Alpha with the accounts as
> Google now allows them.

### Connecting is the owner's, opens a new visit, only once the accounts are known, and never asks for less than an account already allows

The owner can connect Gmail and Calendar, connect Drive for reading,
or request both Drive reading and writing. A first Drive connection alone
requests no mail or Calendar access. A first mail connection alone
requests no Drive access. On a later connection Account shows which
permissions will be requested again to keep existing grants. An OAuth
grant by itself never turns on an agent write switch.

```quint
pure def canConnect(g: Google, read: bool, modify: bool, send: bool, driveRead: bool, driveWrite: bool, signIn: int, origin: O::Origin, now: int): bool =
  signIn > 0 and O::acts(origin) and not(g.tab.open) and g.work == Resting and not(g.review.showing) and g.list.status == R::Loaded
    and (read or modify or send or driveRead or driveWrite)

pure def connect(g: Google, read: bool, modify: bool, send: bool, driveRead: bool, driveWrite: bool, signIn: int, origin: O::Origin, now: int): Moved =
  val m = modify or g.links.some(l => l.modify)
  val sd = send or g.links.some(l => l.send)
  val r = read or m or g.links.some(l => l.read)
  val dw = driveWrite or g.links.some(l => l.driveWrite)
  val dr = driveRead or dw or g.links.some(l => l.driveRead)
  { state: { ...g, tab: O::go(g.tab, now), note: Quiet },
    out: List(OpenConsent({ tab: g.tab.number + 1, read: r, modify: m, send: sd, driveRead: dr, driveWrite: dw })) }

pure def stepConsentNeverAsksForLess(before: Google, after: Google, out: List[Effect]): bool =
  out.every(e => match e {
    | OpenConsent(x) => (x.modify implies x.read) and (x.driveWrite implies x.driveRead) and x.tab == after.tab.number and after.tab.number == before.tab.number + 1
        and before.links.every(l => covers({ id: l.id, read: x.read, modify: x.modify, send: x.send, driveRead: x.driveRead, driveWrite: x.driveWrite }, l))
    | _ => true
  })
```

### Only the return of the visit that is open is taken, once, and it grants nothing: the accounts are read back

A denied or failed connection is said so.

```quint
type Result = Granted | Declined | Broken

pure def canReturned(g: Google, tab: int): bool = O::canReturn(g.tab, tab)

pure def returned(g: Google, tab: int, result: Result): Moved =
  reading(g.work, { ...g, tab: O::back(g.tab), note: if (result == Declined) Denied else if (result == Broken) Failed else Quiet })

pure def stepABrowserReturnGrantsNothing(before: Google, via: str, after: Google, out: List[Effect]): bool =
  after.tab.number >= before.tab.number
    and ((via == "returned" or via == "returnedCold" or via == "stopWaiting" or via == "consentTimedOut" or via == "resumed")
      implies (after.links == before.links and out.length() == 1 and out.every(e => match e { | ReadAccounts(r) => r.check == after.list.ticket | _ => false })
        and (not(after.tab.open) or via == "resumed")))
```

### The owner can stop waiting for the browser, and a visit not back within ten minutes ends; either way the accounts are read back

```quint
pure val consentLimit = 600000

pure def canStopWaiting(g: Google): bool = g.tab.open

pure def stopWaiting(g: Google): Moved = reading(g.work, { ...g, tab: O::back(g.tab) })

pure def canConsentTimedOut(g: Google, now: int): bool = O::overdue(g.tab, now, consentLimit)

pure def consentTimedOut(g: Google, now: int): Moved = reading(g.work, { ...g, tab: O::back(g.tab) })
```

### Coming back to Alpha with a visit open reads the accounts back once for that visit

The return may still come.

```quint
pure def canResumed(g: Google): bool = g.tab.open and g.resumedFor != g.tab.number and g.list.status != R::Loading

pure def resumed(g: Google): Moved = reading(g.work, { ...g, resumedFor: g.tab.number })
```

### A consent visit never keeps the owner waiting for good

```quint
pure def leadsToAConsentVisitEnds(g: Google, later: Google): bool =
  g.tab.open implies (not(later.tab.open) or later.tab.number > g.tab.number)

pure val fair_consentTimedOut = "weak"
```

### Coming back to Alpha during a visit can read the accounts back

```quint
pure def sometimesResumedWithoutAReturn(g: Google): bool = g.tab.open and g.resumedFor == g.tab.number and g.list.status == R::Loading
```

### A connection can be denied in the browser

```quint
pure def sometimesDenied(g: Google): bool = g.note == Denied and not(g.tab.open)
```

### A connection can fail in the browser

```quint
pure def sometimesAConnectionFailed(g: Google): bool = g.note == Failed and g.list.status == R::Loading
```

### The owner can be waiting for the browser

```quint
pure def sometimesInTheBrowser(g: Google): bool = g.tab.open and g.links.length() > 0
```

## Story: Disconnect a Google account

> As the owner, I want to disconnect an account only after confirming it
> for that account, and be told only what Cloud's own list confirms.

### Disconnecting is reviewed for one listed account, and is refused if the list changed meanwhile

```quint
pure def canAskDisconnect(g: Google, account: int): bool =
  g.work == Resting and not(g.tab.open) and not(g.review.showing) and g.list.status != R::Loading and holds(g.links, account)

pure def askDisconnect(g: Google, account: int): Google = { ...g, leaving: account, review: V::present(g.review), note: Quiet }

pure def canKeepAccount(g: Google): bool = g.review.showing

pure def keepAccount(g: Google): Google = { ...g, leaving: 0, review: V::dismiss(g.review) }
```

### Confirming tells Calendar to pause that account's sync and asks Cloud to disconnect it, and whatever Cloud answers, the accounts are read back to confirm it

An account whose sync is still paused from a disconnect a restart cut
short, and which the accounts last read back still list, has its sync
resumed first. Discovered by the proof: without it, a second disconnect
left the first account paused for good.

```quint
pure def canConfirmDisconnect(g: Google): bool =
  V::canConfirm(g.review) and g.work == Resting and holds(g.links, g.leaving) and g.list.status != R::Loading

pure def confirmDisconnect(g: Google): Moved =
  { state: { ...g, work: Disconnecting, ticket: g.ticket + 1, review: V::confirm(g.review), paused: g.leaving },
    out: (if (g.paused > 0 and g.paused != g.leaving and holds(g.links, g.paused)) List(ResumeSync({ account: g.paused })) else List())
      .concat(List(PauseSync({ account: g.leaving }), Disconnect({ ticket: g.ticket + 1, account: g.leaving }))) }

pure def canDisconnectAnswered(g: Google, ticket: int): bool = g.work == Disconnecting and ticket == g.ticket

pure def disconnectAnswered(g: Google, ticket: int): Moved = reading(Confirming, g)

pure def stepADisconnectIsConfirmedAndToldToCalendar(before: Google, via: str, after: Google, out: List[Effect]): bool =
  out.every(e => match e {
    | Disconnect(x) => via == "confirmDisconnect" and V::canConfirm(before.review) and holds(before.links, x.account)
        and x.account == before.leaving and out.some(e => match e { | PauseSync(p) => p.account == x.account | _ => false })
    | _ => true
  })

pure def alwaysADisconnectNamesItsAccount(g: Google): bool = and {
  O::valid(g.tab),
  g.work != Resting implies (g.leaving > 0 and holds(g.links, g.leaving) and not(g.tab.open)),
  g.work == Disconnecting implies g.list.status != R::Loading,
  g.work == Confirming implies g.list.status == R::Loading,
  g.review.showing implies (g.leaving > 0 and g.work == Resting and not(g.tab.open)),
}
```

### Only a disconnect the readback confirmed leaves an account's sync paused

This is the result of a completed, valid readback. While the result is
unknown, an unavailable or malformed account list keeps sync paused. A
later valid list resumes the paused account if it is still linked; if the
account is absent, there is nothing to resume.

```quint
pure def stepOnlyAConfirmedDisconnectLeavesSyncPaused(before: Google, via: str, after: Google, out: List[Effect]): bool =
  val resumed = out.some(e => match e { | ResumeSync(r) => r.account == before.paused | _ => false })
  val checking = via == "listed" and before.paused > 0
  and {
    (before.paused > 0 and after.paused != before.paused and holds(after.links, before.paused)) implies resumed,
    (checking and after.list.status == R::Failed) implies (after.paused == before.paused and not(resumed)),
    (checking and after.list.status == R::Loaded) implies (after.paused == 0 and (resumed iff holds(after.links, before.paused))),
  }
```

### A disconnect left still connected resumes the account's sync

```quint
pure def sometimesSyncResumed(g: Google): bool = g.note == StillConnected and g.paused == 0 and g.links.length() > 0
```

### An account is said to be disconnected only when the readback no longer lists it, and it then holds nothing

```quint
pure def stepADisconnectedAccountHoldsNothing(before: Google, via: str, after: Google, out: List[Effect]): bool =
  (after.note == Disconnected and before.note != Disconnected)
    implies (via == "listed" and before.work == Confirming and after.gone == before.leaving and not(holds(after.links, after.gone))
      and forgets(out, after.gone) and not(mayRead(after, after.gone)) and not(maySend(after, after.gone))
      and not(mayDriveRead(after, after.gone)) and not(mayDriveWrite(after, after.gone)))
```

### A disconnect can be reviewed for one account

```quint
pure def sometimesADisconnectIsReviewed(g: Google): bool = g.review.showing and g.leaving == 2 and g.links.length() == 2
```

### An account can be disconnected

```quint
pure def sometimesDisconnected(g: Google): bool = g.note == Disconnected and g.gone > 0
```

### A disconnect confirmed in the same readback as another account narrowing is told as a narrowing

```quint
pure def sometimesANarrowingOutranksADisconnect(g: Google): bool = g.note == Narrowed and g.gone > 0 and not(holds(g.links, g.gone))
```

### A disconnect can leave the account still connected, or unconfirmed

```quint
pure def sometimesStillConnected(g: Google): bool = g.note == StillConnected

pure def sometimesUnconfirmed(g: Google): bool = g.note == Unconfirmed
```

## Story: Keep Google to its sign-in

> As the owner, I want the Google accounts shown to be those of the Cloud
> account signed in, nothing of another's to stay behind, and nothing to
> survive erasing Alpha.

### A new sign-in, or signing out, forgets the accounts and their mail, ends a visit or disconnect in flight, and reads the new sign-in's accounts

The visit's number is kept, so the old visit's return is refused.

```quint
pure def cleared(note: Note, g: Google): Google =
  { ...g, links: List(), tab: O::ended(g.tab), work: Resting, leaving: 0, gone: 0, paused: 0,
    review: V::dismiss(V::revise(g.review)), note: note, list: O::retire(g.list) }

pure def canReset(g: Google, signIn: int): bool = signIn >= 0

pure def reset(g: Google, signIn: int): Moved =
  val c = cleared(Quiet, g)
  val request = readingForSignIn(c, signIn)
  if (signIn > 0) { state: request.state, out: forgotten(g.links, List()).concat(request.out) }
  else { state: c, out: forgotten(g.links, List()) }

pure def lawSigningOutLeavesNoGoogle(read: bool, send: bool, driveRead: bool): bool =
  val g = { ...initial, links: List({ id: 1, read: read, modify: false, send: send, driveRead: driveRead, driveWrite: false }), tab: { open: true, number: 1, orphan: false, at: 0 } }
  val out = reset(g, 0)
  out.state.links.length() == 0 and not(out.state.tab.open) and out.state.list.status != R::Loading
    and out.out.length() == 1 and forgets(out.out, 1)
```

### Accounts can be listed for the sign-in

```quint
pure def sometimesANewSignInsAccounts(g: Google): bool = g.links.length() > 0 and g.list.ticket >= 2 and g.tab.number == 0 and g.note == Quiet
```

### A restart keeps the accounts last read back for the sign-in still saved, orphans an open visit, leaves a disconnect in flight unconfirmed, and reads the accounts again; with no sign-in it keeps nothing

A sign-in the phone reports as changed after the restart resets the
accounts too ([Session](./session.md)). What became of a connection before
the restart is not said again: a connection denied, failed or cut short
belongs to the visit that ended with it.

```quint
pure def canRestart(g: Google, signIn: int): bool = signIn >= 0

pure def restart(g: Google, signIn: int): Moved =
  val r = { ...g, tab: O::orphaned(g.tab), work: Resting, leaving: 0, review: V::dismiss(V::revise(g.review)), list: O::retire(g.list),
    note: if (g.work != Resting) Unconfirmed else if (attempt(g.note)) Quiet else g.note }
  if (signIn > 0) readingForSignIn(r, signIn)
  else { state: cleared(Quiet, g), out: forgotten(g.links, List()) }

pure def lawRestartReadsOnlyForTheSavedSignIn(g: Google, signIn: int): bool =
  val restarted = restart(g, signIn)
  signIn > 0 implies restarted.out == List(ReadAccountsForSignIn({ check: restarted.state.list.ticket, signIn: signIn }))

pure def stepNoSignInHoldsNoGoogle(before: Google, via: str, after: Google): bool =
  (via == "restart" and after.list.status != R::Loading) implies (after.links == List() and not(after.tab.open) and not(after.tab.orphan))
```

### A consent visit's return after a restart grants nothing and reads the accounts back

```quint
pure def canReturnedCold(g: Google, tab: int): bool = O::canReturnCold(g.tab, tab) and g.work == Resting

pure def returnedCold(g: Google, tab: int): Moved = reading(Resting, { ...g, tab: O::coldBack(g.tab), note: CutByRestart })
```

### A consent visit can come back after a restart and be read back

```quint
pure def sometimesAColdReturnIsReadBack(g: Google): bool = g.note == CutByRestart and g.list.status == R::Loading
```

### Erasing Alpha forgets every account and its mail and refuses every answer still in flight

```quint
pure def erase(g: Google): Moved = { state: cleared(Quiet, g), out: forgotten(g.links, List()) }
```
