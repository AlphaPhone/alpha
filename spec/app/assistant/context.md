# Turn context

What a turn tells the agent about the phone besides the screen the
[conversation](./index.md) tells it: the phone's last known location, the
page open in Browser, a reviewed email or selected voice-note transcript flag,
the assistant overlay height, what Maps shows, the time zone, the phone actions this
phone can carry out, and whether the owner's words go to a hosted model.
Eliza encodes the turn context (`encodeTurnContext` of
`@elizaos/agent`) and drops what a peer does not declare; no wire
shape is restated here. The location is read through eliza's location
bridge, and the network answer through Alpha's network-location plugin,
only on a phone and only while "Location for Alpha" is on in Settings'
privacy page and Android allows it; Ask Alpha never asks for the
permission itself.

## Story: Let my agent know where I am when I allow it

> As the owner, I want my ordinary chats to carry my last known location
> while Location for Alpha is on, indoors too, so that "near me" works
> whenever the phone knows where I am. My messages and app switches must
> go ahead immediately even when the phone has yet to answer. I want the
> position gone the moment I turn it off.

### The locator holds whether the owner allows it, the time last told, the last GPS fix and the last network answer, each read once under its ticket, and when each may be read again

The locator checks Android's permission without prompting. Only the newest
check can authorize a turn. Times are Alpha's, in milliseconds. A missing
fix or answer is at -1.
Location for Alpha is on until the owner turns it off.

```quint
import read as R from "../../kit/read"
import permission as P from "../../kit/permission"
import shell as S from "../shell"

type Locator = {
  enabled: bool, permission: P::Permission, access: R::Read, clock: int,
  gps: R::Read, gpsAt: int, gpsNext: int, network: R::Read, networkAt: int, networkNext: int,
}

pure val initial: Locator = {
  enabled: true, permission: P::unasked, access: R::unread, clock: 0,
  gps: R::unread, gpsAt: -1, gpsNext: 0, network: R::unread, networkAt: -1, networkNext: 0,
}

pure val reuseMs = 300000
pure val retryMs = 120000
pure val sendableMs = 1800000
pure val networkReuseMs = 900000
pure val networkUnchangedMs = 3600000
pure val networkRetryMs = 120000

pure def allowed(l: Locator): bool = l.enabled and P::allows(l.permission)

pure def gpsCurrent(l: Locator, now: int): bool = l.gpsAt >= 0 and now - l.gpsAt <= sendableMs

pure def networkCurrent(l: Locator, now: int): bool = l.networkAt >= 0 and now - l.networkAt <= networkUnchangedMs

pure def located(l: Locator, now: int): bool = gpsCurrent(l, now) or networkCurrent(l, now)
```

### What the locator needs done outside comes back as an answer naming its ticket

A permission check, a GPS read and a lookup of the visible Wi-Fi access points and cell
towers. Only their identities and signal leave the phone, never network
names.

```quint
type Effect = CheckPermission({ ticket: int, warm: bool }) | ReadFix({ ticket: int }) | LookUp({ ticket: int })
type Moved = { state: Locator, out: List[Effect] }
```

### What the simulator tries

```quint
pure val nowValues = Set(0, 100000, 400000, 2000000, 4000000)
pure val takenValues = Set(-1, 0, 100000, 350000)
pure val ticketValues = Set(1, 2, 3)
pure val lValues = Set(initial)
  .union(Set({ ...initial, permission: P::observe(P::unasked, P::Granted), access: R::answer(R::ask(R::unread), true), clock: 2000000, gpsAt: 0 }))
  .union(Set({ ...initial, permission: P::observe(P::unasked, P::Granted), access: R::answer(R::ask(R::unread), true), clock: 100000, gpsAt: 100000, gpsNext: 400000 }))
  .union(Set({ ...initial, permission: P::observe(P::unasked, P::Granted), access: R::answer(R::ask(R::unread), true), clock: 4000000, networkAt: 350000 }))
```

### Turning Location for Alpha off, or Android taking the permission away, forgets every fix and answer, and leaves what was being read behind

```quint
pure def forgetting(l: Locator): Locator =
  { ...l, gps: R::drop(l.gps), gpsAt: -1, gpsNext: 0, network: R::drop(l.network), networkAt: -1, networkNext: 0 }

pure def canToggle(l: Locator, on: bool): bool = on != l.enabled

pure def toggle(l: Locator, on: bool): Locator =
  if (on) { ...l, enabled: true }
  else forgetting({ ...l, enabled: false, permission: P::unasked, access: R::drop(l.access) })

pure def canCheckPermission(l: Locator, warm: bool): bool = l.enabled

pure def checkPermission(l: Locator, warm: bool): Moved =
  val access = R::ask(l.access)
  { state: { ...l, access: access }, out: List(CheckPermission({ ticket: access.ticket, warm: warm })) }

pure def canPermit(l: Locator, ticket: int, grant: P::Grant): bool = l.enabled and R::canAnswer(l.access, ticket)

pure def permit(l: Locator, ticket: int, grant: P::Grant): Locator =
  val seen = { ...l, permission: P::observe(l.permission, grant), access: R::answer(l.access, true) }
  if (not(allowed(seen)) or (l.permission.grant == P::Granted and grant == P::Limited)) forgetting(seen) else seen
```

### Rough location is enough: a GPS read happens at most every five minutes, and an empty or failed one waits two minutes

```quint
pure def canRead(l: Locator, now: int): bool =
  allowed(l) and now >= l.clock and now >= l.gpsNext and l.gps.status != R::Loading

pure def read(l: Locator, now: int): Moved =
  val gps = R::ask(l.gps)
  { state: { ...l, clock: now, gps: gps, gpsNext: now + retryMs }, out: List(ReadFix({ ticket: gps.ticket })) }

pure def canFixed(l: Locator, ticket: int, ok: bool, taken: int, now: int): bool =
  R::canAnswer(l.gps, ticket) and now >= l.clock and (ok implies (taken >= 0 and taken <= now and now - taken <= reuseMs))

pure def fixed(l: Locator, ticket: int, ok: bool, taken: int, now: int): Locator =
  if (ok) { ...l, clock: now, gps: R::answer(l.gps, true), gpsAt: taken, gpsNext: now + reuseMs }
  else { ...l, clock: now, gps: R::answer(l.gps, false) }
```

### The network is looked up only when GPS has nothing current, and its answer is reused before it is asked again

Alpha reads the position at the moments it warms the agent: at launch, on
return to the foreground, after a sign-in and when Ask Alpha is raised from
its bar ([Ask Alpha](./index.md), "Alpha asks the agent to warm up at
launch, on return to the foreground, after a sign-in and when Ask Alpha is
raised from its bar, only while the agent can answer, and shows nothing of
it"), once the phone has read whether the owner allows it. That warm-up, a
Maps action or a locate card looks up, warm, after its GPS read left no
current fix. A chat turn that has no position at all starts one lookup
beside its GPS read in the background. An answer is reused
for fifteen minutes; after that the same visible networks keep it,
confirmed without a request, for up to an hour from when it was resolved; a
failed lookup is not tried again for two minutes. An answer Maps looked up
is the same answer, and a turn carries it too.

```quint
pure def canLookUp(l: Locator, now: int, warm: bool): bool =
  allowed(l) and now >= l.clock and now >= l.networkNext and l.network.status != R::Loading
    and not(gpsCurrent(l, now)) and (warm or not(networkCurrent(l, now)))

pure def lookUp(l: Locator, now: int, warm: bool): Moved =
  val network = R::ask(l.network)
  { state: { ...l, clock: now, network: network, networkNext: now + networkRetryMs }, out: List(LookUp({ ticket: network.ticket })) }

pure def canLooked(l: Locator, ticket: int, ok: bool, taken: int, now: int): bool =
  R::canAnswer(l.network, ticket) and now >= l.clock and (ok implies (taken >= 0 and taken <= now and now - taken <= networkUnchangedMs))

pure def looked(l: Locator, ticket: int, ok: bool, taken: int, now: int): Locator =
  if (ok) { ...l, clock: now, network: R::answer(l.network, true), networkAt: taken, networkNext: now + networkReuseMs }
  else { ...l, clock: now, network: R::answer(l.network, false) }

pure def canConfirm(l: Locator, now: int): bool =
  allowed(l) and now >= l.clock and networkCurrent(l, now) and l.network.status != R::Loading

pure def confirm(l: Locator, now: int): Locator = { ...l, clock: now, networkNext: now + networkReuseMs }
```

### A turn uses an authorized position already in hand or goes without it, even during a permission check or a read

Typed and spoken turns start the permission check alongside the other
context. If permission is still unknown, the position is stale or no fix
has arrived, the turn goes without location. The first turn after launch
follows the same rule. A late fix can help a later turn and never resends
a message or changes which app is open.

```quint
type TurnPosition = WithoutPosition | HeldGps | HeldNetwork

pure def positionForTurn(l: Locator, now: int): TurnPosition =
  if (not(allowed(l)) or l.access.status != R::Loaded) WithoutPosition
  else if (gpsCurrent(l, now)) HeldGps
  else if (networkCurrent(l, now)) HeldNetwork
  else WithoutPosition

pure def lawNothingIsWaitedForWithoutLeave(l: Locator, now: int): bool =
  (not(allowed(l)) or l.access.status != R::Loaded) implies positionForTurn(l, now) == WithoutPosition

pure def lawAHeldPositionIsNeverWaitedFor(l: Locator, now: int): bool =
  (allowed(l) and l.access.status == R::Loaded and located(l, now)) implies positionForTurn(l, now) != WithoutPosition

pure def sometimesATurnGoesAheadDuringARead(l: Locator): bool =
  allowed(l) and l.access.status == R::Loaded and (l.gps.status == R::Loading or l.network.status == R::Loading)
    and positionForTurn(l, l.clock) == WithoutPosition
```

### Opening an app does not wait for a new position or Android status

Opening an app never waits for a sensor or device status, even with a
review pending. The screen, its capabilities and facts already held in
memory can go with the request. Matching the app gives no permission to
open it. Switching apps skips folder lookups even when leaving Notes.
Ordinary messages also go ahead immediately. Only a question
that needs a particular reading may wait briefly for that reading, such
as “How much battery do I have left?” A battery question does not wait
for volume, notifications or location. A mention in a note, the screen
or a question about another subject never requests a reading. Typed and
spoken turns follow the same rule. A late answer never changes an earlier turn.

```quint
pure def refreshForTurn(opening: bool, requested: bool): bool =
  not(opening) and requested

pure def lawAnAppOpeningCanUseOnlyHeldContext(requested: bool): bool =
  not(refreshForTurn(true, requested))

pure def lawOnlyRequestedReadingsCanDelayATurn(requested: bool): bool =
  refreshForTurn(false, requested) == requested
```

### A turn carries the location only while the owner allows it, from a screen that is not sensitive, to a peer that declares it, and only a GPS fix at most thirty minutes old or a network answer that still stands

```quint
pure def sendsLocation(l: Locator, now: int, observed: bool, declares: bool): bool =
  observed and declares and positionForTurn(l, now) != WithoutPosition

pure def lawASensitiveScreenNeverSendsLocation(l: Locator, now: int, declares: bool): bool =
  not(sendsLocation(l, now, false, declares))

pure def lawAnOldFixIsNeverSent(l: Locator, now: int): bool =
  (not(gpsCurrent(l, now)) and not(networkCurrent(l, now))) implies not(sendsLocation(l, now, true, true))
```

### Nothing is kept or read without the owner's leave

```quint
pure def alwaysNothingIsKeptWithoutLeave(l: Locator): bool =
  not(allowed(l)) implies
    (l.gpsAt == -1 and l.networkAt == -1 and l.gps.status != R::Loading and l.network.status != R::Loading)
```

### Reads back off, and what was read is never from the future

```quint
pure def alwaysReadsBackOff(l: Locator): bool =
  l.gpsNext <= l.clock + reuseMs and l.networkNext <= l.clock + networkReuseMs
    and l.gpsAt <= l.clock and l.networkAt <= l.clock and l.gpsAt >= -1 and l.networkAt >= -1
```

### A turn looks up only without a position, and a fresh GPS fix needs no lookup

```quint
pure def lawATurnLooksUpOnlyWithoutAPosition(l: Locator, now: int): bool =
  canLookUp(l, now, false) implies not(located(l, now))

pure def lawAFreshFixNeedsNoLookup(l: Locator, now: int): bool =
  gpsCurrent(l, now) implies not(canLookUp(l, now, true))
```

### Time and tickets never go back

```quint
pure def stepTimeAndTicketsNeverGoBack(before: Locator, via: str, after: Locator): bool =
  after.clock >= before.clock and after.access.ticket >= before.access.ticket
    and after.gps.ticket >= before.gps.ticket and after.network.ticket >= before.network.ticket
```

### A location can be sent from a fix or from the network, and turning the setting off forgets it

```quint
pure def sometimesLocationIsSentFromAFix(l: Locator): bool = sendsLocation(l, l.clock, true, true) and gpsCurrent(l, l.clock)

pure def sometimesLocationIsSentFromTheNetwork(l: Locator): bool =
  sendsLocation(l, l.clock, true, true) and not(gpsCurrent(l, l.clock))

pure def sometimesTurnedOffForgetsTheFix(l: Locator): bool = not(l.enabled) and l.gps.ticket >= 1 and l.gpsAt == -1
```

## Story: Tell my agent what my screen shows, and nothing more

> As the owner, I want my agent to know which screen and record I mean, and
> an optional field to go only to an agent that understands it, so that I
> can say "this one" and an older agent still answers; a spoken turn should
> carry what a typed one would.

### The day and the location go only to a peer that takes them, and a sensitive screen sends no optional field

The day on the calendar goes only to the agent that said, on this
connection, that it takes the screen; the location only to one whose turn
observation declares it. A turn retired before it is posted posts nothing,
and the text is sent exactly as written.

```quint
type Peer = { takes: bool, declaresLocation: bool, declaresPage: bool }

pure val peerValues = Set({ takes: true, declaresLocation: true, declaresPage: true },
  { takes: false, declaresLocation: true, declaresPage: false }, { takes: true, declaresLocation: false, declaresPage: false })

pure def sendsDay(observed: bool, onCalendar: bool, peer: Peer): bool = observed and onCalendar and peer.takes

pure def sendsLocationField(observed: bool, peer: Peer): bool = observed and peer.declaresLocation

pure def lawASensitiveScreenSendsNoOptionalField(onCalendar: bool, peer: Peer): bool =
  not(sendsDay(false, onCalendar, peer)) and not(sendsLocationField(false, peer))

pure def lawAPeerThatDoesNotTakeTheScreenGetsNoDay(observed: bool, onCalendar: bool): bool =
  not(sendsDay(observed, onCalendar, { takes: false, declaresLocation: true, declaresPage: true }))
```

### A turn carries what the phone reads of itself as it is sent: the battery, the volumes, the appearance, the text size, the account signed in, Alpha's version and update, and the notifications Alpha collects

So Ask Alpha answers "How much battery do I have left?" or "What account am
I signed in with?" from what the phone read, and never from a guess. The
phone sends facts it already holds and reads only what the owner asks
about. These include its battery level, whether it is charging and
whether it is plugged in (a phone holding a full charge, or one that paused
charging to spare the battery, is plugged in without charging), its media,
ring and alarm volumes as percentages of each stream, the appearance and
text size Alpha holds, whether an Alpha account is signed in, with that
account's email address or, where it has none, its phone number, and
Alpha's installed version name and build with what its last update check
found ([Updates](../update/index.md), "Each turn tells the agent the
installed build and what the last check found: an update that installs
here, nothing newer, a newer build signed with another key, a check that
failed, or an install under way"), so "What version am I on?" and "How do I
install it?" are answered from what Alpha holds. On request it says whether the
phone collects other apps' notifications for Alpha, as the policy chosen in
Settings ([Collection](../notices/collection.md), "Story: Manage collection
in Settings") stands: off, paused, on without Android's notification access,
or on with no app chosen; and while it collects, how many notifications each
app has out as the phone lists them, never a title or text, beside how many
of Alpha's own notices are out. So "What notifications do I have?" is
answered from it, and with collecting off the answer says so and that it is
turned on in Settings → General → Notifications, never a guess. Each part goes only where the phone could read it: Android is given
a moment to answer, and a part it did not answer in time is left out, never
filled in. It goes beside the observation as `phoneStatus` when the peer
takes the screen, and never from a sensitive screen. The account's contact goes to the
provider the owner chose for the agent, as the message itself does
(`spec/app/account/provider.md`).

```quint
pure def sendsPhoneStatus(sensitive: bool, known: bool, peer: Peer): bool = not(sensitive) and known and peer.takes

pure def lawNoPhoneStatusGoesToAPeerThatDoesNotTakeTheScreen(sensitive: bool, known: bool): bool =
  not(sendsPhoneStatus(sensitive, known, { takes: false, declaresLocation: true, declaresPage: true }))

pure def lawAPhoneStatusNotReadIsNeverSent(sensitive: bool, peer: Peer): bool = not(sendsPhoneStatus(sensitive, false, peer))

pure def lawASensitiveScreenSendsNoPhoneStatus(known: bool, peer: Peer): bool = not(sendsPhoneStatus(true, known, peer))
```

### A spoken turn carries what a typed turn sent at that moment would, the view claim included

Each turn of a voice conversation reads the screen again when it is sent:
the observation with its day, location and selected record, the Browser
page beside it, the direct-request mode of approvals (for Files filter and
open only, since a spoken turn shows no review card), and, from a screen
that is not sensitive, the claim of a view the agent prepares for it. Voice
opens that view as it opens any screen it is asked for, and a saved note
the owner names aloud opens as one named in writing would ([Notes](../notes/index.md),
"The agent opens the one note the owner named, as the list last read it,
once for the owner's current request, and is told whether it opened").

```quint
type Source = Typed | Spoken
type Part = Observation | Page | DirectMode | ViewClaim

pure def carries(source: Source, part: Part, observed: bool, direct: bool): bool =
  if (part == DirectMode) direct else observed

pure def lawASpokenTurnCarriesWhatATypedTurnDoes(part: Part, observed: bool, direct: bool): bool =
  carries(Spoken, part, observed, direct) == carries(Typed, part, observed, direct)

pure def lawASensitiveScreenSendsNoScreen(source: Source, direct: bool): bool =
  not(carries(source, Observation, false, direct)) and not(carries(source, Page, false, direct))
    and not(carries(source, ViewClaim, false, direct))
```

### A turn reports the assistant overlay height from the shell detent and dock state, only when the screen is not sensitive and the peer takes optional fields

Each typed or spoken turn sent to a peer that takes optional turn-context
fields reports `observation.chatHeight` (`hidden`, `bar`, `typing`, `sheet`
or `full`) from the live shell detent and dock state at send time: `Full`
reports `full`, `Sheet` reports `sheet`, `Typing` reports `typing`, and
`Bar` reports `hidden` when Ask Alpha rests as a compact or stowed pill
or when the app's own bar replaces the dock in Phone, Messages or Contacts.
A whole resting Ask Alpha bar reports `bar`. The phone omits `chatHeight`
on sensitive screens and when the peer does not take optional turn-context
fields.

```quint
type ChatHeight = ChatHidden | ChatBar | ChatTyping | ChatSheet | ChatFull
type TurnChatHeight = NoChatHeight | ReportedChatHeight({ height: ChatHeight })

pure def chatHeightOf(detent: S::Detent, hidden: bool): ChatHeight =
  if (detent == S::Full) ChatFull
  else if (detent == S::Sheet) ChatSheet
  else if (detent == S::Typing) ChatTyping
  else if (hidden) ChatHidden
  else ChatBar

pure def sendsChatHeight(notSensitive: bool, peerTakes: bool): bool =
  notSensitive and peerTakes

pure def chatHeightForTurn(source: Source, detent: S::Detent, hidden: bool, notSensitive: bool, peerTakes: bool): TurnChatHeight =
  if (sendsChatHeight(notSensitive, peerTakes)) ReportedChatHeight({ height: chatHeightOf(detent, hidden) }) else NoChatHeight

pure def lawOpenSheetOrFullAlwaysReportsOpenHeight(detent: S::Detent, hidden: bool): bool =
  (detent == S::Sheet implies chatHeightOf(detent, hidden) == ChatSheet)
    and (detent == S::Full implies chatHeightOf(detent, hidden) == ChatFull)

pure def lawHiddenHeightRequiresAHiddenRestingChat(detent: S::Detent, hidden: bool): bool =
  (chatHeightOf(detent, hidden) == ChatHidden) == (detent == S::Bar and hidden)

pure def lawSensitiveScreenSendsNoChatHeight(source: Source, detent: S::Detent, hidden: bool, peerTakes: bool): bool =
  not(sendsChatHeight(false, peerTakes))
    and chatHeightForTurn(source, detent, hidden, false, peerTakes) == NoChatHeight

pure def lawUnsupportedPeerSendsNoChatHeight(source: Source, detent: S::Detent, hidden: bool, notSensitive: bool): bool =
  not(sendsChatHeight(notSensitive, false))
    and chatHeightForTurn(source, detent, hidden, notSensitive, false) == NoChatHeight

pure def lawSpokenAndTypedTurnsReportSameChatHeight(detent: S::Detent, hidden: bool, notSensitive: bool, peerTakes: bool): bool =
  chatHeightForTurn(Spoken, detent, hidden, notSensitive, peerTakes)
    == chatHeightForTurn(Typed, detent, hidden, notSensitive, peerTakes)
```

### A turn an agent refuses whole for a direct-request mode it does not know is sent once more without it

An agent older than the direct-request mode a turn asks for refuses the
whole turn as an invalid voice view context, before it records the owner's
words. The turn is then sent once more, the same in every other part,
without the mode, so it is answered with no direct action; any other
refusal stands.

```quint
type TurnAnswer = TurnAccepted | ContextRefused | OtherRefusal
pure def resent(answer: TurnAnswer, askedDirect: bool): bool = askedDirect and answer == ContextRefused
pure def lawOnlyAContextRefusalOfADirectTurnIsResent(answer: TurnAnswer, askedDirect: bool): bool =
  resent(answer, askedDirect) implies (askedDirect and answer == ContextRefused)
pure def lawATurnWithoutTheModeIsNeverResent(answer: TurnAnswer): bool = not(resent(answer, false))
```

### A turn asked while Files shows a readable document attaches it for that turn

When Files is showing a readable text document the owner opened, each turn the owner asks,
typed or spoken, takes with it the text that Files confirmed for that same
preview and send, and the agent decides whether the question is about it;
the owner's words are never matched to decide it. Secret text, an
unreadable file, a file larger than a chat attachment may be, and a file
whose selection or contents changed supply no attachment, and a sensitive
screen sends none. The file belongs only to that turn and does not enter
the typed draft. A text preview opened by a screen press stays local
until the owner explicitly attaches it or opens the file themselves.

```quint
type OpenDocumentTurn = { filesShowing: bool, readable: bool, sensitive: bool, currentTurn: bool }

pure val docValues = Set(
  { filesShowing: true, readable: true, sensitive: false, currentTurn: true },
  { filesShowing: false, readable: true, sensitive: false, currentTurn: true },
  { filesShowing: true, readable: false, sensitive: false, currentTurn: true },
  { filesShowing: true, readable: true, sensitive: true, currentTurn: true },
  { filesShowing: true, readable: true, sensitive: false, currentTurn: false },
)

pure def sendsOpenDocument(source: Source, doc: OpenDocumentTurn): bool =
  doc.filesShowing and doc.readable and not(doc.sensitive) and doc.currentTurn

pure def lawAnOpenDocumentNeedsFilesShowingItReadableOnACurrentTurn(source: Source, doc: OpenDocumentTurn): bool =
  sendsOpenDocument(source, doc) implies (doc.filesShowing and doc.readable and not(doc.sensitive) and doc.currentTurn)

pure def lawATypedAndASpokenTurnTakeTheSameDocument(doc: OpenDocumentTurn): bool =
  sendsOpenDocument(Typed, doc) == sendsOpenDocument(Spoken, doc)
```

### An open Account panel reports its fixed section and tab name, and never while signing in

While the Account layer is open over Settings or Inbox and the owner is
not in the sign-in flow, Ask Alpha reports the Account section and active
tab (`settings-account-overview`, `settings-account-billing`,
`settings-account-ai`, `settings-account-google`, or `settings-account`
before a tab reports) as a Settings selection, with no email address,
account identifier, billing amount, or key. While Account sign-in is open,
the screen is sensitive and carries no selection.

```quint
type AccountTab = OverviewTab | BillingTab | AiTab | GoogleTab | UnknownTab

pure def accountSelection(open: bool, signingIn: bool, tab: AccountTab): str =
  if (not(open) or signingIn) ""
  else match tab {
    | OverviewTab => "settings-account-overview"
    | BillingTab => "settings-account-billing"
    | AiTab => "settings-account-ai"
    | GoogleTab => "settings-account-google"
    | UnknownTab => "settings-account"
  }

pure def lawClosedOrSigningInAccountSendsNoSelection(open: bool, signingIn: bool, tab: AccountTab): bool =
  (not(open) or signingIn) implies accountSelection(open, signingIn, tab) == ""

pure def lawOpenAccountOutsideSignInNamesItsSection(tab: AccountTab): bool =
  accountSelection(true, false, tab) != ""
```

## Story: Let my agent read the page I have open in Browser

> As the owner, when I ask about the page I have open in Browser, I want my
> agent to see its address, title and visible text, never a private tab and
> never once I turned Browser page for Alpha off, so that "summarize this
> page" just works.

### A turn carries the page Browser hands it for the tab in front, beside the observation, only to a peer that declares it

Browser owns the read: which page may be read, how long it waits, the
bounds of what is read, the forms withheld and the links an open may name.
Ask Alpha asks it once per turn, only when the screen is told and a
Browser tab is in front, which is never a private tab; it sends what
Browser handed it unchanged and stores nothing of it. A turn whose page
Browser did not hand over goes without it.

```quint
pure def asksForPage(observed: bool, onBrowser: bool): bool = observed and onBrowser

pure def sendsPage(observed: bool, onBrowser: bool, handed: bool, peer: Peer): bool =
  asksForPage(observed, onBrowser) and handed and peer.declaresPage

pure def lawASensitiveScreenSendsNoPage(handed: bool, peer: Peer): bool = not(sendsPage(false, true, handed, peer))

pure def lawOffBrowserNoPageIsSent(handed: bool, peer: Peer): bool = not(sendsPage(true, false, handed, peer))

pure def lawAPageBrowserWithheldIsNeverSent(peer: Peer): bool = not(sendsPage(true, true, false, peer))
```

## Story: Let my agent see the screen in front and work its controls

> As the owner, on any view of my phone, I want my agent to know what the
> screen in front shows and to press a button or fill a field I name there,
> so that "what do you see?", "turn on the flash" and "set the title to
> test" just work, while nothing private is read and nothing that sends,
> calls or deletes happens without my approval: a review card's yes, or my
> own words clearly choosing the answer to a question the screen asks me.
> When I change apps, I want the controls to follow the screen in front.
> A screenshot I ask for belongs only to the window and chat I chose.

### A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card

When I stop or replace a question while Core is waiting for the app to
describe its screen, the next question can start straight away. A late
answer cannot supply controls or a reply for the new question. This
also applies when the resident agent is replaced. A new question never
repeats a press or a fill from the previous one.

Every told turn, typed or spoken, from Home and from every view, sent to an
agent that said, on this connection, that it takes the screen, carries a
description of what the view in front draws as the turn is sent, beside the
observation and bound to its view and revision
(eliza's turn context, `spec/agent/conversation/turnContext.md` there, has
its form and bounds); an agent that does not take the screen gets no
description. On a renderer page, Alpha reads it from the view's own accessibility
tree: each control a person could press or fill, by its role
(button, field, toggle, tab, link or option) and its accessible name (its
`aria-label`, the element that labels it, its `<label>`, its placeholder or
its own text), with the label of a selected fixed choice, whether a toggle
is on, which tab or option is chosen and whether it is disabled. Free text
in an editor stays on the phone for local checks. It does not ride along
as a value, label or nearby text with a message. In the email composer,
recipient chips and the sender address stay private, including the value
of a From account selector. The description includes
the chosen tab and the title of a
dialog, sheet or menu in front of the view, whose controls and text are then
the ones described; the first heading; and the visible text beside the
controls, with the visible words of a frame Alpha draws itself but no
control in it. A control with
no name is not described, so a view names each control it wants reachable.
When I ask to name the view and list controls, the answer keeps the
view name even when a tab is selected or a section is open.
Controls that would share a name (two “New note” buttons, or two fields
both labeled “Name”) are told apart by their order on the screen: the
first keeps its name and the next gets an unused number, such as “New
note (2)”. A control already named “New note (2)” keeps that name. Each
press or fill can therefore name one control.
On a dense renderer screen, a direct typed or spoken press or fill keeps the
one exact on-screen label the owner names within the turn's description limits.
Every description keeps controls in the viewport ahead of offscreen ones
as it fits the byte limit, then presents the retained controls in screen
order. A hidden, disabled or ambiguous control receives no preference
from an explicit request. Read-only fields and controls available only to
the owner keep their labels and public states and are marked unavailable
to the agent.

When a control or sheet must be fully visible, a difference of one
single-precision rounding step at the visual viewport edge counts as
flush with that edge. The entire control must still fit its scrollport.
Clipping by a fraction of a CSS pixel beyond that step prevents the offer
or confirmation.

On a split Android install the Ask Alpha tile opens the elected Core
assistant before any other activity opens. The signed OS overlay may ask
Core to start a fresh, single-use Assist session. Android identifies the
activity beneath the shade, and Core closes the shade as it opens. The
tile supplies no screen, field, or prompt. If Core cannot accept the
request, the split chat can open without access to the previous activity.
An Assist request made while the split chat itself is open does not forward
the chat's incoming share intent, attachment grants, or previous app URI.
For the optional AOSP Home, Android must identify the selected, preinstalled
Launcher3 activity, and Launcher3 verifies the attached Alpha assistant.
The mounted workspace menu can offer Apps list. The app drawer can offer
Search apps from its mounted local search editor. A successful press confirms
the drawer appeared. A successful fill confirms the requested value in that
same drawer. The offer shares no existing query, installed apps, or results.
While See screen is on, if the selected Launcher3 is the sole visible
activity and cannot pass those identity checks, Core answers a direct Apps
list or Search apps command with a local message that its controls are
unavailable. The rejection shares no screen description with the agent and
does not admit the activity for actions.

Nothing hidden is described: not what is not drawn, what a page or sheet
covers, the Home screen behind an open view, the content of a frame from
another origin (a frame of Alpha's own adds only its visible text) or of a
native surface that provides no app-owned screen description. The signed
standalone and native Inbox describe **Sign in to Alpha** while the empty
signed-out landing is in front. Search, Account, authentication, reconnect
or another view covering that landing withdraws the description. Ordinary
native Contacts and Camera can name **Contacts off** and **Allow camera
access** respectively while the app's own notice is fully visible. These
notices carry only the heading. No control or action handle goes with it.
On a phone without image admission, standalone Phone, Messages and
Contacts can name their unavailable notice. Standalone Camera, Photos and
Files can name **Camera off**, **Photos access needed** and **Allow all
files access** while the matching notice is fully visible. If Photos can
already display its own pictures without wider access, a library grid
with no offered controls gives just **Photos**, with no image or filename.
Core accepts
only the fixed heading for the app in front, without controls or action
handles. The owner signs in and grants permissions directly.

On the native Notes list and editor, the elected Alpha assistant and Notes verify each
other's app identity and signer. The list offers New note and Search notes
when drawn. Search notes opens the search field. Close search clears it
and brings the toolbar back. Notes options offers the drawn menu choices.
With notes to show, Grid view or List view changes the layout and confirms
when the list returns. Select opens selection. Ask Alpha can press Done
while the selection is empty. Recently deleted offers **Close recently deleted**
when drawn, otherwise only its heading, without counts or contents.
The list can offer **Open folder in position 2** for a fully visible folder
in the current strip, **Clear folder filter** on its active chip, and
**Show all notes** in an empty folder. Neither the folder name nor its
identifier travels with a control. The editor and its options can open
**Move to folder**. Only **Close move to folder** is offered there.
Choosing a destination stays with the owner. New folder opens a local draft while
there is room for a folder. The owner reviews filling **Folder name** or
pressing **Cancel** on that same draft. A fill confirms only when the
dialog draws the requested name. The description omits the name. The
owner selects notes, creates and manages folders, restores notes and
deletes them. A covered list offers none of its underlying controls.
Native Notes, Phone Recents, Contacts, the Messages list and Telegram's
chat list and conversation offer their search field while it is fully visible.
A fill uses the owner's query handler and confirms when the same field
draws the exact query on the current list. They offer **Clear search**
when the drawn field holds text and the clear button is fully visible.
The press uses the owner's clear handler and confirms after the same
field draws empty and the button disappears. The offer carries the
label and omits the query.
Ask Alpha can use **Open note in position 2** for a
saved note with content when its whole card is visible and unobstructed.
Positions count the entire filtered list, with pinned notes first. Ask
Alpha confirms the opening when the matching editor draws Back. The
foreground context for that editor carries a generic title and route.
While Undo is available for a recent deletion, opening stays with the
owner. The editor offers visible Title, Note, Back and More options
controls, along with Pin note or Unpin note, Add checklist, the List item
button, and numbered fields and Check item or Uncheck item buttons for
each visible checklist row. A press autosaves that row with
the same behavior as tapping its checkbox. The receipt confirms the new
checkmark only while that same row is drawn in the same editor. If the
row moves out of view and cannot be confirmed, the receipt says so. The
editor labels each visible tint swatch. Ask Alpha can press an unselected
swatch, and the receipt waits for that tint in the same drawn editor.
New note, pinning, checklist and tint changes, and the autosaving fields require review.
Back also requires review because closing a blank note can remove it.
More options confirms the owner's menu only after Close note options is
drawn. While the menu covers the editor, it offers Close note options.
Closing confirms that the menu is gone and the same note editor is drawn.
Sharing, Ask Alpha analysis, clearing completed items and deleting stay
with the owner. An analysis response belongs to the note editor visit that
requested it. A newer request or editor visit cannot receive or append an
older result. While the analysis sheet covers the editor, only Close note
analysis is offered. The receipt waits for the sheet to leave and the same
editor to be drawn. Appending the result stays with the owner. The screen
offer shares no analysis contents, stored note text or field values.
Leaving the screen, changing the shown view or acting once retires the
offer. The native Phone app uses the same
signed foreground offer for its Recents, Contacts, Keypad and Voicemail
navigation buttons. The active tab is named, with its labeled search field
where drawn. Voicemail exposes navigation and search only. Recordings,
transcripts, playback and deletion stay with the owner.
In standalone WebView Phone, when the carrier is ready and Phone knows no
call or dial is active, Ask Alpha can press the Voicemail tab from Recents
or Keypad. It waits for the selected tab and the corresponding list read,
with the same digits and no message open or playing. No digits or message
details leave the phone.
Contacts can open New contact. While that draft is in front, it offers
Name, Phone, Label (optional) and Cancel. Filling any of these single-line
fields keeps the draft open. Cancel drops the draft without saving. The
offer shares no draft values. The owner saves through Save. The native
pre-call Keypad offers its enabled fixed digits and symbols and Backspace
when shown. A press changes only its local draft through the same handler as the owner's
tap. The number readout, T9 matches, search values, contact records, and
live-call and review surfaces stay on the phone. Native Messages offers
its list search and the drawn Start chat button. Start chat confirms when
the new conversation dialog is drawn. The dialog offers Recipient, Phone
number, Message (optional) and Cancel when each control is drawn. Filling
Message (optional) requires review. A fill confirms after its own mounted
field shows the requested text in the same draft. The other draft fields
keep their text. Cancel confirms after that dialog closes and the same
filtered list is drawn. Continue stays with the owner. It remains disabled
when Recipient contains only a name and Phone number is empty.
A fully visible, already-read conversation in the native Messages list
can offer **Open conversation in position N**. The position counts the
whole filtered conversation list from the top, including rows Ask Alpha
cannot open. Only ordinary conversations from the phone's allowed
message list qualify. The press opens the exact drawn row without marking
messages read or sending anything and confirms when its conversation
draws. The screen offer and the context of that opening share no sender,
address, thread identifier or message content. Conversations with
verification codes, account credentials or private financial alerts stay
hidden. Back from that opening confirms after the conversation
closes and the same filtered list draws again.
Native Messages can offer **Load earlier conversations** on the list
and **Load earlier messages** in a read conversation. The whole button
must be visible and still. A press requests one earlier page and confirms
only after the matching provider read and redraw in the same visit.
Changing the account, permission, filter or conversation ends the offer.
An agent page request never acknowledges unread messages. The offer
includes no participants, message text or provider identifiers.
A conversation offers Back and its own fully visible Text message or RCS message field.
Both require review because leaving or replacing the draft can discard
unsent text. The review shows what the owner asked to fill. After approval,
the fill confirms when that same reply field draws the exact requested text,
including line breaks. It leaves the reply unsent and the phone's messages
unchanged. The attachment sheet, a different dialog, or a verification-code
conversation withholds the whole offer.
It shares no address, typed value, conversation content, attachment, or send
control.
The packaged WebView Notes app can report the visible list heading, its public header
buttons and eligible rows through the same elected Assistant gesture. On a
settled list, **Open note in position 2** opens the second row if fully visible
and eligible. Positions count all rows of the filtered list, pinned first,
including rows the agent cannot open. The offer carries no note words or
stored identifiers. Only a saved, unlinked text note or checklist with content
or a saved voice note can open this way. The owner, read, filter, shelf, row
and revision must still match. Opening is confirmed only when that note's
editor or voice detail is on screen with its return control.
The foreground list
can offer Notes options, its Notes options menu can offer New folder, and
its open new-folder draft can offer Folder name and Cancel. An offer can
be used once, on the activity and screen that drew it. Filling the folder
name leaves the draft open. Saving a folder is outside this offer. New note
opens the ordinary text editor. A visible text editor can offer Title,
Note and Back to notes. Each requires review because filling can trigger
autosave and going back can flush the current draft. The review applies to
one current control and the exact requested value. A fill receipt confirms
the draft was filled. The Notes editor still owns save and its result.
In standalone Notes, Ask Alpha can press More on a new, untouched text
note in the editor that created it. The press opens the menu for that
same draft. An edit retires the offer. The menu reports **Note actions**
without publishing draft words or offering to share, pin or delete the note.
A saved checklist can offer New item and More. Filling New
item confirms the pending field without adding a row or saving the note.
More opens the same Note actions menu as a saved text note and keeps the
pending item. An owner edit to the pending field requires a new offer.
Done in a saved text note or checklist requires approval because closing
can save changes. The approved action uses the editor's own Done button
and confirms the return to the same Notes list. It does not report the
outcome of a save.
Add item on a saved checklist requires approval for the exact pending item.
The checklist title and pending item appear on the local owner review card.
The receipt confirms the new row and empty New item field in the same editor.
The normal Notes writer reports any storage failure separately.
Back to notes in the saved checklist also requires approval. It keeps the
ordinary close behavior and confirms the return to that Notes list.
Turn into text requires approval and confirms the same editor showing the
converted text. The contents stay out of the screen description and the
normal writer handles saving the new format.
Turn into checklist uses the Notes APK’s local review of all resulting items
and confirms that the same saved note editor draws them. The resident receives
only the action label. If the complete result cannot be reviewed or the text
draft changes, Ask Alpha does not convert it.
The newly converted checklist can still be identified while its writer is
busy. During that time Notes can withhold the edit controls and show only the
fixed Checklist label.
Filling Title on a saved checklist also needs approval for the exact
replacement. The receipt checks the same Title field while the items stay
in place. The title value stays out of screen descriptions.
An approved fill of an existing checklist Item changes that row's text while
keeping its tick and the neighboring rows. The Item labels distinguish the
rows by order without carrying the previous text in the description.
While a saved checklist is saving, only those fields and an empty New item
can be offered for the exact draft being written. Approval still applies to
one Title or Item replacement. A change or the end of that save retires the
offer. Filling confirms the local field and makes no claim about the write.
Check item and Uncheck item need approval for one row and confirm its visible
checkmark. Their labels use the row’s position and keep its text on the phone.
Note titles, contents, privately entered values, recording, linked
editors, deletion, and review surfaces stay on the phone.
In the current saved plain-text or checklist editor, Ask Alpha can press
More, read the fixed Note actions title, and press Share note to open the
local preview. Close share returns to the same mounted Note actions menu.
The owner chooses the destination from the preview.
In a saved voice note, Close share returns to the same voice note and its
More control during or after playback. The action leaves playback and all
share destinations with the owner.
An owner-opened link note or idle voice note can offer More and Back to notes.
More reports the fixed Note actions title while its choices stay with the
owner. Back returns to the same loaded list. Neither action opens a link
or uses playback.
Ask Alpha can see the fixed Voice note title and press Play recording or
Stop recording playback for the current saved voice note. The receipt waits
for the phone to confirm that the same recording has started or stopped and
then for the note to display the corresponding Stop or Play control.
When a saved voice note already has an unadded transcript, Ask Alpha can
press Review transcript and Cancel whether the same recording is at rest or
playing. The Notes APK shares the review title and Cancel. The receipt
confirms the same note and staged transcript after dismissal, keeping the
contents with the owner. Playback continues on the same request or finishes
on its own.
The packaged WebView Clock app can offer Add city from World Clock and
Search cities from the open city picker. Filling the field filters the
picker without adding a city or sharing the search value.
The packaged Slack and Telegram apps can offer Message in the ordinary
composer of the conversation open on the phone. Filling it replaces the
unsent text through the field's own handler after review of the exact
value. Review ends if the account, conversation, draft, or foreground
visit changes. Telegram also offers Back to chats when the owner opened
that conversation from the current chat list and its draft is empty.
Slack offers Back to conversations for a loaded conversation in the
current workspace's list with an empty draft. If the owner types while
Slack is closing, the phone keeps the new draft open. A return settles
when the same account's list and its original filter are drawn again.
In a current Slack or Telegram conversation with an empty draft,
**Attach media** can open the attachment chooser. **Close attachments**
returns to that same composer while the chooser remains untouched.
In standalone Messages an empty, eligible reply offers **Message attachments**
when the phone supports pictures. **Close message attachments** returns to
that same empty reply from the untouched picker.
The owner chooses what to attach. Ask Alpha receives no media, file
names or picker choices.
Ask Alpha can open Slack options from the unfiltered workspace or Conversation
options in a loaded conversation with an empty draft. The button must still
belong to that workspace and visit, and the open menu must belong to that
button. The offer reports only the menu title. Workspace and conversation
names, menu items and controls behind the menu stay private.
In a loaded standalone Slack conversation with an empty draft, the
header offers **Conversation info**. It opens the local details panel.
Only **Close channel info** is offered there. Closing returns to the
same conversation and empty composer. The title, topic, members and
workspace stay out of the offer. Opening the panel from the owner's
menu gives the agent no control of it.
From the unfiltered, loaded Slack list in the launcher or app, Ask Alpha can
open New message, fill Find a person and close the same sheet. The
field searches the workspace directory. A fill confirms the local
edit only. The search text, directory matches and workspace identity
stay out of the offer. Only the owner can choose a recipient. If only
private directory results arrive, the original Close button still
works on that same sheet. Editing the query, even to restore the
original text, or leaving the sheet retires the button.
An ordinary loaded Slack thread with an empty reply draft offers Back to
channel. The same workspace's conversation confirms the return when it is
drawn again. A thread visit and its reply draft stay on the phone.
The account and list identity used to check the return stays in
memory. The offers use fixed control labels. Account and conversation
names, message history, typed values, thread and reply composers, edits,
attachments, in-flight sends, and review panels stay on the phone.
Packaged Maps can describe the open place card as Place details and offer
Close place when it returns to Maps browse or search. A card that can
rename its place can offer Rename place and, in the resulting form, Place
name and Cancel. Filling requires the owner's approval of the exact new
text, stays with the same place card and draft revision, and fills the
field without applying the name. Cancel returns to the place card.
The offer carries no place name, coordinates, results, route details,
or typed value. Permission, credits, share, provider waits, and reviews
withhold the place or name offer. Returning to Calendar, applying a
name, saving, sharing, and requesting directions stay with the owner.
On a native Maps card that allows renaming, **Rename** opens **Rename
place**. Only **Place name** and **Cancel** can be offered in the
dialog. Both require review. A fill changes only the draft and confirms
after the same field draws the exact text. Cancel discards the draft
and returns to the same card. A different card, owner edit or closed
dialog invalidates the request. The offer shares no name, coordinates
or search text. The owner alone applies the name or saves the place.
In native Maps, **Dismiss** clears the visible status notice without
changing the selected place. It cannot cancel a location read or route
preview, or clear a notice that replaced the one the owner saw.
The packaged apps use the suite's exact application and view identity
for these offers. The app marks the scope and the controls it can offer
in that scope. An explicit screen question can name a panel's fixed
public title alongside its controls when that title matches the exact
packaged app and foreground layer. The labels, roles, disabled state and
consequence come from the drawn controls. A disabled control can be described without
giving the assistant an action. A consequential control can require an
owner review. Workflows can change draft filters and apply them together.
Its standalone Steps builder can change a schedule preset or custom day
and fill the draft's Time using a fixed label. The time and zone stay on
the phone. Inbox can choose which mailbox folder to show. On the same loaded
mailbox, Inbox can open Search email, fill its visible Search mail draft and
go Back to inbox. The owner submits a search. Once the submitted results
have loaded, even when empty, Ask Alpha can replace the local draft with
a nonempty search, press Clear search on a nonempty field or go Back to inbox.
The offer omits the query and the contents of result rows. A fully visible
email on a loaded list or search can be [opened by position](../inbox/message.md)
after the owner reviews that it may mark mail read and load remote images.
Clearing an unsubmitted draft
leaves the folder read alone. Clearing after submission or going Back waits
for the same mailbox and folder to load and draw the first page. Clear keeps
the empty field open. Neither action submits another search. The elected Assistant carries these
observations from the actual app and can dispatch a named field, button,
tab, toggle, link or option only when that exact displayed control offers
an action. An open review or sensitive surface withholds its controls and
content. A signed standalone WebView can take up to nine seconds to
return its current controls within Core's ten-second request. This wait
applies only to reading. Losing the foreground visit, withdrawing consent
or reaching the deadline discards the response. A late response cannot
replace a later reading or repeat an action.

The original native offer and its renderer handle each last at
most three minutes, within the original Core screen turn's deadline.
Leaving that visit, changing the control, withdrawing screen access or
using the offer can end it sooner. A late proposal never takes a new
handle for the old turn. If its screen or proposal has expired before the
phone can start the action, Ask Alpha says the action did not start.
An ordinary, loaded Photos album reports that a photo album is open and
can offer Back to albums. The button returns through the current album's
own handler and confirms when the Albums list has loaded. The offer follows
the visible album while it is in front and carries no album name, media
name, count or image.
In the standalone library viewer, a loading preview, a failed preview and
hidden controls have fixed descriptions. None offers a button or discloses
the media, its position or a read error. Showing the controls again restores
the current viewer's ordinary offer.
The native Alpha OS Settings hub reports its Alpha OS heading and offers
its visible Account, AI engine & API keys, Passwords & autofill, System
updates, Local AI, Phone Use, Notification summaries, Device & privacy,
Sandboxed Google Play, Themes & navigation and Linux Terminal (AVF)
links as navigation buttons. The visible **Resident Agent** card opens the
same Local AI page through its own named control. A hub press confirms
when the exact destination it opened has drawn and is in front. Each
subpage offers Back once it is visible. Account, AI engine & API keys,
Passwords & autofill and Device & privacy report only their fixed heading
and Back. They share no account details, credentials or privacy settings.
System updates offers Back and the fully visible, enabled **Refresh update status**
button. Refresh reads local and Core status. It confirms only when that read
succeeds and the same visit draws its result. Both the opening status read
and a requested refresh publish the controls of the resulting screen.
No update details, update check,
installation or restart controls are shared. A reboot dialog covers the page.
The Local AI and Linux Terminal pages report their headings. With the
Local AI status connection ready, Ask Alpha can press the fully visible
**Refresh local AI status** button. It confirms when the same page reflects
the status returned by that request. The visible Linux Terminal
**Refresh status** button runs the same AVF and Linux bridge status reads
as the owner's tap. It confirms only when both reads return and the same
visible page reflects both results. A skipped, failed, or retired read
does not earn confirmation. Local model status and management controls
stay in Settings. An owner-opened cellular download confirmation
reports its fixed heading and offers **Cancel** while both are fully visible.
Pressing Cancel dismisses only that opening and confirms after the same
Local AI page has removed the confirmation. The model details and
**Use cellular** stay with the owner. Terminal launch, bridge
settings and setup credentials stay with the owner. **Copy setup** puts
the Debian command on the sensitive clipboard only while the same owner,
unlocked page and bridge session remain current. Leaving the page,
stopping the bridge or rotating its token retires an outstanding copy.
Settings checks the new clip's unique label before reporting success.
Starting, stopping or rotating the bridge takes priority over a pending
status read. Settings discards replies after disconnection and retires
the credential when the local bridge address or port changes. The
address and port must agree before the owner can copy a command.
A Phone Use profile preview replaces the parent offer. Settings
authorization stays at the owner surface. In Themes & navigation, Ask
Alpha describes the fully visible choice labels and their drawn selection.
Scrolling out of those labels or a selection change retires the earlier
description. When the phone saves appearance locally, Ask Alpha can press
one fully visible theme through its selector. The same mounted row must
show the chosen theme before Alpha confirms the change. The owner handles
system overlay and navigation policy changes and checks system overlay status.
The native Notifications page describes the fully visible shade switches
with their drawn state. Ask Alpha can press Smart bundles and confirms
after the same switch shows the new setting. With Smart bundles off,
the overlay lists eligible notices separately. The owner controls
summarization and per-app notification access. Settings lists every
launcher app visible to the current user and retains saved choices
through an empty discovery result. Returning to the page shows the latest
saved switches. Changing one app preserves every other exclusion, even
when another Settings window made the change. While summaries are off,
an old view cannot change an app's permission. A failed save leaves the
previous choice in effect and tells the owner to try again.
Settings shows no sample apps or unsupported
model choices.
Phone Use reports its visible accessibility switch and execution display
choices with their drawn state. Ask Alpha can open the visible **Preview
diff for Focus Mode** or **Preview diff for Recording Mode** through the
same handler as the owner's button. The phone brings the full preview into
view if it fits and brings the heading into view if the owner needs to
scroll through the diff. The phone confirms only when the matching preview
heading is visible on the same Phone Use page. When that
heading and **Cancel** are fully visible, Ask Alpha can name the heading and
press **Cancel** for that exact opening through the owner's dismiss handler.
It confirms after the preview clears on the same Phone Use visit and leaves
the active profile and settings unchanged. The diff contents, Apply and
restore stay with the owner. Sandboxed Play reports its visible install
or removal controls and the state shown on the install button. On Android 17
the owner installs Google Play services followed by the Google Play Store.
The phone checks the signed repository's compatibility requirements before
downloading either package and verifies both packages before installation.
Installation and removal stay with the owner. Ask Alpha can use Back from
either uncovered page.
Private setting values, package audit details and installation errors stay
in native Settings.
The native translucent Phone Use HUD offers **Expand HUD sheet** from
its collapsed header. When the sheet is drawn, it offers **Collapse HUD
sheet** and the other visible Phone Use or Digest tab. These controls
are available while no owner takeover or protected surface is in front.
The phone uses the owner's handler and confirms a size change after the
same HUD finishes drawing it with its selected tab preserved. It confirms
a tab change when the same sheet draws that tab. The offer carries
neither digest entries nor session and target-app content. Stop, Resume,
Take Over and Close HUD stay with the owner. When Android also reports an
activity behind the HUD, this offer requires the exact signed, focused
HUD activity and the exact other activity identifier from the same Assist
request, with both still visible. No content or controls come from that
other activity. An activity leaving the pair withdraws the offer. All
other split app offers continue to require a single visible activity.
For a paired view, the HUD waits for Android to confirm both activities
are visible. Until then the pair offers nothing. The first departure
or a different pair retires that offer even if both original activities
later return.
In native Messages, Attach opens the options on the current ordinary
conversation. The options offer Close attachments. Alpha waits for the
sheet to appear or for the same composer to return, with the unsent
message intact. The options never offer an attachment send, expose
conversation contents or bypass withholding for verification messages.
In native Phone Recents, Ask Alpha can press **Contact** when the expanded
call shows that button in full. The action uses the owner's button handler
and confirms when the matched contact's sheet is drawn. Changing the
expanded call or search, or moving the button offscreen, retires the offer.
In contact details, Ask Alpha reports the fixed title and the visible
**Close contact details** button. The press dismisses that exact sheet and
confirms after the same search and tab return. Private contact details and
call and favorite controls stay with the owner.
In packaged Files, Create on an open
new-folder draft can prepare a review for the elected Alpha assistant. The
card shows the owner the exact proposed name and parent. Its words and
one-use confirmation stay on the phone outside the agent's turn. Editing
or leaving that draft retires the approval. Files checks the parent again
before dispatch and reports the storage attempt's outcome. The floating
sheet gives the same foreground Files window focus only while it prepares
or applies that action, so Files makes its own focus and identity checks.
Ask Alpha takes focus again to show the review and its outcome.
In packaged Contacts, Save on a new name-only contact can prepare the same
kind of review. The owner sees the exact first and last name. An edit or a
retired form ends that approval. The receipt comes from Contacts' pending
write and the address book's answer to it.
The Files naming cards can offer their name field and cancellation.
In native Files the **Rename** dialog offers only **Name** and **Cancel**,
both after review. It must come from the same listing or its drawn local
PDF or image. A different file, page or listing ends the offer. No name
or path accompanies the controls. Only the owner confirms the rename.
In native Files tools, **Open a file** asks for review before opening
the document picker. The owner alone chooses a file and grants access.
Files can retain read access to the chosen document. A successful launch
says only that the picker opened.
In native Files the **Search files**
button opens a field of the same name. **Filter files** in Files tools
reaches that field too. Only the open field accepts a fill. **Clear
filter** empties it, and **Close filter** returns to the listing. These
controls share no query or result names. In a native folder the visible
**Internal storage** breadcrumb returns to the root. **Open breadcrumb in
position N** opens the corresponding ancestor, counting the root as one.
Only fully visible buttons in the settled trail are offered. The current
folder has no button. The offer omits folder names and paths. Changing
the listing or scrolling the button out of view retires it. A press
clears the filter and succeeds once that ancestor's listing is drawn
in the same visit.
In the standalone Files app, **Open volume in position 2** opens the
second Storage row. The row must still be fully visible in the same
storage listing. Alpha confirms the root of that volume without sharing
the volume name, path or identifier.
The suite Files tools menu can
open Filter files for the folder or category it shows. The resulting
form offers the Filter field, Apply filter and Close filter controls. Its offer follows
the same listing and draft, and carries no query, folder or result names.
Filling drafts text in the form. Closing discards it without running a
search. Apply filter uses the visible draft and the form's normal local search.
The receipt confirms the next complete answer for that exact filter in the
same mounted form. A changed draft or folder retires the offer.
In the launcher, a Reminders list is offered under its name. Its count
is a separate value, so a change in count does not rename the control.
The standalone WebView instead offers **Open list in position 2** for
the second fully drawn row in My Lists, counting from the start of the
list even when scrolled. Alpha confirms the same list opened and leaves
its name and count out of the offer. Manage stays with the owner.
In the standalone Reminders overview, a background refresh that returns
the same data leaves Search reminders and Clear usable on the same draft
and a list selectable in its original position. Clear must still belong
to that search field. A different owner, view, list at that position,
reminder version or edit, even one that restores the same words, retires
the request. A pending or failed refresh cannot confirm an action.
On the native overview, typing in Ask Alpha leaves an idle **Search
reminders** field unfocused. Minimizing chat keeps the default list
visible for **Press Reminders**. If the owner was searching, the field
keeps its focus and the keyboard still limits which rows are available.
When a request names the title of the native screen, only a visible
control of that name may answer the press. If the keyboard covers
**Reminders**, Core reports that the control is unavailable without
asking the agent to press **New reminder**.
In Sort and filter, Ask Alpha can tell which sort and priority are
selected in the current menu. Both the launcher and the native app
keep those choices in the description. A question about the selection
leaves the menu and reminders unchanged. In the native menu, the arrow
on the visible selected sort offers **Sort ascending** or **Sort descending**.
A press reverses that sort and keeps the current filter.
In the native quick reminder card, the visible **Today** and **Tomorrow**
switches report which override is on. After review a press switches the
override or clears it. The title stays private and only the owner can add
the reminder.
In a reminder's List picker in the launcher, standalone app or native
editor, **Select list in position N** uses the fully visible row's
position in the displayed order, counting from the first row even
after scrolling. After review it selects that list on the same draft
without sharing names or identifiers or saving the reminder. A change
of order, draft or visit cancels the offer. The standalone WebView can
offer the first 32 positions and Back. A selection succeeds only when
the same draft returns to the form with that list selected.
Reminders can open a new-list draft and fill its name or choose its color or icon.
Creating or saving the list is consequential.
In the native app, the new list's name stays private. Ask Alpha can
describe the selected color and icon and press a different visible choice
in either group. The change must appear in the same unsaved draft.
Cancel and Close list editor both require review. The owner saves the
list or edits an existing one.
Contacts can name the parts of an open new-contact draft without sharing
their values, and saving is consequential. Calendar and Maps can offer
their open search fields without attaching the search query to the turn.
When Maps needs the owner to sign in, its search draft still offers the
same visible field. Any Cloud search still requires an account.
On a drawn map in standalone Maps, **Recenter** is available while
browsing or on empty Search if the phone already grants location.
Ask Alpha checks the grant again without prompting. Only a fresh fix
shown on the same map confirms the press. The offer includes no location.
In native Maps the owner reviews each press. It requires an existing
foreground location watch, a fully visible button and the visible centre
of the map. It cannot start a watch, ask for permission or open Settings.
On the empty Search sheet in standalone Maps, a ready provider lets
Ask Alpha press a fully visible Coffee, Food, Gas, Pharmacy, Groceries
or Gym button. The same sheet must show that category's search starting
or completing. The offer omits the query, coordinates and results.
Typing a draft or changing the sheet retires the previous buttons.
For a completed search, both the launcher and standalone Maps can offer
each fully visible result as **Open result in position N**. The number counts from the start
of the results even after scrolling. Only the same result in the same
search can open its place card. The labels omit place details, recent
searches, saved places and coordinates.
On a standalone place card, the search bar's **Back** returns to the
same view as **Close place**. Where the card offers **Share**, Ask Alpha
can open the [local panel](../maps/index.md) and press **Close share**.
Only that close button and the panel title are offered. The owner
chooses where to share.
In the launcher and the signed Calendar app, Ask Alpha can open a fully
visible saved phone event by its position in Day, Schedule or Search.
The position counts every row, including rows only the owner can open.
The event and the reads behind the list must still match. Editing or
resetting Search retires the previous offer. Event details, search
words and identities stay on the phone. The matching event card must
appear before Ask Alpha reports success.
The [invitation cards above the days](../calendar/index.md) have their
own positions. **Open invitation in position N** shows the invitation
and leaves Accept and Decline to the owner.
Calendar can also open its date chooser, fill its month or year, and
pick a day without changing any event. A standalone new-event draft for
This phone's calendar can offer its Video link switch. The owner completes
the event or opens it in Android Calendar.
Photos can switch between its Library and Albums. In the ordinary library
viewer with controls showing, Ask Alpha can open Photo actions. It checks
the same media visit and the open menu tied to that button. Only the title
is reported. File information and the actions in that menu stay private.
On an open clip, the
floating sheet yields focus so Photos can open Edit video for that same
clip and confirm when its new editor is ready. On a paused library clip,
the signed Photos viewer can offer **Video position** as a field. The
offer omits the time and file details. Photos accepts seconds to the
nearest tenth and confirms the seek on that same player and slider.
Settings can open
General, Display, Sound, Battery, Notifications, Carrier & SIM setup on
a phone, Phone on an Alpha image,
About, and Licenses, fill
Search components, open a visible public license and go Back to the same
search. In standalone Settings, Carrier & SIM setup reports its fixed title
and Back to General until the owner requests identifiers. That request
withholds the page until a fresh visit. In native Settings the owner alone
can open the setup page, which never offers controls or context.
On their General route, the standalone Sound, Battery,
Notifications and Phone screen reports contain only the fixed page title and Back
to General. The owner reads the phone facts and manages Android settings,
channels and notification collection through the page. Notifications
opened from App permissions goes back to Privacy. From Privacy, Ask Alpha
can open the visible Inbox and Calendar rows and return to Privacy.
It cannot read or change the owner's sharing choices there.
The packaged Phone and Messages views offer local Phone tab navigation and a Messages
search draft. The ordinary Messages list after its read can offer New message.
On Android that press can wait up to four seconds for protected local
storage and the same draft's actual To field to open.
The new draft offers the labeled To field and Back, without sharing names,
numbers, contact matches, the draft body or Send. A To fill changes the
uncommitted search text through the normal typing handler. It cannot include
recipient separators or select, commit or save a recipient. The first Back
closes recipient picking while staying on the same draft. The next confirms
the returned Messages list. Changing the query or leaving the draft retires
the offer. When the phone reports that SMS read access is unavailable,
the settled Messages list can still offer New message, its local To field
and Back. The list's read permission and Settings controls stay with the
owner, and no conversation rows or recipients are shared. In a loaded
standalone conversation with an ordinary single
phone recipient, the app can report the fixed Conversation title. Back can
return to the same conversation list while the mounted reply is empty and
settled. Displayed address, name, messages, and composer contents stay on
the phone. An incomplete conversation or a conversation with verification
codes, account credentials or private financial alerts withholds its offer. A reply, attachment, send in progress or open message menu retires
the Back offer. Camera can switch between Photo and Video when it has a live
preview and confirms the mode. In the standalone viewfinder, **Focus at
center** uses the middle of the visible idle native preview. Camera
confirms the focus request only after the same lens and preview accept
that tap. A newer tap supersedes it. The action takes no picture and
shares no image or coordinates. On an idle native Video preview with a light,
Camera can offer Light off and Light on and confirms the same preview's
light write. During ordinary standalone video recording, the only public
state is **Recording video**. No timer value, picture, sound, control or
action leaves the viewfinder. Starting and stopping stay with the owner.
Browser can fill a blank tab's address and open a new tab
through its own controls. On an uncovered normal blank launcher tab,
**Edit address** opens the empty **Address** editor even when the bar
shows a hint. Filling that field, pressing **Clear address** and then
**Cancel editing** leaves the same tab blank without navigating.
On a current normal secure loaded
tab, Edit address opens the local Address draft. Clear address empties the
current draft in place on a blank or loaded tab. Cancel editing returns to
the same tab and page, if any. When Edit address, Clear address or Cancel
editing is bound to a loaded or failed page, the standalone app allows
up to four seconds for that exact visit to confirm the result. It checks
the original action without pressing again. A replaced visit or an expired
deadline cannot confirm a change. The screen offer withholds original and draft
addresses, suggestions and page contents. The owner submits the address.
In standalone Browser, a normal tab can report **Loading page** while
navigation is in progress, without an address, page content or actions.
A normal tab offers Menu once it has settled
blank or committed a secure page. Both the menu and the switcher can open a
new normal tab at its blank Address editor, keeping the previous tabs and
their pages. Close menu and Back to page from the Library return to the
same tab and visit. Only the loaded page offers Find in page, whose
search field and Close find in page stay bound to that page.
In the launcher and standalone Browser renderer on Android, a fully visible
[tab card](../browser/index.md) can open a settled blank tab or a
retained secure page. A saved page waiting to load stays unavailable.
When the signed Browser offers both Previous match
and Next match with action handles, Core can use those two buttons on that
same Find in page view. The screen offer withholds the query and matches.
The signed native Browser offers its mounted address editor, menu, tabs,
library and Find controls through the elected Assistant. A question about
visible controls is answered locally from this offer, including when the
address editor has an unsent draft. A request to describe a blank tab
also uses the controls. Reading page content still requires the current
approved page. On a blank normal tab the mounted **Search Google or type a URL** field takes a local
draft. **Clear search** empties it. The draft stays in memory on that tab alone.
Changing tabs retires its controls. Only the owner submits a search,
and the query stays off the offer. A normal page must report a current
completed secure document and pass the page's sensitivity check before
its page controls are offered. If an ordinary HTTPS tab fails before
commit, the only offer is [address editing](../browser/address.md)
under the current owner's sharing choice. The failed page is never read.
The native offer
confirms a change against the composed Browser view in that same tab, or
the new blank tab when explicitly opened. From the tab switcher it can
[choose another retained page](../browser/index.md) by the position of a
fully visible card. Both normal pages must still have permission, and the
same loaded page must appear again without a new navigation. The offer
omits titles and addresses. A blank tab cannot be the source or target
of a signed native tab pick. Any private tab withholds both the Tabs
button and the switcher from Ask Alpha.
Private and sensitive Browser views withhold their offers. Signed-in Telegram
and Slack can switch their public filters without sharing account values,
counts, or message contents.
On the loaded standalone Telegram chat list with an empty search and
no pending draft review, **Telegram options** opens the workspace menu.
Alpha confirms the menu on the same account and describes its fixed
title only. Profile edits and sign-out stay with the owner.
On a normal Browser page, a question about its contents can use the
page the owner allowed Browser to share. A URL alone does not permit an
image or page text. The same tab, revision and page must still be shared
when Core sends the request or retries it. Opening a menu or visiting a
private page retires that context. Native controls never fall back to
reading the underlying window.

In the native apps, the current rendered view decides which of these
controls are present. The Browser, Calendar and Clock descriptions identify
the active tab, panel or editor by its public purpose, without the address,
event or draft values. A Calendar refresh that returns to the same view
needs a fresh rendering before its controls work again, including when the
owner has declined calendar access. In native Calendar Day, Schedule and Search,
Ask Alpha may open a fully visible event row by its position in that timeline,
schedule or result list. A row clipped by scrolling or covered by the keyboard
or Ask Alpha dock is unavailable. The offer contains the position and omits
the event identity, title, time, location, notes and search query.
The press uses the owner's row handler, and succeeds only after the matching
event details are drawn in the same visit. Changing the view or moving the
row out of sight retires its offer. The visible Day button in Schedule returns
to the selected day's timeline.
In Day, pressing a visible free hour such as **New event at 09:00** opens a
draft for that hour. **Dismiss** closes a visible status banner only.
In an event draft, **Choose date** names a visible date in the two-week
strip in year-month-day order. A new event can offer a writable destination
by its position in the calendar strip. The owner reviews the destination
change. Calendar confirms each choice on the redrawn draft. No calendar
name, account or identifier is shared. Saving stays with the owner.

On native Clock's Alarms page, **Edit alarm** opens the only saved alarm.
With several alarms, **Edit alarm in row 2** opens the second one in
the full list, even after scrolling. Only fully visible rows clear of
the dock are available. Scrolling, a menu or a change to the list retires
the offer. Clock checks the same alarm at that position and confirms
that its editor is drawn before reporting success. Names, times and
identifiers stay out of the offer. Saving, enabling and deleting an
alarm stay with the owner.

In a new or edited alarm draft, native Clock names the seven repeat buttons
by full day, such as **Repeat on Monday**, and reports whether each visible
day and **Vibrate** are on or off. A press changes that one setting and
confirms the redrawn choice. With **Snooze duration** open, only its visible
minute choices and close button are available. The selection returns to
the same unsaved draft. None of these presses schedules an alarm.

On native Clock's Timers page, **Pause** names the only running timer
and **Resume** names the only paused one. With several in the same state,
**Pause timer in row 2** uses the position in the full list. Clock
requires the entire row and its button to be visible and stationary.
An expired timer, a changed row or an open draft retires the offer.
Clock confirms the saved change on the redrawn row. Names, times and
identifiers stay off the offer. Starting, resetting or deleting a timer
stays with the owner. Native and packaged Clock share the duration labels
of fully visible timer presets as read-only choices. At the timer limit,
they are marked unavailable. They disappear on leaving Timers or when
covered.

Native Contacts distinguishes the visible phone and email type
choices on a new contact, including **Phone Work** and **Email Work**.
Each group reports its selected type. A press changes only its own group
in that draft. The owner saves the contact. While Ask Alpha has focus,
the alarm, timer, reminder and contact forms and the city picker keep the space
their own keyboard occupied when the owner left the view. Typing a request cannot push another row
out of view or uncover a row the owner's keyboard had hidden. Each
request still reads the controls from the current drawing.

In Contacts, Phone, Messages, Files, Maps and Photos, the number in a row
control counts from the start of the current ordered list, even after the
owner scrolls past position 60. Only fully visible rows may be offered.
Rows behind the resting Ask Alpha bar or the owner's keyboard are
unavailable. While Ask Alpha has focus, the list keeps the keyboard inset
it had when the owner left it, including zero. Typing a request cannot
hide a row or reveal one under the owner's keyboard. The limit on controls
in a single offer still applies. The owner app checks the same row and
position again before acting. A scrolling list or grid offers its rows
only after it settles. A row retained outside the visible layout is
unavailable. For a control inside a group taller than the screen, the
group must still be in view and the control itself must be fully visible.
Core can describe public selections such as the active Recents filter
while keeping personal row contents and field values private.

In native Files and Maps, **Search files** and **Search** keep their
accessible names while empty, filled and cleared. The owner and Ask Alpha
can identify the editable field even when the placeholder disappears.
Typing into Ask Alpha leaves an idle Maps search unfocused. A search
the owner had already focused keeps its focus when chat closes.
Maps can edit Search, zoom, change map style,
open a visible result by position and close results, directions, saved
places or place details. The offer omits queries, places and coordinates.
Camera can switch lenses or zoom on the live preview without publishing
a scan or media path. The live image stays inside the viewfinder so it
cannot cover the timer, lens switch or flash when the camera and screen
have different aspect ratios. In the Photo and Video previews the visible timer
button cycles from Off to 3s, then 10s and back to Off. A press confirms
the new timer on the same preview without taking a picture or starting
a recording. Photos can search, switch tabs, open a visible
item by position, navigate the viewer, operate playback and inspect or
close the information panel without disclosing the media or its details.
In the native viewer, **Video position** takes seconds to one decimal
place on a paused, ready video. The slider and player must confirm the
same seek. Playing, changing videos or hiding the slider retires the field.
Files can move between categories and the library, use the tools and
filter panels, and navigate a preview. A visible PDF, image or eligible
[plain text file](../files/preview.md) in a native folder can open by
position in the built-in viewer. Only the first page, image or text card
drawn for that file confirms the press. Private
paths, filenames, contents and drafts stay off the offer.
Wallet offers the section, manual pass and
close controls described below. It withholds account details, balances
and transfer inputs. On the signed native Calendar, Clock, Contacts,
Reminders and Wallet screens the owner reviews a proposed draft text
fill even when the field is empty. Searches stay separate from drafts.
A new account, a changed screen or a different review cancels the request.

In the launcher's Drive, only public navigation buttons in the foremost
panel are available. The visible tab and section identify the page without
offering a second press on the current tab. A search page replaces the
underlying folder. The Type, People and Modified filter sheets offer only
their own Close button. The screen description leaves out account
information, file names, document text, fields and filter values.
Searching, reading files and making changes still require the phone's
[Drive approval](../drive/agent.md), even under Direct.
The Settings row offers **Account** without its status or address.
The account profile and linked Google accounts stay private. Only the
owner can connect, disconnect or change the agent's permissions.

In native Messages, Signal, Slack and Telegram, the composer keeps the
space the owner's keyboard occupied when Ask Alpha took focus, including
zero when it was closed. This space belongs only to the current visit to
the conversation or thread. The native Telegram Message field must be
fully visible in that same visit when offered, when filled and when
confirming the unsent draft.

In a connected Slack workspace, the agent can search, use filters,
refresh and find a person. A loaded channel or thread can offer a
reviewed unsent draft. A native channel with an empty composer can open
a single visible **Open thread** target. The receipt waits for the
matching thread. Changing the account, chat or thread invalidates
the previous controls. Inbox can search, filter and navigate folders,
including Drafts and Trash. Forward and Reply open local drafts. The
owner reviews edits to To, Cc, Subject and the message body in a draft.
Restore to Inbox requires review of a change to the same open message.
Undo requires review while the same notice is visible on the list.
If the notice disappears or changes, that approval expires. Moving a
message to Trash and sending it stay with the owner.
In the standalone React Workflows app, Add to Workflows can open
**Automation**. On **New automation** the owner can review a fill of
Name, Instructions or Time, or a press of Cancel. The offer identifies
the visible controls without draft values. Save and Run now decisions
remain with the owner, including inline reviews in the launcher.

In that standalone React app, Ask Alpha can open a visible routine by
position, press **Edit steps** when the current version can be edited,
and fill **Name** in the local draft. On idle routine details,
**Back to workflows** returns to the same owner's list and filters.
Opening an editor or review retires that offer. The offer omits routine names,
step text, versions and identifiers. Only the owner can save the edit.
On the details of an idle editable routine, Ask Alpha can open
**Workflow actions** and choose **Change**. When run history is shown,
only the owner can open that menu.
Ask Alpha can fill **Workflow name** in the local rename draft or press
**Cancel**. Once the owner types in the draft, replacing the text or
discarding it requires approval for the exact field and replacement
or for that cancellation. This stays true after an approved edit.
Another keystroke retires the offer even if it restores the old text.
Only the owner can submit the rename, save it or remove the workflow.
Closing an editor, changing the owner or replacing the draft retires
its controls.

Native Workflows can search routines and apply the visible
[filter choices](../workflows/list.md) together. From Routines it can open
a fully visible row by its position in the filtered list. The offer omits
names, identifiers, instructions, history and approval details. The press
uses the owner's handler and succeeds when the same routine's detail is
drawn in that visit. Back returns to the filtered list. Running, editing,
stopping and approving a routine stay with the owner. It can open the add
menu. On a new draft the agent can see which visible schedule choice is
selected. The owner reviews a change to Daily, Weekdays, Weekends,
Mondays or One-time before it reaches that draft. One-time reveals the
Date field. Changing the choice retires the old field and button actions.
The owner reviews changes to Name, Instructions, Time and the one-time
Date. Draft values stay private. An invalid time or date cannot be applied.
Cancel and Close editor each require review before discarding the draft.
**Review workflow** can open the app’s own confirmation for an eligible
new draft. Sending messages, saving a workflow and scheduling it remain
with the owner. An interrupted review is
unavailable. Only a decision on the same visible card counts.

In AlphaCore's floating Ask Alpha sheet, the Android Assistant gesture or
a tap on the floating Ask Alpha pill or microphone opens the elected
Assistant's session. It can carry the same Notes list description while See
screen is on and the sheet and foreground activity stay current. A pill tap
that cannot open that session still opens ordinary chat. The same
rule applies to native Phone navigation, search and new contact drafts. Core
reads the offer when the owner sends and gives the resident the same
view and revision in both the observation and the description. Opening the
native sheet can start WebView engine preparation asynchronously on an owned
view. The hidden screen worker opens when a live request needs it after the
engine is ready. A request retired during startup cannot reach that worker.
Closing the sheet or turning See screen off ends that permission.

A native app that offers its own screen controls reports its view to Core
only while Android names that activity as the top resumed activity and
the view is still current. Losing that position withdraws the report,
even if the app stays visible. Returning starts a new visit. A late update
from the previous visit cannot publish or clear the new visit's report.
If the owner opens an editor and returns to the list while the editor
report is on its way, the app must report the list again. A view report
never grants permission to read the screen or work its controls.

An idle sheet can stay open while the owner changes apps. A change
withdraws the old controls immediately. Android can identify the new
signed activity before the previous window leaves. An ordinary, fresh
Assist response with one unprotected activity can wait for that exact
activity to be the only one visible. The wait expires two seconds after
the request and retains no screen text. Only the outgoing window may
overlap the incoming one during that wait. Losing the activity, observing
an unrelated window or losing consent ends the wait permanently.
Once admitted, the visit stays current while consent holds and that
same eligible, authenticated activity remains alone in front. A retired
visit needs a fresh request. An approval or draft never moves to a
different activity. Both the native and standalone versions of Calendar,
Settings, Wallet and Workflows can offer only their own signed controls.
If the keyboard interrupts the focused composer there, even before the
first character, a new read at submission must confirm the original,
continuously visible activity before any control is offered.

**What controls are on the Ask Alpha sheet?** names the controls on the
current header, open panels and composer after the request clears. It reports
the See screen setting. The owner changes that preference in Settings.
On Android 17 the elected Assistant can also need Android’s permission
to read screen context. With See screen on and a current owner, the
attachment panel offers **Screen**. Tapping **Screen** attaches one screenshot
of the current eligible window to the draft. It never sends the draft or
grants ongoing access. If Android needs a decision, holding **Screen** or
using its **Screen access options** accessibility action reveals **Take
screenshot** and **Let Alpha read the screen**. Only the latter with an idle
composer opens the Android consent dialog. If Android blocks the request,
the options show that restriction. A long press alone never captures or
asks for permission.
On Android 14 and later, the bubble stays visible while the selected app
window is captured. The draft keeps its text. The owner can remove the
thumbnail or send it. A retired window, chat or turn cannot add an image.
A voice command, an old sheet or changing the owner cannot grant access.
After granting access the owner opens Ask Alpha again. A denial leaves
ordinary chat available and does not grant a screen read.
**Press Minimize chat**, **Hide Ask Alpha** and **Press Hide Ask Alpha**
use the same visible minimize control on the unlocked, idle sheet.
The header lets the owner expand, shrink or minimize chat. In the attachment
panel, **Search** opens search within the current chat. **Chat history**
in the search bar opens earlier chats and offers **New chat**.
With See screen on, the sheet lists fully visible saved chats by position
in the list, starting at one. It leaves out chat titles, identifiers and
messages. I can type **Press Open chat in position 2 on the Ask Alpha
sheet** to open that row. With no app behind the sheet I can omit **on
the Ask Alpha sheet**. The same row must remain in view on the same
unlocked sheet for the same owner and conversation while it loads.
A new edit, attachment, review or change of owner cancels the request.
Only the selected chat and room can supply its messages.
**Clear chat** in **Settings → Phone Use** starts a fresh conversation
in the bubble after the owner confirms. Earlier chats remain in history.
The confirmation is valid only for its original owner and chat. A pending
turn, review, attachment or draft prevents the reset. A restart must not
reopen the previous chat after a successful reset. An explicit choice from
History or a conversation handed over by another Alpha app takes precedence.
The reset applies to the first conversation only. Later restarts again
follow the most recently updated conversation.

When Android removes the bubble window, reopening an empty sheet can
show the last completed typed question and reply again. The same owner,
session, chat, room and turn must still be current. The unlocked sheet
must be visible and idle, with no draft, attachment or review in progress.
Only the two matching final rows from that chat can return, even when
older pages exist. Only a plain streamed turn with both final message
identifiers qualifies. Quotes, attachments, extra screen text and
incomplete turns stay out.
The bubble keeps no recovery copy of the text and never resends it.

Appending **on the Ask
Alpha sheet** to a named press distinguishes it from the same label in the
app behind the sheet. **Fill Search messages on the Ask Alpha sheet with**
and a value updates only the mounted search field.
The owner can move between matches and close search. The sheet never
lists message contents, search terms or past conversation titles. Local
navigation cannot send a message, select a file or start recording.
Typing and submitting **Press Voice dictation** removes that command
from the current composer and uses the sheet's visible microphone control,
with the normal microphone permission and capture status. A recording
started by the sheet's dictation control keeps going when the sheet collapses
into the floating pill, its window is hosted again or the owner switches to
another app. The pill can send a new spoken turn only when the sheet and
pill both allow sending. When the owner dictates while quoting a reply,
editing a message or keeping text in the composer, the words remain
unsent after the switch. The sheet keeps the original quote, edit and draft private.
The handoff tells the pill to keep the recognized words for review.
Read aloud is unavailable during capture. The owner can stop a reading
from the voice controls. If Android cannot confirm the stop, the sheet
keeps the microphone closed and asks the owner to restart Alpha. A
callback from a previous reading cannot silence a new one, even when the
owner plays the same message again.
Stopping voice, starting a new recording, locking the device, opening a
protected app or replacing the owner or resident session ends the old
capture. A late result puts nothing in the composer and sends no request.
Resuming a muted handoff or interrupting a spoken reply must still belong
to the session that handed off voice when the microphone opens. The sheet
and pill check the owner and resident launch on capture and resume under
the [native voice rule](../voice/index.md#on-device-talk-audio-stays-in-the-current-owners-native-capture-and-resident-recognizer).
A native Alpha app with voice open hands it to the floating pill when
the owner leaves it. The pill keeps listening and starts the next turn
with the words the app already heard. The pill finishes any pending or
partly spoken reply first, unless the owner comes back. Words the owner says while Alpha is still
thinking about a spoken turn cancel that reply and are sent as the next turn.
Spoken words are never sent over a draft the owner typed, an owner review, an
app's request to use the screen or a screen focus yield: they are added after
the typed draft in the message box, unsent, and the sheet says so, asking the
owner to answer a waiting review first.

A native app can hand over a specific conversation. If Alpha cannot open
that conversation, the owner can choose New chat. Alpha never redirects
the turn to another conversation. With no handoff or selection, a turn
continues the most recently updated chat. An empty list allows a new
chat. A missing or malformed list does not. A fork, New chat or confirmed
Clear chat also starts a new conversation. Once a message has been posted,
a timeout, connection loss or missing route cannot authorize another post.
Only a refusal known to precede delivery can allow a single retry for the
same destination while the same owner and screen context remain current.

When the owner types **Fill Message Alpha with** or **Fill Message Alpha on
the Ask Alpha sheet with** followed by a value into the eligible Core sheet
and submits it, the phone replaces that exact command in the same composer
with the literal value. It confirms only after reading that value
back from the mounted composer. Turning off See screen, covering or retiring
the sheet, or starting a review withholds the fill. The value remains a
draft in the owner's field and the local confirmation does not repeat it.
A spoken, suggested or attachment-bearing local fill cannot send that value
as a chat request.
An ordinary Core sheet can fill its own field even when the app behind it
cannot supply an Assist description. A retired Assist visit cannot carry a
fill into a newly opened sheet.
These local sheet requests send no chat turn and read no app behind the sheet.
An owner can start a local fill with **Please**. The sheet and the
standalone Assistant keep the literal after the first separating space,
including further spaces. A letter immediately after **with** continues
the word, so **without** is ordinary prose. If **with** ends the command
or a nonletter other than a space follows, the request stays local and
cannot send the draft to chat. In the native Browser, a fill addressed to a local
field that fails the single-line command format stays on the phone.
Neither the refusal nor later control descriptions repeat the draft.
The split fallback sheet keeps the ambient Ask Alpha pill from covering its
composer on Android 12 or later. With Accessibility off, a plain Assist
gesture while that signed sheet owns the dock leaves the owner in the
existing editor. Core skips a second hidden editor and retires an empty
one still waiting for its first focus if the signed report arrives late.
The visit grants no screen access. Leaving the app does not replay the
gesture.
With See screen on, the sheet accepts both
forms of **Fill Message Alpha** from an owner edit in its current unlocked,
focused composer. A pending approval, open attachment panel or active
voice session keeps the draft unchanged.
Submitting that command replaces it with the literal in the same field and
leaves it as a draft. The split sheet accepts a nonblank literal of up
to 4,000 characters on one line with no control characters. A retired edit,
invalid literal or unavailable field leaves the draft unchanged. The fill
sends no turn and uses no attachments or screen capture. Any explicit shares
stay staged. Launch intents and voice use their regular prompt paths.
The split fallback sheet answers an explicit screen read locally when it
has no current screen description. The owner can still ask about an image
or file they submit from the sheet. An explicit screen read from a new
launch does not send attachments staged in an earlier visit. Each new launch
replaces the previous app or page. Leaving the foreground retires the
automatic page context while preserving the owner’s draft and explicit
shares. Before posting or retrying a request that needs the page, the sheet
checks that the selected page, owner and See screen consent still match.
If any changed, the request stops.
Asking what else is on this screen uses the same current evidence as
asking what is on it. If the question also asks to scroll up or down,
the answer says that the screen has not scrolled. No gesture is issued.
These questions grant no new access to a page or to another app.
When the signed standalone Assistant is in front and See screen is on, an
explicit request can name its current public navigation controls locally.
Minimizing Ask Alpha leaves no visible or touchable dock over Assistant.
It ends the screen visit. Opening the same conversation again on that
host shows the last reply above the keyboard and asks for a fresh visit
before using any controls. Changing the resident clears the conversation.
Asking which panel is open names **Chat**, **Threads**, **Runtime status**,
**Actions**, **Search chat** or **Voice input** and lists only the controls offered on that visit.
The phone keeps conversation titles, message text and runtime details
out of the answer. It never treats a combined question and command as
a request to perform the command.
**Press Threads** opens its actual drawer and **Press Close threads**
returns to the same conversation. In that drawer, **Press New** starts
one empty local conversation only while there is no composer draft,
attachment or attachment import, send, retry, or open voice input. The
receipt waits for the drawer to close and the new chat and empty composer
to be drawn. Earlier conversations stay intact. **Press Runtime status**
opens the status sheet from chat or the fully visible button at the foot
of Threads. The drawer must finish closing in the same visit before the
sheet opens. A change of conversation or draft during that move stops it.
The phone confirms only once the expanded sheet is drawn over the closed
drawer. **Press Close runtime status** returns to the same conversation
and draft.
**Press Attach in the Assistant app** opens Actions. While it covers
chat, only **Search chat** is offered to the agent, once the sheet is
fully open. On a short screen or with larger text, Search chat stays
visible while the owner scrolls through the media options above it.
**Press Search chat in the Assistant app** opens the conversation's
inline search. **Fill Search messages in the Assistant app with** and
a single line changes only that local search. Confirmation waits for
the same visit and conversation to draw the new query. Editing or
closing search retires its previous controls. When a match is available
and both arrows are visible, **Press Next match in the Assistant app**
and **Press Previous match in the Assistant app** move between matches,
wrapping at either end. The phone confirms the move only after that
match is drawn in the same conversation and search visit. These controls
stay local and never move a search on the Ask Alpha sheet.
**Press Close search in
the Assistant app** returns to chat with the same draft and attachments.
These commands leave Ask Alpha's own controls alone. Neither the query
nor the matches, counts or attachment pickers go to the agent.
Only the voice input visit that started recognition can receive its
callbacks or submit a final result.
If Android refuses recognition before the Assistant process has made a
capture attempt, Ask Alpha can describe the **Voice prompt** field.
Typing into Ask Alpha cannot focus an idle Voice prompt, Message Alpha
or Search messages field in the standalone app. A field the owner
already focused keeps its focus. Closing the empty manual panel returns
to chat. Once the prompt contains text, Ask Alpha can identify the field
but cannot close the panel or send the text.
**Fill Voice prompt in the Assistant app with** and a literal updates that
manual draft. The receipt waits for the same voice visit and conversation
to show the exact value, and the composer and attachments stay in place.
Only the owner sends the draft. While it is empty, Ask Alpha can also
press **Close voice input**. Its receipt waits for the sheet to leave and
the same conversation, composer and attachments to be drawn. Asking Android
to destroy a recognizer supplies no retirement receipt for a previous capture.
The field stays private during and after an actual recognition attempt.
**Fill Message Alpha in the Assistant app with** and a literal fills the
standalone Assistant's visible composer in the same conversation. The phone
confirms after the mounted composer shows that value. The text remains an
unsent draft, and the fill leaves the conversation and attachments intact.
With See screen off or that composer unavailable, Core keeps the request
local and reports that it cannot fill the field. The resident receives no
turn from these requests. Conversation titles and contents, draft values,
attachments, status values and send controls stay private.
The launcher and Core Assistants carry out proposed named controls through the phone's device
action client. Core shows any approval in its floating sheet and binds it to
the live offer when the owner chooses Approve. The same journal keeps the
settled outcome before the phone sends a receipt. Core reports that
outcome in its answer. If an explicit named press or fill for a signed
Alpha app has no live offer, Core says it cannot see the active app screen
or asks the owner to turn on See screen. If the app offers a current public
heading and explicitly offers no controls, Core can still describe the
heading. It answers a named press or fill locally by saying the control
is unavailable. It neither sends the request to chat nor retries the action.
For an explicit request to describe
the active screen, Core requires visible text or labeled controls from the
current visit, or a permitted visual description of that screen. An app name
alone is insufficient. When a signed app has a current offer, Core answers
an explicit screen read on the phone using the offer's visible text,
labels and public control states, including while the resident is unavailable.
Named presses and fills still need the live resident and the current offer.
Core keeps the values attached to field
controls, Android action handles and the prompt out of the answer. In a
supported external Android app, an explicit read briefly exposes the
underlying app while **See screen** is on. Core reads the current visible
text and labeled controls only after the original primary app window has
focus again and the same sheet visit is still allowed. The answer stays
local and keeps editable values, cached page addresses, and accessibility
handles out. With no current evidence, Core answers locally
that the screen is unavailable or asks the owner to turn on See screen. It does
not use a previous screen from the conversation to answer the request.
The launcher handles the same explicit request in its composer and in Talk,
including “What do you see on screen?”, “What am I looking at?” and
“What controls are visible?” In the launcher, Core and the split overlay,
“Which fields are visible?”, “What fields are visible here?”,
“What buttons are available?” and “Which panel
is open and which fields are on it?” also ask for the current screen.
A standalone request to list the visible fields, buttons or controls
reads those same public labels locally. When I ask for just fields or
just buttons in the launcher, I hear the labels of that kind in view,
without unrelated controls or body text. A plain question about a
mounted launcher screen can be answered from that view without waiting
for device action enrollment, chat binding or saved note folders.
A question about available
timer presets reads the visible, enabled durations. It never starts a
timer, presses a control or waits for chat. A request that also asks for an action is not a screen read.
In native Browser a question about its controls uses the mounted controls even
when the owner has shared the page. The answer identifies the current view
even when its heading is absent. When asked for the view and two controls
on an empty Notes list it includes the list's empty state.
When the turn carries visible text or labeled controls from the current launcher
view, the phone answers with the view's text, control labels and public states.
It keeps editable field values out of that answer and renders the words as plain text.
The mounted view, including a dialog, menu or nested editor visit, still has to
match and stay permitted when the answer is kept and when prepared audio plays.
If the turn cannot carry visible text or labeled controls, the current
conversation shows the phone's unavailable answer and Talk can read it aloud.
An attachment, quote, or readable document open in Files still travels with an
ordinary chat request.

Ordinary messages and messages with an attachment can carry a fresh
description in the native overlay while See screen, the same owner and
the original visit are current. A signed app supplies its current public
controls. For other supported apps the phone reads the same package,
activity, window and root again. Those public labels are untrusted
observations and confer no authority to act. A selected picture stays
with the message if no description is available. It rules out a second
capture and a direct control request. Only an eligible visual question
can add a picture of an external app. Ordinary chat does not capture pixels.

Once the native overlay hands a request to the agent with screen context,
it does not post the request a second time as ordinary chat if the reply
fails. A failed reply follows the [same recovery rules](./reply.md) as
other assistant replies. A missing answer alone does not mean the screen
was hidden.

If the resident grounds a direct
request in the description and the current offer has no action for that
control, Core says that control is unavailable. When the live screen is
available and the resident cannot report whether it can take the screen
description, Core says the screen request could not be completed. Ordinary
questions still go to chat.
A password, one-time-code or payment-card field is
never described, by label or by value. The assistant's own chat, the alerts
above the screen, any part a view marks `data-screen-withheld` (every
review and approval card, and every dialog in which the owner reviews what
the agent proposed or what it may read) and every review a view marks
`data-alpha-review`, with its send control, are never described. Views
mark withheld, too, what the owner shares with the agent only through its
own consent or operation: the body of an email, the bubbles of a
conversation and the previews of conversations and emails, the call log,
voicemail and the launcher keypad, and every Call and Send control of a
call, text, email or chat, so a call or a message goes only through its own reviewed
operation; a code the owner types for an account is marked secret.

In the launcher, when the owner types “Press Send” or “Tap Send email”
in Ask Alpha over the open Inbox draft, the phone can open [Inbox's send review](../inbox/sending.md)
locally. The whole request must name just that button, without a quote,
attachment or other pending review. The same composer, account, saved
draft revision and permission to send must still be current. The draft
must have a valid recipient, no unfinished address or unsaved edit, and
no prior or uncertain send. Only the owner can confirm in Inbox. Neither
the request nor a repeat can press a Send control or approve that review.

In the launcher, a request to discard the current email draft can only
open Inbox’s existing Keep or Discard question. The same saved revision
and account must still be in front, without another review or uncertain
send. The question itself keeps the draft intact. Back sets a draft
aside and is never a substitute for Discard.

On the launcher's Privacy page in Settings, typing a request to turn
**Ask before Alpha acts** on or off opens a local owner review only
for the same visible, enabled switch in the opposite state. The request
itself changes no preference.
The review stays private. If the page, switch or permission changes,
Alpha cannot report a change or act on a different setting.

A question a view asks the owner before something of theirs is done, opened
by the owner's tap or by a press the owner asked for, is not withheld:
Inbox's “Discard this draft?”, “Archive 1 email?” and “Move to Trash 1
email?”, a draft's “Save to Gmail Drafts?”; the deletion of a list, a
note, a recording, a message, an event, an album, a model, photos for good,
or files into or out of the Trash (“Move … to the Trash?”, “Delete
permanently?”, “Empty Trash?”); Files' “Name conflict”; discarding a
calendar draft; clearing completed reminders, the problem log, browsing data
or history; removing or pausing an automation or a digest; and restarting
Alpha, recovering device settings, signing out of Alpha Cloud and
disconnecting Google. The view marks such a question
`data-screen-asks`, and it is described as the layer in front, with its
title, its text and its buttons, and each consequential button marked as
answering that question (`answers`), as below; a send inside one, the body of an email as
it would go, and the subjects and senders of the emails or drafts it names
stay withheld as everywhere, its title giving their count. A question that
pays, or that gives a provider, a cloud or the agent more of the owner's
data (a plan change or cancellation, a key or Cloud switch, cloud speech,
reading other apps' notifications, a private page handed to another
browser), one that answers someone else (declining an invitation), and one
that sets something going that acts later on its own or runs it now
(creating, editing, turning on or resuming an automation or a digest,
running a missed digest) is described but not marked as asking, as is
every confirmation a view does not mark. A question that reviews what the agent proposed or
what it may read (the agent's own page, a Photos request, a notice or an
email shared with Alpha, a workflow to save) stays withheld. While a
withheld layer stands in front, or the page is covered with no layer over
it, the description holds no control and no text. Ask Alpha's own sheet
covers nothing here: Home under it, at any height, is the view in front, as
an open view is, and Home's cards and Apps tile, which stay drawn but take
no input while Ask Alpha is open, are described with its tiles and as
disabled, since no tap reaches them while it is open, the
previews of conversations, email and calls on those cards withheld as
everywhere. A view, or Home, under Ask Alpha at full height is described
as it draws, its controls as its own and not disabled, since a press or
fill of one lowers Ask Alpha to its sheet first (a part kept
from input only while Ask Alpha stands over it is marked
`data-screen-shown`, and `data-screen-lowers` only while that is Ask Alpha
at full height). Home under Talk beside it in landscape is described as it
draws, its controls disabled, since nothing a press does lowers Talk. A
sensitive screen sends no description. Passwords and Approvals withhold the
view: a turn from one of those views states its screen sensitive, as a
sensitive screen's turn does, so the agent is told the view is private and
names nothing on it. Asked what the agenda card on Home says, the launcher
reads only the current card's shared label. It opens nothing and reports
when the card is missing. On the unobstructed Wallet page, the description is
**Wallet sections**, the visible **Crypto** and **Passes & Cards** tabs and
their selection. When asked to name this view and two controls or to list
its tabs, the launcher reads the two mounted tabs and their selection
locally. It does not infer actions from a wallet's usual features.
Ask Alpha can press the other tab using the page's own
selection and confirms after that tab is drawn selected. On **Passes & Cards**,
its enabled **Add pass** opens the ordinary manual **Add to Passes** sheet.
Ask Alpha can press **Close add pass** while the default manual draft is
pristine. In an empty manual draft it can press a visible alternate pass
type and confirm the selection in the same sheet. **Pass title**, **Issuer**,
and **Subtitle** are available individually while blank in that same safe
manual draft. A fill changes only the retained local input and refuses
payment-card data. Close returns to the same Passes & Cards tab. The manual
sheet describes its fixed title and the available controls described here.
An ordinary selected pass sheet describes **Pass details** and
its **Close pass** button, which returns to the same deck. On **Crypto**,
the visible **Receive** button opens the ordinary receive sheet when an
account is available. The sheet describes **Receive** and **Close receive**,
which returns to the same Crypto tab. On a Send sheet whose recipient and
amount are still blank, Ask Alpha can see **Send** and **Close transfer
draft**. Its close returns to the same Crypto tab without asking to send
funds. Wallet balances, addresses, address QR codes and clipboard controls,
pass contents, transfer inputs and payment controls, file import, bank
links, barcode, NFC, saving and the owner's other Wallet sheets stay outside
the description.
When there is more than fits, the controls on the visible part of the
screen are kept first, then text is cut, and the description says it was
cut; a very large page is read only up to a bound, and the description
says so too.

A control that sends, calls, pays, signs out or deletes is described as
consequential: one a view marks `data-consequence="outward"` or
`data-consequence="destructive"` (the destructive button and the confirming
button of a confirmation do, as do the switches that turn an automation or
a collection on), and otherwise a button, link or toggle whose name begins
with such a word (Send, Call, Answer, Accept, Join, Pay, Share, Delete,
Remove, Clear, Deny, Decline, Unsubscribe, Sign out and their like) or holds
Send, Call, Pay, Delete or Sign out anywhere, or a link that is not a web
address of Alpha's own. A control a view itself marks
`data-consequence="none"` is not consequential whatever its name: the
control that backs out of or closes a dialog or sheet, such as a list
deletion's “Cancel delete list”, only closes it; a note's
row, named by the title the owner wrote, only opens or selects that note,
a chip's clear control the view marks as a filter's or a search's ("Clear
filter") only takes that filter or search away, leaving every item as it
was, while a chip that removes a picture from a draft stays consequential,
and a photo's "Remove from
favorites" only unmarks it, as "Favorite" marks it again.

A consequential button of a question marked `data-screen-asks` that is the
layer in front is described as an answer of that question (`answers`),
which no other control is. A turn sent while a review card waits in Ask
Alpha for the owner's yes, the cards that turn carries for the agent to
decide, describes no answer: the question's buttons are then described as
any consequential control is, so a yes decides the card it names and never
also the question behind it. The native Notes list asks no question, so
none of its controls is an answer. New note still needs review when it
carries a consequence. The model below takes whether a control answers
the question in front as the phone's
reading of the view gives it, and states only what a waiting card does to
it.

```quint
type ScreenView = OrdinaryView | HomeView | WalletSections | WalletPassDraft | WalletPassDetail | WalletReceive | WalletTransferDraft | WithheldView

type AssistVisit = WaitingForWindow | VisibleActivity | RetiredVisit

pure def observeActivity(visit: AssistVisit, currentVisit: bool, soleActivity: bool): AssistVisit =
  if (visit == RetiredVisit or not(currentVisit)) RetiredVisit
  else if (soleActivity) VisibleActivity
  else if (visit == VisibleActivity) RetiredVisit
  else WaitingForWindow

pure def lawOnlyTheCurrentSoleActivityIsAdmitted(visit: AssistVisit, currentVisit: bool, soleActivity: bool): bool =
  (observeActivity(visit, currentVisit, soleActivity) == VisibleActivity)
    iff (visit != RetiredVisit and currentVisit and soleActivity)

pure def lawLeavingTheForegroundEndsTheVisit(currentVisit: bool, soleActivity: bool): bool =
  observeActivity(observeActivity(VisibleActivity, true, false), currentVisit, soleActivity) == RetiredVisit

type HudPair = { request: int, focused: int, underlay: int }
pure val requestedPairValues = Set({ request: 1, focused: 1, underlay: 2 }, { request: 1, focused: 1, underlay: 1 })
pure val reportedPairValues = Set({ request: 1, focused: 1, underlay: 2 },
  { request: 2, focused: 1, underlay: 2 }, { request: 1, focused: 2, underlay: 1 },
  { request: 1, focused: 1, underlay: 3 }, { request: 1, focused: 1, underlay: 1 })
pure val visibleCountValues = Set(0, 1, 2, 3)

pure def observeHudPair(
  visit: AssistVisit, currentVisit: bool, signedFocusedHud: bool,
  requestedPair: HudPair, reportedPair: HudPair, visibleCount: int
): AssistVisit =
  if (visit == RetiredVisit or not(currentVisit) or not(signedFocusedHud) or requestedPair != reportedPair or
      requestedPair.focused == requestedPair.underlay) RetiredVisit
  else if (visibleCount == 2) VisibleActivity
  else if (visit == WaitingForWindow and visibleCount >= 0 and visibleCount < 2) WaitingForWindow
  else RetiredVisit

pure def lawOnlyTheExactSignedHudPairIsAdmitted(
  visit: AssistVisit, currentVisit: bool, signedFocusedHud: bool,
  requestedPair: HudPair, reportedPair: HudPair, visibleCount: int
): bool =
  (observeHudPair(visit, currentVisit, signedFocusedHud, requestedPair, reportedPair, visibleCount) == VisibleActivity)
    iff (visit != RetiredVisit and currentVisit and signedFocusedHud and visibleCount == 2 and
      requestedPair.request == reportedPair.request and requestedPair.focused == reportedPair.focused and
      requestedPair.underlay == reportedPair.underlay and reportedPair.focused != reportedPair.underlay)

pure def lawAChangedHudPairCannotReturn(requestedPair: HudPair, reportedPair: HudPair, visibleCount: int): bool =
  val seen = observeHudPair(VisibleActivity, true, true, requestedPair, reportedPair, visibleCount)
  (visibleCount != 2 or requestedPair != reportedPair) implies
    observeHudPair(seen, true, true, requestedPair, requestedPair, 2) == RetiredVisit

type ContextUpdate = KeepContext | WithdrawContext | ReportView
pure val topVisitValues = Set(0, 1, 2)
pure val reportingVisitValues = Set(1, 2)

pure def contextUpdate(topVisit: int, reportingVisit: int, ready: bool, unchanged: bool, replacing: bool): ContextUpdate =
  if (topVisit <= 0) WithdrawContext
  else if (reportingVisit != topVisit) KeepContext
  else if (not(ready)) WithdrawContext
  else if (unchanged and not(replacing)) KeepContext
  else ReportView

pure def lawLosingTopWithdrawsTheReport(reportingVisit: int, ready: bool, unchanged: bool, replacing: bool): bool =
  contextUpdate(0, reportingVisit, ready, unchanged, replacing) == WithdrawContext

pure def lawAnOldVisitCannotChangeTheNewReport(topVisit: int, reportingVisit: int, ready: bool, unchanged: bool, replacing: bool): bool =
  (topVisit > 0 and reportingVisit != topVisit) implies
    contextUpdate(topVisit, reportingVisit, ready, unchanged, replacing) == KeepContext

pure def lawReturningDuringAWriteRestoresTheCurrentView(topVisit: int, ready: bool): bool =
  (contextUpdate(topVisit, topVisit, ready, true, true) == ReportView) iff (topVisit > 0 and ready)

type DraftTarget = { visit: int, revision: int, field: str, text: str }
pure val liveValues = Set(
  { visit: 1, revision: 1, field: "Title", text: "Dinner" },
  { visit: 2, revision: 1, field: "Title", text: "Dinner" },
  { visit: 1, revision: 2, field: "Title", text: "Dinner" },
  { visit: 1, revision: 1, field: "Notes", text: "Dinner" },
  { visit: 1, revision: 1, field: "Title", text: "" }
)
pure val proposedValues = liveValues

pure def nativeDraftFillAllowed(live: DraftTarget, proposed: DraftTarget, writable: bool, approved: bool): bool =
  writable and approved and live == proposed

pure def lawRetiredDraftApprovalCannotBeReused(live: DraftTarget, proposed: DraftTarget): bool =
  nativeDraftFillAllowed(live, proposed, true, true) implies
    (live.visit == proposed.visit and live.revision == proposed.revision
      and live.field == proposed.field and live.text == proposed.text)

pure def lawAnUnapprovedOrReadOnlyDraftIsUnchanged(live: DraftTarget, proposed: DraftTarget): bool =
  not(nativeDraftFillAllowed(live, proposed, true, false)) and not(nativeDraftFillAllowed(live, proposed, false, true))

pure def describesAnswer(answersInFront: bool, reviewWaits: bool): bool = answersInFront and not(reviewWaits)

pure def lawNoAnswerIsDescribedWhileAReviewWaits(answersInFront: bool): bool = not(describesAnswer(answersInFront, true))

pure def lawAControlThatAnswersNoQuestionInFrontIsNeverDescribedAnAnswer(reviewWaits: bool): bool = not(describesAnswer(false, reviewWaits))

pure def describesScreen(observed: bool, sensitive: bool, shown: ScreenView, peer: Peer): bool =
  observed and not(sensitive) and shown != WithheldView and peer.takes

pure def lawASensitiveScreenIsNeverDescribed(observed: bool, shown: ScreenView, peer: Peer): bool =
  not(describesScreen(observed, true, shown, peer))

pure def lawAWithheldViewIsNeverDescribed(observed: bool, sensitive: bool, peer: Peer): bool =
  not(describesScreen(observed, sensitive, WithheldView, peer))

pure def lawAnUntoldTurnDescribesNothing(sensitive: bool, shown: ScreenView, peer: Peer): bool =
  not(describesScreen(false, sensitive, shown, peer))

pure def statesSensitive(sensitive: bool, shown: ScreenView): bool = sensitive or shown == WithheldView

pure def lawAWithheldViewIsStatedSensitive(sensitive: bool): bool = statesSensitive(sensitive, WithheldView)

pure def carrierSetupView(nativeSettings: bool, guidanceOnly: bool): ScreenView =
  if (nativeSettings or not(guidanceOnly)) WithheldView else OrdinaryView

pure def lawOnlyStandaloneCarrierGuidanceCanBeDescribed(nativeSettings: bool, guidanceOnly: bool, peer: Peer): bool =
  val page = carrierSetupView(nativeSettings, guidanceOnly)
  describesScreen(true, false, page, peer) iff (peer.takes and not(nativeSettings) and guidanceOnly)
```

### The Android overlay attaches a picture of an Alpha app only when the owner chooses Screen and the same app stays clear

The overlay never adds an Alpha app's picture or identifies that app from its
screenshot context on its own. The owner can choose Screen in the composer to
attach a picture. Android must observe the same clear, unblocked app window
before and after taking it. When Android identified an activity for that
window, losing it or seeing a different activity ends the choice even if
the package and window number are unchanged. The request must still belong to the same
window visit, open sheet, owner, chat and turn when the picture reaches
the draft. Switching away and back or turning See screen off and on cannot
revive a request. If either observation is missing, permission ends or
capture returns no usable picture, no picture is attached. A successful
choice adds just that picture from this source, without the app's name.
Other attachments already chosen stay in the draft.

A system screenshot saved by the owner is a separate
[handoff into the draft](./composer.md). On the Alpha system image,
SystemUI grants just that image to the installed, verified chat surface.
The automatic handoff is for the current unlocked personal user only.
A blocked or mixed-profile capture, an expired request or a competing
screenshot action cannot open the draft. If Core's floating editor is
already open, a protected handoff adds the image to that same draft
without moving keyboard focus. Send waits for the pending reads. Only
the absence of the editor allows the handoff to another chat surface.
An expired claim or changed owner, window, draft or turn cannot send
the image elsewhere. The picture stays unsent until the owner chooses
Send.

```quint
type OwnedScreenSource = ImplicitScreen | ComposerScreen
type OwnedScreenPart = NoOwnedScreen | ChosenPictureWithoutAppName

pure def ownedScreenPart(source: OwnedScreenSource, sameClearBefore: bool, captured: bool, sameClearAfter: bool): OwnedScreenPart =
  if (source == ComposerScreen and sameClearBefore and captured and sameClearAfter) ChosenPictureWithoutAppName else NoOwnedScreen

pure def lawAnOwnedScreenAddsNothingImplicitly(before: bool, captured: bool, after: bool): bool =
  ownedScreenPart(ImplicitScreen, before, captured, after) == NoOwnedScreen

pure def lawAnOwnedScreenChoiceSendsOnlyItsCapturedPicture(before: bool, captured: bool, after: bool): bool =
  (ownedScreenPart(ComposerScreen, before, captured, after) == ChosenPictureWithoutAppName) == (before and captured and after)

type CaptureVisit = { request: int, window: int, sheet: int, owner: int, chat: int, turn: int }
pure val firstCapture: CaptureVisit = { request: 1, window: 1, sheet: 1, owner: 1, chat: 1, turn: 1 }
pure val chosenVisitValues = Set(firstCapture)
pure val draftVisitValues = Set(firstCapture, { ...firstCapture, request: 2 }, { ...firstCapture, window: 2 },
  { ...firstCapture, sheet: 2 }, { ...firstCapture, owner: 2 }, { ...firstCapture, chat: 2 }, { ...firstCapture, turn: 2 })

pure def attachScreenPart(chosenVisit: CaptureVisit, draftVisit: CaptureVisit, stillAllowed: bool, part: OwnedScreenPart): OwnedScreenPart =
  if (stillAllowed and chosenVisit == draftVisit) part else NoOwnedScreen

pure def lawOnlyTheChoosingDraftKeepsAPermittedPicture(chosenVisit: CaptureVisit, draftVisit: CaptureVisit, stillAllowed: bool, part: OwnedScreenPart): bool =
  (attachScreenPart(chosenVisit, draftVisit, stillAllowed, part) == ChosenPictureWithoutAppName) iff
    (part == ChosenPictureWithoutAppName and stillAllowed and chosenVisit.request == draftVisit.request
      and chosenVisit.window == draftVisit.window and chosenVisit.sheet == draftVisit.sheet
      and chosenVisit.owner == draftVisit.owner and chosenVisit.chat == draftVisit.chat and chosenVisit.turn == draftVisit.turn)
```

### A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front

On a new Android Core installation, the native phone negotiates its
supported capabilities before handing the first eligible turn to the
screen worker. Registration includes screen control only when offered.
The worker checks the existing owner and installation and sends only
`screen.control.v1` for its turn. It cannot register, revoke or replace
the phone. If it cannot verify the enrollment, it returns before sending
the message so the ordinary guarded path can handle it once.

The phone declares `screen.control.v1`, and the agent proposes a
`screen_press` or a `screen_fill` that names a control by the label the
turn's description gave it
(eliza's device operations, `spec/agent/deviceActions/operations.md`
there, has the rule the agent and the phone share). A direct proposal has
the same owner message identifier as the reply that offered it. The phone
passes that identifier to Eliza's executor, so actions in the same reply
share its execution limit. The phone finds the control again on the
screen as it is now, by the same reading and the same matching, and
does nothing when the label names none or several, when the control is
disabled, on a sensitive or withheld view, or once the owner's request or
the described screen visit is no longer current. The phone binds the control
to the foreground view or layer that held it when the request was sent.
The control must be available to Ask Alpha both when described and when
used. Unlocking it later requires a new request. An unavailable control
cannot lower Ask Alpha or trigger a review.
Closing a layer ends that visit, even when a reopened layer uses the same
title and control label. A redraw keeps a bound press available when the
same mounted control still acts on the same state and draws the same
destination. A Notes checklist fill confirms the result in the same mounted
editor and field even if keeping that edit refreshes the screen observation.
On Home the owner's
typed or spoken request must explicitly ask to press, tap or click the
control by its entire visible name. A tile's badge describes what is
waiting separately from the name, so “Press Messages” works with any
unread count. Home does not allow a screen fill.
“Press Notes” uses the visible Notes control. “Open Notes” uses Alpha's
ordinary app navigation. A press sends the control the pointer and click
events a tap sends, and a fill types into the field in place of what it
held as typing does and submits nothing, and never into a read-only field,
so the view's own handlers, and every guard of its machine, decide what
happens. Before reporting a fill as applied, the phone checks what the
field kept after the view updated. For an ordinary text field the same
visible field must still hold the requested text. If the editor assigns
a new draft to each edit, only that exact edit can confirm the fill.
Replacing it and restoring the same text does not confirm the original.
While Ask Alpha stands at full height over the view, where no tap
of the owner's reaches the control either, the phone lowers Ask Alpha to its sheet, as
Back does, once it has found the control and that it may run, then finds
it again and presses or fills it; a step that may not run leaves Ask Alpha
where it stands. When the owner explicitly asks to press a uniquely named,
visible closed chooser in the launcher, that turn offers its trigger as a
button. The press opens the same chooser's dialog in front without changing
the choice. A read still describes the field and its selection.
A fill of a closed chooser uses its own selection handler for one
unique, enabled option by its displayed name. The phone checks the value
drawn by the same chooser before reporting the selection applied.

Within a suite app, line feeds and tabs go only to the current authorized
textarea through its own text input. Other control characters and the
Unicode line and paragraph separators are refused. A reviewed suite fill
can carry line feeds and tabs in the Note body or Message composer of
their exact reviewed draft.

The phone dispatches a suite app's screen action once. Within its existing
deadline it can ask the same foreground activity and screen visit again
for the outcome of that exact attempt. A new screen reading retires the
old result. If the phone cannot confirm the outcome in time, it reports
that the action is unconfirmed.

A press or fill of a control that is not consequential, proposed for the
owner's own message whose words name it or supply the text to fill, runs
right after the reply with no card. Ask before Alpha acts covers the
actions named in Settings (`spec/app/settings/preferences.md`). Several
controls of one reply run in order, stopping at the first that does not run
or once the view, layer, tab or heading in front has changed. A press of an
answer of the question in front needs no card: the question is its own
review. eliza's rule decides whether the owner's own message chooses it
(a message that asks, negates or backs out never does, and neither does a
spoken message of one word, which a recognizer can make of noise or of
Alpha's own voice; a turn is spoken when Alpha sends it on the voice
channel). When it does, the phone runs the press right after the reply, as
that live message's direct request, whatever Ask before Alpha acts says,
and the question closes as the owner's own tap closes it; otherwise
nothing is pressed and no card is shown, and the agent tells the owner
what the question asks and its choices and waits for their answer, in chat
or by their own tap. The phone never draws a review card for a press of a
button the turn described as an answer, whatever a reply proposes, and
runs one only as that direct request, never for a workflow, a scheduled
run or a native control. Every other
consequential control and every other press or fill requires a review card
that names the control ("Press “Delete”") and where it stands (the layer,
tab and heading in front, the group it sits in, and its fields and their
contents). The control runs only after the owner approves and only while
it stands where the card showed it.
While the screen is current, when Core cannot match a pending screen review
to a single proposal or prepare its approval card, it tells the owner that
the card could not be shown and the screen action did not run.
An Inbox draft field stays bound to the composer session, account and
draft in front at the time of the request. An offered rewrite also stops
if that draft's revision changes before approval.
Whether a control is consequential, and whether it answers the question
in front as the turn's description said it did, is decided on the phone
when it runs, whatever the agent was told. A control inside a review or approval card is
never described and never matched, so no press of the agent's can approve
one.

The model below holds only that no step runs on a sensitive screen, on a
withheld view, or once the owner's request is no longer the current one,
and that on Home a step runs only when the owner's request explicitly
asked to press that control.
The rest of this rule, the exact label, the disabled and read-only
controls, whether a button answers the question in front, the review card
and its approval, is kept by the phone's shell
when it runs the step, and the model does not check it.

```quint
pure def screenStepAllowed(sensitive: bool, shown: ScreenView, stillAsked: bool, explicitHomePress: bool): bool =
  not(sensitive) and stillAsked and (shown == OrdinaryView or shown == WalletSections or shown == WalletPassDraft
    or shown == WalletPassDetail or shown == WalletReceive or shown == WalletTransferDraft or (shown == HomeView and explicitHomePress))

pure def lawOnlyTheOwnersNamedPressWorksOnHome(peer: Peer, explicitHomePress: bool): bool =
  (describesScreen(true, false, HomeView, peer) iff peer.takes)
    and (screenStepAllowed(false, HomeView, true, explicitHomePress) iff explicitHomePress)

pure def lawNothingIsPressedOnASensitiveOrWithheldView(shown: ScreenView, stillAsked: bool): bool =
  not(screenStepAllowed(true, shown, stillAsked, true)) and not(screenStepAllowed(false, WithheldView, stillAsked, true))

pure def lawAStaleRequestPressesNothing(sensitive: bool, shown: ScreenView): bool =
  not(screenStepAllowed(sensitive, shown, false, true))
```

## Story: Keep reviewed email and voice-note context out of my request words

> As the owner, when I ask Alpha about an email I reviewed or a saved voice
> note transcript, I want my typed request text to hold only the words I wrote,
> so that untrusted email contents or synthetic transcript instructions never
> mix into my authored request words.

### A reviewed email or voice-note transcript flag travels in structured turn context, never inside the owner's request text

When the owner sends a turn carrying a reviewed email from Inbox or a saved
voice-note transcript attached from Notes, the turn's `text` carries strictly
the owner's trimmed typed text (including `""` when the owner sent only the
attachment), never email headers, email body JSON, or a synthetic voice-note
instruction prefix. The reviewed email is normalized and validated against the
agent's `ReviewedEmail` schema at review time and revalidated on send so it
goes in structured turn context (`metadata.reviewedEmail`), while the
voice-note transcript goes as `metadata.useSelectedVoiceNoteTranscript: true`
bound to the non-sensitive selected `saved-note` observation, both encoded
through `encodeTurnContext` only for a peer that takes optional turn-context
fields. When peer support has not yet loaded or failed transiently on this
connection, Alpha re-checks `/api/status` before refusing; when the peer does
not take optional turn-context fields, Alpha refuses to post a turn carrying a
reviewed email or voice-note transcript rather than concatenating untrusted
data into `text` or silently dropping the attachment. If Alpha cannot confirm
support, the words and the chip stay in the same draft for the same owner
and open item. A later attempt still checks the current item and the agent
before sending. A turn sent with only
the reviewed email or transcript draws no empty bubble of the owner's, live
or read again from history.

```quint
pure def sendsReviewedEmail(hasMail: bool, validMail: bool, peerTakes: bool): bool =
  hasMail and validMail and peerTakes

pure def sendsVoiceNoteTranscript(hasTranscript: bool, exactNote: bool, sensitive: bool, peerTakes: bool): bool =
  hasTranscript and exactNote and not(sensitive) and peerTakes

pure def turnContextCarriesAttachment(hasMail: bool, validMail: bool, hasTranscript: bool, exactNote: bool, sensitive: bool, peerTakes: bool): bool =
  (not(hasMail) or sendsReviewedEmail(hasMail, validMail, peerTakes))
    and (not(hasTranscript) or sendsVoiceNoteTranscript(hasTranscript, exactNote, sensitive, peerTakes))

pure def lawInvalidReviewedEmailRefusesTurn(hasTranscript: bool, exactNote: bool, sensitive: bool, peerTakes: bool): bool =
  not(turnContextCarriesAttachment(true, false, hasTranscript, exactNote, sensitive, peerTakes))

pure def lawSensitiveScreenRefusesVoiceNoteTranscript(hasMail: bool, validMail: bool, exactNote: bool, peerTakes: bool): bool =
  not(turnContextCarriesAttachment(hasMail, validMail, true, exactNote, true, peerTakes))

pure def lawUnsupportedPeerRefusesStructuredContextAttachment(hasMail: bool, hasTranscript: bool, validMail: bool, exactNote: bool, sensitive: bool): bool =
  (hasMail or hasTranscript) implies not(turnContextCarriesAttachment(hasMail, validMail, hasTranscript, exactNote, sensitive, false))
```

## Story: Let my agent see the Telegram or Slack chat I have open

> As the owner, when I ask about the Telegram chat or Slack channel or
> thread I have open, I want my agent to see only a bounded snapshot of that
> conversation when I allowed it, never while signing in or entering a code
> or password, and never once I turned that share off.

### A turn carries bounded Telegram or Slack context only while that app is in front, authenticated, non-sensitive, allowed by Settings' privacy share, and taken by the peer

Telegram, Slack and Signal each hand over at most the last 15 messages
(`messagingContextMessages`), 6000 characters of them in all
(`messagingContextChars`), and non-secret draft metadata, stripped of every
code, password, QR token, OAuth secret and session token. When the screen
is sensitive, the session is not authenticated, the matching privacy share
(`TelegramContext`, `SlackContext` or `SignalContext`) is off or unread, or another app is in
front, nothing of the chat leaves the phone.

```quint
type MessagingApp = NoMessaging | OnTelegram | OnSlack | OnSignal

pure val messagingContextMessages = 15
pure val messagingContextChars = 6000

pure def asksForMessagingContext(observed: bool, app: MessagingApp, authenticated: bool, shareAllowed: bool): bool =
  observed and app != NoMessaging and authenticated and shareAllowed

pure def sendsMessagingContext(observed: bool, app: MessagingApp, authenticated: bool, shareAllowed: bool, handed: bool, peer: Peer): bool =
  asksForMessagingContext(observed, app, authenticated, shareAllowed) and handed and peer.takes

pure def lawASensitiveScreenSendsNoMessagingContext(app: MessagingApp, authenticated: bool, shareAllowed: bool, handed: bool, peer: Peer): bool =
  not(sendsMessagingContext(false, app, authenticated, shareAllowed, handed, peer))

pure def lawOffMessagingNoMessagingContextIsSent(authenticated: bool, shareAllowed: bool, handed: bool, peer: Peer): bool =
  not(sendsMessagingContext(true, NoMessaging, authenticated, shareAllowed, handed, peer))

pure def lawUnauthenticatedSendsNoMessagingContext(app: MessagingApp, shareAllowed: bool, handed: bool, peer: Peer): bool =
  not(sendsMessagingContext(true, app, false, shareAllowed, handed, peer))

pure def lawDisallowedShareSendsNoMessagingContext(app: MessagingApp, authenticated: bool, handed: bool, peer: Peer): bool =
  not(sendsMessagingContext(true, app, authenticated, false, handed, peer))
```

## Story: Let my agent see what Maps shows when I ask about it

> As the owner, when I ask about the place or route Maps shows, I want my
> agent to know which one I mean without seeing it, so that it can ask to
> read exactly that one, and only after I approve.

### A turn names the place, route or search Maps shows as its selected object only while Maps is in front and nothing else is selected

Maps names it by an opaque handle and revision that it keeps while the
same selection stays shown, never a place id. Nothing of the place itself
travels with the turn.

```quint
type MapsShown = Nothing | Place | Route | Search

pure def namesMaps(observed: bool, onMaps: bool, otherSelected: bool, shown: MapsShown): bool =
  observed and onMaps and not(otherSelected) and shown != Nothing

pure def lawOffMapsNothingOfMapsIsNamed(shown: MapsShown): bool = not(namesMaps(true, false, false, shown))

pure def lawASensitiveScreenNamesNothingOfMaps(shown: MapsShown): bool = not(namesMaps(false, true, false, shown))

pure def lawAnotherSelectionWins(shown: MapsShown): bool = not(namesMaps(true, true, true, shown))
```

## Story: Be offered only what this phone can do

> As the owner, I want my agent to propose only phone actions this phone
> can carry out, so that a card never asks me for something that cannot
> happen here.

### Every request of Ask Alpha carries the capabilities this phone runs of those the agent offered, and none when it offered none

The agent offers capabilities when the phone enrolls; each area says what
it runs on this build. Every turn, proposal and view request, and every
voice turn, carries the selection, read again for each request; a name the
agent did not offer is never sent, and an empty selection sends nothing.

On an updated phone, Phone use offers to restore controls only when Core
can verify an existing registration lacks one the phone and agent support.
Only the signed owner can confirm, during the same unlocked visit, for
new private chat and voice requests to create Notes folders or adjust
appearance, text size and volume. The review
lists only missing groups the current phone session can use. Restoring
a permission does not replace an active session or cancel another read.
Core alone checks the registration, consumes the review once within a
minute and verifies the result by reading it back. A changed registration,
busy phone or expired visit requires a fresh review. No request is replayed.
Keys, workflow capabilities and approval settings stay unchanged.

```quint
pure def sentNames(offered: Set[str], runs: Set[str]): Set[str] = offered.intersect(runs)

pure def sendsCapabilities(offered: Set[str], runs: Set[str]): bool = sentNames(offered, runs).size() > 0

pure val offeredValues = Set(Set(), Set("maps.selected-read.v1"), Set("maps.selected-read.v1", "files.browser.v1"))
pure val runsValues = Set(Set(), Set("maps.selected-read.v1"))

pure def lawOnlyOfferedNamesAreSent(offered: Set[str], runs: Set[str]): bool = sentNames(offered, runs).subseteq(offered)

pure def lawNothingOfferedSendsNothing(runs: Set[str]): bool = not(sendsCapabilities(Set(), runs))
```

## Story: Keep my agent on my clock

> As the owner, I want my agent to read times in the time zone my phone
> shows, so that "at nine" is nine where I am.

### The time zone told is the one the phone's interface shows, else the one the screen reported, else the one the agent was launched with, else the host's

```quint
pure def zoneOf(ui: str, reported: str, launched: str, host: str): str =
  if (ui != "") ui else if (reported != "") reported else if (launched != "") launched else host

pure val uiValues = Set("", "Europe/Paris")
pure val reportedValues = Set("", "Asia/Tokyo")

pure def lawTheZoneShownWins(ui: str, reported: str): bool =
  ui != "" implies zoneOf(ui, reported, "UTC", "UTC") == ui

pure def lawAZoneIsAlwaysTold(ui: str, reported: str): bool = zoneOf(ui, reported, "", "UTC") != ""
```

## Story: Know when my words leave the phone

> As the owner, I want to check where my prompts go in Account and
> review a change of provider without a permanent label in chat.

### Account identifies the selected provider and chat keeps the composer free of provider captions

The Language model row in Account opens the provider settings. Those
settings, Runtime status and the confirmation for a change of provider
explain where the owner's words go. The resting controls, empty conversation, draft,
open sheet and voice controls have no provider caption. A consent request
or a problem with a reply can still name the service involved.

```quint
type Inference = OnDevice | Cloud | OwnKey
type InferenceSurface = ProviderSettings | ChatSurface

pure def disclosed(i: Inference, surface: InferenceSurface): bool =
  surface == ProviderSettings and i != OnDevice

pure def lawAHostedModelIsDisclosedInSettings(i: Inference): bool =
  (i == Cloud or i == OwnKey) implies disclosed(i, ProviderSettings)

pure def lawChatHasNoProviderCaption(i: Inference): bool = not(disclosed(i, ChatSurface))

pure def lawOnDeviceIsNotDisclosed(surface: InferenceSurface): bool = not(disclosed(OnDevice, surface))
```
