# Shell

Where the owner is in Alpha: on Home or in one of the built-in apps, with
Ask Alpha as a layer over it. Every other area is shown
inside the shell and moves through it.

- [Layers](./layers.md): the sheets, menus and dialogs over the page, and what holds the phone
- [Keyboard and canvas](./keyboard.md): the window without the keyboard, the canvas, text size and Ask Alpha's footprint
- [Focus](./focus.md): where focus goes when the screen changes under the owner
- [Gestures](./gestures.md): what a swipe on the page means
- [Haptics](./haptics.md): touch feedback

## Story: Move between Home and the apps

> As the phone's owner, I want to open an app from Home, go back the way I
> came and return Home in one step, so that I never lose my place.

### The shell holds the apps opened on the way here, the Apps drawer, how far Ask Alpha is raised, and what this phone admits

Home is the empty trail; the app showing is the last one on it. Ask Alpha
rests as a bar, takes typing, opens as a sheet, or fills the screen. An app
rises over Home, which stays where the owner left it and takes no input
underneath; an app opened from another takes that app's place at once,
with nothing of Home between them; going back takes the app away at once.
Home shows under a rising app only until the rise is over, whether it ran
to its end or stopped early. The shell also holds which window Android last
put in front: Home's own, or an app's task.

```quint
type View = Phone | Messages | Inbox | Telegram | Slack | Signal | Calendar | Clock | Reminders | Browser | Camera | Photos | Maps | Notes | Contacts | Files | Drive | Workflows | Wallet | Settings
type Detent = Bar | Typing | Sheet | Full
type TextAsk = NoTextAsk | TextAskVisit({ ticket: int, prior: Detent, closing: bool })
type Front = HomeFront | AppFront({ view: View })
type Shell = { trail: List[View], drawer: bool, assistant: Detent, image: bool, contacts: bool, localComms: bool, route: int, spokenRoute: int, textAsk: TextAsk, textAskThrough: int, front: Front }

pure val initial: Shell = { trail: List(), drawer: false, assistant: Bar, image: false, contacts: false, localComms: false, route: 0, spokenRoute: 0, textAsk: NoTextAsk, textAskThrough: 0, front: HomeFront }
pure val maxTrail = 6

type RouteMove = { before: Shell, after: Shell }
pure def recordRoute(move: RouteMove): Shell =
  if (move.before.trail == move.after.trail and move.before.drawer == move.after.drawer and move.before.assistant == move.after.assistant) move.after
  else { ...move.after, route: move.before.route + 1 }
```

### Changing the open app trail, drawer or panel takes a new route number

A returned route is a new visit even when the same apps and panel are
showing again.

```quint
pure def stepRouteHasItsOwnNumber(before: Shell, after: Shell): bool =
  if (before.trail == after.trail and before.drawer == after.drawer and before.assistant == after.assistant)
    after.route == before.route
  else after.route == before.route + 1
```

### Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it

When Android opens one of these standalone apps on a phone that does not
admit it, the app says it is unavailable on this device and explains that
it requires the Alpha Phone system image. No list, editor or dialer opens.

In the all-in-one Android launcher, an explicit request to open Phone or
Messages can always reach that app's first screen inside Alpha. When the
launcher lacks system access, that screen explains the limit and keeps Ask
Alpha available. It cannot enter the call log, dialer or conversations.
Home and the agent still offer only apps with full access.

```quint
pure def available(s: Shell, view: View): bool =
  if (view == Phone or view == Messages) s.image
  else if (view == Contacts) s.image and s.contacts
  else true

pure def rootAvailable(s: Shell, view: View): bool =
  available(s, view) or (s.localComms and (view == Phone or view == Messages))

pure def lawOnlyPhoneAndMessagesCanShowAccess(s: Shell, view: View): bool =
  (rootAvailable(s, view) and not(available(s, view))) implies
    (s.localComms and not(s.image) and (view == Phone or view == Messages))
```

### The phone says what it admits, and an app it no longer admits leaves the trail

The phone reports system access and Contacts access separately from the
Android launcher's ability to show a local access screen. Losing system
access closes the private view even when its access screen can stay.

```quint
pure def admit(s: Shell, image: bool, contacts: bool, localComms: bool): Shell =
  val told = { ...s, image: image, contacts: contacts, localComms: localComms }
  recordRoute({ before: s, after: { ...told, trail: s.trail.select(view => rootAvailable(told, view)) } })
```

### Opening an app shows it on top, with Ask Alpha where it was unless the full screen would hide the app

The app already showing is not opened again, and the trail keeps the last
six. An Android Ask Alpha visit closes before the owner can open another app.
Switching apps keeps the conversation open, as agent navigation does: Ask
Alpha keeps its sheet or typing over the app, and only the full screen,
which would hide it, lowers to the bar.

```quint
pure def showing(s: Shell, view: View): bool =
  s.trail.length() > 0 and s.trail.nthOr(s.trail.length() - 1, view) == view

pure def canOpenView(s: Shell, view: View): bool =
  s.textAsk == NoTextAsk and available(s, view) and not(showing(s, view))

pure def openView(s: Shell, view: View): Shell =
  val grown = s.trail.append(view)
  recordRoute({ before: s, after: { ...s, trail: if (grown.length() > maxTrail) grown.tail() else grown, drawer: false, assistant: if (s.assistant == Full) Bar else s.assistant } })
```

### The Apps drawer opens on phone Home with Ask Alpha at rest

An app or the Home command closes the drawer. Ask Alpha can rise above it.

```quint
pure def canOpenDrawer(s: Shell, phone: bool): bool =
  phone and s.trail.length() == 0 and not(s.drawer) and s.assistant == Bar

pure def openDrawer(s: Shell, phone: bool): Shell = recordRoute({ before: s, after: { ...s, drawer: true } })

pure def canCloseDrawer(s: Shell): bool = s.drawer

pure def closeDrawer(s: Shell): Shell = recordRoute({ before: s, after: { ...s, drawer: false } })
```

### Apps can open beside the landscape Ask sheet and Close leaves Ask open

On a landscape phone, the quiet Ask sheet can sit beside Home and its
Apps drawer. Apps opens in the left pane
without moving Ask. Close apps closes only the drawer. Escape does the
same with focus inside Apps after its menu is closed. Back keeps its
usual order. After a rotation the drawer remains on the same route, and
a sheet over it takes input before the drawer until they are beside each
other again or the owner lowers Ask.

```quint
pure def adjacentAskSheet(s: Shell, landscapePhone: bool): bool =
  landscapePhone and s.textAsk == NoTextAsk and s.trail.length() == 0 and s.assistant == Sheet

pure def canOpenDrawerBeside(s: Shell, phone: bool, landscapePhone: bool): bool =
  phone and not(s.drawer) and adjacentAskSheet(s, landscapePhone)

pure def openDrawerBeside(s: Shell, phone: bool, landscapePhone: bool): Shell = openDrawer(s, phone)

pure def lawOpeningAppsBesideKeepsAsk(s: Shell, phone: bool, landscapePhone: bool): bool =
  val opened = openDrawerBeside(s, phone, landscapePhone)
  canOpenDrawerBeside(s, phone, landscapePhone)
    implies (opened.drawer and opened.assistant == s.assistant and opened.route == s.route + 1)

pure val eval_witness_canOpenDrawerBeside = (("raise", Sheet), ("openDrawerBeside", true, true))
```

### Ask Alpha rises to typing, a sheet or the full screen

```quint
pure def height(detent: Detent): int =
  if (detent == Bar) 0 else if (detent == Typing) 1 else if (detent == Sheet) 2 else 3

pure def canRaise(s: Shell, detent: Detent): bool = height(detent) > height(s.assistant)

pure def raise(s: Shell, detent: Detent): Shell = recordRoute({ before: s, after: { ...s, assistant: detent } })
```

### On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises

In Classic these apps draw one bar that addresses the person on screen
or Alpha. The app's bar takes the place of the whole resting
[Dock](../assistant/dock.md), even after the owner has stowed or restored
the pill in another app. Tapping Alpha's mark or dragging up opens the
sheet. Closing it restores the app's bar. An ongoing voice conversation
keeps its controls accessible above the bar.
The access screen has no communications bar, so Ask Alpha keeps its own
input there.
The bar or pill stays in reach on Home and in other apps, with a clear
viewfinder for standalone Camera as described below.

The signed standalone Phone, Messages and Contacts apps also keep their
own bottom controls when Ask Alpha rests: over them Core draws no bar, only
Ask Alpha stowed to a small white pill, 64 by 20 points, centred above the
app's bar. A tap or a swipe up on the pill restores Core's centred wide
bar or the compact controls at the owner's chosen edge. The sheet stays
closed. The owner's choice to show these controls lasts until a swipe down,
a fresh foreground report or another app coming to the front. Opening Ask Alpha
from the bar raises it over the app, and an active voice session or action
shows its bar while it runs and leaves the pill stowed for after.
The full-screen app on the phone's main display reports when Android gives
it or takes away the foreground. Core accepts a communications bar only from
these signed apps and releases the space when that activity leaves or its process
ends. The bar and the pill work with Accessibility off.

```quint
pure def barApp(view: View): bool = view == Phone or view == Messages or view == Contacts

pure def ownBarStandsIn(s: Shell): bool =
  s.image and s.assistant == Bar and s.trail.length() > 0 and barApp(s.trail.nthOr(s.trail.length() - 1, Settings))

pure def alwaysHomeKeepsAskAlphasOwnBar(s: Shell): bool = s.trail.length() == 0 implies not(ownBarStandsIn(s))

pure def sometimesAnAppsBarStandsInForAskAlpha(s: Shell): bool = ownBarStandsIn(s)

pure def coreStowed(s: Shell, reported: bool, unstowed: bool, swiped: bool): bool =
  s.assistant == Bar and (swiped or (reported and not(unstowed)))

pure def lawAReportedAppBarStowsCoreUntilTheOwnerUnstows(s: Shell, unstowed: bool, swiped: bool): bool =
  (s.assistant == Bar and not(unstowed)) implies coreStowed(s, true, unstowed, swiped)

pure def lawCoreStowsOnlyAtRest(s: Shell, reported: bool, unstowed: bool, swiped: bool): bool =
  coreStowed(s, reported, unstowed, swiped) implies s.assistant == Bar
```

### Standalone Camera keeps the resting dock off its controls

When signed standalone Camera has the foreground full screen on the main
display, its shutter and other controls stay clear. Ask Alpha's resting
bar and stowed pill are hidden and let touches through. The owner can still
invoke Ask Alpha. Its open sheet, active voice session and action controls
stay available on an unlocked, unprotected screen. When they finish, the
resting dock stays hidden until Camera leaves the foreground.

This works with Accessibility off. Camera reports only its foreground visit
through the same signed channel as the communications apps. The report
grants no access to screen contents or controls. Leaving full screen,
losing the foreground or losing the reporting process releases the space.
An earlier visit cannot replace or release a newer report.

```quint
pure def cameraHidesDock(s: Shell, cameraReported: bool, voiceActive: bool, controlActive: bool): bool =
  cameraReported and s.assistant == Bar and not(voiceActive or controlActive)

pure def lawCameraKeepsActiveAskAlpha(s: Shell, voiceActive: bool, controlActive: bool): bool =
  (s.assistant != Bar or voiceActive or controlActive) implies not(cameraHidesDock(s, true, voiceActive, controlActive))
```

### Back closes one layer: Ask Alpha by a step, then the app on top

The full screen lowers to the sheet, and typing or the sheet to the bar.
When Ask Alpha is at rest, Back closes the drawer before it leaves Home. On
bare Home, Android Back keeps Alpha in front while Alpha holds the HOME
role. Otherwise Android Back moves the task behind the previous one and
keeps the page for the next visit.

```quint
pure def layers(s: Shell): int =
  s.trail.length() + (if (s.drawer) 1 else 0) + (if (s.assistant == Bar) 0 else if (s.assistant == Full) 2 else 1)

pure def canGoBack(s: Shell): bool = s.textAsk == NoTextAsk and layers(s) > 0

pure def goBack(s: Shell): Shell =
  if (s.assistant == Full) recordRoute({ before: s, after: { ...s, assistant: Sheet } })
  else if (s.assistant != Bar) recordRoute({ before: s, after: { ...s, assistant: Bar } })
  else if (s.drawer) closeDrawer(s)
  else recordRoute({ before: s, after: { ...s, trail: s.trail.removeAt(s.trail.length() - 1) } })
```

### On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it

As in Sunday's v119, which drew an app's Back only when Alpha was not the
phone's launcher, the first page of Settings and of Workflows has no Back
control in its header while Alpha is the launcher, and nor has the first
page of Inbox, of Calendar, of Notes, of Files or of Photos (the notes
list, the top of Files, the photo library or albums). A page inside any
of them keeps its Back, and
away from the launcher the first page keeps it too.
The control is only how Back is drawn: Android's own Back gesture still
closes the app as the rule above says.

In a standalone Android app, the header Back lets the current detail,
sheet or assistant visit take its step first. The same is true of the
system gesture, even before Home's first-run walkthrough is finished.
While its page is ready, the standalone app gets Back even if it has
no visible header Back button. Only when the current view declines the
step does it ask Android to put its task in the background. A borrowed
Camera closes its capture instead. If the handoff arrives late or Android
cannot leave the task, the same view stays active and the owner can try
again. When the owner opens the app again, its rendered view and session agree.

Phone, Messages and Contacts draw their first page the same way, as v119's
telephony headers did: the Phone tabs (on Recents, Keypad, Voicemail and
Contacts), the Messages conversation list and the Contacts list have no
Back on the launcher. A conversation, a contact and a new message keep
theirs.

```quint
type AppPage = FirstPage | InnerPage

pure def drawsAppBack(s: Shell, launcher: bool, page: AppPage): bool =
  canGoBack(s) and not(launcher and page == FirstPage)

pure def lawAFirstPageOnTheLauncherDrawsNoBack(s: Shell): bool =
  not(drawsAppBack(s, true, FirstPage)) and drawsAppBack(s, false, FirstPage) == canGoBack(s) and drawsAppBack(s, true, InnerPage) == canGoBack(s)
```

### Returning to the prior communications app keeps Ask Alpha open at its current height

The communications stage asks for this step only when its history names
the preceding app. It can return from Phone, Messages or Contacts to one
of those apps while Ask Alpha is open. An Android Ask Alpha visit
handles Back before that history returns.

```quint
pure def commsView(view: View): bool = view == Phone or view == Messages or view == Contacts

pure def canReturnCommsView(s: Shell, previous: View): bool =
  s.textAsk == NoTextAsk and (s.assistant == Sheet or s.assistant == Full)
    and s.trail.length() > 1 and commsView(previous)
    and commsView(s.trail.nthOr(s.trail.length() - 1, Settings)) and s.trail.nthOr(s.trail.length() - 2, Settings) == previous

pure def returnCommsView(s: Shell, previous: View): Shell = recordRoute({ before: s, after: { ...s, trail: s.trail.removeAt(s.trail.length() - 1) } })

pure def stepACommsReturnPreservesTheSheet(before: Shell, via: str, after: Shell): bool =
  via == "returnCommsView" implies (after.assistant == before.assistant and after.trail.length() == before.trail.length() - 1)
```

### Opening another communications app from the stage keeps Ask Alpha open

The owner's action can open an admitted communications app from the app
currently on stage. Back can return to the source at the same height.

While Ask Alpha rests at its sheet in portrait, a switch of the staged app
slides the app layer in over 0.42 s on v119's curve (cubic-bezier(.22, 1,
.36, 1)), from 18% at 0.4 opacity: from the right when a communications app
opens over another, from the left when the stage returns to the one before
(45f6bed30 prototype/model.js:5759-5785, phone.css:412-417). A return chosen
from Phone's tabs on its Contacts tab swaps at once, as v119's Phone tabs did
(phone-adapter.ts:256-270); that choice holds only for the return it makes, so
choosing Contacts again on Contacts, or any Back after the view has changed,
slides as v119's Back did (model.js:6018), and going Home ends that choice
too. An emergency call is never staged, so nothing slides while one is live
(model.js:6286), and nothing slides under reduced motion.

```quint
pure def canOpenCommsView(s: Shell, view: View): bool =
  s.textAsk == NoTextAsk and (s.assistant == Sheet or s.assistant == Full)
    and commsView(s.trail.nthOr(s.trail.length() - 1, Settings)) and commsView(view) and canOpenView(s, view)

pure def openCommsView(s: Shell, view: View): Shell =
  val opened = openView(s, view)
  { ...opened, assistant: s.assistant }

pure def stepACommsOpeningPreservesTheSheet(before: Shell, via: str, after: Shell): bool =
  via == "openCommsView" implies (after.assistant == before.assistant
    and after.trail.nthOr(after.trail.length() - 2, Settings) == before.trail.nthOr(before.trail.length() - 1, Settings)
    and commsView(after.trail.nthOr(after.trail.length() - 1, Settings)))
```

### Home leaves every app and the drawer at once, and keeps Ask Alpha's sheet or typing over Home

On Android, HOME, the app icon and a return to Alpha deliver their intents
to the live page when Android can bring its task forward. If Android
repeatedly refuses the handoff, subsequent launches proceed in their own
task. Going Home from an app keeps the conversation open over Home, as
opening an app does; the full screen lowers to the bar. Home pressed on
Home itself, or during an Android Ask Alpha visit, closes Ask Alpha too.

```quint
pure def canGoHome(s: Shell): bool = layers(s) > 0

pure def goHome(s: Shell): Shell =
  val bare = (s.trail.length() == 0 and not(s.drawer)) or s.textAsk != NoTextAsk or s.assistant == Full
  recordRoute({ before: s, after: { ...s, trail: List(), drawer: false, assistant: if (bare) Bar else s.assistant, textAsk: NoTextAsk } })
```

### Agent navigation shows an admitted app or Home, lowering Ask Alpha only where it would hide it

When the agent navigates during an open conversation or voice session, Ask
Alpha stays at its current height so the conversation is not interrupted,
as in v119: a destination opened beside or above a sheet is in sight.
Where Ask Alpha would still hide the destination, it lowers to its rest in
the same move, so the owner sees where the agent went: the full screen over
any destination, or a sheet over the view already showing, Home included.
An Android Ask Alpha visit keeps its full screen. An app the agent brings
forward for an action (a drafted message, an approved page, a reviewed
keypad, Files for a reply's review) comes forward under Ask Alpha at its
current height, so the card the owner is reading stays. A saved note the
agent opens is a page inside Notes: a sheet over Notes stays, with the
note in sight above it, while the full screen lowers to the bar, since it
would hide the note.

An explicit request from the owner can show the Phone or Messages access
screen in the Android launcher. Opening anything inside either app still
requires access to the app.

This departs from v119, and the owner sees it. v119 kept Ask Alpha's
height on every agent navigation. Here the full screen lowers to the bar
whenever the agent shows Home, an app or a saved note, and a sheet lowers
when the view the agent was asked for is already showing, Home included.
So "go home" with the full screen up, or with a sheet over Home, now shows
Home where v119 changed nothing on screen, and a note the agent opens
under the full screen shows where v119 kept it hidden.

```quint
pure def canAgentOpenView(s: Shell, view: View): bool = available(s, view) and not(showing(s, view))

pure def agentOpenView(s: Shell, view: View): Shell =
  val grown = s.trail.append(view)
  recordRoute({ before: s, after: { ...s, trail: if (grown.length() > maxTrail) grown.tail() else grown, drawer: false } })

pure def canAgentOpenFilesFrom(s: Shell, source: List[View], panel: Detent, route: int, spoken: bool): bool =
  s.route == route and s.trail == source and s.assistant == panel and not(s.drawer)
    and (panel == Sheet or panel == Full or (spoken and panel == Bar))
    and canAgentOpenView(s, Files)

pure def agentOpenFilesFrom(s: Shell, source: List[View], panel: Detent, route: int, spoken: bool): Shell = agentOpenView(s, Files)

pure val sourceValues = Set(List(), List(Notes), List(Calendar), List(Notes, Calendar), List(Files))
pure val panelValues = Set(Bar, Sheet, Full)
pure val routeValues = Set(0, 1, 2, 3, 6)
pure val eval_witness_canAgentOpenFilesFrom = (("raise", Sheet), ("agentOpenFilesFrom", List(), Sheet, 1, false))

pure def hides(s: Shell, arrived: bool): bool =
  s.textAsk == NoTextAsk and (s.assistant == Full or (s.assistant == Sheet and arrived))

pure def shownOver(s: Shell, arrived: bool): Detent = if (hides(s, arrived)) Bar else s.assistant

pure def canAgentShowView(s: Shell, view: View): bool = rootAvailable(s, view) and (not(showing(s, view)) or hides(s, true))

pure def agentShowView(s: Shell, view: View): Shell =
  val arrived = showing(s, view)
  val grown = s.trail.append(view)
  val trail = if (arrived) s.trail else if (grown.length() > maxTrail) grown.tail() else grown
  recordRoute({ before: s, after: { ...s, trail: trail, drawer: false, assistant: shownOver(s, arrived) } })

pure def canAgentShowInside(s: Shell, view: View): bool = available(s, view) and (not(showing(s, view)) or hides(s, false))

pure def agentShowInside(s: Shell, view: View): Shell =
  val grown = s.trail.append(view)
  val trail = if (showing(s, view)) s.trail else if (grown.length() > maxTrail) grown.tail() else grown
  recordRoute({ before: s, after: { ...s, trail: trail, drawer: false, assistant: shownOver(s, false) } })

pure def homeShowing(s: Shell): bool = s.trail.length() == 0 and not(s.drawer)

pure def canAgentGoHome(s: Shell): bool = not(homeShowing(s)) or hides(s, true)

pure def agentGoHome(s: Shell): Shell =
  recordRoute({ before: s, after: { ...s, trail: List(), drawer: false, assistant: shownOver(s, homeShowing(s)) } })

pure def stepAgentNavigationKeepsAssistant(before: Shell, via: str, after: Shell): bool =
  (via == "agentOpenView" or via == "agentOpenFilesFrom" or via == "agentOpenSpoken") implies (after.assistant == before.assistant)

pure def stepAgentNavigationLeavesItsViewInSight(before: Shell, via: str, after: Shell): bool =
  (via == "agentShowView" or via == "agentGoHome" or via == "agentShowSpoken" or via == "agentHomeSpoken")
    implies ((after.assistant == before.assistant or after.assistant == Bar)
      and (after.assistant == Full implies after.textAsk != NoTextAsk)
      and ((after.trail == before.trail and after.drawer == before.drawer) implies after.assistant == Bar))

pure def stepAPageInsideAViewKeepsASheet(before: Shell, via: str, after: Shell): bool =
  (via == "agentShowInside" or via == "agentShowInsideSpoken")
    implies ((before.assistant == Sheet implies after.assistant == Sheet)
      and (after.assistant == Full implies after.textAsk != NoTextAsk)
      and (after.assistant == before.assistant or after.assistant == Bar))

pure def sometimesAgentNavigatesKeepingSheet(s: Shell): bool = s.assistant == Sheet and s.trail.length() > 0
```

### A page the agent opens in Browser lowers Ask Alpha to its bar

When the page the agent asked for opens in Browser, at once or after the
owner's Open, Ask Alpha lowers to its bar so the page fills the screen, as
on Sunday's v119 demo phone. Only a page opening lowers it to the bar this
way; any other agent navigation keeps Ask Alpha where it is unless it would
hide the view asked for (above).

```quint
pure def canAgentShowPage(s: Shell): bool = s.textAsk == NoTextAsk and showing(s, Browser) and s.assistant != Bar

pure def agentShowPage(s: Shell): Shell = recordRoute({ before: s, after: { ...s, assistant: Bar } })

pure def stepAnAgentsPageLowersAskAlpha(before: Shell, via: str, after: Shell): bool =
  via == "agentShowPage" implies (after.assistant == Bar and after.trail == before.trail and showing(after, Browser))
```

### Only a spoken move from its exact source route is marked as Talk's navigation

An agent's spoken move can open the destination only from the route the
turn was sent from. The shell records the route that this move created. A
manual move names a new route even when it reaches the same destination.
Talk's move to Home or a view it names shows it as agent navigation does;
an exact spoken Files request keeps Ask Alpha's panel, as Files opened for
a reply's review does.

```quint
pure def canAgentOpenSpoken(s: Shell, view: View, route: int): bool =
  s.route == route and canAgentOpenView(s, view)

pure def agentOpenSpoken(s: Shell, view: View, route: int): Shell =
  val opened = agentOpenView(s, view)
  { ...opened, spokenRoute: opened.route }

pure def canAgentShowInsideSpoken(s: Shell, view: View, route: int): bool =
  s.route == route and canAgentShowInside(s, view)

pure def agentShowInsideSpoken(s: Shell, view: View, route: int): Shell =
  val shown = agentShowInside(s, view)
  { ...shown, spokenRoute: shown.route }

pure def canAgentShowSpoken(s: Shell, view: View, route: int): bool =
  s.route == route and canAgentShowView(s, view)

pure def agentShowSpoken(s: Shell, view: View, route: int): Shell =
  val shown = agentShowView(s, view)
  { ...shown, spokenRoute: shown.route }

pure def canAgentHomeSpoken(s: Shell, route: int): bool =
  s.route == route and canAgentGoHome(s)

pure def agentHomeSpoken(s: Shell, route: int): Shell =
  val returned = agentGoHome(s)
  { ...returned, spokenRoute: returned.route }

pure def stepSpokenRouteMarksTheWriter(before: Shell, via: str, after: Shell): bool =
  if (via == "agentOpenSpoken" or via == "agentShowSpoken" or via == "agentShowInsideSpoken" or via == "agentHomeSpoken")
    after.spokenRoute == after.route and after.route == before.route + 1
  else after.spokenRoute == before.spokenRoute
```

### When Alpha opens again the trail is kept, and Ask Alpha is closed

The page starts in Home's own window, whatever window held it before.

```quint
pure def reopen(s: Shell): Shell = recordRoute({ before: s, after: { ...s, drawer: false, assistant: Bar, textAsk: NoTextAsk, textAskThrough: 0, front: HomeFront } })
```

### The trail never holds more than six apps

```quint
pure def alwaysTrailIsBounded(s: Shell): bool = s.trail.length() <= maxTrail
```

### Every app on the trail is one this phone admits

Phone and Messages may stay on the trail as access screens in the
Android launcher. They never grant access to the phone's data.

```quint
pure def alwaysTrailIsAdmitted(s: Shell): bool = s.trail.every(view => rootAvailable(s, view))
```

### Back never closes more than one layer

```quint
pure def stepBackClosesOneLayer(before: Shell, via: str, after: Shell): bool =
  via == "goBack" implies layers(after) == layers(before) - 1
```

### Home always ends on Home, with nothing over it but Ask Alpha's sheet or typing kept from an app

```quint
pure def stepHomeEndsOnHome(before: Shell, via: str, after: Shell): bool =
  via == "goHome" implies (after.trail.length() == 0 and not(after.drawer) and after.textAsk == NoTextAsk
    and (after.assistant == Bar or (after.assistant == before.assistant and after.assistant != Full and before.trail.length() + (if (before.drawer) 1 else 0) > 0)))
```

### Ask Alpha can fill the screen over an app

```quint
pure def sometimesAskAlphaOverAnApp(s: Shell): bool = s.assistant == Full and s.trail.length() > 0
```

### The trail can fill

```quint
pure def sometimesTrailIsFull(s: Shell): bool = s.trail.length() == maxTrail
```

### The Apps drawer can be open

```quint
pure def sometimesDrawerOpen(s: Shell): bool = s.drawer
```

### Contacts can be showing

```quint
pure def sometimesContactsShowing(s: Shell): bool = showing(s, Contacts)
```

## Story: Open each app in its own task

> As the phone's owner, I want each app I open from Alpha's Home to be an
> app of its own on the phone, so that Android's Recents switches between
> them and closes one with a fling, and Back steps through the app I am in.

On a launcher built to open each app in its own task, one page draws Home
and every app, and the window in front holds it: Home's own, or the task
of the app on top of the trail. The shell brings an app it opens forward
in its own task, and Home forward when going Home, outside the rules; the
page draws the app of the window it is in, so a window it leaves keeps
showing what it showed. When Android brings a window forward itself, from
Recents, the Home gesture or a fling that closed the one in front, the page
goes to that window and draws
what it holds. Ask Alpha, voice and every app's state are the same
wherever the page is. An app the phone has installed on its own, as the
standalone Clock is, opens in that app in place of a task of Alpha's, as
it does on the one-page launcher, and Alpha stays where it was behind it.
A launcher built to show every app in its one page opens no app in a task of its own: Home,
Ask Alpha and every app stay on that one page, and the shell opens Home
for an app's task an earlier build left in Recents; the rules do not tell
the two launchers apart.

### Android bringing an app's window forward shows that app, with Ask Alpha where it was

The trail goes back to that app where it is last on the trail, or holds
that app alone, and the Apps drawer closes. Home's window in front empties
the trail and closes the drawer too.

```quint
type TrailWalk = { seen: List[View], kept: List[View] }

pure val trailUnwalked: TrailWalk = { seen: List(), kept: List() }

pure def walkTo(walk: TrailWalk, at: View, view: View): TrailWalk =
  { seen: walk.seen.append(at), kept: if (at == view) walk.seen.append(at) else walk.kept }

pure def keptTo(trail: List[View], view: View): List[View] =
  val walked = trail.foldl(trailUnwalked, (walk, at) => walkTo(walk, at, view))
  if (walked.kept.length() == 0) List(view) else walked.kept

pure def canAppInFront(s: Shell, view: View): bool = available(s, view)

pure def appInFront(s: Shell, view: View): Shell =
  recordRoute({ before: s, after: { ...s, trail: keptTo(s.trail, view), drawer: false, front: AppFront({ view: view }) } })

pure def homeInFront(s: Shell): Shell =
  recordRoute({ before: s, after: { ...s, trail: List(), drawer: false, front: HomeFront } })

pure def stepAWindowInFrontKeepsAskAlpha(before: Shell, via: str, after: Shell): bool =
  (via == "appInFront" or via == "homeInFront") implies (after.assistant == before.assistant and after.textAsk == before.textAsk)
```

### A standalone task keeps only its own app in its trail

When a standalone app opens or hands a link to a sibling app, it keeps
its own page as the root. Android owns the return between tasks. Back
inside the app can still close a detail, a dialog or Ask Alpha.

```quint
pure def canStandaloneInFront(s: Shell, view: View): bool = available(s, view)

pure def standaloneInFront(s: Shell, view: View): Shell =
  recordRoute({ before: s, after: { ...s, trail: List(view), drawer: false, front: AppFront({ view: view }) } })

pure def lawAStandaloneTaskHasOneRoot(s: Shell, view: View): bool =
  val shown = standaloneInFront(s, view)
  shown.trail == List(view) and shown.front == AppFront({ view: view }) and not(shown.drawer)
    and shown.assistant == s.assistant and shown.textAsk == s.textAsk
```

### The app drawn is the one whose window is in front

Once Android brings an app's window forward, that app is on top of the
trail and its window is the one recorded in front. That record changes
only when Android reports a window in front or Alpha reopens to Home:
opening an app, Back or Home inside the page leave it as it was.

```quint
pure def lawTheAppInFrontIsOnTop(s: Shell, view: View): bool =
  val shown = appInFront(s, view)
  showing(shown, view) and shown.front == AppFront({ view: view })
```

## Story: Open text Ask Alpha from Android

> As the owner, I want an Android assistant invocation on my Alpha image
> to open Ask Alpha and let me return to where I was without opening the
> microphone.

### Only a native Android visit opens text Ask, and Back or Close settles that exact visit

Alpha raises its existing chat without starting a voice turn or applying
any intent content. The phone says when the current visit has closed.
When Alpha was already visible the prior panel returns in place.
Otherwise Android moves Alpha's task behind the preceding one. A refused
return leaves Ask open so the owner can try again. A communications
stage behind the visit does not take Back before that visit closes.

```quint
pure val ticketValues = Set(1, 2, 3)

pure def canOpenTextAsk(s: Shell, ticket: int): bool = s.image and ticket > s.textAskThrough and s.textAsk == NoTextAsk
pure def openTextAsk(s: Shell, ticket: int): Shell =
  recordRoute({ before: s, after: { ...s, assistant: Full, textAsk: TextAskVisit({ ticket: ticket, prior: s.assistant, closing: false }), textAskThrough: ticket } })

pure def canCloseTextAsk(s: Shell, ticket: int): bool =
  val visit = s.textAsk
  match visit { | NoTextAsk => false | TextAskVisit(v) => not(v.closing) and v.ticket == ticket }

pure def closeTextAsk(s: Shell, ticket: int): Shell =
  val visit = s.textAsk
  match visit { | NoTextAsk => s | TextAskVisit(v) => { ...s, textAsk: TextAskVisit({ ...v, closing: true }) } }

pure def canTextAskClosed(s: Shell, ticket: int, closed: bool): bool =
  val visit = s.textAsk
  match visit { | NoTextAsk => false | TextAskVisit(v) => v.closing and v.ticket == ticket }

pure def textAskClosed(s: Shell, ticket: int, closed: bool): Shell =
  val visit = s.textAsk
  match visit {
    | NoTextAsk => s
    | TextAskVisit(v) =>
      if (closed) recordRoute({ before: s, after: { ...s, assistant: v.prior, textAsk: NoTextAsk } })
      else { ...s, textAsk: TextAskVisit({ ...v, closing: false }) }
  }

pure def alwaysTextAskIsFull(s: Shell): bool = s.textAsk != NoTextAsk implies s.assistant == Full

pure def stepClosedTextAskKeepsTheAdmittedTicket(before: Shell, via: str, after: Shell): bool =
  (via == "closeTextAsk" or via == "textAskClosed") implies after.textAskThrough == before.textAskThrough
```
