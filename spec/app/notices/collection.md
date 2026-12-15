# Collection

Other apps' notifications, which Alpha collects only when the owner
consents and Android gives it the authority to: it lists them, shows their
text only with the owner's consent to previews, keeps a short history only
if asked and only for so long, and forgets everything when collecting
stops. Alpha's own notices are listed beside them as rows of its own app,
which need no listener consent: they show while their channel is on and
the phone unlocked, and dismissing one withdraws its
[delivery](./posting.md). The listing is a kit [read](../../kit/read.md), so an answer to
an older listing is never shown, and listener access is a kit
[permission](../../kit/permission.md) that only Android's Settings grants.
Asking Alpha about one of these rows is a [notice tap](./index.md) from the
shade. Who is signed in comes from the account area.

## Story: Let Alpha see my notifications

> As the owner, I want Alpha to read other apps' notifications only while I
> have turned collection on, chosen the app, and Android allows it, and to
> forget them when any of that stops.

### Collection holds whose consent it is, the consent, the app chosen, Android's listener access, the phone's lock, the listing, the rows shown, Alpha's own rows and the history kept since a time

```quint
import read as R from "../../kit/read"
import permission as K from "../../kit/permission"
import operation as O from "../approvals/operation"
import review as V from "../../kit/review"

type Act = Listing | Open | Dismiss | ClearAll | OpenSettings | DismissOwn | ReadPolicy | ApplyPolicy | ReadPolicyApps | ReadPolicyHistory
type Effect = { act: Act, ticket: int }
type Collection = {
  owner: int, on: bool, preview: bool, keep: bool, paused: bool, chosen: bool,
  access: K::Permission, locked: bool,
  listing: R::Read, rows: int, previews: bool, kept: int, keptSince: int, own: int, panel: PolicyPanel,
}
type Listed = { state: Collection, out: List[Effect] }

pure val maxKept = 20
pure val historyAge = 100

pure val initial: Collection = {
  owner: 0, on: false, preview: false, keep: false, paused: false, chosen: false,
  access: K::unasked, locked: false,
  listing: R::unread, rows: 0, previews: false, kept: 0, keptSince: 0, own: 0, panel: initialPanel,
}

pure val ticketValues = Set(1, 2, 3, 4)
pure val rowsValues = Set(0, 1, 3)
pure val atValues = Set(0, 50, 150)
pure val nowValues = Set(0, 50, 150, 250)
pure val signedInValues = Set(1, 2)
pure val weight_listed = 3
pure val weight_consent = 2
```

### Collection is active only while it is on and not paused, Android allows it and the app is chosen

```quint
pure def active(c: Collection): bool = c.on and not(c.paused) and K::allows(c.access) and c.chosen
```

### Any change of consent or authority drops the rows shown, asks for a new listing when collection is active, and forgets the history when it is not

A listing asked before the change can no longer be answered.

```quint
pure def fenced(asked: R::Read, c: Collection): Listed =
  val live = active(c) and not(c.locked)
  val listing = if (live) R::ask(asked) else { ...asked, status: R::Idle }
  { state: { ...c, listing: listing, rows: 0, previews: false, kept: if (active(c) and c.keep) c.kept else 0 },
    out: if (live) List({ act: Listing, ticket: listing.ticket }) else List() }
```

### Only the owner signed in turns collection, previews and history on or off; previews and history need collection on

```quint
pure def canConsent(c: Collection, on: bool, preview: bool, keep: bool, signedIn: int, by: O::Actor): bool =
  by == O::Owner and signedIn == c.owner and signedIn > 0 and ((preview or keep) implies on)

pure def consent(c: Collection, on: bool, preview: bool, keep: bool, signedIn: int, by: O::Actor): Listed =
  fenced(c.listing, { ...c, on: on, preview: preview, keep: keep })

pure def lawOnlyTheOwnerConsents(c: Collection, on: bool, preview: bool, keep: bool, signedIn: int, who: O::Actor): bool =
  (who != O::Owner or signedIn != c.owner) implies not(canConsent(c, on, preview, keep, signedIn, who))
```

### The owner pauses and resumes collection, and chooses the app to collect from

```quint
pure def canPause(c: Collection, paused: bool, by: O::Actor): bool = by == O::Owner and c.paused != paused

pure def pause(c: Collection, paused: bool, by: O::Actor): Listed = fenced(c.listing, { ...c, paused: paused })

pure def canChoose(c: Collection, by: O::Actor): bool = by == O::Owner and not(c.chosen)

pure def choose(c: Collection, by: O::Actor): Listed = fenced(c.listing, { ...c, chosen: true })
```

### Alpha never grants listener access itself: Android grants it, by the image's default or in its Settings, which Alpha opens for the owner

On Alpha's own image Android grants it at first boot, and the owner can
turn it off in Android's Settings; anywhere else, and after the owner turned
it off, Alpha only opens that page.

```quint
pure def canOpenSettings(c: Collection, by: O::Actor): bool = by == O::Owner and not(K::allows(c.access))

pure def openSettings(c: Collection, by: O::Actor): Listed =
  { state: { ...c, access: K::ask(c.access) }, out: List({ act: OpenSettings, ticket: c.listing.ticket }) }
```

### The phone says what Android allows, and whether the chosen app is still signed the same for this user; one that changed must be chosen again

```quint
pure def canObserve(c: Collection, by: O::Actor): bool = by == O::Phone

pure def observe(c: Collection, grant: K::Grant, sameSigner: bool, by: O::Actor): Listed =
  fenced(c.listing, { ...c, access: K::observe(c.access, grant), chosen: c.chosen and sameSigner })
```

### The phone says when it locks, and a locked phone shows no rows

The lock hides the history as well as the current rows, even when the
owner chose to keep history. Unlocking asks for a new listing. It never
restores an unfinished action from the previous one.

```quint
pure def canLock(c: Collection, locked: bool, by: O::Actor): bool = by == O::Phone and c.locked != locked

pure def lock(c: Collection, locked: bool, by: O::Actor): Listed =
  fenced(c.listing, { ...c, locked: locked, own: if (locked) 0 else c.own })
```

### Only the newest listing is shown, while collection is active and the phone unlocked; its text only with consent to previews and never for a secret notification; a listing can fail

The history keeps what was listed, up to twenty, only with consent to it,
dated from the time the oldest it keeps was listed.

```quint
pure def canListed(c: Collection, ticket: int, rows: int, by: O::Actor): bool =
  by == O::Phone and R::canAnswer(c.listing, ticket) and active(c) and not(c.locked) and rows >= 0

pure def listed(c: Collection, ticket: int, ok: bool, rows: int, secret: bool, at: int, by: O::Actor): Collection =
  val shown = if (ok) rows else 0
  val total = c.kept + shown
  { ...c, listing: R::answer(c.listing, ok), rows: shown, previews: c.preview and not(secret) and shown > 0,
    kept: if (not(c.keep)) 0 else if (total > maxKept) maxKept else total,
    keptSince: if (c.kept == 0) at else c.keptSince }
```

### History older than its limit is forgotten

```quint
pure def canForget(c: Collection, now: int, by: O::Actor): bool = by == O::Phone and c.kept > 0 and now >= c.keptSince + historyAge

pure def forget(c: Collection, now: int, by: O::Actor): Collection = { ...c, kept: 0 }

pure def leadsToOldHistoryIsForgotten(c: Collection, later: Collection): bool =
  c.kept > 0 implies (later.kept == 0 or later.keptSince != c.keptSince)

pure val fair_forget = "weak"
```

### Rows are shown only while collection is active and the phone unlocked

```quint
pure def alwaysRowsNeedAuthority(c: Collection): bool =
  (c.rows > 0 implies (active(c) and not(c.locked))) and c.rows >= 0
```

### Text is shown only with consent to previews

```quint
pure def alwaysAPreviewNeedsConsent(c: Collection): bool = c.previews implies (c.preview and c.rows > 0)
```

### When collection stops, nothing collected is kept

```quint
pure def alwaysClearedWhenCollectionStops(c: Collection): bool =
  (not(active(c)) implies c.kept == 0) and (c.kept > 0 implies c.keep) and 0 <= c.kept and c.kept <= maxKept
```

### Rows appear only from a listing, and an app is collected from again only once the owner chooses it

```quint
pure def stepRowsComeFromAListing(before: Collection, via: str, after: Collection): bool =
  ((after.rows > before.rows or after.kept > before.kept) implies via == "listed")
    and ((after.chosen and not(before.chosen)) implies via == "choose")
```

### The native digest respects the owner's per-app summary choices

The overlay checks each unread item's source against the choices in
Settings for the same unlocked profile. Notices relayed by Core must also
pass the check for Core. A snooze receipt grouped by Alpha Reminders
still needs permission for Reminders when Core omits the reminder ID.
Its group starts with `alpha-reminder:` followed by the item key. A
reminder category alone does not identify the app.
The overlay asks once per distinct package and
shares no title, route or message body with Settings. A missing or
ambiguous decision withholds the digest. Changing the preference clears
the displayed results and invalidates any lookup still in flight.
Verification codes, including grouped digits, and private device-linking
addresses stay out of message previews and suggestions. A code can mix
letters and digits, even when the verification label and the code appear
on different lines. Messages checks the displayed sender with each
message or digest preview and also checks adjacent messages together.
When only the combination reveals a private alert, neither part appears
in the notification. The original conversation stays available to the
owner in Messages, without suggestions, screen controls or shared context.
An ordinary tracking reference or discount code alone does not identify
a verification request. Standalone Signal, Slack
and Telegram apply the same protection before offering screen controls
for an open conversation or sharing its context. A matching participant
name or message prevents the phone from sending a reply suggestion
request to the agent.
Payment, withdrawal, deposit and balance alerts stay private, including
multi-digit amounts, currency symbols and negative balances. Time spent
on an activity does not by itself identify a payment. Native Messages,
Signal, Slack and Telegram withhold the conversation's screen controls,
context and reply requests when the sender or conversation contains
one of these alerts. Messages keeps the alert out of notification titles
and previews without counting it as a verification code.

Settings edits the latest exclusions, including any saved in another
window. Only the named app changes. A switch can change its app's
exclusion only while summaries are on, the current list offers that
switch and the write succeeds. Refresh keeps the previous rows in
place without accepting edits until the phone returns the current list.

```quint
pure def digestRowAllowed(policyFresh: bool, unlocked: bool, coreAllowed: bool, sourcesAllowed: bool, sensitive: bool): bool =
  policyFresh and unlocked and coreAllowed and sourcesAllowed and not(sensitive)
pure def lawNativeDigestHonorsExclusions(policyFresh: bool, unlocked: bool, coreAllowed: bool, sourcesAllowed: bool, sensitive: bool): bool =
  (not(policyFresh) or not(unlocked) or not(coreAllowed) or not(sourcesAllowed) or sensitive) implies
    not(digestRowAllowed(policyFresh, unlocked, coreAllowed, sourcesAllowed, sensitive))

pure def digestExclusionsAfter(saved: Set[str], app: str, summariesOn: bool, offered: bool, stored: bool, allow: bool): Set[str] =
  if (not(summariesOn and offered and stored) or app == "") saved
  else if (allow) saved.exclude(Set(app)) else saved.union(Set(app))
pure def lawDigestEditsPreserveOtherApps(saved: Set[str], app: str, other: str, summariesOn: bool, offered: bool, stored: bool, allow: bool): bool =
  val after = digestExclusionsAfter(saved, app, summariesOn, offered, stored, allow)
  (app != other) implies (after.contains(other) == saved.contains(other))
pure def lawDigestChangesNeedAnEditableSavedChoice(saved: Set[str], app: str, summariesOn: bool, offered: bool, stored: bool, allow: bool): bool =
  val after = digestExclusionsAfter(saved, app, summariesOn, offered, stored, allow)
  if (summariesOn and offered and stored and app != "") not(after.contains(app)) == allow
  else after.subseteq(saved) and saved.subseteq(after)
```

### A secret notification's text is never shown

```quint
pure def lawASecretIsNeverPreviewed(ticket: int, rows: int, at: int): bool =
  val c = { ...initial, owner: 1, on: true, preview: true, chosen: true, access: K::observe(K::unasked, K::Granted),
    listing: { status: R::Loading, ticket: ticket } }
  not(listed(c, ticket, true, rows, true, at, O::Phone).previews)
```

### Rows can show with their text, without it, the history can be kept while the phone is locked, a listing can fail, and an app can need choosing again

```quint
pure def sometimesPreviews(c: Collection): bool = c.previews

pure def sometimesRowsWithoutText(c: Collection): bool = c.rows > 0 and not(c.previews)

pure def sometimesKeptWhileLocked(c: Collection): bool = c.locked and c.kept > 0

pure def sometimesListingFailed(c: Collection): bool = c.listing.status == R::Failed and active(c)

pure def sometimesChooseAgain(c: Collection): bool = c.on and K::allows(c.access) and not(c.chosen) and c.listing.ticket > 0

pure def sometimesPausedAndForgotten(c: Collection): bool = c.paused and c.on and c.keep and c.kept == 0

pure def sometimesNeedsSettings(c: Collection): bool = K::needsSettings(c.access) and c.on
```

## Story: Act on another app's notification

> As the owner, I want to open or dismiss a notification from Alpha the way
> its own app would, and never have Alpha open something that is not that
> app's own.

### A row is opened only through its own app, never when it is secret, and only while the phone is unlocked

Open, Dismiss and Ask Alpha require the same row in the current listing.
A new listing retires the previous buttons even if an app reuses an
identifier. A missing selection never acts on the first row. A secret
row cannot offer Ask Alpha. With previews off a review omits the body.

```quint
pure def currentShadeRow(c: Collection, ticket: int, present: bool): bool =
  present and c.rows > 0 and not(c.locked) and c.listing.status == R::Loaded and ticket == c.listing.ticket

pure def lawRetiredRowsHaveNoActions(c: Collection, ticket: int, present: bool): bool =
  (not(present) or ticket != c.listing.ticket or c.locked or c.rows == 0) implies
    not(currentShadeRow(c, ticket, present))


pure def canOpen(c: Collection, owned: bool, secret: bool, by: O::Actor): bool =
  by == O::Owner and c.rows > 0 and not(c.locked) and owned and not(secret)

pure def open(c: Collection, owned: bool, secret: bool, by: O::Actor): Listed = { state: c, out: List({ act: Open, ticket: c.listing.ticket }) }
```

### A row its app lets be cleared can be dismissed, and Clear all dismisses every row, each against the listing shown, never while locked

Clear all acts on the listing the owner reviewed. A stale press does
nothing, even if the new list has the same number of notifications.

```quint
pure def canDismiss(c: Collection, clearable: bool, by: O::Actor): bool = by == O::Owner and c.rows > 0 and not(c.locked) and clearable

pure def dismiss(c: Collection, clearable: bool, by: O::Actor): Listed =
  { state: { ...c, rows: c.rows - 1, previews: c.previews and c.rows > 1 }, out: List({ act: Dismiss, ticket: c.listing.ticket }) }

pure def canClearAll(c: Collection, by: O::Actor): bool = by == O::Owner and c.rows > 0 and not(c.locked)

pure def clearAll(c: Collection, by: O::Actor): Listed =
  { state: { ...c, rows: 0, previews: false }, out: List({ act: ClearAll, ticket: c.listing.ticket }) }
```

### Clear all leaves what dismissing each row in turn leaves

```quint
pure def lawClearAllIsEachDismissedInTurn(ticket: int): bool =
  val c = { ...initial, owner: 1, on: true, preview: true, chosen: true, access: K::observe(K::unasked, K::Granted),
    listing: { status: R::Loaded, ticket: ticket }, rows: 2, previews: true }
  clearAll(c, O::Owner).state == dismiss(dismiss(c, true, O::Owner).state, true, O::Owner).state
```

### The owner can clear the history

```quint
pure def canClearHistory(c: Collection, by: O::Actor): bool = by == O::Owner and c.kept > 0

pure def clearHistory(c: Collection, by: O::Actor): Collection = { ...c, kept: 0 }
```

### Nothing is opened or dismissed without a row on an unlocked phone, and each act names the listing shown

```quint
pure def stepActingNeedsARow(before: Collection, via: str, after: Collection, out: List[Effect]): bool =
  out.every(e => if (e.act == Listing) e.ticket == after.listing.ticket
    else if (e.act == OpenSettings) via == "openSettings"
    else if (e.act == DismissOwn) via == "dismissOwn" and before.own > 0 and not(before.locked)
    else if (e.act == ReadPolicy or e.act == ApplyPolicy or e.act == ReadPolicyApps or e.act == ReadPolicyHistory)
      e.ticket == after.panel.serial
    else before.rows > 0 and not(before.locked) and active(before) and e.ticket == before.listing.ticket)
    and out.length() <= 1
```

### Every row can be cleared at once

```quint
pure def sometimesAllCleared(c: Collection): bool = c.rows == 0 and c.kept > 0 and not(c.locked)
```

## Story: See and dismiss Alpha's own notices

> As the owner, I want Alpha's own notices listed with the others whether
> or not I let Alpha read other apps, and to dismiss them the same way.

### The phone lists Alpha's own notices still out while their channel is on and the phone unlocked, whatever the listener consent

An answer belongs to the owner for whom the phone requested it.
Each row needs a unique identifier in that answer. A duplicate cannot
withdraw two entries for one dismissal. Even when an identifier is
reused, an old button cannot spend its replacement.

In the split build, the phone keeps active notification rows in the
Android shade. A signed app, including Settings, cannot request those
rows through the general Core plugin bridge. The same rule protects
Android notification keys, posting tags and mirrored rows. Settings
still lets the owner review collection choices and text-free history.

```quint
pure def canShowOwn(c: Collection, rows: int, by: O::Actor): bool = by == O::Phone and rows >= 0

pure def showOwn(c: Collection, rows: int, channel: bool, by: O::Actor): Collection =
  { ...c, own: if (channel and not(c.locked)) rows else 0 }
```

### An own notice is dismissed only on an unlocked phone, which withdraws its delivery

The lock is checked in the same step that dismisses it. The dismissal
names one of Alpha's listed rows. A repeated tap on a row already removed
cannot dismiss another row or decrease the count again.

```quint
pure def canDismissOwn(c: Collection, by: O::Actor): bool = by == O::Owner and c.own > 0 and not(c.locked)

pure def dismissOwn(c: Collection, by: O::Actor): Listed =
  { state: { ...c, own: c.own - 1 }, out: List({ act: DismissOwn, ticket: c.listing.ticket }) }
```

### Alpha's own rows need no listener consent, and show only while the phone is unlocked

```quint
pure def alwaysOwnRowsNeedNoListenerConsent(c: Collection): bool = c.own >= 0 and (c.own > 0 implies not(c.locked))
```

### Own rows can show while collection is off

```quint
pure def sometimesOwnRowsWithoutConsent(c: Collection): bool = c.own > 0 and not(active(c))
```

## Story: Change owner or restart while collecting

> As the owner, I want what Alpha collected for me never shown to someone
> else, and my consent to survive a restart.

### Changing owner forgets everything collected, the consent, which is the new owner's to give, and the own rows of the owner before

```quint
pure def canSwitchOwner(c: Collection, signedIn: int, by: O::Actor): bool = by == O::Phone and signedIn != c.owner

pure def switchOwner(c: Collection, signedIn: int, by: O::Actor): Listed =
  fenced(c.listing, { ...c, owner: signedIn, on: false, preview: false, keep: false, paused: false, chosen: false, own: 0, panel: { ...initialPanel, serial: c.panel.serial } })
```

### A restart keeps the consent and the history, drops the rows shown, Alpha's own included until the phone lists them again, and asks for a new listing

```quint
pure def canRestart(c: Collection, by: O::Actor): bool = by == O::Phone

pure def restart(c: Collection, by: O::Actor): Listed = fenced(c.listing, { ...c, own: 0, panel: { ...initialPanel, serial: c.panel.serial } })

pure def stepARestartKeepsTheConsent(before: Collection, via: str, after: Collection): bool =
  (via == "restart" implies
    (after.on == before.on and after.preview == before.preview and after.keep == before.keep and after.chosen == before.chosen
      and after.rows == 0 and after.own == 0 and after.kept == before.kept))
    and (via == "switchOwner" implies (not(after.on) and after.kept == 0 and after.rows == 0 and after.own == 0))
```

## Story: Manage collection in Settings

> As the owner, I want to choose which apps Alpha may collect from and
> which may show previews, and decide whether to keep a short history
> without notification text. In native Settings I review the exact change
> before enabling collection, previews or history, resuming collection,
> or clearing history. Leaving or changing accounts cancels that review.

### A Settings visit holds the native policy revision, app choices and text-free history

In the split build, only Settings and Core may read the selected apps,
their preview choices or the local history. The phone checks the caller
and unlock state before the read. It discards a reply if the owner visit
ends or the phone locks before delivery.

These are what Android reported for the current owner, not permission
Alpha can grant itself. Android alone grants listener access, verifies
the current signer for each chosen app and stores the policy. History in
Settings has only the app, event, and time, with at most 100 events from
the last 24 hours. It is not shared with Ask Alpha.

```quint
type PolicyApp = { packageName: str, label: str, available: bool, preview: bool }
type PolicyChoice = { packageName: str, label: str }
type PolicyHistoryRow = { id: str, appLabel: str, at: int, word: str }
type PolicyReport = { revision: str, enabled: bool, paused: bool, access: bool, connected: bool,
  history: bool, historyUnavailable: bool, apps: List[PolicyApp] }
type PolicyCommand = NoPolicyChange | EnableCollection | DisableCollection | ResumeCollection | AddApp | RemoveApp | EnablePreview | DisablePreview | EnableHistory | DisableHistory | ClearPolicyHistory
type PolicySelection = { command: PolicyCommand, packageName: str }
type PolicyPhase = PolicyAway | PolicyReading | PolicyReady | PolicyApplying | PolicyChoosing | PolicyHistoryReading | PolicyUnavailable
type PolicyPanel = {
  here: bool, serial: int, phase: PolicyPhase, report: PolicyReport,
  review: V::Review, selection: PolicySelection, choices: List[PolicyChoice],
  history: List[PolicyHistoryRow], choosing: bool, viewing: bool, failed: bool,
}

pure val noPolicy: PolicyReport = { revision: "", enabled: false, paused: false, access: false, connected: false,
  history: false, historyUnavailable: false, apps: List() }
pure val noSelection: PolicySelection = { command: NoPolicyChange, packageName: "" }
pure val initialPanel: PolicyPanel = { here: false, serial: 0, phase: PolicyAway, report: noPolicy, review: V::unreviewed,
  selection: noSelection, choices: List(), history: List(), choosing: false, viewing: false, failed: false }

pure def policyRequest(phase: PolicyPhase, act: Act, c: Collection): Listed =
  val serial = c.panel.serial + 1
  { state: { ...c, panel: { ...c.panel, serial: serial, phase: phase, failed: false } },
    out: List({ act: act, ticket: serial }) }

pure def policyReady(c: Collection): bool =
  c.panel.here and c.panel.phase == PolicyReady and c.panel.report.revision != ""
```

### Opening Settings reads the current policy and leaving retires every review and read

Alpha retires a visit when it is covered, leaves the foreground or changes
owner. A return reads a fresh policy. Neither an old read nor an unknown
outcome is displayed as a policy change. The separate Android Settings
app accepts a complete reply with a nonblank revision. A failed or
incomplete read leaves the switches unavailable until a fresh read.
The history view shows only the app, event and time. The listener checks
the current owner and the reviewed revision when applying a change.

```quint
pure def canPolicyVisit(c: Collection, here: bool, by: O::Actor): bool = by == O::Phone and here != c.panel.here

pure def policyVisit(c: Collection, here: bool, by: O::Actor): Listed =
  val panel = { ...initialPanel, here: here, serial: c.panel.serial }
  if (here) policyRequest(PolicyReading, ReadPolicy, { ...c, panel: panel })
  else { state: { ...c, panel: panel }, out: List() }

pure def canPolicyReported(c: Collection, ticket: int, report: PolicyReport, failed: bool, by: O::Actor): bool =
  by == O::Phone and c.panel.here and ticket == c.panel.serial and (c.panel.phase == PolicyReading or c.panel.phase == PolicyApplying)

pure def policyReported(c: Collection, ticket: int, report: PolicyReport, failed: bool, by: O::Actor): Collection =
  { ...c, panel: { ...c.panel, phase: if (report.revision == "") PolicyUnavailable else PolicyReady,
    report: report, review: V::dismiss(V::revise(c.panel.review)), selection: noSelection, failed: failed,
    choices: List(), history: List(), choosing: false, viewing: false } }

pure def canPolicyRefresh(c: Collection, by: O::Actor): bool =
  by == O::Owner and (policyReady(c) or (c.panel.here and c.panel.phase == PolicyUnavailable))

pure def policyRefresh(c: Collection, by: O::Actor): Listed = policyRequest(PolicyReading, ReadPolicy,
  { ...c, panel: { ...c.panel, review: V::dismiss(V::revise(c.panel.review)), selection: noSelection } })

pure val samplePolicy: PolicyReport = { ...noPolicy, revision: "first" }
pure val reportValues = Set(noPolicy, samplePolicy, { ...samplePolicy, enabled: true, paused: true, access: true },
  { ...samplePolicy, enabled: true, history: true, apps: List({ packageName: "test.app", label: "Test app", available: true, preview: false }) })
pure val packageNameValues = Set("", "test.app")
```

### Enabling collection, resuming, enabling previews, keeping history and clearing it take an exact review

Selecting an app starts with previews off. Turning a setting off, or removing an
app, applies only to the same policy revision. A signature change prevents
previewing that app. Clearing history uses the same owner and revision as
the review.

```quint
pure def needsPolicyReview(command: PolicyCommand): bool =
  command == EnableCollection or command == ResumeCollection or command == EnablePreview
  or command == EnableHistory or command == ClearPolicyHistory

pure def policyAllows(command: PolicyCommand, packageName: str, c: Collection): bool =
  val p = c.panel.report
  val selected = p.apps.some(a => a.packageName == packageName)
  match command {
    | NoPolicyChange => false
    | EnableCollection => not(p.enabled)
    | DisableCollection => p.enabled
    | ResumeCollection => p.enabled and p.paused
    | AddApp => not(selected) and c.panel.choosing and c.panel.choices.some(a => a.packageName == packageName)
    | RemoveApp => selected
    | EnablePreview => p.enabled and p.apps.some(a => a.packageName == packageName and a.available and not(a.preview))
    | DisablePreview => p.apps.some(a => a.packageName == packageName and a.preview)
    | EnableHistory => p.enabled and not(p.history)
    | DisableHistory => p.history
    | ClearPolicyHistory => p.history or p.historyUnavailable
  }

pure def canPolicyChoose(c: Collection, command: PolicyCommand, packageName: str, by: O::Actor): bool =
  by == O::Owner and policyReady(c) and policyAllows(command, packageName, c) and not(c.panel.review.showing)

pure def policyChoose(c: Collection, command: PolicyCommand, packageName: str, by: O::Actor): Listed =
  val panel = { ...c.panel, selection: { command: command, packageName: packageName } }
  if (needsPolicyReview(command)) { state: { ...c, panel: { ...panel, review: V::present(panel.review) } }, out: List() }
  else policyRequest(PolicyApplying, ApplyPolicy, { ...c, panel: panel })

pure def canPolicyCancel(c: Collection, by: O::Actor): bool = by == O::Owner and c.panel.review.showing

pure def policyCancel(c: Collection, by: O::Actor): Collection =
  { ...c, panel: { ...c.panel, review: V::dismiss(c.panel.review), selection: noSelection } }

pure def canPolicyConfirm(c: Collection, by: O::Actor): bool =
  by == O::Owner and policyReady(c) and V::canConfirm(c.panel.review)
    and policyAllows(c.panel.selection.command, c.panel.selection.packageName, c)

pure def policyConfirm(c: Collection, by: O::Actor): Listed = policyRequest(PolicyApplying, ApplyPolicy,
  { ...c, panel: { ...c.panel, review: V::confirm(c.panel.review) } })
```

### Policy choices and history come from Android, only during this visit

```quint
pure def canPolicyFindApps(c: Collection, by: O::Actor): bool = by == O::Owner and policyReady(c) and not(c.panel.review.showing)

pure def policyFindApps(c: Collection, by: O::Actor): Listed =
  if (c.panel.choosing) { state: { ...c, panel: { ...c.panel, choosing: false, choices: List() } }, out: List() }
  else policyRequest(PolicyChoosing, ReadPolicyApps, c)

pure def canPolicyApps(c: Collection, ticket: int, choices: List[PolicyChoice], failed: bool, by: O::Actor): bool =
  by == O::Phone and c.panel.here and c.panel.phase == PolicyChoosing and ticket == c.panel.serial

pure def policyApps(c: Collection, ticket: int, choices: List[PolicyChoice], failed: bool, by: O::Actor): Collection =
  { ...c, panel: { ...c.panel, phase: PolicyReady, choices: choices, choosing: not(failed), failed: failed } }

pure def canPolicyReadHistory(c: Collection, by: O::Actor): bool =
  by == O::Owner and policyReady(c) and c.panel.report.history and not(c.panel.review.showing)

pure def policyReadHistory(c: Collection, by: O::Actor): Listed = policyRequest(PolicyHistoryReading, ReadPolicyHistory, c)

pure def canPolicyHistory(c: Collection, ticket: int, history: List[PolicyHistoryRow], failed: bool, by: O::Actor): bool =
  by == O::Phone and c.panel.here and c.panel.phase == PolicyHistoryReading and ticket == c.panel.serial

pure def policyHistory(c: Collection, ticket: int, history: List[PolicyHistoryRow], failed: bool, by: O::Actor): Collection =
  { ...c, panel: { ...c.panel, phase: PolicyReady, viewing: not(failed), history: history, failed: failed } }

pure val choicesValues = Set(List(), List({ packageName: "test.app", label: "Test app" }))
pure val historyValues = Set(List(), List({ id: "entry", appLabel: "Test app", at: 50, word: "arrived" }))
```

### A retired collection visit keeps neither a policy, a review nor any rows

```quint
pure def alwaysRetiredPolicyIsEmpty(c: Collection): bool =
  c.panel.here or (c.panel.report.revision == "" and not(c.panel.review.showing)
    and c.panel.choices.length() == 0 and c.panel.history.length() == 0)

pure def stepPolicyNeedsTheShownReview(before: Collection, via: str, after: Collection, out: List[Effect]): bool =
  out.every(requested => requested.act != ApplyPolicy or
    (via == "policyConfirm" and V::canConfirm(before.panel.review) or
      via == "policyChoose" and not(needsPolicyReview(after.panel.selection.command))))
```
