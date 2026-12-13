# Local PII redaction

Alpha can run lightweight on-device PII detection (`nym-pii-multilingual-small`,
with optional `bert-tiny-pii-router`, backed by `libelizainference.so`) inside
the resident agent to replace personal details with stable placeholders before
outbound cloud requests and restore them on replies.

When the owner disables Local PII redaction in Settings › Privacy, Alpha
persists the choice, immediately requests unloading the on-device PII model
(`UnloadPiiModel`) to free phone memory, and stops local neural PII scanning.
A disabled start requests no weights. Enabling requests a model load
(`WarmPiiModel`). If the weights are missing or the detector fails its
local check, Settings leaves protection unconfirmed. Only a working
detector can resume neural scanning. A disabled result confirms scanning
has stopped. It does not measure memory reclaimed by the operating system.
Deterministic secret redaction (`secretSwap`) and
native notification privacy filtering (`NotificationPrivacyFilter`) remain
active regardless of this toggle.

## Story: Enable or disable local PII redaction and load or unload its model

> As the owner, I want a Settings › Privacy switch to turn local PII redaction
> on or off so that enabling it loads the local redaction model to protect
> personal details before cloud requests, and disabling it immediately unloads
> the model to free memory while keeping secret protection active.

### Toggling local PII redaction loads the model when enabled and unloads it when disabled

An accepted change advances the generation. While the agent is offline,
the switch records the owner's preference. When the agent reconnects, it
receives that choice even if the owner turned protection off while it was
away. A disabled startup requests confirmation without warming the model.

Settings waits for a known sign-in before reading or changing the preference.
While the account is being checked or changed, the switch is locked.
Only a confirmed sign-out allows the device's pending choice to be applied.

Settings reads the resident's choice on start and on a change of account
or resident. An unsent or unconfirmed choice for that owner takes
precedence, including one made while the read is under way. A new choice
replaces the earlier one. Only confirmation for the same owner, sign-in,
resident and generation clears that owner's pending choice.

In the separate Android Settings app, only the unlocked foreground owner
can save a change while the resident is stopped. Until the phone can
verify that owner, Settings offers a status check. If the owner has no
recorded choice, Settings offers both actions without claiming either
one is active. An offline change remains pending across restart. A change
of runner keeps the same owner's selection. Choosing off takes precedence
over any earlier saved request to load the model.

When the selected model is available but has not loaded, opening Privacy
requests a load once for that resident session. Returning to the page
only checks status. Retry checks the latest choice before trying again.
A changed account, a new session or a newer choice invalidates an old reply.

Settings shows protection as ready only after the current agent confirms
the detector works. It reports an unload only after the same agent confirms
that the detector is disabled. A failed request leaves the choice intact
and shows that the change is unconfirmed. An answer from an earlier
generation cannot change this result. The agent protects secrets independently
of the detector, as specified in the agent's cloud privacy rule.

```quint
type PiiActor = Owner | Phone
type PiiModelStatus = PiiUnloaded | PiiLoading | PiiLoaded | PiiUnloading | PiiUnavailable | PiiUnconfirmed
type PiiEffect =
  | KeepPiiChoice({ generation: int, on: bool })
  | WarmPiiModel({ generation: int, chosen: bool })
  | UnloadPiiModel({ generation: int, chosen: bool })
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

pure def scansLocally(s: LocalPiiState): bool =
  s.enabled and s.available and s.modelStatus == PiiLoaded

type PiiToggleRow = PiiRowLoaded | PiiRowLoading | PiiRowUnloaded | PiiRowUnloading | PiiRowUnavailable | PiiRowUnconfirmed

pure def piiRow(s: LocalPiiState): PiiToggleRow = {
  val status = s.modelStatus
  if (not(s.available)) PiiRowUnavailable
  else match status {
    | PiiLoaded => PiiRowLoaded
    | PiiLoading => PiiRowLoading
    | PiiUnloading => PiiRowUnloading
    | PiiUnloaded => PiiRowUnloaded
    | PiiUnavailable => PiiRowUnavailable
    | PiiUnconfirmed => PiiRowUnconfirmed
  }
}

pure def canSyncAvailability(s: LocalPiiState, available: bool, on: bool, by: PiiActor): bool =
  by == Phone and (available != s.available or on != s.enabled)

pure def applyPiiChoice(s: LocalPiiState, available: bool, on: bool, chosen: bool): LocalPiiStep = {
  val nextGen = s.generation + 1
  if (not(available)) {
    state: { ...s, available: false, enabled: on, modelStatus: PiiUnavailable, generation: nextGen },
    out: if (chosen) List(KeepPiiChoice({ generation: nextGen, on: on })) else List()
  } else if (on) {
    state: { ...s, available: true, enabled: true, modelStatus: PiiLoading, generation: nextGen },
    out: List(WarmPiiModel({ generation: nextGen, chosen: chosen }))
  } else {
    state: { ...s, available: true, enabled: false, modelStatus: PiiUnloading, generation: nextGen },
    out: List(UnloadPiiModel({ generation: nextGen, chosen: chosen }))
  }
}

pure def syncAvailability(s: LocalPiiState, available: bool, on: bool, by: PiiActor): LocalPiiStep =
  applyPiiChoice(s, available, on, false)

pure def canSetEnabled(s: LocalPiiState, on: bool, by: PiiActor): bool =
  by == Owner and on != s.enabled

pure def setEnabled(s: LocalPiiState, on: bool, by: PiiActor): LocalPiiStep =
  applyPiiChoice(s, s.available, on, true)

pure def canFinishWarm(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): bool =
  by == Phone and s.available and s.enabled and s.modelStatus == PiiLoading and generation == s.generation

pure def finishWarm(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): LocalPiiStep = {
  state: if (succeeded) {
    ...s,
    modelStatus: PiiLoaded,
    loadCount: s.loadCount + 1
  } else {
    ...s,
    modelStatus: PiiUnconfirmed
  },
  out: List()
}

pure def canFinishUnload(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): bool =
  by == Phone and s.available and not(s.enabled) and s.modelStatus == PiiUnloading and generation == s.generation

pure def finishUnload(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): LocalPiiStep = {
  state: if (succeeded) {
    ...s,
    modelStatus: PiiUnloaded,
    unloadCount: s.unloadCount + 1
  } else {
    ...s,
    modelStatus: PiiUnconfirmed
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
    | KeepPiiChoice(k) => not(after.available) and k.on == after.enabled and k.generation == after.generation
    | WarmPiiModel(w) => after.enabled and after.available and after.modelStatus == PiiLoading and w.generation == after.generation
    | UnloadPiiModel(u) => not(after.enabled) and after.available and after.modelStatus == PiiUnloading and u.generation == after.generation
  })

pure def lawDisabledNeverScansLocally(s: LocalPiiState): bool =
  not(s.enabled) implies not(scansLocally(s))

pure def lawStaleWarmCallbackRefused(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): bool =
  generation != s.generation implies not(canFinishWarm(s, generation, succeeded, by))

pure def lawStaleUnloadCallbackRefused(s: LocalPiiState, generation: int, succeeded: bool, by: PiiActor): bool =
  generation != s.generation implies not(canFinishUnload(s, generation, succeeded, by))

pure def alwaysUnloadedRequiresConfirmation(s: LocalPiiState): bool =
  s.modelStatus == PiiUnloaded implies (not(s.enabled) and s.available and s.unloadCount > 0)

pure def lawDisabledReconnectDoesNotWarm(s: LocalPiiState): bool =
  syncAvailability(s, true, false, Phone).out == List(UnloadPiiModel({ generation: s.generation + 1, chosen: false }))

pure def lawAnOfflineChoiceIsKept(s: LocalPiiState, on: bool): bool =
  not(s.available) and canSetEnabled(s, on, Owner) implies
    setEnabled(s, on, Owner).out == List(KeepPiiChoice({ generation: s.generation + 1, on: on }))

pure def lawFailedUnloadCannotConfirmRelease(s: LocalPiiState): bool =
  finishUnload(s, s.generation, false, Phone).state.modelStatus == PiiUnconfirmed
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

pure val eval_witness_sometimesStartedDisabledWithoutLoading = (
  ("setEnabled", false, Owner),
  ("syncAvailability", true, false, Phone),
  ("finishUnload", 2, true, Phone)
)

pure val eval_witness_sometimesModelLoaded = (
  ("syncAvailability", true, true, Phone),
  ("finishWarm", 1, true, Phone)
)

pure val eval_witness_sometimesModelUnloadedAfterLoad = (
  ("syncAvailability", true, true, Phone),
  ("finishWarm", 1, true, Phone),
  ("setEnabled", false, Owner),
  ("finishUnload", 2, true, Phone)
)

pure val eval_witness_sometimesReloadedAfterUnload = (
  ("syncAvailability", true, true, Phone),
  ("finishWarm", 1, true, Phone),
  ("setEnabled", false, Owner),
  ("finishUnload", 2, true, Phone),
  ("setEnabled", true, Owner),
  ("finishWarm", 3, true, Phone)
)
```
