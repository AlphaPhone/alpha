# Photo Graph

On-device Vision OCR screenshot indexing, saved places, return deadlines and
local geofence reminders in Photos. Everything runs locally through the phone's
`ElizaPhotoGraph` plugin when registered; off the phone or without that plugin,
the surface stays absent.

## Story: Index screenshots on device for Photo Graph

> As the owner, I want Photos to index my screenshots on device with Vision OCR,
> surface saved places and return deadlines, cap local geofences within iOS
> limits, and let me query my indexed photo memory without uploading photos.

### Photo Graph tracks availability, incremental scans, indexed counts, geofences within the iOS region cap, filter, and memory questions

```quint
type MemoryFilter = AllMemories | Places | Deadlines | Receipts | Safari
type Effect =
  | RunScan({ ticket: int })
  | CancelScan({ ticket: int })
  | SyncGeofences({ count: int })
  | AskPhotoMemory({ ticket: int, question: str })
type PhotoGraph = {
  available: bool,
  scanning: bool,
  scanTicket: int,
  indexed: int,
  places: int,
  deadlines: int,
  geofences: int,
  filter: MemoryFilter,
  asking: bool,
  askTicket: int,
  answered: bool,
}
type Step = { state: PhotoGraph, out: List[Effect] }

pure val maxGeofences = 20

pure val initial: PhotoGraph = {
  available: false,
  scanning: false,
  scanTicket: 0,
  indexed: 0,
  places: 0,
  deadlines: 0,
  geofences: 0,
  filter: AllMemories,
  asking: false,
  askTicket: 0,
  answered: false,
}

pure def clampGeofences(requested: int): int =
  if (requested <= 0) 0 else if (requested > maxGeofences) maxGeofences else requested

pure val questionValues = Set("", "Where was lunch?")
pure val ticketValues = Set(1, 2)
pure val addedValues = Set(0, 2, 5)
pure val placesValues = Set(0, 2, 25)
pure val deadlinesValues = Set(0, 1, 3)
pure val requestedValues = Set(0, 3, 25)
pure val weight_bind = 10
pure val weight_startScan = 15
pure val weight_finishScan = 15
pure val weight_cancelScan = 10
pure val weight_armGeofences = 10
pure val weight_askMemory = 15
pure val weight_answerMemory = 15
```

### Availability is bound by the host, and losing the plugin cancels pending scan and question state

The host reports whether the plugin is present, and only a report that
differs from the current availability applies. Gaining the plugin changes
nothing else. Losing it stops any scan, clears a pending question and its last
answer, and drops the armed geofence count to zero. It sends nothing to the
phone: no scan cancellation and no geofence sync.

```quint
pure def canBind(s: PhotoGraph, present: bool): bool = s.available != present

pure def bind(s: PhotoGraph, present: bool): PhotoGraph =
  if (present) { ...s, available: true }
  else { ...s, available: false, scanning: false, asking: false, answered: false, geofences: 0 }
```

### A screenshot scan runs one at a time only when Photo Graph is available

```quint
pure def canStartScan(s: PhotoGraph): bool = s.available and not(s.scanning)

pure def startScan(s: PhotoGraph): Step =
  val ticket = s.scanTicket + 1
  { state: { ...s, scanning: true, scanTicket: ticket }, out: List(RunScan({ ticket: ticket })) }
```

### Only the active scan ticket settles a scan, adding only newly indexed unique assets

```quint
pure def canFinishScan(s: PhotoGraph, ticket: int, added: int, places: int, deadlines: int): bool =
  s.scanning and ticket == s.scanTicket and added >= 0 and places >= 0 and deadlines >= 0

pure def finishScan(s: PhotoGraph, ticket: int, added: int, places: int, deadlines: int): PhotoGraph =
  { ...s, scanning: false, indexed: s.indexed + added, places: places, deadlines: deadlines }
```

### An active screenshot scan can always be cancelled, clearing scanning state and ignoring stale completions

```quint
pure def canCancelScan(s: PhotoGraph): bool = s.available and s.scanning

pure def cancelScan(s: PhotoGraph): Step =
  { state: { ...s, scanning: false }, out: List(CancelScan({ ticket: s.scanTicket })) }
```

### The owner filters indexed memories by category

```quint
pure def canSetFilter(s: PhotoGraph, category: MemoryFilter): bool = s.available and s.filter != category

pure def setFilter(s: PhotoGraph, category: MemoryFilter): PhotoGraph = { ...s, filter: category }
```

### Local place geofences arm only when available and never exceed twenty regions

```quint
pure def canArmGeofences(s: PhotoGraph, requested: int): bool = s.available and requested >= 0

pure def armGeofences(s: PhotoGraph, requested: int): Step =
  val capped = clampGeofences(requested)
  { state: { ...s, geofences: capped }, out: List(SyncGeofences({ count: capped })) }
```

### On-device memory questions run one at a time and ignore stale answers

A question can be asked only while Photo Graph is available, no other
question is pending, and the question is not empty. Asking issues the next
ticket, clears the last answer, and sends the question with that ticket to
the phone. A reply must carry the positive ticket issued for the pending
question; it ends the question and records whether it succeeded as the
answer. Any other reply is ignored.

```quint
pure def canAskMemory(s: PhotoGraph, question: str): bool = s.available and not(s.asking) and question != ""

pure def askMemory(s: PhotoGraph, question: str): Step =
  val ticket = s.askTicket + 1
  { state: { ...s, asking: true, answered: false, askTicket: ticket }, out: List(AskPhotoMemory({ ticket: ticket, question: question })) }

pure def canAnswerMemory(s: PhotoGraph, ticket: int, ok: bool): bool =
  s.asking and ticket > 0 and ticket == s.askTicket

pure def answerMemory(s: PhotoGraph, ticket: int, ok: bool): PhotoGraph =
  { ...s, asking: false, answered: ok }
```

### Geofences never exceed twenty, counts stay non-negative, and scans and questions require availability

```quint
pure def alwaysGeofencesWithinCap(s: PhotoGraph): bool =
  s.geofences >= 0 and s.geofences <= maxGeofences

pure def alwaysCountsNonNegative(s: PhotoGraph): bool =
  s.indexed >= 0 and s.places >= 0 and s.deadlines >= 0

pure def alwaysAnswerBelongsToCurrentQuestion(s: PhotoGraph): bool =
  s.askTicket >= 0
    and ((s.asking or s.answered) implies (s.available and s.askTicket > 0))
    and not(s.asking and s.answered)

pure def alwaysBusyOnlyWhenAvailable(s: PhotoGraph): bool =
  (s.scanning or s.asking) implies s.available

pure def stepScanOnlyWhenAvailable(before: PhotoGraph, via: str, after: PhotoGraph, out: List[Effect]): bool =
  out.every(e => match e {
    | RunScan(r) => via == "startScan" and before.available and not(before.scanning) and r.ticket == after.scanTicket
    | CancelScan(c) => via == "cancelScan" and before.available and before.scanning and not(after.scanning) and c.ticket == before.scanTicket
    | SyncGeofences(g) => via == "armGeofences" and before.available and g.count >= 0 and g.count <= maxGeofences
    | AskPhotoMemory(q) => via == "askMemory" and before.available and not(before.asking) and q.ticket == after.askTicket and q.question != ""
  })

pure def lawGeofenceClampNeverExceedsCap(requested: int): bool =
  clampGeofences(requested) >= 0 and clampGeofences(requested) <= maxGeofences

pure def sometimesIndexedAndArmed(s: PhotoGraph): bool =
  s.available and not(s.scanning) and s.indexed > 0 and s.geofences > 0

pure def sometimesAnsweredMemory(s: PhotoGraph): bool =
  s.available and not(s.asking) and s.answered
```
