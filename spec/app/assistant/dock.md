# Dock

How the owner's finger and the keyboard move Ask Alpha. The height Ask
Alpha is raised to belongs to the [shell](../shell/): a gesture here only
chooses where it lands, and asks the shell to raise it there or to go back
by a step or two. The dock keeps one gesture at a time, the moment until which a stray click
is ignored, the height a sheet was left at, and whether the owner stowed
Ask Alpha as the small white pill.

The sheet draws only the arrows Alpha's Sunday v119 build drew (old-line
Alpha 45f6bed30, template.html:4447-4740): Minimize's chevron down, the
chevron of a card that opens, and Send's arrow up while there is text. The
way back to a call or a conversation, the strip above them, the way back
to a fork's original, Earlier, Later and a digest's rows have no arrow.

## Story: Drag Ask Alpha where I want it

> As the owner, I want a drag or a flick of Ask Alpha to land where my
> finger meant: open it fully, keep it at the height I left it, or put it
> away, with one press doing one thing, and the composer never hidden by
> the keyboard.

As in Alpha before VibeStack (the Sunday v119 demo build, old-line Alpha
45f6bed30, which the owner named the reference on 2026-11-26), the sheet
follows the finger while its handle, the strip above a full-screen call or
conversation, or the resting bar is dragged (the bar's background, Alpha's
mark, an empty field, or anywhere on the pill, its buttons too), and lands
where the release says. Each height is reached in order both ways: the
bar, a sheet at any height between the zones, and the full screen; a sheet
dragged down and let go between the zones stays there, so a second drag
down takes it lower again. A finger counts as a drag once it
has moved 8 points. While the sheet rises from the bar or the pill, the
bar or pill is hidden and the sheet shows its own composer; while an open
sheet is pulled down it fades by how far it has gone into the floor's zone
and the bar or pill it will rest on shows through it; as in v119
(chat-overlay-motion-adapter.ts:1037-1039), the floor is the bar drawn when
the finger went down, or 62 points where none is, and 28 more. A release is a flick
when the finger rose or fell at 1 point a millisecond over the last 100
milliseconds before it lifted, and was not held still for 80 milliseconds;
a flick goes the way it was aimed. Once released, the sheet moves to where
it landed over 420 milliseconds on v119's curve, and a tap that opens or
closes it from the bar grows it from the bar or shrinks it onto the bar the
same way, keeping its composer until the bar shows. A sheet put away
shrinks and fades over the bar or pill already drawn under it, which then
stays in place with its own controls in their own colours: no control of
the sheet's, such as its black Talk, is carried onto the bar. As v119's
one field did, which stayed in the sheet until the bar took it (old-line
Alpha 45f6bed30, chat-overlay-motion-adapter.ts:1356-1360), only one field
shows words at a time: the bar or pill drawn under a sheet being pulled
down shows none, and the bar's own words show at once under a sheet put
away: one a tap put away shrinks with its field empty, and one a drag put
away falls with no composer at all, as v119's did once the finger let go
(chat-overlay-motion-adapter.ts:613-651), so its Talk and + never show
over the bar's or under it, and its header slides down onto the bar as it
fades.
A drag on the conversation
that reaches its end moves nothing else: the sheet stays where it is, as
v119's did. Alpha's mark at the start of the open sheet's header is tapped
in v119's box, 46 points wide. Ask Alpha
at rest, the bar or the pill, dragged down and let go is stowed as the
small white pill where it is, with no entrance: as v119 left the bar or
pill in place after any drag (45f6bed30
chat-overlay-motion-adapter.ts:637-646), it does not drop and rise again.
Core's floating bar over the standalone apps, swiped down at rest, stows
likewise to a small white pill, 64 by 20 points, with no controls; a tap or
a swipe up on it brings back Core's bar where it was and never opens the
sheet.
A tap or a drag on the
page outside an open sheet lowers Ask Alpha when it ends; outside the bar
being typed in, it only leaves the field, which rests the bar once.

### A released drag lands on the bar, a sheet at a height, or the full screen

The zones are 120 points deep, or a third of the travel when that is less.
An open sheet flicked up fills the screen and flicked down goes to the bar;
otherwise it fills the screen near the top, goes to the bar near the floor,
and between the zones keeps the height it was left at. Pulled down from the
bar or typing, it stays on the bar detent and is stowed as the white pill,
or over the standalone apps as Core's white pill.
Pulled up from them, it fills the screen near the top and otherwise opens a
sheet: at its fitted height when flicked or let go near the floor, and at
the height it was left at otherwise. Height 0 is its fitted height.

```quint
import shell as S from "../shell"

type Direction = Up | Down
type Landing = { detent: S::Detent, height: int }

pure val snapZone = 120

pure def zone(floor: int, full: int): int = if (snapZone < (full - floor) / 3) snapZone else (full - floor) / 3

pure def isOpen(detent: S::Detent): bool = detent == S::Sheet or detent == S::Full

pure def landing(start: S::Detent, direction: Direction, flick: bool, height: int, floor: int, full: int): Landing =
  val z = zone(floor, full)
  val nearTop = height >= full - z
  val nearFloor = height <= floor + z
  if (isOpen(start))
    if (flick) { detent: if (direction == Up) S::Full else S::Bar, height: 0 }
    else if (nearFloor) { detent: S::Bar, height: 0 }
    else if (nearTop) { detent: S::Full, height: 0 }
    else { detent: S::Sheet, height: height }
  else if (direction == Down) { detent: S::Bar, height: 0 }
  else if (nearTop) { detent: S::Full, height: 0 }
  else { detent: S::Sheet, height: if (flick or nearFloor) 0 else height }
```

### A gesture asks the shell to raise Ask Alpha, to go back a step or two, or nothing; a press that did not move is a tap on its control

```quint
type Effect = Raise({ detent: S::Detent }) | Lower({ steps: int }) | Tap

pure def asked(start: S::Detent, target: S::Detent): List[Effect] =
  if (S::height(target) > S::height(start)) List(Raise({ detent: target }))
  else if (target == start) List()
  else List(Lower({ steps: if (start == S::Full and target == S::Bar) 2 else 1 }))

pure def applied(asks: List[Effect], s: S::Shell): S::Shell =
  val first = asks.nthOr(0, Tap)
  match first {
    | Raise(r) => if (S::canRaise(s, r.detent)) S::raise(s, r.detent) else s
    | Lower(l) => if (l.steps == 2) S::goBack(S::goBack(s)) else S::goBack(s)
    | _ => s
  }

pure def moves(e: Effect): bool = match e { | Tap => false | _ => true }
```

### What the shell is asked brings Ask Alpha exactly where the gesture landed

```quint
pure val phoneValues = Set(S::initial,
  { ...S::initial, trail: List(S::Notes), assistant: S::Sheet },
  { ...S::initial, trail: List(S::Calendar, S::Notes), assistant: S::Full, image: true },
  { ...S::initial, assistant: S::Typing, contacts: true },
  { ...S::initial, drawer: true, assistant: S::Sheet },
  { ...S::initial, trail: List(S::Calendar), assistant: S::Bar },
  { ...S::initial, trail: List(S::Browser), assistant: S::Bar },
  { ...S::initial, trail: List(S::Messages), assistant: S::Bar, image: true })

pure def lawTheShellSettlesWhereTheGestureLands(phone: S::Shell, direction: Direction, flick: bool, height: int, floor: int, full: int): bool =
  applied(asked(phone.assistant, landing(phone.assistant, direction, flick, height, floor, full).detent), phone).assistant
    == landing(phone.assistant, direction, flick, height, floor, full).detent
```

### A flick of an open sheet goes by its direction alone

```quint
pure def lawAFlickGoesByItsDirection(start: S::Detent, direction: Direction, height: int, floor: int, full: int): bool =
  isOpen(start) implies
    landing(start, direction, true, height, floor, full).detent == (if (direction == Up) S::Full else S::Bar)
```

### Pulled down from the bar or from typing, Ask Alpha rests on the bar

An open sheet or the full screen goes down to the bar only when flicked down
or let go near the floor, and then rests on Ask Alpha's resting form first,
not the white pill; swiping down at rest, on the bar, on the pill or while
typing, keeps the bar detent and stows Ask Alpha as the small white pill
everywhere, including on Home and the Browser, so an app that keeps its
own controls at the foot of the screen can use them. Core's floating bar
over the standalone apps stows the same way to its own small white pill,
which has no controls: the lift or click that would tap one of the bar's
controls, and a swipe up, only bring back the bar and ask the shell
nothing, so the stowed pill never opens the sheet. The owner decided
this on 2026-12-09, departing from v119's `!home` rule, under which Home's
bar was never dismissed (old-line Alpha 45f6bed30,
chat-overlay-motion-adapter.ts:337-339, :866-869).

```quint
pure def lawPulledDownAtRestStaysOnTheBar(start: S::Detent, flick: bool, height: int, floor: int, full: int): bool =
  not(isOpen(start)) implies landing(start, Down, flick, height, floor, full).detent == S::Bar

type CoreRest = CoreBar | CoreStowed

type CoreMoved = { rest: CoreRest, out: List[Effect] }

pure def coreSwipedDown(start: S::Detent, rest: CoreRest): CoreRest = if (isOpen(start)) CoreBar else CoreStowed

pure def coreTouched(rest: CoreRest, out: List[Effect]): CoreMoved =
  if (rest == CoreStowed) { rest: CoreBar, out: List() } else { rest: rest, out: out }

pure def lawCoreSwipedDownAtRestStows(start: S::Detent, rest: CoreRest): bool =
  not(isOpen(start)) implies coreSwipedDown(start, rest) == CoreStowed

pure def lawTheStowedPillOnlyBringsBackTheBar(d: Dock, now: int): bool =
  coreTouched(CoreStowed, lift(d, now).out) == { rest: CoreBar, out: List() }
    and coreTouched(CoreStowed, click(d, now).out) == { rest: CoreBar, out: List() }
    and coreTouched(CoreStowed, tapped(S::Bar)) == { rest: CoreBar, out: List() }

pure def lawCoresBarTapsAsTheDockDoes(d: Dock, now: int): bool =
  coreTouched(CoreBar, lift(d, now).out).out == lift(d, now).out
```

### A sheet keeps the height it was left at only between the two zones

```quint
pure def lawAKeptHeightLiesBetweenTheZones(start: S::Detent, direction: Direction, flick: bool, height: int, floor: int, full: int): bool =
  val l = landing(start, direction, flick, height, floor, full)
  val z = zone(floor, full)
  l.height != 0 implies (l.detent == S::Sheet and l.height == height and floor + z < height and height < full - z)
```

### A short, slow pull of the bar or the pill leaves Ask Alpha where it was

As v119 settled a release: a finger that ended within 8 points of where it
pressed goes nowhere; from the bar a pull that was not quick (half a point
a millisecond, over the whole pull or its last move) and travelled less
than 24 points goes nowhere, and from the pill less than 56 (the pull
distance every v119 gesture shared). The gesture is dropped as a shifted
one is: nothing is asked and its late click is ignored. An open sheet
moved past the 8 points always settles.

```quint
pure val tapSlop = 8

pure val barReach = 24

pure val pillReach = 56

pure def stays(start: S::Detent, pill: bool, travel: int, quick: bool): bool =
  travel < tapSlop or (not(isOpen(start)) and not(quick) and travel < (if (pill) pillReach else barReach))

pure def lawAnOpenSheetAlwaysSettles(start: S::Detent, pill: bool, travel: int, quick: bool): bool =
  (isOpen(start) and travel >= tapSlop) implies not(stays(start, pill, travel, quick))

pure def lawAQuickPullAlwaysSettles(start: S::Detent, pill: bool, travel: int): bool =
  travel >= tapSlop implies not(stays(start, pill, travel, true))
```

### A sheet keeps the share of the screen it was left at

As v119 remembered it, the height a sheet was left at is kept as its share
of the full height, in thousandths, so it keeps its place on a screen that
changes size.

```quint
pure val shareScale = 1000

pure def keptShare(height: int, full: int): int = if (full > 0) height * shareScale / full else 0

pure def lawAKeptShareIsBelowTheFullScreen(start: S::Detent, direction: Direction, flick: bool, height: int, floor: int, full: int): bool =
  val l = landing(start, direction, flick, height, floor, full)
  (0 <= floor and floor < full and l.detent == S::Sheet) implies (0 <= keptShare(l.height, full) and keptShare(l.height, full) < shareScale)
```

### While the keyboard covers the composer, a sheet rests at least 300 points tall, and never taller than the full screen

The one exception to "A sheet keeps the share of the screen it was left
at": while the keyboard covers the composer, a sheet left shorter than 300
points rests at 300, or at the full height of the frame above the keyboard
where that is less, so the conversation above the composer stays readable.
It keeps its share, and goes back to it once the keyboard goes.

```quint
pure val keyboardFloor = 300

pure def keyboardResting(height: int, full: int): int =
  val raised = if (height > keyboardFloor) height else keyboardFloor
  if (raised < full) raised else full

pure def lawTheKeyboardKeepsASheetReadable(height: int, full: int): bool =
  val rests = keyboardResting(height, full)
  rests <= full and (full >= keyboardFloor implies rests >= keyboardFloor) and (height <= full implies rests >= height)
```

### The dock holds the gesture under the finger, where it started, until when a click is ignored, the height the sheet was left at, whether the owner stowed Ask Alpha, and whether a drag left the bar or pill in place

It also holds whether Talk or dictation holds Ask Alpha, and the time of its
last event: an event stamped earlier than that is refused. Ask Alpha rests
where the view puts it, is stowed by the owner, or was shown by the owner's
tap on the white pill, which matters only where an app's own bar stands in
for Ask Alpha's.

```quint
type Gesture = Idle | Pressed | Dragging
type Stow = Resting | Stowed | Shown
type Dock = { gesture: Gesture, start: S::Detent, quiet: int, at: int, kept: int, voice: bool, stow: Stow, placed: bool }

pure val initial: Dock = { gesture: Idle, start: S::Bar, quiet: 0, at: 0, kept: 0, voice: false, stow: Resting, placed: false }

pure val clickWindow = 400

type Moved = { state: Dock, out: List[Effect] }
```

### What the simulator tries

```quint
pure val nowValues = Set(100, 300, 700)
pure val heightValues = Set(0, 300, 700)
pure val floorValues = Set(80)
pure val fullValues = Set(800)
pure val travelValues = Set(4, 10, 30, 60)
```

### A press starts one gesture, on Ask Alpha as it stands

```quint
pure def canPress(d: Dock, detent: S::Detent, now: int): bool = d.gesture == Idle and now >= d.at

pure def press(d: Dock, detent: S::Detent, now: int): Dock = { ...d, gesture: Pressed, start: detent, at: now }

pure def canDrag(d: Dock): bool = d.gesture == Pressed and not(d.voice)

pure def drag(d: Dock): Dock = { ...d, gesture: Dragging }
```

### A drag released asks the shell once for where it landed, and keeps a sheet's height

The click Android sends after the finger lifts is ignored for a moment, so
a drag that ends over Talk does not also start voice. As v119 kept it
(45f6bed30 chat-overlay-motion-adapter.ts:859, :961-965), a sheet raised to
the full screen keeps the height it was left at, so shrinking it again
returns there; only a sheet put away forgets it.

```quint
pure def canRelease(d: Dock, direction: Direction, flick: bool, height: int, floor: int, full: int, now: int): bool =
  d.gesture == Dragging and now >= d.at and 0 <= floor and floor < full and 0 <= height

pure def release(d: Dock, direction: Direction, flick: bool, height: int, floor: int, full: int, now: int): Moved =
  val l = landing(d.start, direction, flick, height, floor, full)
  val stows = not(isOpen(d.start)) and direction == Down
  { state: { ...d, gesture: Idle, at: now, quiet: now + clickWindow, kept: if (l.detent == S::Sheet) keptShare(l.height, full) else if (l.detent == S::Full) d.kept else 0, stow: if (stows) Stowed else Resting, placed: not(isOpen(l.detent)) },
    out: asked(d.start, l.detent) }

pure def lawSwipingDownAtRestStowsAskAlpha(d: Dock, flick: bool, height: int, floor: int, full: int, now: int): bool =
  (canRelease(d, Down, flick, height, floor, full, now) and not(isOpen(d.start))) implies release(d, Down, flick, height, floor, full, now).state.stow == Stowed

pure def lawClosingAnOpenSheetRestsOnTheBarFirst(d: Dock, direction: Direction, flick: bool, height: int, floor: int, full: int, now: int): bool =
  (canRelease(d, direction, flick, height, floor, full, now) and isOpen(d.start)) implies release(d, direction, flick, height, floor, full, now).state.stow != Stowed

pure def lawADragUpBringsAStowedPillBack(d: Dock, flick: bool, height: int, floor: int, full: int, now: int): bool =
  canRelease(d, Up, flick, height, floor, full, now) implies release(d, Up, flick, height, floor, full, now).state.stow != Stowed
```

### A press that did not move taps its control once

On Core's stowed pill the tap asks nothing and only brings back the bar
("Pulled down from the bar or from typing, Ask Alpha rests on the bar").

```quint
pure def canLift(d: Dock, now: int): bool = d.gesture == Pressed and now >= d.at

pure def lift(d: Dock, now: int): Moved = { state: { ...d, gesture: Idle, at: now, quiet: now + clickWindow }, out: List(Tap) }
```

### An empty Browser composer can start a drag without taking focus

At rest, the empty and editable Browser field can start the same drag as
the mark. A drag leaves the field unfocused. A press and lift in the field
leaves the tap to the field, so a touch can focus it and open the keyboard.
An open composer or one that holds text uses normal field gestures.

```quint
pure def browserFieldPull(s: S::Shell, blank: bool, editable: bool): bool =
  s.assistant == S::Bar and S::showing(s, S::Browser) and blank and editable

pure def canFieldLift(d: Dock, now: int): bool = canLift(d, now) and d.start == S::Bar

pure def fieldLift(d: Dock, now: int): Dock =
  { ...d, gesture: Idle, at: now, quiet: now + clickWindow }
```

### A click of a control taps it, unless it is the late click of a gesture just ended

On Core's stowed pill a click that fires likewise only brings back the bar.

```quint
pure def canClick(d: Dock, now: int): bool = d.gesture == Idle and now >= d.at

pure def click(d: Dock, now: int): Moved =
  val fires = now >= d.quiet
  { state: { ...d, at: now }, out: if (fires) List(Tap) else List() }
```

### A tap of the stowed pill brings back Ask Alpha's resting form, and never opens the sheet

A still press on the white pill, or its button pressed by a screen reader
or a keyboard, brings back the bar or the pill the view rests on, in place,
as the phone's own overlay does. On Phone, Messages and Contacts, Classic
restores its compact pill above the app's bar. Core restores its wide bar
or the compact controls at the edge the owner chose. The late click of a
gesture just ended does nothing.

```quint
pure def canShow(d: Dock, now: int): bool = d.gesture == Idle and now >= d.at

pure def show(d: Dock, now: int): Moved =
  { state: { ...d, at: now, stow: if (now >= d.quiet) Shown else d.stow }, out: List() }

pure def lawATapShowsTheStowedPillsRestingForm(d: Dock, now: int): bool =
  (canShow(d, now) and now >= d.quiet) implies show(d, now).state.stow == Shown

pure def lawALateClickLeavesThePillStowed(d: Dock, now: int): bool =
  (canShow(d, now) and now < d.quiet) implies show(d, now).state.stow == d.stow

pure def lawATapOfThePillNeverOpensTheSheet(d: Dock, now: int): bool =
  show(d, now).out == List()
```

### A gesture under the finger is dropped when the shell changes beneath it

Navigation, a resize or the window losing focus ends the gesture, pressed
or dragging: it asks for nothing, and its late click is ignored. A drag cut
short this way after it began from the bar or the pill leaves the dock in
place. Voice is not one of these: it lets go only a drag, and a press still
taps. Opening another app leaves a stowed Ask Alpha stowed, so the app's
own controls at the foot of the screen stay clear until the owner brings
it back. It leaves one the owner's tap showed shown too, until the next
drag or the sheet is put away, so a later visit to Phone, Messages or
Contacts rests on the compact pill rather than the white one.

```quint
pure def canShift(d: Dock, now: int): bool = now >= d.at

pure def shift(d: Dock, now: int): Moved =
  { state: { ...d, gesture: Idle, at: now, quiet: if (d.gesture == Idle) d.quiet else now + clickWindow,
      placed: d.placed or (d.gesture == Dragging and not(isOpen(d.start))) }, out: List() }

pure def lawAShiftLeavesAStowedPillStowed(d: Dock, now: int): bool =
  canShift(d, now) implies shift(d, now).state.stow == d.stow
```

### A bar or pill a drag left in place changes between them without an entrance until the sheet next opens

As v119 kept its dock shown after a drag (45f6bed30
chat-overlay-motion-adapter.ts:640, :960, :978), the bar or pill a drag
leaves at rest is already where it belongs: tapping the white pill a drag
stowed shows the bar or the pill in place at once, and a drag down stows it
again the same way. The sheet opening ends it, and the bar and pill rise again after that.

```quint
pure def canOpened(d: Dock): bool = d.placed

pure def opened(d: Dock): Dock = { ...d, placed: false }

pure def lawADragLeftAtRestLeavesTheDockInPlace(d: Dock, direction: Direction, flick: bool, height: int, floor: int, full: int, now: int): bool =
  (canRelease(d, direction, flick, height, floor, full, now) and not(isOpen(landing(d.start, direction, flick, height, floor, full).detent)))
    implies release(d, direction, flick, height, floor, full, now).state.placed

pure def stepOnlyTheSheetOpeningUndoesThePlace(before: Dock, via: str, after: Dock): bool =
  (before.placed and not(after.placed)) implies (via == "opened" or via == "release")
```

### While voice owns Ask Alpha nothing drags it, a drag under way is let go, and it is dragged again once voice ends

As on v119, while Talk or dictation holds the chat no drag starts from the
bar, the pill or the sheet, so the voice controls stay where they are; a
press on them still taps. While voice holds a stowed Ask Alpha its controls
show in place of the white pill, and Ask Alpha stays stowed once voice
ends, as the phone's own overlay does.

```quint
pure def canVoicing(d: Dock, on: bool, now: int): bool = on != d.voice and now >= d.at

pure def voicing(d: Dock, on: bool, now: int): Moved =
  { state: { ...d, voice: on, at: now, gesture: if (on and d.gesture == Dragging) Idle else d.gesture,
      quiet: if (on and d.gesture == Dragging) now + clickWindow else d.quiet }, out: List() }

pure def alwaysVoiceDragsNothing(d: Dock): bool = d.voice implies d.gesture != Dragging

pure def lawVoiceLeavesAStowedPillStowed(d: Dock, on: bool, now: int): bool =
  canVoicing(d, on, now) implies voicing(d, on, now).state.stow == d.stow

pure def sometimesVoiceHoldsTheSheet(d: Dock): bool = d.voice and isOpen(d.start) and d.gesture == Pressed
```

### Ask Alpha put away forgets the height its sheet was left at

Whenever Ask Alpha is put away from an open sheet, the height its sheet was
left at is forgotten, Ask Alpha rests where the view puts it, not stowed,
and any press or drag under the finger ends. Only a drag released or Ask Alpha put
away changes the remembered height.

```quint
pure def canPutAway(d: Dock, now: int): bool = now >= d.at

pure def putAway(d: Dock, now: int): Moved = { state: { ...d, gesture: Idle, at: now, kept: 0, stow: Resting }, out: List() }

pure def stepAPutAwaySheetForgetsItsHeight(before: Dock, via: str, after: Dock): bool =
  (via == "putAway" implies (after.kept == 0 and after.stow == Resting)) and (after.kept != before.kept implies (via == "release" or via == "putAway"))
```

### One gesture asks the shell once, and only a drag released asks it to move

```quint
pure def stepOneGestureAsksOnce(before: Dock, via: str, after: Dock, out: List[Effect]): bool =
  out.length() <= 1 and out.every(e => moves(e) implies (via == "release" and before.gesture == Dragging))
```

### A press does one thing: a tap is never also a drag, and a late click never taps

As on v121, the resting bar drags from anywhere on it, not only its handle:
from its background, the Alpha mark and an empty field. Nothing is taken
until the finger moves a few points, so a tap stays a tap. Its other
controls (Send, Talk, Stop, the chat actions) keep their own presses, and a
field with a draft in it scrolls by finger instead of dragging.

```quint
pure def stepAPressDoesOneThing(before: Dock, via: str, after: Dock, out: List[Effect]): bool =
  out.every(e => match e {
    | Tap => (via == "lift" and before.gesture == Pressed) or (via == "click" and before.gesture == Idle and after.at >= before.quiet)
    | _ => true
  })
```

### The dock's clock never goes back

No step moves the dock's time earlier. The height it keeps for a sheet is
always a share of the full screen in thousandths: at least 0 and below 1000.

```quint
pure def stepTimeNeverGoesBack(before: Dock, via: str, after: Dock): bool = after.at >= before.at

pure def alwaysAKeptHeightIsAShare(d: Dock): bool = d.kept >= 0 and d.kept < shareScale
```

### A drag can be under way, a sheet can keep its height, and a click can be ignored

So can Ask Alpha stowed as the white pill, and a bar or pill a drag left
in place.

```quint
pure def sometimesADragIsUnderWay(d: Dock): bool = d.gesture == Dragging

pure def sometimesASheetKeepsItsHeight(d: Dock): bool = d.kept > 0

pure def sometimesALateClickIsIgnored(d: Dock): bool = d.gesture == Idle and d.at < d.quiet and d.at > 0

pure def sometimesAskAlphaIsStowed(d: Dock): bool = d.stow == Stowed

pure def sometimesTheOwnerShowedAStowedPill(d: Dock): bool = d.stow == Shown

pure def sometimesADragLeftTheDockInPlace(d: Dock): bool = d.placed
```

## Story: Type without losing the composer

> As the owner, I want the composer to stay above the keyboard while I
> type, and Ask Alpha to rest again when the keyboard goes.

### The composer sits on the bottom of the canvas frame, which ends at the keyboard while it covers the composer, and is never lifted again

The shell's canvas frame is as tall as the height left above the keyboard
while the keyboard covers the composer, and as tall as the window otherwise
([Keyboard and canvas](../shell/keyboard.md), "Story: Type without the page
turning sideways"). Ask Alpha rests on the frame's bottom, above the
navigation bar, so the frame clears the keyboard once and nothing lifts the
composer by the keyboard's height again.

On Android, Message Alpha and Search messages ask the keyboard to keep
editing inside the sheet. The draft wraps across up to four visible lines.
In a short window it uses one scrolling row so turning the phone sideways
while typing leaves Talk, attachments and Minimize within reach. When the
keyboard leaves too little height for both fields, Search takes the
composer's place until the owner closes it. Changing the text size resizes
the fields in place, keeping the unsent text and selection.

In the floating chat, changing the window width alone also lets go of a
drag. Returning to a taller window restores the owner's choice of full
height or the share left before expanding. A short window reserves room
for the editor or voice controls before laying out the conversation.
Attachments, replies and pending requests can scroll in the space above.
Opening **Attach media** in the floating chat lets the owner scroll
through the actions to **Search chat**, even sideways with larger text.
Each row is at least 48 dp high. Scrolling leaves screenshot restrictions
in place.

Opening Search messages stops the automatic scroll to a new reply.
The selected match stays in view. Search keeps its name after typing,
announces its match count and gives Previous match, Next match and
Close search separate touch targets. The query belongs only to this
editor and conversation, even when two new chats have no saved ID.
Signing in, changing owner, forking, returning or resending an edit
clears the old search. Voice capture in the floating chat closes search
so the owner can reach Stop.

```quint
pure def frameBottom(covered: bool, visible: int, height: int): int = if (covered and visible > 0) visible else height

pure def lawTheFrameEndsAtTheKeyboardWhileItCovers(visible: int, height: int): bool =
  visible > 0 implies frameBottom(true, visible, height) == visible

pure def lawTheFrameEndsAtTheWindowOtherwise(visible: int, height: int): bool =
  frameBottom(false, visible, height) == height
```

### Focusing the composer on the bar raises Ask Alpha to typing

As on v121, a tap in the resting bar's field types there: the bar rises
above the keyboard and the page keeps its place behind it.
While the software keyboard is up, the page fades to the background
behind the typing bar so a button cannot peek through the gap below it.

```quint
pure def focused(detent: S::Detent): List[Effect] = if (detent == S::Bar) List(Raise({ detent: S::Typing })) else List()

pure def lawFocusingTheBarTypes(phone: S::Shell): bool =
  applied(focused(phone.assistant), phone).assistant == (if (phone.assistant == S::Bar) S::Typing else phone.assistant)
```

### Sending from the bar opens the sheet, where the reply shows

As on v121, a message sent from the bar or while typing on it opens the
conversation sheet; an open sheet or the full screen stays as it is.

```quint
pure def sent(detent: S::Detent): List[Effect] = if (not(isOpen(detent))) List(Raise({ detent: S::Sheet })) else List()

pure def lawSendingShowsTheReply(phone: S::Shell): bool =
  applied(sent(phone.assistant), phone).assistant == (if (not(isOpen(phone.assistant))) S::Sheet else phone.assistant)
```

### A touch of the bar or of Type while the conversation holds a card about the draft opens the sheet, where the card shows

Ask Alpha at the bar or typing shows no conversation, so a card about the
draft, such as Try again after storage failed, is out of sight there and
the bar gives no Send. While such a card waits, focusing the composer or
tapping Type opens the sheet with the card instead of typing on the bar;
an open sheet or the full screen stays as it is. Nothing raises Ask Alpha
again by itself: only the owner's touch does.

```quint
pure def touched(detent: S::Detent, carded: bool): List[Effect] =
  if (carded and not(isOpen(detent))) List(Raise({ detent: S::Sheet })) else focused(detent)

pure def lawATouchShowsTheDraftsCard(phone: S::Shell): bool =
  applied(touched(phone.assistant, true), phone).assistant == (if (not(isOpen(phone.assistant))) S::Sheet else phone.assistant)

pure def lawWithoutACardATouchTypes(detent: S::Detent): bool =
  touched(detent, false) == focused(detent)
```

### A tap of Alpha's mark opens the sheet, and a tap of the open sheet's handle fills the screen

As on v121, the mark on the bar or the pill opens the conversation sheet
without taking the keyboard, and a tap of the handle of a half-open sheet
raises it to the full screen. A tap at the full screen asks nothing.

```quint
pure def tapped(detent: S::Detent): List[Effect] =
  if (not(isOpen(detent))) List(Raise({ detent: S::Sheet }))
  else if (detent == S::Sheet) List(Raise({ detent: S::Full }))
  else List()

pure def lawATapOpensTheSheetOrFillsTheScreen(phone: S::Shell): bool =
  applied(tapped(phone.assistant), phone).assistant ==
    (if (not(isOpen(phone.assistant))) S::Sheet else if (phone.assistant == S::Sheet) S::Full else phone.assistant)
```

### A keyboard closed while typing puts Ask Alpha back on the bar

Leaving the field for anything outside Ask Alpha closes the keyboard too, as
a tap beside the raised bar did in Alpha before VibeStack: a hardware
keyboard or a browser never reports a keyboard going. Only one of the two
lowers it, since the second finds Ask Alpha already on the bar.

```quint
pure def keyboardClosed(detent: S::Detent): List[Effect] = if (detent == S::Typing) List(Lower({ steps: 1 })) else List()

pure def lawAClosedKeyboardLeavesTypingForTheBar(phone: S::Shell): bool =
  applied(keyboardClosed(phone.assistant), phone).assistant == (if (phone.assistant == S::Typing) S::Bar else phone.assistant)
```

## Story: Keep the app's screen while Ask Alpha rests

> As the owner, I want Ask Alpha within reach as I move between apps.
> In Classic I want the compact pill inside an app and the whole bar on
> Home and in the Browser. On the native phone I want Core's bar to stay
> where I put it. I want to swipe it down to a small white pill so I can
> reach controls at the bottom, then bring it back without opening chat.

Classic draws Ask Alpha inside the launcher page. Its resting shape comes
from the view on that page. In the native suite, Core owns a separate
Android window. Its shape follows the owner's placement and the signed
foreground reports described in [Shell](../shell/).

### Inside an app other than the Browser, Ask Alpha at rest is the pill; Type raises it to typing, where the whole bar shows, and a swipe up from it opens the sheet

In Classic, the compact pill and whole bar share one height in the
model. Back, gestures and every guard treat both as the bar. Home
and the Browser rest on the whole bar. Alpha's mark opens the sheet, Type
focuses the composer, and Talk starts a spoken turn. Tapping the Ask Alpha
prompt in the whole bar or Type in the pill puts the cursor in the field
on that tap, so the phone can show its keyboard immediately. A swipe up that starts
on one of the pill's buttons opens the sheet, which follows the finger as it
does from the bar, as the pill in Alpha before VibeStack did; a press there
that does not move stays that button's tap, and a swipe down stows it.

Core starts with the wide bar centred at the bottom on Home, in the
Browser and over other apps. Switching apps alone keeps that form.
A saved side position shows the compact mark, Type and Talk controls
at that edge. The compact controls can be moved by dragging. A diagonal
drag on the wide bar keeps it centred. A swipe down stows either form
as the white pill. A signed communications bar also stows Core until
the owner brings it back.
A tap or upward swipe on Core's white pill restores the resting controls
without opening chat. Voice and phone control use the wide bar while
active and keep the owner's stow and edge choices for when they finish.

On an eligible screen the raised sheet takes the place of the resting
dock. When Android reports another app's keyboard, Core hides the
dock and lets touches through until that keyboard leaves. Ask Alpha's
own keyboard stays with the open sheet.
The Camera viewfinder and an Assistant surface that owns the dock hide
the resting controls. An active voice session or action can still show
its controls there. A locked or protected surface withholds the overlay
even during an active session.

When Android Accessibility reports a fixed row under the centred resting
bar, Core lifts the bar above the controls within its lower screen band.
It leaves the owner's chosen edge, the raised sheet and the app's taps
alone. Scrolling rows do not move the bar. Leaving the app releases its
space. When the fallback window has no confirmed foreground, Core cannot
measure other apps' buttons. Its centred resting bar leaves 64 dp above
the navigation inset for a bottom row. Confirming the foreground restores
normal placement. Signed app reports, manual stow, edge placement and live
voice and control strips keep their own rules. The moving dock measures
the system bars from the display and accepts changed window insets.
Its own distance from the screen edge
cannot increase the space it reserves on the next frame. The full-screen
sheet also accounts for the bars and cutout reported to its window.

On Core's wide resting bar, Chat actions (+) sits beside Alpha's mark
in the same row. It opens the sheet with the attachment choices and
Search chat, leaving the keyboard down until the owner chooses to type.
On a typing entry, including the system assistant gesture, Core requests
the keyboard once its sheet window has focus. The request belongs to
that editor on that visit. Closing, replacing or yielding the sheet
cancels it. A late focus event cannot open the keyboard on another view.

```quint
type Form = WholeBar | CompactPill | StowedPill | Raised | HiddenDock

pure def form(phone: S::Shell, stow: Stow): Form =
  if (phone.assistant != S::Bar) Raised
  else if (stow == Stowed or (S::ownBarStandsIn(phone) and stow != Shown)) StowedPill
  else if (phone.trail.length() > 0 and not(S::showing(phone, S::Browser))) CompactPill
  else WholeBar

type CoreSurface = OrdinaryApp | SignedAppBar | CameraViewfinder | AssistantDock

pure def coreForm(phone: S::Shell, stow: Stow, surface: CoreSurface, edge: bool, voiceActive: bool, controlActive: bool, externalIme: bool, withheld: bool): Form =
  if (withheld) HiddenDock
  else if (phone.assistant != S::Bar) Raised
  else if (externalIme or S::cameraHidesDock(phone, surface == CameraViewfinder, voiceActive, controlActive)) HiddenDock
  else if (voiceActive or controlActive) WholeBar
  else if (surface == AssistantDock) HiddenDock
  else if (S::coreStowed(phone, surface == SignedAppBar, stow == Shown, stow == Stowed)) StowedPill
  else if (edge) CompactPill
  else WholeBar

pure def lawCoreKeepsTheCentredBarAcrossOrdinaryApps(phone: S::Shell): bool =
  phone.assistant == S::Bar implies coreForm(phone, Resting, OrdinaryApp, false, false, false, false, false) == WholeBar

pure def lawCoreRestoresTheOwnersPositionAboveASignedBar(phone: S::Shell, edge: bool): bool =
  phone.assistant == S::Bar implies
    (coreForm(phone, Resting, SignedAppBar, edge, false, false, false, false) == StowedPill and
     coreForm(phone, Shown, SignedAppBar, edge, false, false, false, false) == (if (edge) CompactPill else WholeBar))

pure def lawCoreKeepsItsStowThroughVoiceAndControl(phone: S::Shell, edge: bool, voiceActive: bool, controlActive: bool): bool =
  phone.assistant == S::Bar implies
    coreForm(phone, Stowed, OrdinaryApp, edge, voiceActive, controlActive, false, false)
      == (if (voiceActive or controlActive) WholeBar else StowedPill)

pure def lawCoreClearsTheViewfinderAndAssistantAtRest(phone: S::Shell, stow: Stow, surface: CoreSurface, edge: bool, voiceActive: bool, controlActive: bool): bool =
  (phone.assistant == S::Bar and (surface == CameraViewfinder or surface == AssistantDock)) implies
    coreForm(phone, stow, surface, edge, voiceActive, controlActive, false, false)
      == (if (voiceActive or controlActive) WholeBar else HiddenDock)

pure def lawAnExternalKeyboardHidesOnlyTheDock(phone: S::Shell, stow: Stow, surface: CoreSurface, edge: bool, voiceActive: bool, controlActive: bool): bool =
  coreForm(phone, stow, surface, edge, voiceActive, controlActive, true, false)
    == (if (phone.assistant == S::Bar) HiddenDock else Raised)

pure def lawCoreWithholdsEveryFormOnProtectedScreens(phone: S::Shell, stow: Stow, surface: CoreSurface, edge: bool, voiceActive: bool, controlActive: bool, externalIme: bool): bool =
  coreForm(phone, stow, surface, edge, voiceActive, controlActive, externalIme, true) == HiddenDock

pure def pill(phone: S::Shell, stow: Stow): bool =
  form(phone, stow) == CompactPill or form(phone, stow) == StowedPill

pure def lawThePillIsAlwaysAtTheBarDetent(phone: S::Shell, stow: Stow): bool =
  pill(phone, stow) implies phone.assistant == S::Bar

pure def lawTypeLeavesThePill(phone: S::Shell, stow: Stow): bool =
  form(phone, stow) == CompactPill implies form(applied(focused(phone.assistant), phone), stow) == Raised
```

### Stowed, Ask Alpha rests as a small white pill centred above the bottom edge, in every view, and on Phone, Messages and Contacts it rests there stowed

The white pill is another way of drawing the bar, as the compact pill is,
and looks as the phone's own overlay draws it: a plain white capsule 64 by
20 points with a hairline edge, white in light and dark alike, centred 8
points above the bottom inset, named Show Ask Alpha, in a touch target 88
points wide and 44 tall. It shows nothing else, and its rounded surface
ends at the capsule, leaving the app visible around it. While it shows,
the room the page keeps clear for Ask Alpha shrinks to the pill's, so the
app's own controls at the foot of the screen come back. On Phone, Messages
and Contacts, whose own bar stands in for Ask Alpha's, Ask Alpha rests as
the white pill unless the owner's tap showed it, so it is within reach over
every app, and the white pill or the compact pill sits just above the app's
bar. In Classic a drag up from the white pill raises the sheet with the
finger. In Core it brings back the resting controls. A further swipe up
opens the sheet.

```quint
pure def lawStowingAtRestShowsTheWhitePillEverywhere(phone: S::Shell): bool =
  phone.assistant == S::Bar implies form(phone, Stowed) == StowedPill

pure def lawAnAppsOwnBarRestsAskAlphaStowed(phone: S::Shell): bool =
  S::ownBarStandsIn(phone) implies form(phone, Resting) == StowedPill

pure def lawATapShowsThePillOverAnAppsOwnBar(phone: S::Shell): bool =
  S::ownBarStandsIn(phone) implies form(phone, Shown) == CompactPill

pure def lawNothingRaisedIsStowed(phone: S::Shell, stow: Stow): bool =
  phone.assistant != S::Bar implies form(phone, stow) == Raised
```
