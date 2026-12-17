# Camera

The camera of the phone: a viewfinder that focuses where the owner taps,
zooms by pinch or by its chips, flips between the lenses and lights the
flash; it takes photos and records videos, and shows the last one taken. Its
header sits above the viewfinder without overlapping it, with back on the left,
the flash controls centered, and flip on the right. Camera is a first page: on the launcher it draws no Back,
and Android's Back still leaves it, as the [shell](../shell/) says for
Settings and Workflows. A video's
timer, limits and ending are the [Recording](./recording.md); a photo taken
for Alpha's agent is [Capture for Alpha](./agent.md), which shares the one
shutter with the owner. Camera does not scan: Alpha's approved build drew
no scan control in Camera, so a document is scanned from Files' "Scan
document" and a picture's text from Photos' "Scan text". What is taken is
kept in [Photos](../photos/). The shell
decides when Camera is showing and when Ask Alpha covers it.

## Domain

### Who sends an event

The owner; Alpha's agent, which asks for a photo; and the phone: Android's
camera, its recorder and its permission answers, and what the shell
reports. They are [Who acts on photos](../photos/actor.md).

```quint
import permission as P from "../../kit/permission"
import attempt as A from "../../kit/attempt"
import review as V from "../../kit/review"
import actor.* from "../photos/actor"
import recording as F from "./recording"
import agent as G from "./agent"
```

### What the viewfinder holds

Photo or Video mode, the back or front lens, the flash off, auto or on, a
browser camera's light, and zoom in tenths: from half to ten times on the back
lens, one time on the front, which has no flash. A preview is off, starting,
ready or failed. Ask Alpha covering Camera keeps the preview for ten seconds.
A banner tells the owner of a photo not taken, a video that recorded nothing,
a video not saved, or a light the camera would not change. When Camera fails
the agent's request it names
the cause.

```quint
type Mode = Photo | Video
type Lens = Back | Front
type FlashSetting = FlashOff | FlashAuto | FlashOn
type RequestedLens = AsShown | WantsBack | WantsFront
type Phase = Off | Starting | Ready | Failed
type Said = Quiet | NotTaken | NothingRecorded | NotSaved | LightUnchanged
type Cause = NoCause | Left | Denied | PreviewFailed | Busy | Protected
type Torch = { lit: bool, write: int, issued: int }

pure val minZoom = 5
pure val oneTime = 10
pure val maxZoom = 100
pure val grace = 10000
```

### What Camera asks of the phone

Android's camera and microphone prompts and its Settings; a preview started or
stopped, each under its own number; the flash, the zoom and the focus point; a
photo, for the owner or for the agent's request; a recording started, stopped
or checked; the last capture opened in Photos; asking the shell to lower Ask
Alpha so the owner sees the viewfinder the agent asks to use; and the agent's
answer: how its request ended, why, and the photo taken.

```quint
type Effect =
  | AskAccess
  | AskMicrophone
  | OpenSettings
  | StartPreview({ ticket: int, lens: Lens })
  | StopPreview({ ticket: int })
  | SetFlash({ ticket: int, on: bool, auto: bool, video: bool })
  | SetTorch({ ticket: int, write: int, lit: bool })
  | SetZoom({ level: int })
  | FocusAt({ tap: int })
  | Capture({ ticket: int, request: int })
  | StartRecording({ sound: bool })
  | StopRecording
  | CheckRecording({ video: int })
  | OpenLast({ photo: int })
  | Uncover
  | Answer({ request: int, result: G::Result, cause: Cause, photo: int })
```

### The camera

The camera and microphone permissions; whether Camera is showing, in which
visit, and covered by Ask Alpha since when; the preview and the starts the
phone has not answered; the controls; focus taps; the photo being taken and
for whom; the recording and the visit it started in; the agent's request; the
banner; and the last capture. Nothing is kept through a restart.

```quint
type Camera = {
  permission: P::Permission, mic: P::Permission,
  showing: bool, visit: int, covered: bool, coveredAt: int,
  phase: Phase, preview: int, pending: Set[int],
  mode: Mode, lens: Lens, flash: bool, flashAuto: bool, torch: Torch, zoom: int,
  taps: int, focus: int, writing: int, confirmed: int, waited: int,
  shots: int, shot: int, shotFor: int,
  film: F::Film, filmVisit: int,
  agent: G::Capture, requestedLens: RequestedLens, cause: Cause,
  said: Said, last: int,
}

type Done = { state: Camera, out: List[Effect] }

pure val initial: Camera = {
  permission: P::unasked, mic: P::unasked,
  showing: false, visit: 0, covered: false, coveredAt: 0,
  phase: Off, preview: 0, pending: Set(),
  mode: Photo, lens: Back, flash: false, flashAuto: false, torch: { lit: false, write: 0, issued: 0 }, zoom: oneTime,
  taps: 0, focus: 0, writing: 0, confirmed: 0, waited: 0,
  shots: 0, shot: 0, shotFor: 0,
  film: F::initial, filmVisit: 0,
  agent: G::initial, requestedLens: AsShown, cause: NoCause,
  said: Quiet, last: 0,
}

pure def extinguished(torch: Torch): Torch = { ...torch, lit: false, write: 0 }

pure def emit(out: List[Effect], c: Camera): Done = { state: c, out: out }

pure def holds(c: Camera): bool = c.showing and P::allows(c.permission)

pure def ready(c: Camera): bool = holds(c) and c.phase == Ready and not(c.covered)

pure def recording(c: Camera): bool = F::recording(c.film)

pure def free(c: Camera): bool = c.shot == 0 and not(recording(c))

pure def seen(a: G::Capture): G::Capture = if (G::open(a)) G::viewChanged(a, Phone) else a

pure def blocking(cause: Cause, c: Camera): Camera =
  if (G::open(c.agent)) { ...c, agent: G::block(c.agent, Phone), cause: cause } else c

pure def answering(d: Done, before: Camera): Done =
  val a = d.state.agent
  if (before.agent.stage != G::Over and a.stage == G::Over)
    { state: d.state, out: d.out.append(Answer({ request: a.request, result: a.result, cause: d.state.cause, photo: a.photo })) }
  else d
```

### What the simulator tries

```quint
pure val levelValues = Set(4, 5, 10, 20, 100)
pure val pieceValues = Set(41943040, 73400320)
pure val totalValues = Set(1, 41943040, 104857600)
pure val nowValues = Set(0, 150000, 300000, 450000)
pure val atValues = Set(0, 150000)
pure val ticketValues = 1.to(20)
pure val tapValues = 1.to(20)
pure val writeValues = Set(1, 2, 3, 4, 5, 6, 7, 8)
pure val photoValues = Set(0, 8, 9)
pure val videoValues = Set(0, 7)
pure val newestValues = Set(0, 3)
pure val weight_chunk = 3
pure val weight_previewStarted = 3
pure val weight_agentAsk = 3
pure val weight_agentApprove = 3
pure val weight_agentShoot = 3
pure val weight_captured = 3
pure val weight_recordingStarted = 2
pure val weight_recordingEnded = 2
pure val weight_recordingVerified = 2
```

## Story: Open the camera

> As the owner, I want the camera ready as soon as I open it, to be asked
> for access once, and to be sent to Settings when I refused it.

### Opening Camera starts a preview when it has access

Each opening is a new visit. Camera opens on black, as Alpha's approved build
did: no light frame shows before the viewfinder, and its card for missing
access holds only the title and its buttons.

```quint
pure def starting(out: List[Effect], c: Camera): Done =
  val n = c.preview + 1
  emit(out.append(StartPreview({ ticket: n, lens: c.lens })),
    { ...c, phase: Starting, preview: n, pending: c.pending.union(Set(n)), focus: 0, writing: 0, confirmed: 0, torch: extinguished(c.torch), agent: seen(c.agent) })

pure def mayStart(c: Camera): bool = holds(c) and not(c.covered) and (c.phase == Off or c.phase == Failed)

pure def canOpen(s: Camera, by: Actor): bool = by == Phone and not(s.showing)

pure def open(s: Camera, newest: int, by: Actor): Done =
  val shown = {
    ...s, showing: true, visit: s.visit + 1, covered: false,
    last: newest, said: Quiet,
  }
  if (mayStart(shown)) starting(List(), shown) else emit(List(), shown)
```

### An older library read never replaces a photo taken while it was pending

Camera reads a one-item Camera album page when opening. This may fill its
last-capture tile only for the visit and last capture that asked.
The still capture owns the tile as soon as its checked receipt arrives.

```quint
pure val visitValues = Set(1, 2, 3)
pure val previousValues = Set(0, 3, 8)

pure def canLastSeen(s: Camera, visit: int, previous: int, by: Actor): bool =
  by == Phone and s.showing and s.visit == visit and s.last == previous and free(s)

pure def lastSeen(s: Camera, visit: int, previous: int, newest: int, by: Actor): Camera = { ...s, last: newest }
```

### Camera asks Android for the camera and the microphone once, and afterwards sends the owner to Settings

A video records sound only with the microphone allowed; without it the owner
can record without sound. After the microphone request settles, Camera
checks Android for the current grant.

```quint
pure def canAskAccess(s: Camera, by: Actor): bool = by == Owner and s.showing and P::canAsk(s.permission)

pure def askAccess(s: Camera, by: Actor): Done = emit(List(AskAccess), { ...s, permission: P::ask(s.permission) })

pure def canAskMicrophone(s: Camera, by: Actor): bool =
  by == Owner and s.showing and s.mode == Video and P::canAsk(s.mic)

pure def askMicrophone(s: Camera, by: Actor): Done = emit(List(AskMicrophone), { ...s, mic: P::ask(s.mic) })

pure def canOpenSettings(s: Camera, by: Actor): bool =
  by == Owner and s.showing and (P::needsSettings(s.permission) or P::needsSettings(s.mic))

pure def openSettings(s: Camera, by: Actor): Done = emit(List(OpenSettings), s)

pure def canMicrophoneIs(s: Camera, by: Actor): bool = by == Phone

pure def microphoneIs(s: Camera, grant: P::Grant, by: Actor): Camera = { ...s, mic: P::observe(s.mic, grant) }
```

### What the phone reports about camera access replaces what Camera believed

Access granted, here or in Settings while Alpha was away, starts the
preview. Access taken away retires it at once. A photo the owner is taking
is dropped without a banner. The agent's request fails because access was
denied or, if its shutter already fired, is uncertain and keeps no photo. A
recording under way is interrupted and checked before reporting a save.
This includes a recording still opening when access was lost, even if
access comes back before the phone answers.

```quint
pure def retiring(now: int, out: List[Effect], c: Camera): Done =
  val released = {
    ...c, shot: 0, shotFor: 0, focus: 0, writing: 0, confirmed: 0, torch: extinguished(c.torch),
    agent: if (c.agent.stage == G::Shooting) G::lost(c.agent, Phone) else c.agent,
  }
  if (recording(c)) emit(
    if (c.film.stage == F::Running) out.append(StopRecording) else out,
    { ...released, film: F::interrupted(c.film, now) })
  else if (c.phase == Ready) emit(out.append(StopPreview({ ticket: c.preview })), { ...released, phase: Off, preview: c.preview + 1 })
  else emit(out, { ...released, phase: Off, preview: c.preview + 1 })

pure def canAccessIs(s: Camera, by: Actor): bool = by == Phone

pure def accessIs(s: Camera, grant: P::Grant, now: int, by: Actor): Done =
  val told = { ...s, permission: P::observe(s.permission, grant) }
  if (not(P::allows(told.permission))) answering(retiring(now, List(), blocking(Denied, told)), s)
  else if (mayStart(told)) starting(List(), told)
  else emit(List(), told)
```

### Without access Camera holds no preview, except to finish a recording

```quint
pure def alwaysNoCameraWithoutAccess(s: Camera): bool =
  not(P::allows(s.permission)) implies (s.phase == Off or (s.phase == Ready and recording(s)))
```

### Only the start of the preview Camera is waiting for makes it ready

A preview that fails to start fails the agent's request.

```quint
pure def canPreviewStarted(s: Camera, ticket: int, by: Actor): bool =
  by == Phone and s.phase == Starting and ticket == s.preview and s.pending.contains(ticket)

pure def previewStarted(s: Camera, ticket: int, ok: bool, by: Actor): Done =
  val answered = { ...s, phase: if (ok) Ready else Failed, pending: s.pending.exclude(Set(ticket)) }
  if (ok) emit(List(), { ...answered, agent: seen(s.agent) }) else answering(emit(List(), blocking(PreviewFailed, answered)), s)
```

### A preview the phone loses while ready fails, and can be started again

The camera stops by itself, a call or another app takes it, or a flip's new
lens is lost. A photo being taken is not taken, and the agent's request
fails or, if its shutter fired, is uncertain. A recording under way is
interrupted first, keeping what was recorded.

```quint
pure def canPreviewLost(s: Camera, ticket: int, by: Actor): bool =
  by == Phone and s.phase == Ready and ticket == s.preview and not(recording(s))

pure def previewLost(s: Camera, ticket: int, by: Actor): Done =
  val failed = blocking(PreviewFailed, {
    ...s, phase: Failed, shot: 0, shotFor: 0, focus: 0, writing: 0, confirmed: 0, torch: extinguished(s.torch),
    said: if (s.shot != 0 and s.shotFor == 0) NotTaken else s.said,
    agent: if (s.agent.stage == G::Shooting) G::lost(s.agent, Phone) else s.agent,
  })
  answering(emit(List(StopPreview({ ticket: ticket })), failed), s)

pure def stepALostPreviewFails(before: Camera, via: str, after: Camera): bool =
  via == "previewLost"
    implies (after.phase == Failed and after.shot == 0 and not(G::open(after.agent)) and after.agent.stage != G::Shooting)
```

### A preview starting becomes ready or fails, unless Camera lets it go first

If the phone answers each start, no preview is starting for ever.

```quint
pure def leadsToPreviewSettles(s: Camera, later: Camera): bool =
  s.phase == Starting implies (later.phase != Starting or later.preview != s.preview)

pure val fair_previewStarted = "weak"
```

### A preview that failed to start can be started again

```quint
pure def canRetry(s: Camera, by: Actor): bool = by == Owner and s.phase == Failed and mayStart(s)

pure def retry(s: Camera, by: Actor): Done = starting(List(), s)
```

### The camera can be ready

```quint
pure def sometimesReady(s: Camera): bool = ready(s) and s.lens == Front
```

### The owner can be sent to Settings

```quint
pure def sometimesNeedsSettings(s: Camera): bool = s.showing and P::needsSettings(s.permission) and s.phase == Off
```

### A preview can fail to start, or be lost while ready

```quint
pure def sometimesFailed(s: Camera): bool = s.showing and s.phase == Failed and s.pending.size() == 0

pure def sometimesLost(s: Camera): bool = s.showing and s.phase == Failed and s.said == NotTaken
```

## Story: Leave and come back

> As the owner, I want the camera released the moment I leave it or Ask
> Alpha covers it for long, a video I was recording kept, and the camera
> ready again when I come back.

### Leaving Camera, or Alpha going to the background, retires the preview

A recording is stopped and finished first; the preview stops once it has
ended. A preview still starting is retired: its start is answered too late.
A photo still being taken is let go, its answer refused; one taken for the
agent is then uncertain. A focus write still on its way is let go too.

```quint
pure def canClose(s: Camera, by: Actor): bool = by == Phone and s.showing

pure def close(s: Camera, now: int, by: Actor): Done = answering(retiring(now, List(), blocking(Left, { ...s, showing: false, covered: false })), s)
```

### Ask Alpha covering Camera keeps the preview for a while, and uncovering it starts the preview again

The owner sees the viewfinder no longer, so an agent's approval goes back to
the owner. Ten seconds after it was covered the preview is released, unless
a recording, a photo or an agent's request holds it.

```quint
pure def canCovered(s: Camera, by: Actor): bool = by == Phone and s.showing and not(s.covered)

pure def covered(s: Camera, at: int, by: Actor): Camera = { ...s, covered: true, coveredAt: at, agent: seen(s.agent) }

pure def canUncovered(s: Camera, by: Actor): bool = by == Phone and s.covered

pure def uncovered(s: Camera, by: Actor): Done =
  val shown = { ...s, covered: false, agent: seen(s.agent) }
  if (mayStart(shown)) starting(List(), shown) else emit(List(), shown)

pure def canGraceOver(s: Camera, now: int, by: Actor): bool =
  by == Phone and s.covered and s.phase != Off and now >= s.coveredAt + grace
    and free(s) and not(G::open(s.agent)) and s.agent.stage != G::Shooting

pure def graceOver(s: Camera, now: int, by: Actor): Done = retiring(now, List(), s)
```

### A preview that opens after Camera retired it is released at once

```quint
pure def canStaleOpened(s: Camera, ticket: int, by: Actor): bool =
  by == Phone and s.pending.contains(ticket) and ticket != s.preview

pure def staleOpened(s: Camera, ticket: int, by: Actor): Done =
  emit(List(StopPreview({ ticket: ticket })), { ...s, pending: s.pending.exclude(Set(ticket)) })

pure def canStaleFailed(s: Camera, ticket: int, by: Actor): bool = canStaleOpened(s, ticket, by)

pure def staleFailed(s: Camera, ticket: int, by: Actor): Camera = { ...s, pending: s.pending.exclude(Set(ticket)) }

pure def stepARetiredPreviewIsReleased(before: Camera, via: str, after: Camera, out: List[Effect]): bool =
  out.every(e => match e { | StopPreview(p) => p.ticket <= before.preview and p.ticket > 0 | _ => true })
```

### Away from Camera, Alpha holds no camera but the one finishing a recording, and nothing is being taken

```quint
pure def alwaysNothingHeldAway(s: Camera): bool =
  not(s.showing) implies ((s.phase == Off or (s.phase == Ready and recording(s))) and s.shot == 0 and not(s.covered))
```

### Every start is the current one or one already retired, and a starting preview waits for its own

```quint
pure def alwaysStartsAccounted(s: Camera): bool =
  s.preview >= 0 and s.pending.forall(t => t > 0 and t <= s.preview) and (s.phase != Off implies s.preview > 0)
    and (s.phase == Starting implies (s.showing and s.pending.contains(s.preview)))
    and ((s.phase == Ready or s.phase == Failed or s.phase == Off) implies not(s.pending.contains(s.preview)))
```

### A covered Camera that no recording, photo or request holds releases its preview

If the clock passes the end of the grace period, the preview is let go.

```quint
pure def leadsToGraceReleases(s: Camera, later: Camera): bool =
  (s.covered and s.phase != Off and free(s) and not(G::open(s.agent)) and s.agent.stage != G::Shooting)
    implies (later.phase == Off or not(later.covered) or not(free(later)) or G::open(later.agent))

pure val fair_graceOver = "weak"
```

### A retired preview can still be answered

```quint
pure def sometimesStaleStart(s: Camera): bool = s.showing and s.phase == Starting and s.pending.size() >= 2
```

### Ask Alpha can cover a Camera that keeps its preview

```quint
pure def sometimesCoveredKept(s: Camera): bool = s.covered and s.phase == Ready
```

### The preview can be released under Ask Alpha

```quint
pure def sometimesReleasedUnderAskAlpha(s: Camera): bool = s.showing and s.covered and s.phase == Off and P::allows(s.permission)
```

## Story: Frame the shot

> As the owner, I want to switch between photo and video, flip the lens,
> use the flash, zoom by chip or pinch, and tap to focus.

### Mode changes while nothing is being taken

The two modes are drawn as a choice of one, "Photo mode" and "Video mode",
the one in use marked chosen, as the zoom chips are.

```quint
pure def canSetMode(s: Camera, mode: Mode, by: Actor): bool =
  by == Owner and s.showing and not(s.covered) and mode != s.mode and free(s)

pure def setMode(s: Camera, mode: Mode, by: Actor): Camera = { ...s, mode: mode, flash: false, flashAuto: false, agent: seen(s.agent) }
```

### Flipping the lens turns the flash off, returns to one time and starts the other lens's preview

The switch is named by the lens a press shows, "Switch to front camera" or
"Switch to back camera", so the owner, a screen reader and Alpha pressing
it for the owner each know the lens in use without seeing the viewfinder.
On Android it is offered only when the device list for this preview includes
the other lens. If the other lens is missing or the list cannot be read, the
current preview stays available for capture. When Core can still see that
viewfinder, it answers a direct request for the unavailable switch without
starting another action.

```quint
pure def canFlip(s: Camera, alternate: bool, by: Actor): bool = by == Owner and alternate and ready(s) and free(s)

pure def flip(s: Camera, alternate: bool, by: Actor): Done =
  starting(List(StopPreview({ ticket: s.preview })),
    { ...s, lens: if (s.lens == Back) Front else Back, flash: false, flashAuto: false, zoom: oneTime })
```

### The owner chooses the photo flash off, auto or on, each by its own control; the back lens lights video with a torch

Each setting has a control of its own, named "Flash off", "Flash auto" and
"Flash on" for a photo and "Light off" and "Light on" for a video, which has
no auto; the one in use is marked chosen. In portrait, these controls sit
centered in the top header cleanly above the viewfinder, never overlapping the
image preview. One press reaches any setting, so
when the owner asks Alpha to turn the flash on, Alpha presses "Flash on" and
the flash is on, never left on auto on the way there, and a name is never
read as both the state and the act. A lens without a flash, as the front
lens is, says so where these controls would be ("Front camera has no
flash"), so a request to light it is answered with that and the lens switch
beside it, never with a press.

```quint
pure def flashOf(s: Camera): FlashSetting = if (s.flashAuto) FlashAuto else if (s.flash) FlashOn else FlashOff

pure def lightable(s: Camera, by: Actor): bool = by == Owner and ready(s) and s.lens == Back and (not(recording(s)) or s.film.stage == F::Running)

pure def canChooseFlash(s: Camera, flash: FlashSetting, by: Actor): bool =
  lightable(s, by) and flash != flashOf(s) and (flash == FlashAuto implies s.mode == Photo)

pure def chooseFlash(s: Camera, flash: FlashSetting, by: Actor): Done =
  emit(List(SetFlash({ ticket: s.preview, on: flash == FlashOn, auto: flash == FlashAuto, video: s.mode == Video })),
    { ...s, flash: flash == FlashOn, flashAuto: flash == FlashAuto })
```

### The browser torch changes only when its current back camera confirms the new setting

A browser camera that offers continuous light lets the owner switch it in
Photo or Video. Each press asks for the opposite of the last setting the
camera confirmed; the model does not tie a press to a setting of its own.
Only one light change waits on the camera at a time. A confirmed change
flips the light. A refusal leaves the last confirmed setting and tells the owner.
The light lasts with its preview, including a change between Photo and Video.

```quint
pure def canToggleTorch(s: Camera, by: Actor): bool = lightable(s, by) and s.torch.write == 0

pure def toggleTorch(s: Camera, by: Actor): Done =
  val write = s.torch.issued + 1
  emit(List(SetTorch({ ticket: s.preview, write: write, lit: not(s.torch.lit) })),
    { ...s, torch: { ...s.torch, write: write, issued: write } })

pure def canTorchWritten(s: Camera, ticket: int, write: int, applied: bool, by: Actor): bool =
  by == Phone and s.phase == Ready and s.lens == Back and ticket == s.preview and write > 0 and s.torch.write == write

pure def torchWritten(s: Camera, ticket: int, write: int, applied: bool, by: Actor): Camera =
  { ...s, torch: { ...s.torch, write: 0, lit: if (applied) not(s.torch.lit) else s.torch.lit },
    said: if (applied) s.said else LightUnchanged }

pure def alwaysTorchBelongsToItsPreview(s: Camera): bool =
  s.torch.write >= 0 and s.torch.issued >= s.torch.write
    and ((s.torch.lit or s.torch.write > 0) implies (s.phase == Ready and s.lens == Back))

pure def sometimesTorchIsLit(s: Camera): bool = s.torch.lit

pure val eval_witness_sometimesTorchIsLit = (
  ("open", 0, Phone), ("accessIs", P::Granted, 0, Phone),
  ("previewStarted", 1, true, Phone), ("toggleTorch", Owner),
  ("torchWritten", 1, 1, true, Phone))
```

### Alpha confirms a Camera setting on the viewfinder that accepted its press

Alpha presses the same light, lens, zoom or mode control the owner presses.
A lens switch is confirmed by its new preview, and a native light, zoom or mode
change by the phone's answer to its write. On the web, light is confirmed by
its own torch answer; either answer reaches the rule as whether the press
was applied. A press is reported as applied only when Camera is still ready
as the answer comes: showing, with access, its preview ready and not covered
by Ask Alpha. A press whose setting was refused, or whose viewfinder changed
before the answer, is not reported as applied.

In standalone Camera, a ready native Photo viewfinder with flash offers its
three visible flash choices with or without microphone access. Ask Alpha can
press an inactive flash choice and confirms it from the current preview's
write. An idle native Video viewfinder with a light offers Light off and
Light on. A press uses the current light setting of the same Video preview
and confirms the phone's answer to turning its light off or on. A light
change retires the previous offer. A recording keeps the light controls
with the owner. An idle standalone viewfinder also offers its visible switch
to the other lens with or without microphone access. Alpha confirms that
switch only when the requested lens's next native preview is ready on the
same visit.

An idle native back viewfinder offers its available fixed zoom choices.
Alpha confirms the requested zoom from the current preview's native write.
A replacement preview requests its retained zoom before becoming ready when
its native start did not already restore it. A lens change returns the old
preview to one time before release so its zoom cannot follow to the new lens.

```quint
pure def confirmsControl(s: Camera, visit: int, ticket: int, applied: bool): bool =
  applied and ready(s) and s.visit == visit and s.preview == ticket
```

### Zoom moves within what the lens allows, by chip or by pinch, including while a recording runs

```quint
pure def canZoomTo(s: Camera, level: int, by: Actor): bool =
  by == Owner and ready(s) and (not(recording(s)) or s.film.stage == F::Running) and level != s.zoom
    and level >= minZoom and level <= maxZoom and (s.lens == Front implies level == oneTime)

pure def zoomTo(s: Camera, level: int, by: Actor): Done = emit(List(SetZoom({ level: level })), { ...s, zoom: level, agent: seen(s.agent) })
```

### The front lens has no flash and no zoom, and zoom stays within its range

Zoom stays between its lowest and highest level. On the front lens the flash
is never on and zoom stays at one time. This rule does not hold the automatic
flash off on the front lens; switching lenses clears it.

```quint
pure def alwaysLensSettingsValid(s: Camera): bool =
  s.zoom >= minZoom and s.zoom <= maxZoom and (s.lens == Front implies (not(s.flash) and s.zoom == oneTime))
```

### Focus is written to the lens one tap at a time, and only for the newest tap

A tap while a write is on its way waits; when that write returns, only the
newest tap is written. A write still on its way when the preview restarts or
is retired is let go and its answer refused. The focus confirmed is the
newest tap's.

In the signed standalone Camera WebView, an idle native preview offers
**Focus at center** to Ask Alpha. It uses the keyboard action, which
focuses at the center of the visible frame. No image or coordinates
leave Camera. The control waits for access, any preview start, focus
write or touch gesture, and stays unavailable during capture, recording
and review. A covered center or a changed preview retires the press.
Only the phone's confirmation of this exact tap on the same visit, lens,
mode and zoom counts. A later tap supersedes it. Closing the preview
doesn't wait for a pending focus answer. A camera message must be
dismissed before **Focus at center** becomes available again.

In the native Camera app the owner taps the viewfinder to focus.
Ask Alpha can change the visible preview settings but cannot set focus.

```quint
pure def canTapFocus(s: Camera, by: Actor): bool = by == Owner and ready(s)

pure def tapFocus(s: Camera, by: Actor): Done =
  val t = s.taps + 1
  val tapped = { ...s, taps: t, focus: t, confirmed: 0 }
  if (s.writing == 0) emit(List(FocusAt({ tap: t })), { ...tapped, writing: t }) else emit(List(), { ...tapped, waited: t })

pure def canFocusWritten(s: Camera, tap: int, by: Actor): bool = by == Phone and s.writing != 0 and tap == s.writing

pure def focusWritten(s: Camera, tap: int, applied: bool, by: Actor): Done =
  val answered = { ...s, writing: 0, confirmed: if (applied and tap == s.focus) tap else s.confirmed }
  if (s.focus != 0 and s.focus != tap and ready(s)) emit(List(FocusAt({ tap: s.focus })), { ...answered, writing: s.focus })
  else emit(List(), answered)

pure def alwaysFocusFollowsTheNewestTap(s: Camera): bool =
  s.focus <= s.taps and s.writing <= s.taps and s.writing >= 0 and s.focus >= 0 and s.waited <= s.taps
    and (s.confirmed != 0 implies (s.confirmed == s.focus and s.writing == 0))

pure def stepOneFocusWriteAtATime(before: Camera, via: str, after: Camera, out: List[Effect]): bool =
  out.every(e => match e {
    | FocusAt(f) => f.tap == after.focus and f.tap == after.writing and f.tap > 0
        and (before.writing == 0 or via == "focusWritten") and ready(before)
    | _ => true
  })
```

### A focus write on its way is answered

If the phone answers each write, or Camera lets the camera go, no focus
write waits for ever.

```quint
pure def leadsToFocusWriteEnds(s: Camera, later: Camera): bool = s.writing != 0 implies (later.writing == 0 or later.writing > s.writing)

pure val fair_focusWritten = "weak"
```

### Focus can be confirmed for a tap that waited

```quint
pure def sometimesFocusAfterWaiting(s: Camera): bool = s.confirmed != 0 and s.confirmed == s.waited
```

### The camera can be zoomed in

```quint
pure def sometimesZoomed(s: Camera): bool = ready(s) and s.zoom > oneTime and s.flash
```

## Story: Take photos and videos

> As the owner, I want to take a photo with one press, record a video with
> or without sound, keep everything I recorded even when it hits the limit,
> be told when something was not saved, and see what I took last.

### A photo is taken in Photo mode over a ready preview, one shutter at a time

In standalone Camera, both lenses use the phone's orientation when the
shutter fires, after any countdown, even when the controls stay in portrait.
A photo requested by another app or by Alpha follows the same rule. An
inline thumbnail returned to the caller shows the photo upright.
Camera reads orientation only while resumed with camera access. When the
phone lies flat it keeps the last clear reading from this visit, falling
back to the display rotation until it has one.

```quint
pure def canShutter(s: Camera, by: Actor): bool = by == Owner and ready(s) and s.mode == Photo and free(s)

pure def shutter(s: Camera, by: Actor): Done =
  val n = s.shots + 1
  emit(List(Capture({ ticket: n, request: 0 })), { ...s, shots: n, shot: n, shotFor: 0 })
```

### A capture answers the shutter in flight: the agent's goes to its request, and every photo saved becomes the last

When the owner's photo cannot be saved, Camera says so in the banner.
If a capture for the agent fails or cannot be confirmed, Camera reports
the uncertain result to that request.

```quint
pure def remember(photo: int, c: Camera): Camera = { ...c, last: photo }

pure def canCaptured(s: Camera, ticket: int, by: Actor): bool = by == Phone and s.shot != 0 and ticket == s.shot

pure def captured(s: Camera, ticket: int, photo: int, by: Actor): Done =
  val answered = {
    ...s, shot: 0, shotFor: 0,
    agent: if (s.shotFor != 0) G::captured(s.agent, s.shotFor, photo, Phone) else s.agent,
  }
  answering(emit(List(), if (photo > 0) remember(photo, answered) else if (s.shotFor == 0) { ...answered, said: NotTaken } else answered), s)
```

### A photo being taken ends

If the phone answers every capture, or Camera lets the camera go, a shutter
in flight comes to an end.

```quint
pure def leadsToShotEnds(s: Camera, later: Camera): bool = s.shot != 0 implies later.shot == 0

pure val fair_captured = "weak"
```

### A recording starts in Video mode over a ready preview, with sound only when the microphone is allowed

If the owner asks Alpha to press Record without sound in the microphone
prompt, the recording starts only after the owner reviews that press.

```quint
pure def canStartRecording(s: Camera, sound: bool, by: Actor): bool =
  by == Owner and ready(s) and s.mode == Video and free(s) and F::canStart(s.film)
    and (sound implies P::allows(s.mic))

pure def startRecording(s: Camera, sound: bool, by: Actor): Done =
  emit(List(StartRecording({ sound: sound })), { ...s, film: F::start(s.film, sound), filmVisit: s.visit })

pure def stepSoundOnlyWithTheMicrophone(before: Camera, after: Camera, out: List[Effect]): bool =
  out.every(e => match e { | StartRecording(r) => r.sound implies P::allows(before.mic) | _ => true })
```

### The recording follows the phone, and stops when Camera no longer holds the preview

A recording the phone opens after Camera was left, or lost access, is
stopped at once. When a recording ends away from Camera, the preview it kept
is released. A saved video becomes the last capture, whichever opening of
Camera started it. The recorder may report its cumulative size
again as it finishes, so only new data counts toward the limit.

```quint
pure def afterRecording(out: List[Effect], c: Camera): Done =
  if (not(recording(c)) and c.phase == Ready and not(holds(c)))
    emit(out.append(StopPreview({ ticket: c.preview })), { ...c, phase: Off, preview: c.preview + 1, torch: extinguished(c.torch) })
  else emit(out, c)

pure def settling(f: F::Film, before: Camera): Camera =
  val c = { ...before, film: f }
  val landed = c.film.stage == F::Saved and before.film.stage != F::Saved
  if (landed) remember(c.film.video, c)
  else if (c.film.stage == F::Empty and c.showing and c.filmVisit == c.visit) { ...c, said: NothingRecorded }
  else if (c.film.stage == F::Broken and c.showing and c.filmVisit == c.visit) { ...c, said: NotSaved }
  else c

pure def filming(f: F::Film, now: int, c: Camera): Done =
  val landed = settling(f, c)
  if (c.film.stage != F::Stopping and f.stage == F::Stopping) afterRecording(List(StopRecording), landed)
  else if (f.stage == F::Checking and c.film.stage != F::Checking) afterRecording(List(CheckRecording({ video: f.video })), landed)
  else afterRecording(List(), landed)

pure def canRecordingStarted(s: Camera, by: Actor): bool = by == Phone and F::canStarted(s.film)

pure def recordingStarted(s: Camera, ok: bool, now: int, by: Actor): Done =
  val begun = F::started(s.film, ok, now)
  val held = if (begun.stage == F::Running and not(holds(s))) F::interrupted(begun, now) else begun
  filming(held, now, s)

pure def canTick(s: Camera, now: int, by: Actor): bool = by == Phone and F::canTick(s.film, now)

pure def tick(s: Camera, now: int, by: Actor): Done = filming(F::tick(s.film, now), now, s)

pure def canChunk(s: Camera, piece: int, by: Actor): bool = by == Phone and F::canChunk(s.film, piece)

pure def chunk(s: Camera, piece: int, now: int, by: Actor): Done = filming(F::chunk(s.film, piece, now), now, s)

pure def canRecordingSize(s: Camera, total: int, by: Actor): bool =
  by == Phone and total > s.film.bytes and total <= F::maxBytes and F::canChunk(s.film, total - s.film.bytes)

pure def recordingSize(s: Camera, total: int, now: int, by: Actor): Done =
  chunk(s, total - s.film.bytes, now, by)

pure def canStopRecording(s: Camera, by: Actor): bool = by == Owner and F::canStop(s.film)

pure def stopRecording(s: Camera, now: int, by: Actor): Done = filming(F::stop(s.film, now), now, s)

pure def canRecordingInterrupted(s: Camera, by: Actor): bool = by == Phone and F::canInterrupted(s.film)

pure def recordingInterrupted(s: Camera, now: int, by: Actor): Done = filming(F::interrupted(s.film, now), now, s)

pure def canRecordingFailed(s: Camera, by: Actor): bool = by == Phone and F::canFailed(s.film)

pure def recordingFailed(s: Camera, now: int, by: Actor): Done = filming(F::failed(s.film), now, s)

pure def canStopTimedOut(s: Camera, now: int, by: Actor): bool = by == Phone and F::canTimedOut(s.film, now)

pure def stopTimedOut(s: Camera, now: int, by: Actor): Done = filming(F::timedOut(s.film, now), now, s)

pure def canRecordingEnded(s: Camera, by: Actor): bool = by == Phone and F::canEnded(s.film)

pure def recordingEnded(s: Camera, ok: bool, video: int, now: int, by: Actor): Done = filming(F::ended(s.film, ok, video), now, s)

pure def canRecordingVerified(s: Camera, by: Actor): bool = by == Phone and F::canVerified(s.film)

pure def recordingVerified(s: Camera, ok: bool, now: int, by: Actor): Done = filming(F::verified(s.film, ok), now, s)
```

### Back stays in Camera while the recorder settles

```quint
pure def recordingTakesBack(s: Camera): bool = F::pending(s.film)
```

### Volume keys fire the available shutter while Camera is ready for the owner

The hardware keys adjust volume while Camera is covered, asking about the
microphone, or reviewing a capture request. In the native Camera app
one physical press can fire only once. A repeat or release belongs to
that press. Starting video silently requires the on-screen button.
A volume key can still stop an active recording.

```quint
pure def volumeShutter(s: Camera): bool =
  ready(s) and not(G::open(s.agent))
    and (if (s.mode == Photo) canShutter(s, Owner)
      else s.film.stage == F::Running or (P::allows(s.mic) and canStartRecording(s, true, Owner)))
```

### A saved video becomes the last capture

The last capture can open as soon as the phone saves it. While Camera shows
that newly saved video, the tile can fill in its thumbnail from that same
owned video. If the thumbnail is unavailable, the tile shows the video icon.
The native Camera tile says **Open last video** or **Open last photo**
according to the capture it opens. A thumbnail for an earlier item never
fills it. On returning to Camera, consider only completed, nonempty
items that Camera owns. For items added in the same second the newer
library row wins.

```quint
pure def savedVideoThumbnail(s: Camera): int =
  if (s.showing and not(s.covered) and s.film.stage == F::Saved and s.last == s.film.video) s.last else 0

pure def stepASavedVideoIsTheLast(before: Camera, after: Camera): bool =
  (before.film.stage != F::Saved and after.film.stage == F::Saved) implies after.last == after.film.video
```

### A recording runs only over a preview in Video mode, while no photo is taken, and follows the recording's own rules

```quint
pure def alwaysRecordingHoldsThePreview(s: Camera): bool =
  (recording(s) implies (s.phase == Ready and s.mode == Video and s.shot == 0 and s.filmVisit <= s.visit))
    and (s.film.stage == F::Running implies holds(s))
    and F::alwaysWithinLimits(s.film) and F::alwaysSavedIsWhole(s.film)
```

### The banner says what was not taken or not saved, until the owner dismisses it

On the standalone viewfinder, a named press of Dismiss camera message clears
the same banner. Alpha confirms the press when that viewfinder shows it gone.

```quint
pure def canDismiss(s: Camera, by: Actor): bool = by == Owner and s.said != Quiet

pure def dismiss(s: Camera, by: Actor): Camera = { ...s, said: Quiet }
```

### A recording being stopped ends

If the phone answers, a stopped recording comes to an end.

```quint
pure def leadsToRecordingEnds(s: Camera, later: Camera): bool = s.film.stage == F::Stopping implies later.film.stage != F::Stopping

pure val fair_recordingEnded = "weak"
```

### The last capture opens in Photos

In the launcher, Ask Alpha can press the mounted **Open last photo** or **Open last video** control for the Camera visit and saved capture it saw. The same owner action opens that capture in Photos. The turn confirms the action once Photos draws the matching decoded still or video while the request is live. An older tile, a different capture, or a Photos page without that media cannot confirm the action.

On the signed standalone Camera and Photos apps, the same two labels open one saved item in a temporary Photos activity. A saved capture rediscovered when Camera reopens can still be offered by its kind and confirmed Camera-owned library identity, including when the library supplies no path. Camera verifies ownership and lends Photos a single read of that capture. The item and its storage identity stay out of the screen offer and the agent turn. Photos replies after it draws that exact item. Back closes the temporary activity and returns to Camera.

```quint
pure def canOpenLast(s: Camera, by: Actor): bool = by == Owner and s.showing and s.last != 0 and not(recording(s))

pure def openLast(s: Camera, by: Actor): Done =
  emit(List(OpenLast({ photo: s.last })), s)
```

### A recording that hit the limit can be saved

```quint
pure def sometimesTruncatedSaved(s: Camera): bool = s.film.stage == F::Saved and s.film.truncated and s.last == s.film.video

pure val eval_witness_sometimesTruncatedSaved = (
  ("open", 0, Phone), ("accessIs", P::Granted, 0, Phone),
  ("previewStarted", 1, true, Phone), ("setMode", Video, Owner),
  ("startRecording", false, Owner), ("recordingStarted", true, 0, Phone),
  ("chunk", F::maxBytes - 1, 1, Phone), ("chunk", 2, 2, Phone),
  ("recordingEnded", true, 1, 3, Phone), ("recordingVerified", true, 4, Phone))
```

### A recording can be finished after Camera was left

```quint
pure def sometimesFinishingAway(s: Camera): bool = not(s.showing) and s.film.stage == F::Stopping
```

### A video can be recorded without sound

```quint
pure def sometimesSilent(s: Camera): bool = s.film.stage == F::Running and not(s.film.sound) and not(P::allows(s.mic))
```

### The banner can say a photo was not taken or a video holds nothing

```quint
pure def sometimesNotTaken(s: Camera): bool = s.said == NotTaken

pure def sometimesNothingRecorded(s: Camera): bool = s.said == NothingRecorded
```

## Story: Let Alpha take a photo

> As the owner, I want Alpha's agent to take a photo only on the viewfinder
> I see and approve, never while I am taking one, and to be told why when it
> could not.

### An agent may name a lens, but approval still belongs to the owner looking through it

A requested lens rebinds the preview for review. The owner may frame the
photo or change lenses, but an explicit front or back request can be
approved and shot only on that lens.

```quint
pure def chosenLens(s: Camera): Lens =
  if (s.requestedLens == WantsFront) Front else if (s.requestedLens == WantsBack) Back else s.lens

pure def canAgentLens(s: Camera, requested: RequestedLens, by: Actor): bool =
  G::canAsk(s.agent, by) and s.showing and P::allows(s.permission)
    and s.phase != Failed and free(s)

pure def agentLens(s: Camera, requested: RequestedLens, by: Actor): Done =
  val choice = { ...s, requestedLens: requested }
  val lens = chosenLens(choice)
  val switched = { ...choice, lens: lens, zoom: oneTime, flash: false, flashAuto: false, torch: extinguished(s.torch) }
  if (lens == s.lens) emit(List(), choice)
  else if (s.phase == Ready) starting(List(StopPreview({ ticket: s.preview })), switched)
  else if (s.phase == Starting or mayStart(switched)) starting(List(), switched)
  else emit(List(), switched)
```

### The agent asks only over a Camera that is showing and allowed; an idle preview is started for it, and Ask Alpha over it is lowered

The agent usually asks while the owner talks to Alpha in Ask Alpha over
Camera: the shell lowers Ask Alpha, which it owns, and says when Camera is
uncovered. A request over a camera busy with a photo or a recording, or
whose preview failed, is refused at once; one asked while the viewfinder is
not live waits to be shown.

```quint
pure def canAgentAsk(s: Camera, by: Actor): bool =
  G::canAsk(s.agent, by) and s.showing and P::allows(s.permission) and s.phase != Failed and free(s)

pure def agentAsk(s: Camera, by: Actor): Done =
  val request = G::ask(s.agent, by)
  val asked = { ...s, agent: if (ready(s)) request else seen(request), cause: NoCause }
  val out = if (s.covered) List(Uncover) else List()
  if (mayStart(asked)) starting(out, asked) else emit(out, asked)
```

### The owner is shown the request only over a live viewfinder, and approves or declines it

A request asked while the preview starts waits for it. The request's card
is the owner's alone: it is left out of what Alpha is told of the screen
(`spec/app/assistant/context.md`), so Alpha pressing a control of Camera for
the owner never answers its own request. The shutter is marked as a control
with a consequence while a press would take a photo or start a recording,
so such a press waits for the owner's review too.

In standalone Camera, approving the proposal in Ask Alpha opens the
viewfinder. Only **Take photo** on its live request card can fire the
agent's shutter. **Decline** ends the request. The ordinary shutter and
volume keys remain the owner's own actions. A missing requested lens, loss
of camera access, a protected screen, leaving the viewfinder or losing the
original Core session ends the request. The signed request expires fifteen
seconds after dispatch. If the shutter already fired and its result can no
longer be confirmed, Alpha receives an uncertain outcome without photo data.

```quint
pure def canAgentShown(s: Camera, by: Actor): bool = G::canReshown(s.agent, by) and ready(s) and chosenLens(s) == s.lens

pure def agentShown(s: Camera, by: Actor): Camera = { ...s, agent: G::reshown(s.agent, by) }

pure def canAgentApprove(s: Camera, by: Actor): bool = G::canApprove(s.agent, by) and ready(s) and chosenLens(s) == s.lens

pure def agentApprove(s: Camera, by: Actor): Camera = { ...s, agent: G::approve(s.agent, by) }

pure def canAgentDecline(s: Camera, by: Actor): bool = G::canDecline(s.agent, by)

pure def agentDecline(s: Camera, by: Actor): Done = answering(emit(List(), { ...s, agent: G::decline(s.agent, by) }), s)

pure def canAgentWithdraw(s: Camera, by: Actor): bool = G::canWithdraw(s.agent, by)

pure def agentWithdraw(s: Camera, by: Actor): Done = answering(emit(List(), { ...s, agent: G::withdraw(s.agent, by) }), s)

pure def canAgentExpired(s: Camera, by: Actor): bool = G::canExpire(s.agent, by)

pure def agentExpired(s: Camera, by: Actor): Done = answering(emit(List(), { ...s, agent: G::expire(s.agent, by) }), s)
```

### A request asked is shown over a live viewfinder, or ends

If the shell lowers Ask Alpha, the phone answers the preview's start, Camera
shows the request once it is live and the Approvals area expires a request
that waits, no request waits unseen for ever.

```quint
pure def leadsToTheRequestIsShown(s: Camera, later: Camera): bool =
  s.agent.stage == G::Asked implies (later.agent.stage != G::Asked or (V::canConfirm(later.agent.approval) and ready(later)))

pure val fair_uncovered = "weak"
pure val fair_agentShown = "weak"
pure val fair_agentExpired = "weak"
```

### An approved request is shot on the camera's one shutter, or fails at once when the camera is busy or a protected screen shows

Right before the shutter fires, the phone says whether a protected screen is
showing. The agent's photo is answered like the owner's, and becomes the
last capture.

```quint
pure def canAgentShoot(s: Camera, sensitive: bool, by: Actor): bool = G::canShoot(s.agent, by)

pure def agentShutterReady(s: Camera): bool = ready(s) and free(s) and chosenLens(s) == s.lens

pure def agentShoot(s: Camera, sensitive: bool, by: Actor): Done =
  val n = s.shots + 1
  if (sensitive) answering(emit(List(), blocking(Protected, s)), s)
  else if (not(agentShutterReady(s))) answering(emit(List(), blocking(Busy, s)), s)
  else emit(List(Capture({ ticket: n, request: s.agent.request })),
    { ...s, agent: G::shoot(s.agent, by), shots: n, shot: n, shotFor: s.agent.request })
```

### The shutter fires only over a live viewfinder no one covers, the owner's or the agent's

```quint
pure def stepTheShutterNeverFiresCovered(before: Camera, after: Camera, out: List[Effect]): bool =
  out.every(e => match e { | Capture(c) => ready(before) and free(before) and not(before.covered) | _ => true })
```

### Alpha's agent is told once how each request ended, why, and the photo taken

```quint
pure def stepEachRequestIsAnsweredOnce(before: Camera, after: Camera, out: List[Effect]): bool =
  ((before.agent.stage != G::Over and after.agent.stage == G::Over) iff out.some(e => match e { | Answer(a) => true | _ => false }))
    and out.every(e => match e {
      | Answer(a) => a.request == after.agent.request and a.result == after.agent.result and a.cause == after.cause
          and (a.result == G::Taken implies (a.photo == after.agent.photo and a.photo > 0))
      | _ => true
    })
```

### One shutter is on the camera at a time, the owner's or the request's being shot

```quint
pure def alwaysOneShutterOnTheCamera(s: Camera): bool =
  s.shot >= 0 and s.shot <= s.shots
    and ((s.agent.stage == G::Shooting) iff (s.shot != 0 and s.shotFor != 0))
    and (s.shotFor != 0 implies s.shotFor == s.agent.request)
    and (s.shot == 0 implies s.shotFor == 0)
    and (s.shot != 0 implies (s.showing and not(recording(s))))
    and G::alwaysResultsAreHonest(s.agent)
```

### An open request waits on a Camera that is showing and allowed; an approved one, on the live viewfinder approved

```quint
pure def alwaysTheRequestWaitsOnTheCamera(s: Camera): bool =
  (G::open(s.agent) implies (s.showing and P::allows(s.permission)))
    and (s.agent.stage == G::Approved implies ready(s))
    and G::alwaysApprovedViewIsShown(s.agent) and G::alwaysApprovedByTheOwner(s.agent)
```

### A request fails only for a cause Camera names: left, no access, a failed preview, a busy camera or a protected screen

Each cause is still true when the request fails. Left means Camera is no
longer showing, no access means the permission no longer allows the camera,
and a failed preview means the preview has failed. A protected screen is the
one cause the phone reports, as the shutter is about to fire. Camera itself
names Busy at the shutter when it cannot fire on the reviewed viewfinder: the
viewfinder is not ready, a photo or recording is under way, or the preview is
not on the lens the agent asked for.

```quint
pure def stepTheAgentFailsOnlyForCause(before: Camera, via: str, after: Camera): bool =
  (G::open(before.agent) and after.agent.result == G::Blocked)
    implies ((after.cause == Left and not(after.showing))
      or (after.cause == Denied and not(P::allows(after.permission)))
      or (after.cause == PreviewFailed and after.phase == Failed)
      or (after.cause == Busy and via == "agentShoot" and not(agentShutterReady(before)))
      or (after.cause == Protected and via == "agentShoot"))
```

### A photo can be taken for Alpha and shown as the last capture

```quint
pure def sometimesTakenForAlpha(s: Camera): bool = s.agent.result == G::Taken and s.last == s.agent.photo
```

### A request can wait for a starting preview

```quint
pure def sometimesWaitingForThePreview(s: Camera): bool = s.agent.stage == G::Asked and s.phase == Starting
```

### A request can fail because the camera was busy

```quint
pure def sometimesBusy(s: Camera): bool = s.agent.result == G::Blocked and s.cause == Busy
```

### A request can be shot uncertain when Camera let go of it

```quint
pure def sometimesLetGo(s: Camera): bool = s.agent.result == G::Uncertain and not(s.showing)
```
