# Browser

Web pages in tabs. On Android normal tabs share one kept profile, with its
cookies and sign-ins, and come back after a restart. Private tabs are never
saved. In a web browser the pages are sandboxed frames, and the enclosing
browser controls site cookies and sign-ins. This spec is the tabs and the
saved session.
What one tab does is in the specs beside it:

- [Shared](./shared.md): tab kind shared across Browser specs
- [Address](./address.md): one tab's page: the address bar, loading, the secure mark, back and forward, and find in page
- [Library](./library.md): bookmarks and history
- [Site](./site.md): clearing a site's data
- [Autofill assist](./autofill.md): the launcher's saved-login offer and the native Android Autofill handoff
- [Share](./share.md): sharing a page, copying its link and opening it in another browser
- [Reading](./reading.md): reading a page for Ask Alpha and reading it aloud
- [Safari Co-Pilot](./safariCopilot.md): Safari Web Extension passive capture privacy controls, active-tab analysis and owner-approved Safari actions

Whether Alpha is in the foreground comes from the [Shell](../shell/), and
the owner's approval of a page the agent wants to open from the approvals
area. Clearing all browsing data here also empties the library's history
and forgets every remembered site clearing.

## Story: Open, pick and close tabs

> As the owner, I want a handful of tabs, normal or private, to move
> between them and close them, and never to be left with none.

### The Browser holds its open tabs, which are private, the one shown, their native tabs, the saved session and its writer, and what covers the page

A tab is a number, never used twice. A hosted tab is the web view Android
keeps or the frame a web browser keeps for that tab. The saved session is
the record on the device; the writer carries one copy of it at a time.

```quint
import read as R from "../../kit/read"
import shared.* from "./shared"

type Layer = Uncovered | Address | Switcher | Menu | Library | ReadingReview
type Erasing = Kept | Asked | Running
type Effect = Restore({ ticket: int }) | Create({ tab: int, kind: Kind }) | Close({ tab: int }) | Save({ write: int }) | Erase
type Browser = {
  open: Set[int], privates: Set[int], selected: int, issued: int, native: Set[int],
  kept: Set[int], restore: R::Read, hydrated: bool, untouched: bool,
  stale: bool, writing: bool, write: int, carried: Set[int], began: int, failures: int, retryAt: int,
  erasing: Erasing, agent: int, layer: Layer,
}
type Step = { state: Browser, out: List[Effect] }

pure def closes(out: List[Effect], tab: int): bool = out.some(e => match e { | Close(c) => c.tab == tab | _ => false })

pure val maxTabs = 8

pure def launch(issued: int, kept: Set[int], ticket: int, write: int): Browser = {
  open: Set(issued + 1), privates: Set(), selected: issued + 1, issued: issued + 1, native: Set(),
  kept: kept, restore: { ...R::unread, ticket: ticket }, hydrated: false, untouched: true,
  stale: false, writing: false, write: write, carried: Set(), began: 0, failures: 0, retryAt: 0,
  erasing: Kept, agent: 0, layer: Uncovered,
}

pure val initial: Browser = launch(0, Set(), 0, 0)

pure def normal(s: Browser): Set[int] = s.open.exclude(s.privates)
pure def kindOf(s: Browser, tab: int): Kind = if (s.privates.contains(tab)) Private else Normal
pure def steady(s: Browser): bool = s.restore.status != R::Loading and s.erasing != Running
```

### What the simulator tries

```quint
pure val tabValues = Set(1, 2, 3, 4, 5)
pure val insteadValues = tabValues
pure val openerValues = tabValues
pure val shownValues = tabValues
pure val incomingValues = Set(Set(), Set(2), Set(2, 3), Set(2, 3, 4, 5, 6, 7, 8, 9))
pure val ticketValues = Set(1, 2)
pure val nowValues = Set(0, 3, 70)
pure val weight_openTab = 4
pure val weight_askRestore = 4
pure val weight_restored = 4
```

### A new tab, normal or private, opens on top while fewer than eight are open

Not while the saved session is being read or browsing data is being
cleared.

```quint
pure def canOpenTab(s: Browser, kind: Kind): bool = steady(s) and s.open.size() < maxTabs

pure def openTab(s: Browser, kind: Kind): Browser =
  val tab = s.issued + 1
  { ...s, open: s.open.union(Set(tab)), privates: if (kind == Private) s.privates.union(Set(tab)) else s.privates,
    selected: tab, issued: tab, untouched: false, stale: s.stale or kind == Normal, layer: Address }
```

### Picking another open tab shows it and uncovers the page

In the launcher and the standalone Browser renderer on Android, Ask Alpha can
choose a fully visible card by **Open tab in position N**. The number
is its position among all open tabs. Both normal tabs must hold a
settled blank or a retained secure page. A saved page waiting to load
can look blank but cannot be picked this way. Private tabs are excluded.

In the signed native Browser, Ask Alpha can pick a fully visible card
in positions 1 through 8 only between two retained, secure pages the
owner still allows it to see. These positions count from the start of
the full list, even after scrolling. The owner can still choose a later
tab or a blank tab directly. While a private tab is open, the owner
alone can open and use the switcher.

Browser checks the same switcher, tab order and both tab visits
before picking. A change of address in either tab retires the offer
even if the page does not reload. For a loaded page the native tab
host must freshly present that same page. For a blank tab the host
must freshly confirm that no native page is drawn and the selected
tab must show its search field. The offer keeps addresses, titles
and draft text in Browser.

```quint
pure def canPick(s: Browser, tab: int): bool = steady(s) and s.open.contains(tab) and tab != s.selected

pure def pick(s: Browser, tab: int): Browser =
  { ...s, selected: tab, untouched: false, stale: s.stale or not(s.privates.contains(tab)), layer: Uncovered }
```

### Closing a tab closes its native tab, shows another open tab if it was the one shown, and leaves one new tab when it was the last

A tab the agent was driving is given up with it. The switcher names the
current tab's close button **Close current tab**, and the other close
buttons include each tab's position and title. Matching site titles
still leave distinct controls.

```quint
pure def canCloseTab(s: Browser, tab: int, instead: int): bool =
  steady(s) and s.open.contains(tab) and (s.open.size() == 1 or (s.open.contains(instead) and instead != tab))

pure def closeTab(s: Browser, tab: int, instead: int): Step =
  val alone = s.open.size() == 1
  val fresh = s.issued + 1
  val closed = {
    ...s,
    open: if (alone) Set(fresh) else s.open.exclude(Set(tab)),
    privates: s.privates.exclude(Set(tab)),
    selected: if (alone) fresh else if (s.selected == tab) instead else s.selected,
    issued: if (alone) fresh else s.issued,
    native: s.native.exclude(Set(tab)),
    agent: if (s.agent == tab) 0 else s.agent,
    untouched: false, stale: s.stale or not(s.privates.contains(tab)),
  }
  { state: closed, out: if (s.native.contains(tab)) List(Close({ tab: tab })) else List() }
```

### A tab gets its native tab when it is the one shown and loads a page, and loses it if Android cannot make one

If Android cannot create the tab, the browser shows **Page unavailable**
and keeps the attempted address for editing. It sends no navigation to
an absent tab. Retrying creates a new native tab and loads the attempted
address only if the original tab and request are still current.

```quint
pure def canLoad(s: Browser, tab: int): bool =
  steady(s) and tab == s.selected and not(s.native.contains(tab))

pure def load(s: Browser, tab: int): Step =
  { state: { ...s, native: s.native.union(Set(tab)), untouched: false }, out: List(Create({ tab: tab, kind: kindOf(s, tab) })) }

pure def canNativeLost(s: Browser, tab: int): bool = s.native.contains(tab)

pure def nativeLost(s: Browser, tab: int): Step =
  { state: { ...s, native: s.native.exclude(Set(tab)), agent: if (s.agent == tab) 0 else s.agent },
    out: List() }
```

### A tab a page opens is as private as the page, is shown, and is closed again when eight are open or the tabs are not settled

When the page in that tab closes it, or its link went to another app, the
tab goes and the page that opened it shows again if it is still open.

```quint
pure def canPopup(s: Browser, opener: int): bool = s.native.contains(opener)

pure def popup(s: Browser, opener: int): Step =
  val tab = s.issued + 1
  if (s.open.size() >= maxTabs or not(steady(s))) { state: { ...s, issued: tab }, out: List(Close({ tab: tab })) }
  else {
    state: { ...s, open: s.open.union(Set(tab)), native: s.native.union(Set(tab)),
      privates: if (s.privates.contains(opener)) s.privates.union(Set(tab)) else s.privates,
      selected: tab, issued: tab, untouched: false, stale: s.stale or not(s.privates.contains(opener)), layer: Uncovered },
    out: List(),
  }
```

### One layer at a time covers the page, and Back uncovers it

The address being edited with its suggestions, the tab switcher, the menu,
the library or the reading review can cover the page. The menu drops over
the page, which stays drawn behind it. Any other layer hides the page.
The find bar, page history and leaving the Browser come after, in
[Address](./address.md) and the [Shell](../shell/).

While Browser is in front, it tells Android when Back can cancel a
review, close the current layer or step back on the selected tab.
Back closes the menu or the tab switcher before leaving the app. A
background tab or a Browser I have left cannot claim that step.

For a normal Android tab that has committed a secure page, Ask Alpha can
press Tabs and return with Back to page while the same tab and page visit
remain current. The menu and the switcher both offer New tab when a
normal tab can be opened. The press belongs to the layer that offered it.
It opens the new tab's blank address editor and keeps the existing
tabs and their pages. Those controls have fixed labels. The offer
withholds the tab count, card titles, addresses and page content.

In standalone Browser, Ask Alpha can open Menu on that secure page or
on a normal blank tab once restoration has finished and no page load is
pending. Close menu and Back to page from the [Library](./library.md)
return to that same tab and visit, preserving an unfinished search.
On the blank tab, New tab follows the same opening rule from either
the menu or the switcher. The offer keeps the search text private.

On that same loaded tab the standalone Browser offers Edit address. The
owner's address editor offers Address, Clear address and Cancel editing for
the current draft and original page visit. Filling changes the draft
through the editor's usual input. Clear address acts on a nonempty draft
and completes when the same field shows an empty value. Cancel editing
returns to the original visit.
The offer contains the fixed labels, while the page address, draft value
and suggestions stay on the phone. The owner submits the draft.

Standalone Browser handles an incoming link or search once. Recreating
its Android screen does not submit it again. Within the same task and
owner session, the selected normal tab can recover its unfinished address
and new-tab search from memory when the saved tab still matches. The
initial blank tab can recover its text while the saved session is empty.
A local draft started before the first connection can follow that first
session. It cannot cross a later change of session.
This excludes private tabs, sensitive input and unfinished agent searches.
A late keyboard action from another tab cannot change or submit the text.
A cold launch restores saved tabs without unfinished input.

```quint
pure def canCover(s: Browser, layer: Layer): bool = layer != Uncovered and layer != s.layer

pure def cover(s: Browser, layer: Layer): Browser = { ...s, layer: layer }

pure def canUncover(s: Browser): bool = s.layer != Uncovered

pure def uncover(s: Browser): Browser = { ...s, layer: Uncovered }

pure def pageShown(s: Browser): bool = s.layer == Uncovered and s.erasing == Kept and s.native.contains(s.selected) and steady(s)

pure def pageDrawn(s: Browser): bool = (s.layer == Uncovered or s.layer == Menu) and s.erasing == Kept and s.native.contains(s.selected) and steady(s)
```

### Between one and eight tabs are open, and the one shown is among them

```quint
pure def alwaysTabsAreBounded(s: Browser): bool =
  s.open.size() >= 1 and s.open.size() <= maxTabs and s.open.contains(s.selected)
```

### Only open tabs are private, and only open tabs have a native tab

So no native tab is left without an owner.

```quint
pure def alwaysEveryNativeTabHasAnOwner(s: Browser): bool =
  s.native.subseteq(s.open) and s.privates.subseteq(s.open)
```

### A tab's number is never used again

```quint
pure def alwaysTabNumbersAreNeverReused(s: Browser): bool =
  s.open.forall(tab => tab <= s.issued) and s.kept.forall(tab => tab <= s.issued) and s.carried.forall(tab => tab <= s.issued)

pure def stepANumberNeverGoesBack(before: Browser, via: str, after: Browser): bool = after.issued >= before.issued
```

### A native tab whose tab stops being open is closed

Except where Android ends them all itself: a restart, and clearing all
browsing data.

```quint
pure def stepNoNativeTabIsLeftBehind(before: Browser, via: str, after: Browser, out: List[Effect]): bool =
  via == "restart" or via == "erased" or
    before.native.forall(tab => after.open.contains(tab) or closes(out, tab))
```

### A page's new tab that cannot stay is closed at once

```quint
pure def stepARefusedPopupIsClosed(before: Browser, via: str, after: Browser, out: List[Effect]): bool =
  (via == "popup" and after.open.size() == before.open.size()) implies closes(out, after.issued)
```

### Eight tabs can be open, and a private tab beside a normal one

```quint
pure def sometimesEveryTabIsOpen(s: Browser): bool = s.open.size() == maxTabs

pure def sometimesAPrivateTabBesideANormalOne(s: Browser): bool =
  s.privates.size() > 0 and normal(s).size() > 0 and s.native.size() > 1
```

## Story: Keep my tabs through a restart

> As the owner, I want my normal tabs back after the phone restarts, and
> my private tabs gone.

### A launch reads the saved session, and may ask again after a failed read

```quint
pure def canAskRestore(s: Browser): bool =
  not(s.hydrated) and s.erasing == Kept and (s.restore.status == R::Idle or s.restore.status == R::Failed)

pure def askRestore(s: Browser): Step =
  val asked = R::ask(s.restore)
  { state: { ...s, restore: asked }, out: List(Restore({ ticket: asked.ticket })) }
```

### The saved tabs replace an untouched launch tab, or join the open tabs when they all fit

The tab shown after a restore is one of the saved tabs. After a failed
read the owner browses unsaved; a later read that finds more saved tabs
than fit beside the open ones leaves the saved session unread.

When a web installation has saved tabs and no tab numbers on record yet,
the restore assigns fresh numbers in saved order and keeps the saved
selection. Those tabs count toward the same limit and an already active
tab keeps its place.

```quint
pure def canRestored(s: Browser, ticket: int, ok: bool, shown: int, incoming: Set[int]): bool =
  R::canAnswer(s.restore, ticket) and (
    if (not(ok)) incoming.size() == 0
    else if (incoming.size() == 0) s.kept.size() == 0 or s.kept.contains(shown)
    else s.kept.size() == 0 and incoming.size() <= maxTabs and incoming.contains(shown)
      and incoming.forall(tab => tab > s.issued and tab <= s.issued + maxTabs)
  )

pure def restored(s: Browser, ticket: int, ok: bool, shown: int, incoming: Set[int]): Browser =
  val fromDisk = if (incoming.size() == 0) s.kept else incoming
  val issued = if (incoming.size() == 0) s.issued else s.issued + maxTabs
  val fits = s.untouched or s.open.size() + fromDisk.size() <= maxTabs
  val read = { ...s, restore: R::answer(s.restore, ok and fits) }
  if (not(ok and fits)) read
  else if (fromDisk.size() == 0) { ...read, hydrated: true }
  else if (s.untouched) { ...read, hydrated: true, issued: issued, open: fromDisk, selected: shown }
  else { ...read, hydrated: true, issued: issued, open: s.open.union(fromDisk), stale: true }
```

### A restart ends every private tab and every native tab, and starts from one new tab

A write that had not landed is lost with the process. Reads and writes keep counting, so an answer to one asked before the restart is refused.

```quint
pure def restart(s: Browser): Browser = launch(s.issued, s.kept, s.restore.ticket, s.write)

pure def stepARestartEndsPrivateTabs(before: Browser, via: str, after: Browser): bool =
  via == "restart" implies (after.privates.size() == 0 and after.native.size() == 0 and after.open.size() == 1)
```

### Tabs change only once the saved session has been read or its read has failed

So nothing the owner does can come before the saved tabs.

```quint
pure def stepTabsWaitForTheSavedSession(before: Browser, via: str, after: Browser): bool =
  (before.restore.status == R::Loading and via != "restored" and via != "restart") implies
    (after.open.subseteq(before.open) and before.open.subseteq(after.open) and after.selected == before.selected)
```

### A launch nobody has touched has no private tab, no native tab and no agent

```quint
pure def alwaysAnUntouchedLaunchIsBare(s: Browser): bool =
  s.untouched implies (s.privates.size() == 0 and s.native.size() == 0 and s.agent == 0)
```

### Restored tabs wait without a native tab until they are shown

```quint
pure def sometimesRestoredTabsWait(s: Browser): bool =
  s.hydrated and s.open.size() > 1 and s.native.size() == 0 and s.untouched

pure def sometimesBrowsingUnsaved(s: Browser): bool =
  not(s.hydrated) and s.restore.status == R::Failed and s.open.size() > 1
```

## Story: Save the session

> As the owner, I want my tabs saved as I go, without Alpha hammering the
> phone when a save fails.

### A normal tab whose page changes makes the saved session stale

A private tab never does.

```quint
pure def canTouch(s: Browser, tab: int): bool = s.open.contains(tab) and not(s.privates.contains(tab))

pure def touch(s: Browser, tab: int): Browser = { ...s, stale: true }
```

### A history edit is carried by the same session writer

Marking the saved session stale lets it carry an exact history edit even if
the selected tab is private. Its write still carries only normal tabs.

```quint
pure def canHistoryChanged(s: Browser): bool = s.hydrated and s.erasing == Kept

pure def historyChanged(s: Browser): Browser = { ...s, stale: true }
```

### A stale session is written once it has been read, one write at a time, and never while browsing data is being cleared

The write carries the normal tabs only. After a failed write the next one
waits.

```quint
pure def canSave(s: Browser, now: int): bool =
  s.stale and s.hydrated and not(s.writing) and s.erasing != Running and now >= s.retryAt

pure def save(s: Browser, now: int): Step =
  { state: { ...s, stale: false, writing: true, write: s.write + 1, carried: normal(s), began: now },
    out: List(Save({ write: s.write + 1 })) }
```

### A write that lands becomes the saved session, and one that fails waits longer each time, up to a minute

```quint
pure def backoff(failures: int): int =
  if (failures <= 1) 2 else if (failures == 2) 4 else if (failures == 3) 8
  else if (failures == 4) 16 else if (failures == 5) 32 else 60

pure def canSaved(s: Browser, ticket: int): bool = s.writing and ticket == s.write

pure def saved(s: Browser, ticket: int, ok: bool, now: int): Browser =
  if (ok) { ...s, writing: false, kept: s.carried, failures: 0, retryAt: 0 }
  else { ...s, writing: false, stale: true, failures: if (s.failures < 6) s.failures + 1 else 6, retryAt: now + backoff(s.failures + 1) }

pure def lawTheWaitGrowsAndStopsAtAMinute(failures: int): bool =
  backoff(failures) <= backoff(failures + 1) and backoff(failures) >= 2 and backoff(failures) <= 60
```

### A private tab is never in the saved session, nor in a write

```quint
pure def alwaysAPrivateTabIsNeverSaved(s: Browser): bool =
  s.privates.forall(tab => not(s.kept.contains(tab)) and not(s.carried.contains(tab)))
```

### Nothing is written before the saved session has been read, nor while browsing data is being cleared

```quint
pure def alwaysWritesWaitForTheRead(s: Browser): bool =
  s.writing implies (s.hydrated and s.erasing != Running)
```

### A saved session that has not been read is never written over

```quint
pure def stepAnUnreadSessionIsNeverOverwritten(before: Browser, via: str, after: Browser): bool =
  (not(before.hydrated) and via != "erased") implies (after.kept.subseteq(before.kept) and before.kept.subseteq(after.kept))
```

### One write is in flight at a time

```quint
pure def stepOneWriteAtATime(before: Browser, via: str, after: Browser, out: List[Effect]): bool =
  out.every(e => match e { | Save(w) => via == "save" and not(before.writing) and w.write == after.write | _ => true })
    and after.write >= before.write
```

### A write after a failure started no sooner than its wait allowed

```quint
pure def alwaysAFailedSaveWaits(s: Browser): bool =
  (s.writing implies s.began >= s.retryAt) and s.failures >= 0 and s.failures <= 6
```

### The saved session holds no more tabs than can be open

```quint
pure def alwaysTheSavedSessionFits(s: Browser): bool =
  s.kept.size() <= maxTabs and s.carried.size() <= maxTabs
```

### A session can be saved, and a failed save can be waiting

```quint
pure def sometimesTabsAreSaved(s: Browser): bool = s.kept.size() > 1 and not(s.stale)

pure def sometimesAFailedSaveWaits(s: Browser): bool = s.failures > 1 and s.stale and not(s.writing)
```

## Story: Clear all browsing data

> As the owner, I want to clear everything the Browser kept, after
> confirming, and to keep my private tabs open.

### Clearing is asked for from the Library's history, and confirmed or cancelled

Reset browser data, under the time range for clearing history, asks for it.
Not while the saved session is being read or a write is in flight.

```quint
pure def canAskErase(s: Browser): bool =
  s.erasing == Kept and s.restore.status != R::Loading and not(s.writing)

pure def askErase(s: Browser): Browser = { ...s, erasing: Asked, layer: Uncovered }

pure def canCancelErase(s: Browser): bool = s.erasing == Asked

pure def cancelErase(s: Browser): Browser = { ...s, erasing: Kept }

pure def canConfirmErase(s: Browser): bool =
  s.erasing == Asked and s.restore.status != R::Loading and not(s.writing)

pure def confirmErase(s: Browser): Step = { state: { ...s, erasing: Running }, out: List(Erase) }
```

### Cleared data takes every normal tab and the saved session with it, and keeps the private tabs

If the tab shown was a normal one, a new tab is shown in its place. The
agent's tab goes with the rest. A clearing that fails changes nothing.

```quint
pure def canErased(s: Browser): bool = s.erasing == Running

pure def erased(s: Browser, ok: bool): Step =
  val stays = s.privates.contains(s.selected)
  val fresh = s.issued + 1
  if (not(ok)) { state: { ...s, erasing: Kept }, out: List() }
  else {
    state: { ...s, erasing: Kept, kept: Set(), carried: Set(), hydrated: true, stale: false, agent: 0,
      open: if (stays) s.open.intersect(s.privates) else s.open.intersect(s.privates).union(Set(fresh)), issued: if (stays) s.issued else fresh,
      selected: if (stays) s.selected else fresh,
      native: s.native.intersect(s.privates), untouched: false },
    out: List(),
  }
```

### Clearing waits for the writer, and the saved session is not read while clearing is asked for or under way

```quint
pure def alwaysClearingWaitsForTheWriter(s: Browser): bool =
  (s.erasing == Running implies not(s.writing)) and (s.restore.status == R::Loading implies s.erasing == Kept)
```

### Clearing ends

```quint
pure def leadsToClearingEnds(s: Browser, later: Browser): bool = s.erasing == Running implies later.erasing != Running

pure val fair_erased = "weak"
```

### Private tabs can outlive a clearing

```quint
pure def sometimesPrivateTabsOutliveAClearing(s: Browser): bool =
  s.privates.size() > 0 and normal(s).size() == 0 and s.hydrated and s.kept.size() == 0
```

## Story: Let the agent open a page

> As the owner, I want the agent to open a page I asked for or approved
> where I would have opened it myself: in the tab I am looking at, or in a
> tab of its own when I ask for a new tab, and to close it whenever I like.

### When the agent opens a new tab, it opens one normal tab at a time for an HTTPS address without a user name or password

When a request needs a new tab, it opens one normal tab for the agent. The
request or approval comes from the approvals area or from the Browser's own
card. The native tab is created at once and leaves the owner's tab in place.

```quint
pure def canAgentOpen(s: Browser, secure: bool, userInfo: bool): bool =
  secure and not(userInfo) and steady(s) and s.agent == 0 and s.open.size() < maxTabs

pure def agentOpen(s: Browser, secure: bool, userInfo: bool): Step =
  val tab = s.issued + 1
  { state: { ...s, open: s.open.union(Set(tab)), native: s.native.union(Set(tab)), issued: tab, agent: tab, untouched: false, stale: true },
    out: List(Create({ tab: tab, kind: Normal })) }
```

### An open not asked for in a new tab loads in the normal tab the owner is looking at

Where Browser already shows a normal tab when an open from the approvals
area runs, an address the agent did not ask to put in a new tab (eliza's
`newTab`) loads in that tab as the owner's own address bar would load it,
so "go to google.com" stays in the tab in front and only "make a new tab
and go to google.com" adds one. Where Browser was not showing, so the owner
is not looking at any tab, where the tab in front is private, where the
agent asked for a new tab, or for a page from the Browser's own card, the
page opens in a new normal tab of the agent's (previous rule).

```quint
pure def opensInTabInFront(newTab: bool, browserShowing: bool, frontPrivate: bool): bool =
  not(newTab) and browserShowing and not(frontPrivate)
pure def lawANewTabNeverLoadsInTheTabInFront(browserShowing: bool, frontPrivate: bool): bool =
  not(opensInTabInFront(true, browserShowing, frontPrivate))
pure def lawTheAgentNeverLoadsInAPrivateTab(newTab: bool, browserShowing: bool): bool =
  not(opensInTabInFront(newTab, browserShowing, true))
```

### A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open

The phone
runs `browser.open-direct.v1` (eliza's `spec/browser/control.md`): a
`browser_navigate` step the agent offers as asked by the owner's whole
message runs at once, after the reply, through the same approvals path and
journal as an approved one, and a page the agent hands to this screen marked
to open at once opens with no card. Whether the message asked for that
address is the agent's grounding; the phone reads nothing of the owner's
words. Any other page, such as a link of the page or an address the agent
proposed, waits for the owner's Open on its card, in Ask Alpha or on the
Browser's card, as before. While the owner has "Ask before Alpha acts" on,
or the phone has not read that preference or is still reading or saving it
(`asksBeforeActing(WebAction)` in [Preferences](../settings/preferences.md)),
even a page the whole message asked for waits for the owner's Open on its
card. So a typed or spoken turn
declares `browser.open-direct.v1` only while such a page would open at
once, read as the turn is sent: the agent then keeps the open for review, and its card shows
in Ask Alpha for a spoken request too, from Files as from any other
screen. Every page still opens only under the rule above.

```quint
pure val directOpenCapability: str = "browser.open-direct.v1"
pure def opensWithoutCard(askedWhole: bool, asksFirst: bool): bool = askedWhole and not(asksFirst)
pure def pageOpens(askedWhole: bool, asksFirst: bool, ownerChoseOpen: bool, secure: bool, userInfo: bool): bool =
  (opensWithoutCard(askedWhole, asksFirst) or ownerChoseOpen) and secure and not(userInfo)
pure def lawAPageNotAskedWholeWaitsForTheOwner(asksFirst: bool, secure: bool, userInfo: bool): bool =
  not(pageOpens(false, asksFirst, false, secure, userInfo))
pure def lawAskingFirstWaitsForTheOwner(askedWhole: bool, secure: bool, userInfo: bool): bool =
  not(pageOpens(askedWhole, true, false, secure, userInfo))
pure def lawNoPageOpensOutsideHttps(askedWhole: bool, asksFirst: bool, ownerChoseOpen: bool, userInfo: bool): bool =
  not(pageOpens(askedWhole, asksFirst, ownerChoseOpen, false, userInfo))
```

### The agent searches, opens, switches, lists and closes tabs and moves through a tab's pages only as the owner's own taps would

The phone declares eliza's Browser controls
(`spec/browser/control.md`): a web search, tabs, the tab list, history
moves and an open in a tab of its own. Each runs through the events the
owner's own taps send. A search loads in a new normal tab of the agent's, as
a page the agent opens in a new tab does. A search of a site opens that site in such a
tab and, once its page shows, submits the words in the page's own search
field; where the page has none, or did not show in time, the same tab
searches the web for the words and the site. A new tab is an empty tab. A
switch picks the one open tab whose title or address holds the words the
owner said, leaving out filler such as "the" or "tab" and the parts every
address shares such as "www" or "com", so "wikipedia.com" names a tab on
en.wikipedia.org, and otherwise shows the tab switcher, so the owner picks
where several do and sees the open tabs where none does. The tab list is
the tab switcher. A history move is the shown tab's own Back, Forward,
Reload or Stop. Closing closes the tab shown, or the one tab
the words name.

In the signed native Browser, the command belongs to the page in front
and any tab chosen for a switch or close. An address change in either
retires the command before it runs, even if the original address returns.

A control the agent offered as asked by the owner's own words runs at once
only while a page the whole message asked for would (previous rule), so
"Ask before Alpha acts" keeps each for its card; closing a tab always waits
for the owner's approval on its card. A control the Browser cannot carry
out, because eight tabs are open or the tab has no page to go back to, is
refused: nothing changes and nothing is reported as done. A switch no open
tab matches changes no tab either: it shows the open tabs, never another
page.

```quint
type AgentControl = AgentSearch | AgentNewTab | AgentSwitch | AgentClose | AgentTabList | AgentHistory
type TabMatch = NoTabMatches | OneTabMatches | SeveralTabsMatch
type Switched = TabPicked | SwitcherShown
pure val agentControlCapabilities: List[str] =
  List("browser.search.v1", "browser.tabs.v1", "browser.tabs.show.v1", "browser.history.v1", "browser.open-new-tab.v1")
pure def controlRunsAtOnce(control: AgentControl, askedAsTyped: bool, asksFirst: bool): bool =
  control != AgentClose and askedAsTyped and not(asksFirst)
pure def switched(found: TabMatch): Switched =
  if (found == OneTabMatches) TabPicked else SwitcherShown
pure def lawClosingATabAlwaysWaitsForTheOwner(askedAsTyped: bool, asksFirst: bool): bool =
  not(controlRunsAtOnce(AgentClose, askedAsTyped, asksFirst))
pure def lawAskingFirstKeepsEveryControlForTheOwner(control: AgentControl, askedAsTyped: bool): bool =
  not(controlRunsAtOnce(control, askedAsTyped, true))
pure def lawOnlyOneMatchingTabIsPicked(found: TabMatch): bool =
  (switched(found) == TabPicked) iff (found == OneTabMatches)
```

### The agent gives its tab up when it is done

```quint
pure def canAgentDone(s: Browser): bool = s.agent != 0

pure def agentDone(s: Browser): Browser = { ...s, agent: 0 }
```

### The agent drives only an open normal tab that has a native tab

```quint
pure def alwaysTheAgentDrivesAnOpenNormalTab(s: Browser): bool =
  s.agent != 0 implies (s.native.contains(s.agent) and not(s.privates.contains(s.agent)))
```

### The agent's page never takes the owner's place

```quint
pure def stepTheAgentNeverTakesTheOwnersPlace(before: Browser, via: str, after: Browser, out: List[Effect]): bool =
  via == "agentOpen" implies after.selected == before.selected
```

### The agent can be driving a tab the owner is not on

```quint
pure def sometimesTheAgentDrivesAnotherTab(s: Browser): bool = s.agent != 0 and s.agent != s.selected
```
