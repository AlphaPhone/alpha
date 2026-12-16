# Preferences

What the owner sets about Alpha itself: its appearance and legible text,
the size of its text, whether Alpha asks before it acts, what it may share
or change without asking (the phone's location, the Browser page open,
Telegram, Slack or Signal context and changes to Gmail, Calendar and Drive), and whether Inbox loads images from the
web. Alerts and their channels are Android's: Settings shows what
the phone reports ([Facts](./facts.md)) and opens Android's page for them
([Android](./android.md)). Recovering notification data, device roles and
alert sounds is offered on the [Developer](./developer.md) page.
In the separate Android Settings app, Device & privacy also offers Smooth
display and a preference for restarting after inactivity.

## Story: Choose how Alpha looks

> As the owner, I want to choose a light or dark Alpha, or follow the
> phone, and to keep my choice.

### Preferences hold the appearance chosen and the one kept, the phone's look, the text size the phone reported, and the device preferences as last read

Who sends an event matters here: the owner chooses, the phone answers and
tells Alpha when it starts, comes back or opens Settings, and the agent
changes only the appearance and the text size, as a step the owner asked it
for. A text size of zero is one the phone has not reported.
Beside the device preferences they hold what Alpha last told the phone the
agent may change in Gmail, Calendar and Drive and whether the phone verified
those switches for the current account.

```quint
import read as R from "../../kit/read"
import timed as T from "./timed"

type Sender = Owner | Agent | Phone
type Theme = System | Light | Dark
type Look = LightLook | DarkLook
type SizeOutcome = Applied | NotConfirmed | NoTextSize
type Notice = Quiet | NotSaved | SizeNotConfirmed | SizeUnavailable | NotRecovered
type Share = AgentLocation | BrowserPage | GmailChanges | CalendarEdits | DriveChanges | TelegramContext | SlackContext | SignalContext

type Preferences = {
  theme: Theme, kept: Theme, legible: bool, keptLegible: bool, keeping: T::Timed, phoneLook: Look,
  size: int, sizing: T::Timed, changing: bool,
  document: T::Timed, askFirst: bool, images: bool, shares: List[Share],
  saving: T::Timed, nextAskFirst: bool, nextImages: bool, nextShares: List[Share],
  recovering: T::Timed, notice: Notice, accountReviewed: bool, agentGoogle: AgentGoogle,
}

type Effect =
  KeepTheme({ keep: int, chosen: Theme, chosenLegible: bool })
  | SetTextSize({ sizeAsk: int, percent: int })
  | ReadTextSize({ sizeRead: int })
  | ReadDocument({ docRead: int })
  | SaveDocument({ save: int, saveAskFirst: bool, saveImages: bool, saveShares: List[Share], saveConsent: AgentGoogle })
  | RecoverDocument({ recovery: int })
type Changed = { state: Preferences, out: List[Effect] }

pure val initial: Preferences = {
  theme: Light, kept: Light, legible: false, keptLegible: false, keeping: T::unasked, phoneLook: LightLook,
  size: 0, sizing: T::unasked, changing: false,
  document: T::unasked, askFirst: true, images: false, shares: List(),
  saving: T::unasked, nextAskFirst: true, nextImages: false, nextShares: List(),
  recovering: T::unasked, notice: Quiet, accountReviewed: false, agentGoogle: Unsaid,
}

pure val limit = 10000
pure val atValues = Set(0, 4000, 20000)
pure val nowValues = Set(0, 4000, 20000, 40000)
```

### The owner changes a preference, the agent only the appearance and the text size, and the phone none

Asked in Ask Alpha for light, dark or the phone's own look, or for larger or
smaller text, the agent changes it as the owner's own tap in Display would:
the same choice, kept or applied by the phone the same way, and taken back
the same way when the phone does not keep it. Legible text, what Alpha asks
before it acts, what it loads and what it shares stay the owner's alone.
Display leaves the Legible text switch out of Ask Alpha's screen controls.
On Display, Ask Alpha can press the named appearance and text size choices.
It reports a change only after the phone confirms the choice.

```quint
pure def chooses(by: Sender): bool = by == Owner

pure def restyles(by: Sender): bool = by == Owner or by == Agent

pure def lawOnlyTheOwnerAndTheAgentRestyleAndOnlyTheOwnerChooses(by: Sender): bool =
  (restyles(by) iff (by == Owner or by == Agent)) and (chooses(by) iff by == Owner) and (chooses(by) implies restyles(by))

pure def answers(by: Sender): bool = by == Phone
```

### Alpha is light or dark as chosen, and follows the phone when the choice is System

Before reading its saved appearance, the page starts light. It then draws
the saved choice, using the phone's look for System. A new choice appears
right away while Alpha asks the phone to keep it.

```quint
pure def shown(s: Preferences): Look =
  if (s.theme == System) s.phoneLook else if (s.theme == Dark) DarkLook else LightLook

pure def lawSystemFollowsThePhone(look: Look): bool =
  val s = { ...initial, theme: System, phoneLook: look }
  shown(s) == look and shown({ ...s, theme: Light }) == LightLook and shown({ ...s, theme: Dark }) == DarkLook

pure def canPhoneLookChanged(s: Preferences, look: Look, by: Sender): bool = answers(by)

pure def phoneLookChanged(s: Preferences, look: Look, by: Sender): Preferences = { ...s, phoneLook: look }
```

### Android's status and navigation bars follow the look Alpha draws

On a phone the shell tells Android each time the look drawn changes, and
never twice in a row for the same look; a browser has no bars to tell.

```quint
pure def barsDark(s: Preferences): bool = shown(s) == DarkLook

pure def lawTheBarsAreDarkExactlyWhenAlphaIs(theme: Theme, look: Look): bool =
  barsDark({ ...initial, theme: theme, phoneLook: look }) iff (theme == Dark or (theme == System and look == DarkLook))
```

### A choice shows at once and is kept on the phone, one at a time, with ten seconds to be kept

```quint
pure def canChooseTheme(s: Preferences, theme: Theme, at: int, by: Sender): bool =
  restyles(by) and not(T::busy(s.keeping))

pure def chooseTheme(s: Preferences, theme: Theme, at: int, by: Sender): Changed =
  val asking = T::ask(s.keeping, at, limit)
  { state: { ...s, theme: theme, keeping: asking, notice: Quiet }, out: List(KeepTheme({ keep: asking.read.ticket, chosen: theme, chosenLegible: s.legible })) }
```

### Legible text is turned on or off by the owner and kept with the appearance, the same way

Alpha then draws its text in a heavier, more open face.

```quint
pure def canSetLegible(s: Preferences, legible: bool, at: int, by: Sender): bool =
  chooses(by) and not(T::busy(s.keeping)) and legible != s.legible

pure def setLegible(s: Preferences, legible: bool, at: int, by: Sender): Changed =
  val asking = T::ask(s.keeping, at, limit)
  { state: { ...s, legible: legible, keeping: asking, notice: Quiet }, out: List(KeepTheme({ keep: asking.read.ticket, chosen: s.theme, chosenLegible: legible })) }
```

### A choice that could not be kept in time is taken back, and Alpha says it was not saved

```quint
pure val keepValues = Set(1, 2)

pure def notKept(keeping: T::Timed, s: Preferences): Preferences = { ...s, keeping: keeping, theme: s.kept, legible: s.keptLegible, notice: NotSaved }

pure def canThemeKept(s: Preferences, keep: int, ok: bool, by: Sender): bool = answers(by) and T::canAnswer(s.keeping, keep)

pure def themeKept(s: Preferences, keep: int, ok: bool, by: Sender): Preferences =
  if (ok) { ...s, keeping: T::answer(s.keeping, true), kept: s.theme, keptLegible: s.legible }
  else notKept(T::answer(s.keeping, false), s)

pure def canGiveUpKeeping(s: Preferences, now: int, by: Sender): bool = answers(by) and T::canGiveUp(s.keeping, now)

pure def giveUpKeeping(s: Preferences, now: int, by: Sender): Preferences = notKept(T::answer(s.keeping, false), s)
```

### Once nothing is being kept, the appearance and legible text shown are the ones kept

```quint
pure def alwaysTheAppearanceShownIsKept(s: Preferences): bool =
  not(T::busy(s.keeping)) implies (s.theme == s.kept and s.legible == s.keptLegible)
```

### Asked to change the appearance, the agent chooses it as the owner would, and never the legible text

What Ask Alpha does with "Turn on dark mode": the choice shows at once and
is kept on the phone, and Ask Alpha reports the appearance the phone kept.

```quint
pure def lawTheAgentChoosesALookOnlyWhileNoneIsBeingKept(s: Preferences, theme: Theme, at: int): bool =
  canChooseTheme(s, theme, at, Agent) iff not(T::busy(s.keeping))

pure def lawTheAgentNeverSetsLegibleText(s: Preferences, legible: bool, at: int): bool =
  not(canSetLegible(s, legible, at, Agent))
```

### A dark choice can be kept

```quint
pure def sometimesDarkIsKept(s: Preferences): bool = s.kept == Dark and s.keeping.read.status == R::Loaded
```

### A choice can fail to be kept

```quint
pure def sometimesNotSaved(s: Preferences): bool = s.notice == NotSaved and s.keeping.read.status == R::Failed
```

## Story: Make the text larger or smaller

> As the owner, I want Alpha's text at the size I can read, and to know
> when the phone did not apply it.

### Text is 75, 100, 115, 130 or 150 percent, applied by the phone, one change or read at a time

Asked for larger or smaller text, the agent asks for the next of the five
in that direction, and for none past the largest or the smallest; asked
for a percentage, it asks for the nearest of the five, the smaller of two
as near.

```quint
pure val sizes: List[int] = List(75, 100, 115, 130, 150)
pure val percentValues = Set(0, 90, 100, 150)

pure def canChooseSize(s: Preferences, percent: int, at: int, by: Sender): bool =
  restyles(by) and sizes.includes(percent) and percent != s.size and not(T::busy(s.sizing))

pure def larger(held: int): int = sizes.foldl(0, (found, percent) => if (found == 0 and percent > held) percent else found)

pure def smaller(held: int): int = sizes.foldl(0, (found, percent) => if (percent < held) percent else found)

pure def nearest(percent: int): int =
  sizes.foldl(100, (found, one) => if ((one - percent) * (one - percent) < (found - percent) * (found - percent)) one else found)

pure def lawAStepOfTextSizeIsTheNextSizeOrNone(percent: int): bool =
  (larger(percent) == 0 or (sizes.includes(larger(percent)) and larger(percent) > percent))
  and (smaller(percent) == 0 or (sizes.includes(smaller(percent)) and smaller(percent) < percent))
  and sizes.includes(nearest(percent))

pure def chooseSize(s: Preferences, percent: int, at: int, by: Sender): Changed =
  val asking = T::ask(s.sizing, at, limit)
  { state: { ...s, sizing: asking, changing: true, notice: Quiet }, out: List(SetTextSize({ sizeAsk: asking.read.ticket, percent: percent })) }
```

### The size is read from the phone; until the phone reports one, Alpha says it is unavailable

```quint
pure def readSize(at: int, s: Preferences): Changed =
  val asking = T::ask(s.sizing, at, limit)
  { state: { ...s, sizing: asking, changing: false, size: 0 }, out: List(ReadTextSize({ sizeRead: asking.read.ticket })) }

pure val sizeAskValues = Set(1, 2)

pure def canSizeReported(s: Preferences, sizeAsk: int, percent: int, by: Sender): bool =
  answers(by) and not(s.changing) and T::canAnswer(s.sizing, sizeAsk)

pure def sizeReported(s: Preferences, sizeAsk: int, percent: int, by: Sender): Preferences =
  if (sizes.includes(percent)) { ...s, sizing: T::answer(s.sizing, true), size: percent }
  else { ...s, sizing: T::answer(s.sizing, false), size: 0 }
```

### The size shown is the one the phone says it applied; when it cannot say, Alpha says so and reads the size again

After a change the phone did not confirm, Alpha no longer knows the size on
screen, so it says so and reads it. When the phone says it has no text
size, Alpha shows the size as unavailable and says so, and does not read
it again.
Ask Alpha reports the requested size as applied only when the phone
confirms that size or the subsequent read finds it.

```quint
pure def canSizeApplied(s: Preferences, sizeAsk: int, result: SizeOutcome, percent: int, at: int, by: Sender): bool =
  answers(by) and s.changing and T::canAnswer(s.sizing, sizeAsk) and (result == Applied implies sizes.includes(percent))

pure def sizeApplied(s: Preferences, sizeAsk: int, result: SizeOutcome, percent: int, at: int, by: Sender): Changed =
  if (result == Applied) { state: { ...s, sizing: T::answer(s.sizing, true), changing: false, size: percent }, out: List() }
  else if (result == NotConfirmed) readSize(at, { ...s, sizing: T::answer(s.sizing, false), notice: SizeNotConfirmed })
  else { state: { ...s, sizing: T::answer(s.sizing, false), changing: false, size: 0, notice: SizeUnavailable }, out: List() }
```

### A change not answered in time counts as not confirmed, and a read not answered in time leaves the size unavailable

```quint
pure def canGiveUpOnSize(s: Preferences, now: int, by: Sender): bool = answers(by) and T::canGiveUp(s.sizing, now)

pure def giveUpOnSize(s: Preferences, now: int, at: int, by: Sender): Changed =
  if (s.changing) readSize(at, { ...s, sizing: T::answer(s.sizing, false), notice: SizeNotConfirmed })
  else { state: { ...s, sizing: T::answer(s.sizing, false), size: 0 }, out: List() }
```

### Every change or read of the text size ends

```quint
pure def leadsToASizeAskingEnds(s: Preferences, later: Preferences): bool = T::busy(s.sizing) implies not(T::busy(later.sizing))

pure val fair_giveUpOnSize = "weak"
```

### The size is one of the five, or unavailable, and is unavailable while a read is pending

While the phone is asked to read the size, the size is unavailable. While
it is asked to change it, the size it last applied or reported still
shows until it answers.

```quint
pure def alwaysTheSizeIsOneOfTheFiveOrUnavailable(s: Preferences): bool =
  (s.size == 0 or sizes.includes(s.size)) and ((T::busy(s.sizing) and not(s.changing)) implies s.size == 0)
```

### The size shown changes to a size only when the phone reported or applied it

```quint
pure def stepTheSizeIsOneThePhoneGave(before: Preferences, via: str, after: Preferences): bool =
  (after.size != before.size and after.size != 0) implies ((via == "sizeApplied" or via == "sizeReported") and after.sizing.read.status == R::Loaded)
```

### At 150 percent other areas lay out one column

```quint
pure def largeText(s: Preferences): bool = s.size >= 150
```

### The largest text can be applied

```quint
pure def sometimesLargestText(s: Preferences): bool = largeText(s) and s.sizing.read.status == R::Loaded and not(s.changing)
```

### A size can go unconfirmed while Alpha reads it again

```quint
pure def sometimesSizeNotConfirmed(s: Preferences): bool = s.notice == SizeNotConfirmed and T::busy(s.sizing)
```

### The size can be unavailable

```quint
pure def sometimesSizeUnknown(s: Preferences): bool = s.size == 0 and s.sizing.read.status == R::Failed

pure def sometimesNoTextSizeOnThisPhone(s: Preferences): bool = s.notice == SizeUnavailable
```

## Story: Decide whether Alpha asks before it acts

> As the owner, I want Alpha to ask me before it acts unless I turned that
> off, and to keep asking whenever it cannot tell what I chose.

### Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts

The approvals area asks it before carrying one out. Settings names the
covered actions under the switch as Alpha's earlier build did: Web, Camera,
Photos, the texter's number and text drafts. A text Alpha drafts is only
ever sent by the owner's own tap. Writing a note and moving between Alpha's
own screens are never held for it, and neither is pressing the answer to a
question the screen in front asks, in Photos, Files or anywhere else, once
the owner's own words clearly choose it: their words are the approval it
asks for (`spec/app/assistant/context.md`).

```quint
type Act = WebAction | CameraAction | PhotosAction | FilesAction | TexterNumberRead | TextDraft | NoteWrite | InAppMove | ScreenAnswer

pure def governed(act: Act): bool =
  act == WebAction or act == CameraAction or act == PhotosAction or act == FilesAction or act == TexterNumberRead or act == TextDraft

pure def lawAnAnswerTheOwnersWordsChoseIsNeverHeld(act: Act): bool = act == ScreenAnswer implies not(governed(act))
```

### The device preferences are read when Alpha starts, when Settings opens, when Alpha comes back while Settings shows, after a change the phone did not answer in time and when that recovery ends, with ten seconds to answer, never while a change or a recovery is in flight

They hold Ask before Alpha acts, Load images in Inbox, and what Alpha may
share or change without asking. On a phone updated from the previous
Alpha, which kept these in a document of its own, the phone reads that
document, once, while it has none of Alpha's: the choices made there stay,
and a choice it lacks starts as on a new phone. Alpha never writes the
previous document. A change the phone did not answer in time may still
have been kept, so the phone reads them again once it has finished with
that change, and Settings shows what it kept. When a recovery ends,
answered or given up, the phone reads them again as well.

```quint
pure def readAgain(at: int, s: Preferences): Changed =
  val asking = T::ask(s.document, at, limit)
  { state: { ...s, document: asking }, out: List(ReadDocument({ docRead: asking.read.ticket })) }

pure def free(s: Preferences): bool = not(T::busy(s.document)) and not(T::busy(s.saving)) and not(T::busy(s.recovering))

pure def canOpened(s: Preferences, at: int, by: Sender): bool = answers(by) and free(s)

pure def opened(s: Preferences, at: int, by: Sender): Changed = readAgain(at, s)

pure def canResumed(s: Preferences, at: int, showing: bool, by: Sender): bool = answers(by) and showing and free(s)

pure def resumed(s: Preferences, at: int, showing: bool, by: Sender): Changed = readAgain(at, s)

pure def stepTheDocumentIsReadOnlyWhenDue(before: Preferences, via: str, after: Preferences): bool =
  after.document.read.ticket != before.document.read.ticket implies
    (via == "start" or via == "giveUpOnSaving" or ((via == "opened" or via == "resumed" or via == "recovered" or via == "giveUpOnRecovery") and not(T::busy(before.saving))))
```

### A new phone starts with device defaults and no permission to change a signed-in Google account

Location is on because the launcher already holds the location grant on an
Alpha image; the owner turns any of these off here, or revokes the grant in
Android. A recovery restores device defaults. For a signed-in account
the phone replaces the three Google switches with the decisions that
[Agent access](../account/access.md) has verified for that account. An
absent decision means off. Reading or recovering device preferences
cannot grant account permissions. A device default alone never authorizes
the resident to change Gmail, Calendar or Drive.

```quint
type Chosen = { askFirst: bool, images: bool, shares: List[Share] }

pure val newPhone: Chosen = {
  askFirst: false, images: true,
  shares: List(AgentLocation, BrowserPage, GmailChanges, CalendarEdits, DriveChanges, TelegramContext, SlackContext, SignalContext),
}

pure def lawANewPhoneOffersEveryDeviceChoice(share: Share): bool = newPhone.shares.includes(share) and not(newPhone.askFirst) and newPhone.images
```

### What the phone could not read is taken as asking first, loading no images and sharing nothing

The phone reports the document readable, with its values, or not. It marks
the Google switches reviewed only after reading them for the current credential.

```quint
pure val docReadValues = Set(1, 2, 3)
pure val sharesValues = Set(
  List(),
  List(AgentLocation, BrowserPage, TelegramContext),
  List(AgentLocation, BrowserPage, GmailChanges, CalendarEdits, DriveChanges, TelegramContext, SlackContext, SignalContext))
pure val shareValues = Set(AgentLocation, BrowserPage, GmailChanges, CalendarEdits, DriveChanges, TelegramContext, SlackContext, SignalContext)

pure def safe(document: T::Timed, s: Preferences): Preferences = { ...s, document: document, askFirst: true, images: false, shares: List(), accountReviewed: false }

pure def canDocumentRead(s: Preferences, docRead: int, readable: bool, accountReviewed: bool, askFirst: bool, images: bool, shares: List[Share], by: Sender): bool =
  answers(by) and T::canAnswer(s.document, docRead)

pure def documentRead(s: Preferences, docRead: int, readable: bool, accountReviewed: bool, askFirst: bool, images: bool, shares: List[Share], by: Sender): Preferences =
  if (readable) { ...s, document: T::answer(s.document, true), askFirst: askFirst, images: images, shares: shares, accountReviewed: accountReviewed, agentGoogle: accountConsent(readable, accountReviewed, shares) }
  else { ...safe(T::answer(s.document, false), s), agentGoogle: consentOf(List()) }

pure def canGiveUpOnDocument(s: Preferences, now: int, by: Sender): bool = answers(by) and T::canGiveUp(s.document, now)

pure def giveUpOnDocument(s: Preferences, now: int, by: Sender): Preferences = { ...safe(T::answer(s.document, false), s), agentGoogle: consentOf(List()) }

pure def alwaysAnUnreadDocumentIsSafe(s: Preferences): bool =
  (s.document.read.status == R::Idle or s.document.read.status == R::Failed) implies (s.askFirst and not(s.images) and s.shares.length() == 0)
```

### Every read of the device preferences ends, answered or given up

```quint
pure def leadsToADocumentReadEnds(s: Preferences, later: Preferences): bool =
  T::busy(s.document) implies not(T::busy(later.document))

pure val fair_giveUpOnDocument = "weak"
```

### Alpha asks before it acts unless the phone read that the owner turned it off, and loads images only when the phone read that the owner turned it on

Other areas ask these before acting or loading. While the document is being
read again, Alpha asks first.

```quint
pure def asksBeforeActing(s: Preferences, act: Act): bool =
  governed(act) and (s.document.read.status != R::Loaded or s.askFirst)

pure def loadsImages(s: Preferences): bool = s.document.read.status == R::Loaded and s.images
```

### Alpha shares the phone's location, the Browser page open, or Telegram, Slack or Signal screen context with a chat turn, and changes Gmail, Calendar or Drive, only when the phone read that the owner allowed it

Each turn reads this just before it is sent, so the first turn after a
start reads what the phone kept. A private tab, a sign-in page, or any
Telegram, Slack or Signal authentication or OAuth consent screen is never shared.

```quint
pure def googleChange(share: Share): bool = Set(GmailChanges, CalendarEdits, DriveChanges).contains(share)
pure def allows(s: Preferences, share: Share): bool =
  s.document.read.status == R::Loaded and s.shares.includes(share) and (not(googleChange(share)) or s.accountReviewed)

pure def lawAnUnreadDocumentSharesNothing(share: Share): bool = not(allows(initial, share))
```

### The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer

eliza's agent takes the owner's consent to change Gmail, edit Calendar,
and change Drive only from its launch (the pinned eliza's
`spec/os/agentService/config.md`, "A launch carries the Google consent the
owner saved, else the host file's"). The phone supplies the host with
the choices read back for this owner and credential. An unsigned device
choice, stale credential or an unverified account permits no changes.
Signing in rechecks the saved switches for the same organization and
user. Settings can ask the host to apply a change only for the credential
whose switches the owner reviewed. A refused change leaves the prior
consent in force. The host restarts a running or starting agent when the
consent changes. Before the first read the host keeps only an already
verified consent for this owner or allows none. A browser launches no agent.

A change to Gmail changes, Calendar edits or Drive changes is saved only once the host
has taken it: the save carries the new consent, and when the host refuses
it the phone puts back the document it had and answers that the change was
not saved, so Settings never shows a refused change as saved. A save that
changes none of them carries none. The phone finishes one save, with its host
call and any putting back, before it starts a read or tells the host
another consent. Settings can still show what a read gave before the host
has taken it; a consent the host refused at a read is told again at the
next read.

```quint
type AgentGoogle = Unsaid | Consents({ gmailChanges: bool, calendarEdits: bool, driveChanges: bool })

pure def consentOf(shares: List[Share]): AgentGoogle =
  Consents({ gmailChanges: shares.includes(GmailChanges), calendarEdits: shares.includes(CalendarEdits), driveChanges: shares.includes(DriveChanges) })

pure def accountConsent(verified: bool, reviewed: bool, shares: List[Share]): AgentGoogle =
  if (verified and reviewed) consentOf(shares) else consentOf(List())

pure def lawDeviceDefaultsAloneGrantNoAccountChanges(verified: bool): bool =
  accountConsent(verified, false, newPhone.shares) == consentOf(List())
    and accountConsent(false, verified, newPhone.shares) == consentOf(List())

pure def consentChanged(accountReviewed: bool, was: List[Share], shares: List[Share]): AgentGoogle =
  if (consentOf(shares) == consentOf(was)) Unsaid else accountConsent(true, accountReviewed, shares)

pure def lawASaveCarriesTheConsentItChanges(on: bool): bool =
  consentChanged(true, List(AgentLocation, CalendarEdits), List(AgentLocation, CalendarEdits, BrowserPage)) == Unsaid
    and consentChanged(true, List(AgentLocation, CalendarEdits), if (on) List(AgentLocation, CalendarEdits, GmailChanges) else List(AgentLocation))
      == Consents({ gmailChanges: on, calendarEdits: on, driveChanges: false })
    and consentChanged(true, List(CalendarEdits, DriveChanges), List(CalendarEdits))
      == Consents({ gmailChanges: false, calendarEdits: true, driveChanges: false })
    and consentChanged(false, List(), newPhone.shares) == consentOf(List())

pure def alwaysTheAgentIsAllowedWhatThePhoneLastReadOrSaved(s: Preferences): bool =
  (s.document.read.status == R::Loaded implies s.agentGoogle == Consents({
    gmailChanges: allows(s, GmailChanges), calendarEdits: allows(s, CalendarEdits), driveChanges: allows(s, DriveChanges),
  }))
    and (s.document.read.status == R::Failed implies s.agentGoogle == consentOf(List()))

pure def stepTheAgentIsToldOnlyWhatThePhoneAnswered(before: Preferences, via: str, after: Preferences): bool =
  after.agentGoogle != before.agentGoogle implies
    (via == "documentRead" or via == "giveUpOnDocument" or via == "documentSaved" or (via == "start" and after.agentGoogle == Unsaid))
```

### The owner changes Ask before Alpha acts, Load images or what Alpha may share only once the phone has read them, one save at a time, with ten seconds to save

On the launcher's Privacy page, when I type a request to turn the one
available Ask before Alpha acts switch on or off, Settings shows me the
change for review. Only my confirmation can start the same save as my own
tap on the switch. Alpha cannot see or press the confirmation. Cancel, Back, leaving
Privacy or another read or save of the preferences ends the review. A
request for the value already saved leaves the switch alone.

```quint
pure def editable(s: Preferences, by: Sender): bool =
  chooses(by) and s.document.read.status == R::Loaded and not(T::busy(s.saving))

pure def saveDocument(at: int, askFirst: bool, images: bool, shares: List[Share], s: Preferences): Changed =
  val asking = T::ask(s.saving, at, limit)
  {
    state: { ...s, saving: asking, nextAskFirst: askFirst, nextImages: images, nextShares: shares, notice: Quiet },
    out: List(SaveDocument({ save: asking.read.ticket, saveAskFirst: askFirst, saveImages: images, saveShares: shares, saveConsent: consentChanged(s.accountReviewed, s.shares, shares) })),
  }

pure def canSetAskFirst(s: Preferences, askFirst: bool, at: int, by: Sender): bool = editable(s, by) and askFirst != s.askFirst

pure def setAskFirst(s: Preferences, askFirst: bool, at: int, by: Sender): Changed = saveDocument(at, askFirst, s.images, s.shares, s)

pure def canSetImages(s: Preferences, images: bool, at: int, by: Sender): bool = editable(s, by) and images != s.images

pure def setImages(s: Preferences, images: bool, at: int, by: Sender): Changed = saveDocument(at, s.askFirst, images, s.shares, s)

pure def canSetShare(s: Preferences, share: Share, on: bool, at: int, by: Sender): bool = editable(s, by) and on != s.shares.includes(share)

pure def setShare(s: Preferences, share: Share, on: bool, at: int, by: Sender): Changed =
  saveDocument(at, s.askFirst, s.images, if (on) s.shares.append(share) else s.shares.select(x => x != share), s)

pure def alwaysASaveBuildsOnWhatWasRead(s: Preferences): bool =
  T::busy(s.saving) implies s.document.read.status == R::Loaded
```

### A change takes effect when the phone saved it; when the phone refuses it, Alpha says it was not saved and nothing changes; when the phone does not answer in time, Alpha says it was not saved and reads the device preferences again

```quint
pure val saveValues = Set(1, 2)

pure def canDocumentSaved(s: Preferences, save: int, ok: bool, by: Sender): bool = answers(by) and T::canAnswer(s.saving, save)

pure def documentSaved(s: Preferences, save: int, ok: bool, by: Sender): Preferences =
  if (ok) { ...s, saving: T::answer(s.saving, true), askFirst: s.nextAskFirst, images: s.nextImages, shares: s.nextShares, agentGoogle: accountConsent(ok, s.accountReviewed, s.nextShares) }
  else { ...s, saving: T::answer(s.saving, false), notice: NotSaved }

pure def canGiveUpOnSaving(s: Preferences, now: int, by: Sender): bool = answers(by) and T::canGiveUp(s.saving, now)

pure def giveUpOnSaving(s: Preferences, now: int, at: int, by: Sender): Changed = readAgain(at, { ...s, saving: T::answer(s.saving, false), notice: NotSaved })
```

### Every save of the device preferences ends

```quint
pure def leadsToASaveEnds(s: Preferences, later: Preferences): bool = T::busy(s.saving) implies not(T::busy(later.saving))

pure val fair_giveUpOnSaving = "weak"
```

### Alpha stops asking first only when the phone has read or saved that the owner turned it off

```quint
pure def stepAskingStopsOnlyOnTheOwnersWord(before: Preferences, via: str, after: Preferences): bool =
  (asksBeforeActing(before, WebAction) and not(asksBeforeActing(after, WebAction))) implies (via == "documentSaved" or via == "documentRead")
```

### When the device preferences cannot be read, the owner can recover them: the phone resets them to its defaults, and they are read again

The owner confirms first: a recovery puts back what a new phone has. A
recovery not answered in ten seconds is given up and the document is read
again; Alpha says when it did not recover.

```quint
pure val recoveryValues = Set(1, 2)

pure def canRecover(s: Preferences, at: int, by: Sender): bool =
  chooses(by) and s.document.read.status == R::Failed and free(s)

pure def recover(s: Preferences, at: int, by: Sender): Changed =
  val asking = T::ask(s.recovering, at, limit)
  { state: { ...s, recovering: asking, notice: Quiet }, out: List(RecoverDocument({ recovery: asking.read.ticket })) }

pure def canRecovered(s: Preferences, recovery: int, ok: bool, at: int, by: Sender): bool =
  answers(by) and T::canAnswer(s.recovering, recovery)

pure def recovered(s: Preferences, recovery: int, ok: bool, at: int, by: Sender): Changed =
  readAgain(at, { ...s, recovering: T::answer(s.recovering, ok), notice: if (ok) Quiet else NotRecovered })

pure def canGiveUpOnRecovery(s: Preferences, now: int, by: Sender): bool = answers(by) and T::canGiveUp(s.recovering, now)

pure def giveUpOnRecovery(s: Preferences, now: int, at: int, by: Sender): Changed =
  readAgain(at, { ...s, recovering: T::answer(s.recovering, false), notice: NotRecovered })
```

### Every recovery ends

```quint
pure def leadsToARecoveryEnds(s: Preferences, later: Preferences): bool = T::busy(s.recovering) implies not(T::busy(later.recovering))

pure val fair_giveUpOnRecovery = "weak"
```

### Recovery is under way only while the device preferences cannot be read, and nothing else is asked of them meanwhile

```quint
pure def alwaysRecoveryOnlyWhenUnread(s: Preferences): bool =
  T::busy(s.recovering) implies (s.document.read.status == R::Failed and s.askFirst and not(s.images) and not(T::busy(s.saving)))
```

### The owner can turn off asking first

```quint
pure def sometimesActsWithoutAsking(s: Preferences): bool =
  not(asksBeforeActing(s, WebAction)) and s.saving.read.status == R::Loaded and not(s.nextAskFirst)
```

### The owner can stop Alpha sharing the Browser page

```quint
pure def sometimesBrowserPageWithheld(s: Preferences): bool =
  s.saving.read.status == R::Loaded and not(s.shares.includes(BrowserPage)) and s.shares.includes(AgentLocation)
```

### The owner can let images load in Inbox

```quint
pure def sometimesImagesLoad(s: Preferences): bool = loadsImages(s) and s.saving.read.status == R::Loaded and s.nextImages
```

### The owner can let the agent edit Calendar and not change Gmail

```quint
pure def sometimesCalendarEditsWithoutGmailChanges(s: Preferences): bool =
  s.agentGoogle == Consents({ gmailChanges: false, calendarEdits: true, driveChanges: false })
    or s.agentGoogle == Consents({ gmailChanges: false, calendarEdits: true, driveChanges: true })
```

### The device preferences can be under recovery, and a recovery can fail

```quint
pure def sometimesRecovering(s: Preferences): bool = T::busy(s.recovering)

pure def sometimesNotRecovered(s: Preferences): bool = s.notice == NotRecovered
```

## Story: Keep my preferences through a restart

> As the owner, I want what I chose to be there when Alpha starts again,
> and nothing half-done to count.

### Alpha starts with the appearance and legible text it kept, or Light and ordinary text when nothing readable was kept, and the phone's look; it reads the text size and the device preferences again, and drops what was in flight

On a phone updated from the previous Alpha, which kept light, dark or the
phone's look on its own, the phone reports that as kept while Alpha has
kept none of its own.

```quint
pure def drop(t: T::Timed): T::Timed = { ...t, read: R::retire(t.read) }

pure def canStart(s: Preferences, by: Sender): bool = answers(by)

pure def start(s: Preferences, at: int, kept: Theme, keptLegible: bool, readable: bool, look: Look, by: Sender): Changed =
  val theme = if (readable) kept else Light
  val legible = readable and keptLegible
  val fresh = safe(drop(s.document), {
    ...s, theme: theme, kept: theme, legible: legible, keptLegible: legible, phoneLook: look, keeping: drop(s.keeping),
    saving: drop(s.saving), recovering: drop(s.recovering), notice: Quiet, agentGoogle: Unsaid,
  })
  val sized = readSize(at, { ...fresh, sizing: drop(s.sizing) })
  val read = readAgain(at, sized.state)
  { state: read.state, out: sized.out.concat(read.out) }

pure def stepStartWaitsForAFreshConsentRead(before: Preferences, via: str, after: Preferences): bool =
  via == "start" implies after.agentGoogle == Unsaid
```

### The appearance kept changes only when the phone saves the requested choice, or when Alpha starts with what it kept

A choice the agent made because the owner asked it to is the owner's
choice here.

```quint
pure def stepTheKeptAppearanceIsTheOwners(before: Preferences, via: str, after: Preferences): bool =
  after.kept != before.kept implies ((via == "themeKept" and after.kept == before.theme) or via == "start")
```

## Story: Check which device settings took effect

> As the owner using Device & privacy in the separate Settings app, I want
> to know which display rate the phone accepted and whether my saved
> restart choice will actually restart my phone.

### Smooth display requests a rate supported by the panel and checks what Android reports

Opening or leaving Settings never waits for a device reading. A pending
battery reading cannot hold back the other device settings or their
readbacks. Leaving cancels publication of that visit's pending readings.

The switch is available when the maximum rounds to at least 90 Hz.
Without permission to modify system settings, it opens the permission
page without writing. Turning it on requests the panel maximum. Turning
it off requests 60 Hz. The page and hub cap the displayed peak at the
panel maximum. An unreadable peak stays unknown and cannot switch
Smooth display on. A change is confirmed only when Android accepted
the write and reports that exact rate within the current panel limit.
Rates below are in millihertz. Zero means no reading or no request.

```quint
pure def requestedPeak(limit: int, permitted: bool, smooth: bool): int =
  if (limit < 89500 or not(permitted)) 0 else if (smooth) limit else 60000

pure def displayPeak(limit: int, reading: int): int =
  if (reading <= 0 or limit <= 0) 0 else if (reading > limit) limit else reading

pure def smoothDisplayOn(limit: int, reading: int): bool =
  displayPeak(limit, reading) >= 89500

pure def peakConfirmed(requested: int, written: bool, currentLimit: int, reading: int): bool =
  requested > 0 and written and reading == requested and requested <= currentLimit

pure def lawPeakRequestStaysWithinThePanel(limit: int, permitted: bool, smooth: bool): bool =
  val target = requestedPeak(limit, permitted, smooth)
  target > 0 implies (permitted and limit >= 89500 and target <= limit)

pure def lawAnUnknownPeakNeverShowsSmoothDisplay(limit: int): bool =
  not(smoothDisplayOn(limit, 0))

pure def lawOnlyAnObservedPeakIsConfirmed(requested: int, written: bool, currentLimit: int, reading: int): bool =
  peakConfirmed(requested, written, currentLimit, reading) implies
    (requested > 0 and displayPeak(currentLimit, reading) == requested)
```

### A saved inactivity timeout alone never counts as an active reboot timer

Settings selects the choice it reads back. If it differs from the request,
Settings reports that it could not confirm the preference. A nonzero
timeout appears as active in the hub only when the system enforces it.
This build saves a preference only. Permission to restart the phone
does not establish that a timer runs.

```quint
type RebootChoice = RebootOff | After12Hours | After18Hours | After24Hours | After72Hours
type RebootStatus = TimerOff | PreferenceOnly | TimerActive

pure def rebootPreferenceSaved(requested: RebootChoice, observed: RebootChoice): bool =
  requested == observed

pure def rebootStatus(observed: RebootChoice, enforced: bool): RebootStatus =
  if (observed == RebootOff) TimerOff else if (enforced) TimerActive else PreferenceOnly

pure def lawAStoredTimeoutCannotStartATimer(observed: RebootChoice): bool =
  rebootStatus(observed, false) != TimerActive
```
