# Curated full-OS theme packs and navigation policy

How the owner switches between the six curated OKLCH full-OS theme packs
(`Ink Dark` [default], `Crisp Light`, `Tokyo Night`, `Gruvbox`, `Catppuccin`,
and `Everforest`) and toggles between stock Android Recents gesture navigation
and focused Home + Back navigation via Android `OverlayManager` RRO overlays.
Every switch runs one operation at a time and rolls back atomically on failure
so the active theme or navigation policy never ends up half-applied.

## Story: Switch curated full-OS theme packs and navigation mode atomically

> As the owner, I want one-tap switching across six curated full-OS theme packs
> and a clean toggle between stock Android Recents gestures and focused Home +
> Back navigation, keeping my previous active configuration intact if Android
> fails to apply an overlay.

### The state tracks the active and pending theme pack, navigation mode, OS overlay capability, and operation tickets

```quint
type Actor = Owner | Phone
type ThemePackId = InkDark | CrispLight | TokyoNight | Gruvbox | Catppuccin | Everforest
type NavMode = StockRecents | FocusedHomeBack
type ApplyStatus = Ready | Applying | ApplyFailed

type ThemeEffect =
  | ReadThemeStatus({ reqId: int })
  | ApplyThemePack({ reqId: int, pack: ThemePackId })
  | ApplyNavMode({ reqId: int, mode: NavMode })

type ThemeState = {
  activePack: ThemePackId,
  pendingPack: ThemePackId,
  applyingTheme: bool,
  themeStatus: ApplyStatus,
  activeNav: NavMode,
  pendingNav: NavMode,
  applyingNav: bool,
  navStatus: ApplyStatus,
  osOverlaysAvailable: bool,
  lastThemeTicket: int,
  lastNavTicket: int,
  lastStatusTicket: int,
}

type ThemeMoved = { state: ThemeState, out: List[ThemeEffect] }

pure val initial: ThemeState = {
  activePack: InkDark,
  pendingPack: InkDark,
  applyingTheme: false,
  themeStatus: Ready,
  activeNav: StockRecents,
  pendingNav: StockRecents,
  applyingNav: false,
  navStatus: Ready,
  osOverlaysAvailable: false,
  lastThemeTicket: 0,
  lastNavTicket: 0,
  lastStatusTicket: 0,
}

pure val reqIdValues = Set(0, 1, 2)
pure val packValues = Set(InkDark, CrispLight, TokyoNight, Gruvbox, Catppuccin, Everforest)
pure val modeValues = Set(StockRecents, FocusedHomeBack)
pure val weight_requestStatus = 10
pure val weight_reportStatus = 20
pure val weight_chooseTheme = 25
pure val weight_themeApplied = 25
pure val weight_chooseNavMode = 20
pure val weight_navModeApplied = 20
```

### Reading device theme status loads the persisted pack, navigation mode, and whether full-OS RRO overlays are available

```quint
pure def canRequestStatus(s: ThemeState, by: Actor): bool =
  (by == Owner or by == Phone) and not(s.applyingTheme) and not(s.applyingNav)

pure def requestStatus(s: ThemeState, by: Actor): ThemeMoved =
  val nextTicket = s.lastStatusTicket + 1
  {
    state: { ...s, lastStatusTicket: nextTicket },
    out: List(ReadThemeStatus({ reqId: nextTicket })),
  }

pure def canReportStatus(
  s: ThemeState,
  reqId: int,
  pack: ThemePackId,
  mode: NavMode,
  osOverlays: bool,
  by: Actor,
): bool =
  by == Phone and reqId == s.lastStatusTicket and not(s.applyingTheme) and not(s.applyingNav)

pure def reportStatus(
  s: ThemeState,
  reqId: int,
  pack: ThemePackId,
  mode: NavMode,
  osOverlays: bool,
  by: Actor,
): ThemeMoved =
  {
    state: {
      ...s,
      activePack: pack,
      pendingPack: pack,
      themeStatus: Ready,
      activeNav: mode,
      pendingNav: mode,
      navStatus: Ready,
      osOverlaysAvailable: osOverlays,
    },
    out: List(),
  }
```

### Choosing a different theme pack applies one switch at a time, and any failure rolls back to the active pack

```quint
pure def canChooseTheme(s: ThemeState, pack: ThemePackId, by: Actor): bool =
  by == Owner and not(s.applyingTheme) and pack != s.activePack

pure def chooseTheme(s: ThemeState, pack: ThemePackId, by: Actor): ThemeMoved =
  val nextTicket = s.lastThemeTicket + 1
  {
    state: {
      ...s,
      pendingPack: pack,
      applyingTheme: true,
      themeStatus: Applying,
      lastThemeTicket: nextTicket,
    },
    out: List(ApplyThemePack({ reqId: nextTicket, pack: pack })),
  }

pure def canThemeApplied(s: ThemeState, reqId: int, ok: bool, by: Actor): bool =
  by == Phone and s.applyingTheme and reqId == s.lastThemeTicket

pure def themeApplied(s: ThemeState, reqId: int, ok: bool, by: Actor): ThemeMoved =
  if (ok) {
    state: {
      ...s,
      activePack: s.pendingPack,
      applyingTheme: false,
      themeStatus: Ready,
    },
    out: List(),
  } else {
    state: {
      ...s,
      pendingPack: s.activePack,
      applyingTheme: false,
      themeStatus: ApplyFailed,
    },
    out: List(),
  }
```

### Toggling navigation policy between stock Android Recents and focused Home + Back runs one switch at a time and rolls back on failure

```quint
pure def canChooseNavMode(s: ThemeState, mode: NavMode, by: Actor): bool =
  by == Owner and not(s.applyingNav) and mode != s.activeNav

pure def chooseNavMode(s: ThemeState, mode: NavMode, by: Actor): ThemeMoved =
  val nextTicket = s.lastNavTicket + 1
  {
    state: {
      ...s,
      pendingNav: mode,
      applyingNav: true,
      navStatus: Applying,
      lastNavTicket: nextTicket,
    },
    out: List(ApplyNavMode({ reqId: nextTicket, mode: mode })),
  }

pure def canNavModeApplied(s: ThemeState, reqId: int, ok: bool, by: Actor): bool =
  by == Phone and s.applyingNav and reqId == s.lastNavTicket

pure def navModeApplied(s: ThemeState, reqId: int, ok: bool, by: Actor): ThemeMoved =
  if (ok) {
    state: {
      ...s,
      activeNav: s.pendingNav,
      applyingNav: false,
      navStatus: Ready,
    },
    out: List(),
  } else {
    state: {
      ...s,
      pendingNav: s.activeNav,
      applyingNav: false,
      navStatus: ApplyFailed,
    },
    out: List(),
  }
```

## Story: Enforce atomic rollback and single-flight theme and navigation switching

> As the owner, I want hard guarantees that failed overlay switches never alter
> the active theme or navigation policy and that no redundant or concurrent
> overlay mutations can overlap.

### Idle pending selections always match active selections, and applying flags match apply status

```quint
pure def alwaysConsistentSelections(s: ThemeState): bool =
  s.lastThemeTicket >= 0
    and s.lastNavTicket >= 0
    and s.lastStatusTicket >= 0
    and (s.applyingTheme iff s.themeStatus == Applying)
    and (s.applyingNav iff s.navStatus == Applying)
    and (not(s.applyingTheme) implies s.pendingPack == s.activePack)
    and (not(s.applyingNav) implies s.pendingNav == s.activeNav)
    and (s.applyingTheme implies s.pendingPack != s.activePack)
    and (s.applyingNav implies s.pendingNav != s.activeNav)
```

### Every failed theme or navigation switch preserves the prior active selection

```quint
pure def stepAtomicRollback(before: ThemeState, via: str, after: ThemeState, out: List[ThemeEffect]): bool =
  ((via == "themeApplied" and after.themeStatus == ApplyFailed) implies (
    after.activePack == before.activePack and after.pendingPack == before.activePack
  ))
    and ((via == "navModeApplied" and after.navStatus == ApplyFailed) implies (
      after.activeNav == before.activeNav and after.pendingNav == before.activeNav
    ))
    and out.every(e => match e {
      | ApplyThemePack(a) => via == "chooseTheme" and a.pack != before.activePack
      | ApplyNavMode(a) => via == "chooseNavMode" and a.mode != before.activeNav
      | ReadThemeStatus(_) => via == "requestStatus"
    })
```

### Selecting the already-active theme pack or navigation mode is refused as a no-op, and only the owner may switch

```quint
pure def lawNoRedundantOrUnauthorizedSwitch(s: ThemeState, pack: ThemePackId, mode: NavMode, by: Actor): bool =
  ((pack == s.activePack or by != Owner) implies not(canChooseTheme(s, pack, by)))
    and ((mode == s.activeNav or by != Owner) implies not(canChooseNavMode(s, mode, by)))
```

### Switching to Tokyo Night, Crisp Light, focused Home + Back, and atomic rollback on failure are all reachable

```quint
pure def sometimesTokyoNightActive(s: ThemeState): bool =
  s.activePack == TokyoNight and not(s.applyingTheme) and s.themeStatus == Ready

pure def sometimesCrispLightActive(s: ThemeState): bool =
  s.activePack == CrispLight and not(s.applyingTheme) and s.themeStatus == Ready

pure def sometimesFocusedHomeBackActive(s: ThemeState): bool =
  s.activeNav == FocusedHomeBack and not(s.applyingNav) and s.navStatus == Ready

pure def sometimesThemeRollback(s: ThemeState): bool =
  s.themeStatus == ApplyFailed and s.activePack == InkDark and not(s.applyingTheme)

pure def sometimesNavRollback(s: ThemeState): bool =
  s.navStatus == ApplyFailed and s.activeNav == StockRecents and not(s.applyingNav)

pure val eval_witness_sometimesTokyoNightActive = (
  ("chooseTheme", TokyoNight, Owner),
  ("themeApplied", 1, true, Phone),
)

pure val eval_witness_sometimesCrispLightActive = (
  ("chooseTheme", CrispLight, Owner),
  ("themeApplied", 1, true, Phone),
)

pure val eval_witness_sometimesFocusedHomeBackActive = (
  ("chooseNavMode", FocusedHomeBack, Owner),
  ("navModeApplied", 1, true, Phone),
)

pure val eval_witness_sometimesThemeRollback = (
  ("chooseTheme", Everforest, Owner),
  ("themeApplied", 1, false, Phone),
)

pure val eval_witness_sometimesNavRollback = (
  ("chooseNavMode", FocusedHomeBack, Owner),
  ("navModeApplied", 1, false, Phone),
)
```
