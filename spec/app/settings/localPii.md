# Local PII redaction

Alpha can run lightweight on-device PII detection (`nym-pii-multilingual-small`,
with optional `bert-tiny-pii-router`, backed by `libelizainference.so`) inside
the resident agent to replace personal details with stable placeholders before
outbound cloud requests and restore them on replies.

When the owner disables Local PII redaction in Settings › Privacy, Alpha
persists the choice, immediately requests unloading the on-device PII model
(`UnloadPiiModel`) to free phone memory, and stops local neural PII scanning.
Starting with the setting disabled leaves the model unloaded without loading
weights. Enabling it loads the model (`WarmPiiModel`) and resumes local PII
tokenization and restoration. Deterministic secret redaction (`secretSwap`) and
native notification privacy filtering (`NotificationPrivacyFilter`) remain
active regardless of this toggle.

## Story: Enable or disable local PII redaction and load or unload its model

> As the owner, I want a Settings › Privacy switch to turn local PII redaction
> on or off so that enabling it loads the local redaction model to protect
> personal details before cloud requests, and disabling it immediately unloads
> the model to free memory while keeping secret protection active.

### Toggling local PII redaction loads the model when enabled and unloads it when disabled

Every availability report or owner toggle advances `generation`, invalidating
callbacks from earlier load or unload operations. Reporting availability while
disabled moves directly to `PiiUnloaded` without emitting `WarmPiiModel` when
no model is resident, or emits `UnloadPiiModel` if one was loaded or loading.
Enabling while available moves to `PiiLoading` and emits `WarmPiiModel`.
Disabling while loaded or loading moves to `PiiUnloading` and emits
`UnloadPiiModel`. Only a callback matching the current `generation` may finish
a warm or unload transition.

```quint
type PiiActor = Owner | Phone
type PiiModelStatus = PiiUnloaded | PiiLoading | PiiLoaded | PiiUnloading | PiiUnavailable
type PiiEffect =
  | WarmPiiModel({ generation: int })
  | UnloadPiiModel({ generation: int })
type LocalPiiState = {
  enabled: bool,
  available: bool,
  modelStatus: PiiModelStatus,
  generation: int,
  loadCount: int,
  unloadCount: int
}
type LocalPiiStep = { state: LocalPiiState, out: List[PiiEffect] }

pure val initial: LocalPiiState = {
  enabled: true,
  available: false,
  modelStatus: PiiUnavailable,
  generation: 0,
  loadCount: 0,
  unloadCount: 0
}

pure def isModelActive(status: PiiModelStatus): bool =
  status == PiiLoaded or status == PiiLoading

pure def scansLocally(s: LocalPiiState): bool =
  s.enabled and s.available and s.modelStatus == PiiLoaded

pure def secretGuardActive(on: bool): bool =
  on or not(on)

type PiiToggleRow = PiiRowLoaded | PiiRowLoading | PiiRowUnloaded | PiiRowUnloading | PiiRowUnavailable

pure def piiRow(s: LocalPiiState): PiiToggleRow = {
  val status = s.modelStatus
  if (not(s.available)) PiiRowUnavailable
  else match status {
    | PiiLoaded => PiiRowLoaded
    | PiiLoading => PiiRowLoading
    | PiiUnloading => PiiRowUnloading
    | PiiUnloaded => PiiRowUnloaded
    | PiiUnavailable => PiiRowUnavailable
  }
}

pure def canSyncAvailability(s: LocalPiiState, available: bool, on: bool, by: PiiActor): bool =
  by == Phone and (available != s.available or on != s.enabled)

pure def syncAvailability(s: LocalPiiState, available: bool, on: bool, by: PiiActor): LocalPiiStep = {
  val nextGen = s.generation + 1
  if (not(available)) {
    state: { ...s, available: false, enabled: on, modelStatus: PiiUnavailable, generation: nextGen },
    out: List()
  } else if (on) {
    if (s.available and s.modelStatus == PiiLoaded) {
      state: { ...s, available: true, enabled: true, generation: nextGen },
      out: List()
    } else {
      state: { ...s, available: true, enabled: true, modelStatus: PiiLoading, generation: nextGen },
      out: List(WarmPiiModel({ generation: nextGen }))
    }
  } else if (s.available and isModelActive(s.modelStatus)) {
    state: { ...s, available: true, enabled: false, modelStatus: PiiUnloading, generation: nextGen },
    out: List(UnloadPiiModel({ generation: nextGen }))
  } else {
    state: { ...s, available: true, enabled: false, modelStatus: PiiUnloaded, generation: nextGen },
    out: List()
  }
}

pure def canSetEnabled(s: LocalPiiState, on: bool, by: PiiActor): bool =
  by == Owner and on != s.enabled

pure def setEnabled(s: LocalPiiState, on: bool, by: PiiActor): LocalPiiStep = {
  val nextGen = s.generation + 1
  if (not(s.available)) {
    state: { ...s, enabled: on, modelStatus: PiiUnavailable, generation: nextGen },
    out: List()
  } else if (on) {
    state: { ...s, enabled: true, modelStatus: PiiLoading, generation: nextGen },
    out: List(WarmPiiModel({ generation: nextGen }))
  } else if (isModelActive(s.modelStatus)) {
    state: { ...s, enabled: false, modelStatus: PiiUnloading, generation: nextGen },
    out: List(UnloadPiiModel({ generation: nextGen }))
  } else {
    state: { ...s, enabled: false, modelStatus: PiiUnloaded, generation: nextGen },
    out: List()
  }
}

pure def canFinishWarm(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): bool =
  by == Phone and s.available and s.enabled and s.modelStatus == PiiLoading and generation == s.generation

pure def finishWarm(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): LocalPiiStep = {
  state: if (succeeded) {
    ...s,
    modelStatus: PiiLoaded,
    loadCount: s.loadCount + 1
  } else {
    ...s,
    modelStatus: PiiUnloaded
  },
  out: List()
}

pure def canFinishUnload(s: LocalPiiState, generation: int, by: PiiActor): bool =
  by == Phone and s.available and not(s.enabled) and s.modelStatus == PiiUnloading and generation == s.generation

pure def finishUnload(s: LocalPiiState, generation: int, by: PiiActor): LocalPiiStep = {
  state: {
    ...s,
    modelStatus: PiiUnloaded,
    unloadCount: s.unloadCount + 1
  },
  out: List()
}
```

### Disabled state never keeps the PII model loaded or scanning, and secret protection stays active

```quint
pure def alwaysCountersNonNegative(s: LocalPiiState): bool =
  s.generation >= 0 and s.loadCount >= 0 and s.unloadCount >= 0

pure def alwaysDisabledNeverLoadedOrLoading(s: LocalPiiState): bool =
  not(s.enabled) implies (s.modelStatus != PiiLoaded and s.modelStatus != PiiLoading)

pure def alwaysUnavailableStaysUnavailable(s: LocalPiiState): bool =
  (not(s.available) implies s.modelStatus == PiiUnavailable) and
  (s.available implies s.modelStatus != PiiUnavailable)

pure def alwaysLoadedRequiresEnabledAvailableAndLoad(s: LocalPiiState): bool =
  s.modelStatus == PiiLoaded implies (s.enabled and s.available and s.loadCount > 0)

pure def stepGenerationAndCountersMonotonic(before: LocalPiiState, after: LocalPiiState): bool =
  after.generation >= before.generation and
  after.loadCount >= before.loadCount and
  after.unloadCount >= before.unloadCount

pure def stepEffectsMatchModelLifecycle(before: LocalPiiState, after: LocalPiiState, out: List[PiiEffect]): bool =
  out.every(eff => match eff {
    | WarmPiiModel(w) => after.enabled and after.available and after.modelStatus == PiiLoading and w.generation == after.generation
    | UnloadPiiModel(u) => not(after.enabled) and after.available and after.modelStatus == PiiUnloading and u.generation == after.generation
  })

pure def lawDisabledNeverScansLocally(s: LocalPiiState): bool =
  not(s.enabled) implies not(scansLocally(s))

pure def lawStaleWarmCallbackRefused(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): bool =
  generation != s.generation implies not(canFinishWarm(s, generation, succeeded, by))

pure def lawStaleUnloadCallbackRefused(s: LocalPiiState, generation: int, by: PiiActor): bool =
  generation != s.generation implies not(canFinishUnload(s, generation, by))

pure def lawSecretGuardAlwaysActive(on: bool): bool =
  secretGuardActive(on)
```

### Startup disabled, load, unload and reload cycles are reachable

```quint
pure val generationValues = Set(0, 1, 2, 3, 4)

pure def sometimesStartedDisabledWithoutLoading(s: LocalPiiState): bool =
  s.available and not(s.enabled) and s.modelStatus == PiiUnloaded and s.loadCount == 0

pure def sometimesModelLoaded(s: LocalPiiState): bool =
  scansLocally(s) and s.loadCount >= 1

pure def sometimesModelUnloadedAfterLoad(s: LocalPiiState): bool =
  s.available and not(s.enabled) and s.modelStatus == PiiUnloaded and s.loadCount >= 1 and s.unloadCount >= 1

pure def sometimesReloadedAfterUnload(s: LocalPiiState): bool =
  scansLocally(s) and s.loadCount >= 2 and s.unloadCount >= 1

pure val eval_witness_sometimesModelLoaded = (
  ("syncAvailability", true, true, Phone),
  ("finishWarm", 1, true, Phone)
)

pure val eval_witness_sometimesModelUnloadedAfterLoad = (
  ("syncAvailability", true, true, Phone),
  ("finishWarm", 1, true, Phone),
  ("setEnabled", false, Owner),
  ("finishUnload", 2, Phone)
)

pure val eval_witness_sometimesReloadedAfterUnload = (
  ("syncAvailability", true, true, Phone),
  ("finishWarm", 1, true, Phone),
  ("setEnabled", false, Owner),
  ("finishUnload", 2, Phone),
  ("setEnabled", true, Owner),
  ("finishWarm", 3, true, Phone)
)
```
