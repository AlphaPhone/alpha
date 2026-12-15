# Settings

What the owner can see and change about Alpha and the phone, and erasing it
all. This spec is the pages, the way back and the links to other areas.
The rest of the area:

- [Android](./android.md): the hand-over to Android's own settings pages
- [Facts](./facts.md): what the phone reports, read fresh and never guessed, and Set as Home
- [Saved payment cards](./paymentCards.md): metadata-only payment card management in Settings › Privacy › Password manager
- [Preferences](./preferences.md): appearance, text size, Ask before Alpha acts, loading images in Inbox, and the separate Settings app’s display and reboot choices
- [Local PII redaction](./localPii.md): loading and unloading the on-device PII redaction model from Settings › Privacy
- [Activity](./activity.md): the agent's recovery and the phone actions it took or proposed
- [Licences](./licences.md): the licences shipped with Alpha
- [Developer](./developer.md): the Problem log, diagnostics and recovery tools of a development build
- [Reset](./reset.md): erasing all data, decided by the phone
- [Timed read](./timed.md): a read with a time limit, which every asking here uses
- [Network](./network.md): nearby Wi-Fi, a join through Android's approval, and whether the phone is online
- [Carrier & SIM setup](./carrier.md): the identifiers a carrier asks for, read only when the owner asks

Rows of other areas sit on these pages and are theirs: the update rows
on General (the update area); the listening rows and the "Microphone may be on" notice
(the voice area); sign-in, the plan, the AI provider and the agent's
connection, its Cancel and its restart details (the account area); the
access walkthrough and the crash journal (the startup area); collecting
other apps' notifications, their history and recovering notification data
(the notices area); Google Calendar and its saved-event backups (the
calendar area); the conversations (Ask Alpha); and each phone action's custody (the
approvals area). Account opens over the first page as a page of its own, with
Back in its header as every other page has, never as a sheet to drag. Like
every other page it covers the pages under it and leaves Ask Alpha in reach:
the owner asks Ask Alpha about the account section in front, and touching
Ask Alpha never closes it.

Each page rises over the one it was opened from, as Alpha's earlier build
drew it, and the pages on the way to it stay under it; Back takes the page
away at once and shows its parent at the row the owner left. Before Settings
knows its page, it shows the first page's header, never a blank screen.

## Story: Find a setting and come back

> As the owner, I want every setting on a page I can reach in a few taps,
> and Back to return me to the row I left.

### Settings is a small tree of pages, each with one parent

General holds Display, Notifications and Carrier & SIM setup. On a phone
it also offers Sound, Battery and Network, and on an Alpha image, Phone.
In a browser the carrier page gives setup guidance without reading the phone. Privacy
holds Permissions and the three apps with something of their own to set: Inbox,
Calendar and Password manager. There is no page listing the apps. About holds
Agent activity and the Licences. Developer and its Problem log hang from
the first page.

A shortcut opens its requested Settings page once. A recognized theme
shortcut without an explicit page opens Themes & navigation. Only a choice
on the page changes the theme. Opening a shortcut cannot select one for
the owner. Turning the phone leaves the owner on the page they reached.
Restoring the task from Recents never reapplies an old shortcut. A fresh
shortcut can open its own page again.

```quint

type Page = Top | General | Display | Sound | Notifications | Battery | NetworkPage | CarrierPage | CarrierInfoPage | PhonePage | Privacy | Permissions | PrivacyNotifications | InboxApp | CalendarApp | PasswordsPage | BrowserPasswordsPage | About | Activity | Licences | Developer | Problems

pure def passwordPage(page: Page): bool = page == PasswordsPage or page == BrowserPasswordsPage

pure def parent(page: Page): Page =
  if (page == Display or page == Sound or page == Notifications or page == Battery or page == NetworkPage or page == CarrierPage or page == CarrierInfoPage or page == PhonePage) General
  else if (page == Permissions or page == PrivacyNotifications or page == InboxApp or page == CalendarApp or page == PasswordsPage) Privacy
  else if (page == Activity or page == Licences) About
  else if (page == Problems) Developer
  else Top

pure def depth(page: Page): int = if (page == Top) 0 else if (parent(page) == Top) 1 else 2

pure def onTheWay(page: Page, target: Page): bool = page == target or page == parent(target) or page == Top
```

### Each page is one step below its parent, and none is more than two steps from the first

```quint
pure def lawEachPageIsOneStepBelowItsParent(page: Page): bool =
  depth(Top) == 0 and depth(page) <= 2 and (page != Top implies depth(parent(page)) == depth(page) - 1)
```

### Settings remembers the page showing, the row focused on each page on the way to it, and what the build and the phone are

The places are the rows focused on the pages from the first to the one
showing, one for each step. Nothing here outlives Alpha: after a restart
Settings opens at its first page.

```quint
type Settings = { page: Page, places: List[int], told: bool, development: bool, phone: bool, image: bool }

pure val initial: Settings = { page: Top, places: List(0), told: false, development: false, phone: false, image: false }

pure def row(s: Settings, page: Page): int =
  if (onTheWay(page, s.page)) s.places.nthOr(depth(page), 0) else 0

pure def atTop(page: Page): List[int] =
  if (depth(page) == 0) List(0) else if (depth(page) == 1) List(0, 0) else List(0, 0, 0)

pure def refocused(places: List[int], focused: int): List[int] =
  places.removeAt(places.length() - 1).append(focused)
```

### The build says once whether it is a development build, and the phone whether Alpha runs on a phone and on an Alpha image

The Developer page and its Problem log exist only in a development build,
Network and the carrier identifiers only on a phone, and the carrier
guidance without identifiers only in a browser. The Phone page is only on
an Alpha image, which is a phone. What the build
and the phone are never changes while Alpha runs. A development build is
the development server or a build that allows test mocks
([platform](../platform/index.md)), opened with the explicit `?tools=1`
query, as Alpha's earlier build gated its Developer page; that query alone
admits nothing, and a development build opened without it shows Settings
as a production build does. A production build, a release or a debug one,
never shows the developer pages or their controls.

```quint
pure def admitted(s: Settings, page: Page): bool =
  if (page == Developer or page == Problems) s.development
  else if (page == NetworkPage or page == CarrierPage) s.phone
  else if (page == CarrierInfoPage) s.told and not(s.phone)
  else if (page == PrivacyNotifications) s.told
  else if (page == PhonePage) s.image
  else true

pure def canAdmit(s: Settings, development: bool, phone: bool, image: bool): bool = not(s.told) and (image implies phone)

pure def admit(s: Settings, development: bool, phone: bool, image: bool): Settings =
  { ...s, told: true, development: development, phone: phone, image: image }

pure def stepTheBuildIsToldOnce(before: Settings, after: Settings): bool =
  before.told implies (after.told and after.development == before.development and after.phone == before.phone and after.image == before.image)
```

### Before the build has said what it is, it admits no page that needs it, and an Alpha image is always a phone

```quint
pure def alwaysNothingIsAdmittedUntold(s: Settings): bool =
  (not(s.told) implies (not(s.development) and not(s.phone) and not(s.image))) and (s.image implies s.phone)
```

### Every page showing is one this build and phone admit

```quint
pure def alwaysEveryPageShownIsAdmitted(s: Settings): bool = admitted(s, s.page)
```

### A row opens only an admitted page that hangs from the page showing, at its top

In the launcher's General page, the owner can ask Alpha to press Carrier & SIM
setup by its title. On a phone, the same goes for Wi-Fi, Bluetooth and Mobile
data. The titles stay the same as the readings change. Each press takes the
same route as a tap, including the handoff to Android for those three rows.
In standalone Settings on a phone, the visible Carrier & SIM setup row
opens the same [guidance](./carrier.md). The phone confirms the new visit
before reporting it open. Back to General restores focus to that row.
Only the owner can request, refresh or copy identifiers, which stay private.
In native Settings this row is under System. Only the owner can open it.

The native Settings header draws its actions with the same foreground
color as Back so that Refresh is visible in light and dark themes.
Theme names wrap at large text sizes, and screen readers announce the
selected choice. The selection describes the theme for Alpha apps. Settings
counts only the system overlays Android confirms for that theme and names
any it could not confirm. Material You leaves system overlays unchanged.

On the standalone phone, Ask Alpha can open Privacy from Settings and
open Permissions, Inbox or Calendar from Privacy. Each press reports the
page actually shown. Back returns to the parent and restores focus to the
row that opened the page. The screen report names these pages and the
available navigation controls. Sharing choices, account details and
permission changes stay with the owner.

In standalone Settings, opening Display from General is reported once the
Display page shows the settled preference state. Ask Alpha can describe
Display by its fixed title and return to General at the Display row.

```quint
pure def canOpen(s: Settings, page: Page): bool =
  page != Top and page != BrowserPasswordsPage and page != PrivacyNotifications and parent(page) == s.page and admitted(s, page)

pure def open(s: Settings, page: Page): Settings = { ...s, page: page, places: s.places.append(0) }
```

### The owner can open Password manager from the Browser menu

The shortcut opens the same Password manager as the Privacy row. Its Back
goes to the first Settings page. Back from the Privacy row returns to Privacy.
In a browser build the page shows the provider information alone.

```quint
pure def canOpenBrowserPasswords(s: Settings): bool = s.page == Top

pure def openBrowserPasswords(s: Settings): Settings =
  { ...s, page: BrowserPasswordsPage, places: s.places.append(0) }
```

### The Browser shortcut opens Password manager at its top

```quint
pure def stepTheBrowserShortcutReturnsToSettings(before: Settings, via: str, after: Settings): bool =
  via == "openBrowserPasswords" implies
    (before.page == Top and after.page == BrowserPasswordsPage and parent(after.page) == Top)
```

### The owner can open Notifications from App permissions

This replaces App permissions with the same Notifications settings found in
General. Back returns to Privacy at the row the owner left there. A notice
or Ask Alpha opening Notifications still goes back to General.

While the standalone phone shows App permissions, Ask Alpha can describe
its fixed title and press the shown Notifications or Back to Privacy button.
Notifications replaces App permissions and offers its fixed title and Back
to Privacy. Both presses are reported once the destination is showing, with
Privacy returning to its remembered row. The permission reports, channel
names and Android shortcuts stay in Settings. The offers end during an
Android handoff or access review.

```quint
pure def canOpenPrivacyNotifications(s: Settings): bool =
  s.page == Permissions and admitted(s, PrivacyNotifications)

pure def openPrivacyNotifications(s: Settings): Settings =
  { ...s, page: PrivacyNotifications, places: refocused(s.places, 0) }
```

### Notifications reached from App permissions can show with the place on Privacy remembered

```quint
pure def sometimesNotificationsOpenedFromPermissions(s: Settings): bool =
  s.page == PrivacyNotifications and row(s, Privacy) == 2
```

### A notice or Ask Alpha may open a section directly, at its top, and Back from it goes to its parent

Opening Settings from Home shows the first page. A notice or Ask Alpha may
open the first page, General, Display, Sound, Notifications, Battery, Privacy, Permissions,
the Inbox and Calendar pages, or About. Account, Billing, AI and Google
open the corresponding tab owned by the account area. From Android's Ask
Alpha overlay, Settings acknowledges the exact tab it opened before the
handoff is reported as successful. Ask Alpha may also open Agent activity,
only as the owner's chats, with the [conversations](../assistant/chats.md)
listed. The developer pages, the Phone page, Network, Carrier & SIM setup,
Passwords and the licences are never opened this way. At the owner's request, Ask Alpha can change
[the appearance or text size](./preferences.md) and [Android's media,
ring or alarm volume](./facts.md). The owner chooses the other preferences.

```quint
pure def addressable(page: Page): bool =
  page == Top or page == General or page == Display or page == Sound or page == Notifications or page == Battery
    or page == Privacy or page == Permissions or page == InboxApp or page == CalendarApp or page == About or page == Activity

pure def canOpenSection(s: Settings, page: Page): bool = addressable(page)

pure def openSection(s: Settings, page: Page): Settings = { ...s, page: page, places: atTop(page) }
```

### The owner's place on a page is the row focused there

```quint
pure val focusedValues = Set(-1, 0, 2)

pure def canFocus(s: Settings, focused: int): bool = focused >= 0

pure def focus(s: Settings, focused: int): Settings = { ...s, places: refocused(s.places, focused) }
```

### Ask Alpha's check for updates opens General with its place on the update rows

General draws the update rows below its other rows, out of view on a
phone. Opening General for Ask Alpha's check for updates
([Updates](../update/index.md), "Check for updates checks at once, takes
over a check Alpha started on its own, and waits during an install or its
own check") then puts the place on them, as the owner's own focus there
would, so the rows and the check's answer show without scrolling.

```quint
pure val updatesRow = 15

pure def lawTheUpdateRowsArePlacedOnGeneral(s: Settings): bool =
  row(focus(openSection(s, General), updatesRow), General) == updatesRow
```

### Back shows the parent and forgets the page it closed

On the first page there is nothing to go back to inside Settings: the
shell's Back leaves the app.

```quint
pure def canGoBack(s: Settings): bool = s.page != Top

pure def goBack(s: Settings): Settings =
  { ...s, page: parent(s.page), places: s.places.removeAt(s.places.length() - 1) }
```

### Whenever a page closes, other than by opening a section directly, its parent shows at the row the owner left

```quint
pure def stepAClosedPageReturnsToTheRowLeft(before: Settings, via: str, after: Settings): bool =
  after.places.length() < before.places.length() implies
    (via == "openSection" or (after.page == parent(before.page) and after.places == before.places.removeAt(before.places.length() - 1)))
```

### Whenever a page opens by a row, it starts at its top and the page behind keeps its row

```quint
pure def stepOpeningKeepsThePlaceBehind(before: Settings, via: str, after: Settings): bool =
  after.places.length() > before.places.length() implies
    (via == "openSection" or (parent(after.page) == before.page and after.places == before.places.append(0)))
```

### Settings holds one place for each step from the first page to the one showing, and none is negative

So a page opened again starts at its top.

```quint
pure def alwaysOnePlacePerStep(s: Settings): bool =
  s.places.length() == depth(s.page) + 1 and s.places.every(p => p >= 0)
```

### A deep page can be showing with a row remembered behind it

```quint
pure def sometimesDeepWithARowBehind(s: Settings): bool = s.page == Display and row(s, General) == 2
```

### The Problem log can be showing in a development build

```quint
pure def sometimesProblemLogShowing(s: Settings): bool = s.page == Problems
```

### The Phone page can be showing on an Alpha image

```quint
pure def sometimesPhonePageShowing(s: Settings): bool = s.page == PhonePage
```

### The carrier identifiers and Phone are sensitive screens, only on a phone

While either page shows, phone numbers and identifiers stay on the phone.
The browser carrier page contains public setup guidance alone. Password manager is also sensitive on a phone, where it reports Android's autofill choice and takes the owner to Android's own provider selection.
The launcher's assistant context reports the sensitive screen without a
selection or action. In standalone Settings the separate [navigation
controls](../assistant/context.md) offer only the fixed title and Back
on the [untouched setup guidance](./carrier.md). As soon as the owner
requests identifiers the whole page is withheld for that visit. Native
Settings withholds the entire setup page from the start and prevents
screen capture and task previews.

```quint
pure def sensitive(s: Settings): bool = s.page == CarrierPage or s.page == PhonePage or (s.phone and passwordPage(s.page))

pure def alwaysASensitivePageIsOnAPhone(s: Settings): bool = sensitive(s) implies s.phone
```

### An ordinary Settings section is described to Ask Alpha by its public name alone

The name is the fixed section identifier in the view. No entered value, phone fact, permission, licence text or diagnostic record is part of it. The first page and the carrier, phone, passwords, network, activity, developer and licence pages send no selection.

```quint
pure def selectionOf(page: Page): str =
  if (page == General) "settings-general"
  else if (page == Display) "display"
  else if (page == Sound) "sound"
  else if (page == Notifications or page == PrivacyNotifications) "notifications"
  else if (page == Battery) "battery"
  else if (page == Privacy) "settings-privacy"
  else if (page == Permissions) "settings-permissions"
  else if (page == InboxApp) "settings-app-inbox"
  else if (page == CalendarApp) "calendar"
  else if (page == About) "about"
  else ""

pure def lawNoSensitiveSettingsSelection(s: Settings): bool = sensitive(s) implies selectionOf(s.page) == ""
```

### Carrier & SIM setup can be showing on a phone that is no Alpha image

```quint
pure def sometimesCarrierOnALauncher(s: Settings): bool = s.page == CarrierPage and not(s.image)
```

## Story: Reach what another area owns

> As the owner, I want Settings to take me to my account, my Google
> accounts, my calendar, my passwords, the apps whose notifications Alpha
> collects, the listener, my conversations and the access walkthrough,
> without keeping a copy of them.

### Each page links to what another area owns there

While Calendar is open in standalone Settings, Ask Alpha can describe its
fixed title and press Back to Privacy. That press returns to Privacy at the
remembered row even while the connection read is pending. Settings shows
the connection status, Google Calendar and Android Permissions to the owner.

When standalone Settings shows Inbox, Ask Alpha can describe its fixed title
and press Back to Privacy. Privacy returns to the remembered Inbox row.
Google & email, Load images and delivery details are for the owner.

Account and plan is on the first page. Google and email is on the Inbox
page, and Google Calendar and its saved events on the Calendar page. Collecting other apps' notifications, with its
history, is on Notifications. The listener is on Privacy on an Alpha
image, the only phone that has one ([the listener](../voice/listener.md)),
and on the first page while the voice area reports that it could not
confirm the microphone stopped. Where speech goes is shown on Privacy as
the voice area holds it ([where speech goes](../voice/route.md)). The conversations are on Agent activity, and in a development
build the agent's restart details too and, on Developer, the calendar's
backups. Settings hands over and keeps nothing.

```quint
type Neighbour = AccountAndPlan | GoogleAndEmail | CalendarAccount | NotificationCollection | Listener | Conversations | RestartDetails | CalendarBackups

type Effect = Handed({ neighbour: Neighbour }) | ReviewAllAccess
type Moved = { state: Settings, out: List[Effect] }

pure def links(s: Settings, neighbour: Neighbour, micMayBeOn: bool): bool =
  if (neighbour == AccountAndPlan) s.page == Top
  else if (neighbour == GoogleAndEmail) s.page == InboxApp
  else if (neighbour == CalendarAccount) s.page == CalendarApp
  else if (neighbour == NotificationCollection) (s.page == Notifications or s.page == PrivacyNotifications)
  else if (neighbour == Listener) (s.page == Privacy and s.image) or (s.page == Top and micMayBeOn)
  else if (neighbour == Conversations) s.page == Activity
  else if (neighbour == RestartDetails) s.page == Activity and s.development
  else s.page == Developer

pure def canHandOver(s: Settings, neighbour: Neighbour, micMayBeOn: bool): bool = links(s, neighbour, micMayBeOn)

pure def handOver(s: Settings, neighbour: Neighbour, micMayBeOn: bool): Moved = { state: s, out: List(Handed({ neighbour: neighbour })) }
```

### Set up Alpha access opens all permissions in review

The startup area owns the walkthrough and lets the owner choose one access
from its list. A finished walkthrough stays finished.

```quint
pure def canReviewAllAccess(s: Settings): bool = s.page == Privacy

pure def reviewAllAccess(s: Settings): Moved = { state: s, out: List(ReviewAllAccess) }

pure def stepTheWalkthroughOpensFromPrivacy(before: Settings, after: Settings, out: List[Effect]): bool =
  out.every(e => match e {
    | ReviewAllAccess => out.length() == 1 and before.page == Privacy
    | _ => true
  })
```

### Handing over changes nothing in Settings

```quint
pure def stepHandingOverKeepsSettings(before: Settings, after: Settings, out: List[Effect]): bool =
  out.length() > 0 implies (after == before and out.length() == 1)
```

### A development build can show the agent's restart details

```quint
pure def sometimesRestartDetailsOffered(s: Settings): bool = canHandOver(s, RestartDetails, false)
```
