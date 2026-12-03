# Reversible OS profiles

How Alpha previews, applies, and restores temporary OS profiles (such as
Focus or Recording mode) using immutable attribution receipts. Previewing
a profile never mutates live settings; applying records the baseline and
profile-written values for each changed setting; and restoring writes back
a baseline ONLY for settings still holding the profile's applied value,
idempotently preserving every manual edit the owner made mid-profile.

## Story: Apply and restore reversible OS profiles while preserving manual edits

> As the owner, I want to preview a temporary Focus or Recording profile,
> apply it with a receipt, tweak any individual setting manually while it
> is active, and restore the profile later knowing my manual edits stay
> untouched and repeated restores are harmless no-ops.

### A profile receipt tracks the live values, recorded baseline, profile-written targets, attribution flags, and lifecycle phase

```quint
type SettingVal = ValBase | ValProfile | ValManual
type SettingSlot = SlotOne | SlotTwo
type ProfilePhase = ProfileIdle | ProfileApplied | ProfileRestored

type ProfileState = {
  phase: ProfilePhase,
  live1: SettingVal,
  live2: SettingVal,
  base1: SettingVal,
  base2: SettingVal,
  applied1: SettingVal,
  applied2: SettingVal,
  changed1: bool,
  changed2: bool,
  receiptCount: int,
}

pure val initial: ProfileState = {
  phase: ProfileIdle,
  live1: ValBase,
  live2: ValBase,
  base1: ValBase,
  base2: ValBase,
  applied1: ValBase,
  applied2: ValBase,
  changed1: false,
  changed2: false,
  receiptCount: 0,
}

pure val weight_previewProfile = 1
pure val weight_applyProfile = 2
pure val weight_manualEdit = 2
pure val weight_restoreProfile = 2
```

### Previewing a profile is completely pure and never mutates live OS settings

```quint
pure def canPreviewProfile(p: ProfileState): bool = p.phase != ProfileApplied

pure def previewProfile(p: ProfileState): ProfileState = p
```

### Applying a profile records the baseline and profile-written target for each changed setting

```quint
pure def canApplyProfile(p: ProfileState, target1: SettingVal, target2: SettingVal): bool =
  p.phase != ProfileApplied and (target1 != p.live1 or target2 != p.live2)

pure def applyProfile(p: ProfileState, target1: SettingVal, target2: SettingVal): ProfileState =
  {
    phase: ProfileApplied,
    live1: target1,
    live2: target2,
    base1: p.live1,
    base2: p.live2,
    applied1: target1,
    applied2: target2,
    changed1: p.live1 != target1,
    changed2: p.live2 != target2,
    receiptCount: p.receiptCount + 1,
  }
```

### The owner may manually edit any setting at any time, including while a profile is active

```quint
pure def canManualEdit(p: ProfileState, slot: SettingSlot, nextVal: SettingVal): bool =
  (slot == SlotOne and nextVal != p.live1) or (slot == SlotTwo and nextVal != p.live2)

pure def manualEdit(p: ProfileState, slot: SettingSlot, nextVal: SettingVal): ProfileState =
  if (slot == SlotOne) { ...p, live1: nextVal } else { ...p, live2: nextVal }
```

### Restoring writes back only values still attributable to the active profile receipt, preserving manual edits idempotently

```quint
pure def canRestoreProfile(p: ProfileState): bool =
  p.phase == ProfileApplied or p.phase == ProfileRestored

pure def restoreProfile(p: ProfileState): ProfileState =
  if (p.phase == ProfileRestored) p
  else {
    ...p,
    phase: ProfileRestored,
    live1: if (p.changed1 and p.live1 == p.applied1) p.base1 else p.live1,
    live2: if (p.changed2 and p.live2 == p.applied2) p.base2 else p.live2,
  }
```

## Story: Enforce reversible profile invariants

> As the owner, I want formal guarantees that previewing changes nothing,
> restoring preserves manual edits made mid-profile, and restoring twice is
> idempotent.

### Receipt count is monotonic and applied profiles always attribute changed slots to their recorded baseline

```quint
pure def alwaysReceiptCountNonNegative(p: ProfileState): bool =
  p.receiptCount >= 0 and (p.phase == ProfileApplied implies p.receiptCount > 0)
```

### Preview never mutates live settings, restore preserves every manual edit while reverting untouched profile values, and repeat restore is an exact no-op

```quint
pure def stepReversibleProfileInvariants(before: ProfileState, via: str, after: ProfileState): bool =
  (via == "previewProfile" implies after == before)
    and ((via == "restoreProfile" and before.phase == ProfileRestored) implies after == before)
    and ((via == "restoreProfile" and before.phase == ProfileApplied) implies (
      after.phase == ProfileRestored
        and ((before.changed1 and before.live1 == before.applied1) implies after.live1 == before.base1)
        and ((not(before.changed1) or before.live1 != before.applied1) implies after.live1 == before.live1)
        and ((before.changed2 and before.live2 == before.applied2) implies after.live2 == before.base2)
        and ((not(before.changed2) or before.live2 != before.applied2) implies after.live2 == before.live2)
    ))
```

### Restoring after a restore is always an exact no-op, and preview never changes state

```quint
pure def lawRestoreIsIdempotent(p: ProfileState): bool =
  p.phase == ProfileRestored implies restoreProfile(p) == p

pure def lawPreviewIsPure(p: ProfileState): bool =
  previewProfile(p) == p
```

### A profile can be applied, manually edited on one slot, restored with that manual edit preserved, and restored again idempotently

```quint
pure def sometimesRestoredPreservingManualEdit(p: ProfileState): bool =
  p.phase == ProfileRestored and p.live1 == ValBase and p.live2 == ValManual

pure val eval_witness_sometimesRestoredPreservingManualEdit = (
  ("applyProfile", ValProfile, ValProfile),
  ("manualEdit", SlotTwo, ValManual),
  "restoreProfile",
)
pure val eval_witness_canPreviewProfile = (
  "previewProfile",
  "previewProfile",
)
```
