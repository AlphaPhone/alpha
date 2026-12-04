# Sandboxed Google Play

How the owner installs, audits, and removes Sandboxed Google Play under
GrapheneOS `GmsCompat` on Alpha OS without granting any privileged system
permission to Google packages. Installation fails closed unless `GmsCompat`
and `AlphaPlayInstaller` are present, the release manifest and official Google
signing certificate verify, every package installs strictly in
`GSF -> GMS -> Play Store` order into `/data/app`, and zero privileged Google
grants exist.

## Story: Install Sandboxed Google Play in strict verified order

> As the owner, I want one-tap Sandboxed Google Play installation that verifies
> official Google packages, installs GSF then GMS then Play Store as ordinary
> sandboxed user apps with zero privileged grants, and fails closed on any
> verification or isolation error.

### The state tracks the fail-closed install phase, GmsCompat readiness, per-package installation progress, and sandbox isolation

```quint
type Actor = Owner | Phone
type PlayPhase = Idle | Verifying | InstallingGsf | InstallingGms | InstallingStore | Installed | Failed
type PlayPackage = PkgGsf | PkgGms | PkgStore
type FailureCode =
  NoFailure
  | GmsCompatUnavailable
  | VerificationFailed
  | GsfInstallFailed
  | GmsInstallFailed
  | StoreInstallFailed
  | PrivilegedGrantDetected
  | UninstallFailed

type PlayEffect =
  | CheckSandboxStatus({ reqId: int })
  | VerifyPlayRelease({ reqId: int })
  | InstallPlayPackage({ reqId: int, pkg: PlayPackage })
  | UninstallPlaySuite({ reqId: int })

type PlayStoreState = {
  phase: PlayPhase,
  gmsCompatReady: bool,
  manifestVerified: bool,
  gsfInstalled: bool,
  gmsInstalled: bool,
  storeInstalled: bool,
  googlePrivAppGrants: int,
  sandboxedInDataApp: bool,
  removing: bool,
  failure: FailureCode,
  lastTicket: int,
}

type PlayMoved = { state: PlayStoreState, out: List[PlayEffect] }

pure val initial: PlayStoreState = {
  phase: Idle,
  gmsCompatReady: false,
  manifestVerified: false,
  gsfInstalled: false,
  gmsInstalled: false,
  storeInstalled: false,
  googlePrivAppGrants: 0,
  sandboxedInDataApp: true,
  removing: false,
  failure: NoFailure,
  lastTicket: 0,
}

pure def isMidInstall(p: PlayPhase): bool =
  p == Verifying or p == InstallingGsf or p == InstallingGms or p == InstallingStore

pure val reqIdValues = Set(0, 1, 2, 3)
pure val privGrantsValues = Set(0, 1)
pure val weight_requestRefresh = 10
pure val weight_reportStatus = 20
pure val weight_requestInstall = 20
pure val weight_verificationDone = 20
pure val weight_gsfDone = 20
pure val weight_gmsDone = 20
pure val weight_storeDone = 20
pure val weight_requestUninstall = 15
pure val weight_uninstallDone = 15
```

### Checking sandbox status reports whether GmsCompat is present and fails closed if any privileged Google grant or non-user partition is detected

```quint
pure def canRequestRefresh(s: PlayStoreState, by: Actor): bool =
  (by == Owner or by == Phone) and not(isMidInstall(s.phase)) and not(s.removing)

pure def requestRefresh(s: PlayStoreState, by: Actor): PlayMoved =
  val nextTicket = s.lastTicket + 1
  {
    state: { ...s, lastTicket: nextTicket },
    out: List(CheckSandboxStatus({ reqId: nextTicket })),
  }

pure def canReportStatus(
  s: PlayStoreState,
  reqId: int,
  gmsCompatReady: bool,
  gsf: bool,
  gms: bool,
  store: bool,
  privGrants: int,
  inDataApp: bool,
  by: Actor,
): bool =
  by == Phone
    and reqId == s.lastTicket
    and not(isMidInstall(s.phase))
    and not(s.removing)
    and privGrants >= 0
    and (gms implies gsf)
    and (store implies gms)

pure def reportStatus(
  s: PlayStoreState,
  reqId: int,
  gmsCompatReady: bool,
  gsf: bool,
  gms: bool,
  store: bool,
  privGrants: int,
  inDataApp: bool,
  by: Actor,
): PlayMoved =
  val anyGoogle = gsf or gms or store
  val sandboxBreach = privGrants > 0 or (anyGoogle and not(inDataApp))
  if (sandboxBreach) {
    state: {
      ...s,
      phase: Failed,
      gmsCompatReady: gmsCompatReady,
      manifestVerified: false,
      gsfInstalled: false,
      gmsInstalled: false,
      storeInstalled: false,
      googlePrivAppGrants: privGrants,
      sandboxedInDataApp: false,
      failure: PrivilegedGrantDetected,
    },
    out: List(),
  } else if (gmsCompatReady and gsf and gms and store) {
    state: {
      ...s,
      phase: Installed,
      gmsCompatReady: true,
      manifestVerified: true,
      gsfInstalled: true,
      gmsInstalled: true,
      storeInstalled: true,
      googlePrivAppGrants: 0,
      sandboxedInDataApp: true,
      failure: NoFailure,
    },
    out: List(),
  } else {
    state: {
      ...s,
      phase: Idle,
      gmsCompatReady: gmsCompatReady,
      manifestVerified: false,
      gsfInstalled: gsf,
      gmsInstalled: gms,
      storeInstalled: store,
      googlePrivAppGrants: 0,
      sandboxedInDataApp: true,
      failure: if (not(gmsCompatReady)) GmsCompatUnavailable else NoFailure,
    },
    out: List(),
  }
```

### Only the owner may trigger installation when GmsCompat is ready and zero privileged grants exist, starting with manifest and signature verification

```quint
pure def canRequestInstall(s: PlayStoreState, by: Actor): bool =
  by == Owner
    and (s.phase == Idle or s.phase == Failed)
    and not(s.removing)
    and s.gmsCompatReady
    and s.googlePrivAppGrants == 0
    and s.sandboxedInDataApp

pure def requestInstall(s: PlayStoreState, by: Actor): PlayMoved =
  val nextTicket = s.lastTicket + 1
  {
    state: {
      ...s,
      phase: Verifying,
      manifestVerified: false,
      gsfInstalled: false,
      gmsInstalled: false,
      storeInstalled: false,
      failure: NoFailure,
      lastTicket: nextTicket,
    },
    out: List(VerifyPlayRelease({ reqId: nextTicket })),
  }
```

### Passing cryptographic verification with zero privileged grants begins installing GSF first; any failure stops closed

```quint
pure def canVerificationDone(s: PlayStoreState, reqId: int, ok: bool, privGrants: int, by: Actor): bool =
  by == Phone and s.phase == Verifying and reqId == s.lastTicket and privGrants >= 0

pure def verificationDone(s: PlayStoreState, reqId: int, ok: bool, privGrants: int, by: Actor): PlayMoved =
  if (ok and privGrants == 0) {
    state: {
      ...s,
      phase: InstallingGsf,
      manifestVerified: true,
      googlePrivAppGrants: 0,
      failure: NoFailure,
    },
    out: List(InstallPlayPackage({ reqId: s.lastTicket, pkg: PkgGsf })),
  } else {
    state: {
      ...s,
      phase: Failed,
      manifestVerified: false,
      googlePrivAppGrants: privGrants,
      failure: if (privGrants > 0) PrivilegedGrantDetected else VerificationFailed,
    },
    out: List(),
  }
```

### GSF must complete inside the user app sandbox with zero privileged grants before GMS installation starts

```quint
pure def canGsfDone(s: PlayStoreState, reqId: int, ok: bool, inDataApp: bool, privGrants: int, by: Actor): bool =
  by == Phone and s.phase == InstallingGsf and reqId == s.lastTicket and privGrants >= 0

pure def gsfDone(s: PlayStoreState, reqId: int, ok: bool, inDataApp: bool, privGrants: int, by: Actor): PlayMoved =
  if (ok and inDataApp and privGrants == 0) {
    state: {
      ...s,
      phase: InstallingGms,
      gsfInstalled: true,
      failure: NoFailure,
    },
    out: List(InstallPlayPackage({ reqId: s.lastTicket, pkg: PkgGms })),
  } else {
    state: {
      ...s,
      phase: Failed,
      googlePrivAppGrants: privGrants,
      sandboxedInDataApp: inDataApp,
      failure: if (privGrants > 0 or not(inDataApp)) PrivilegedGrantDetected else GsfInstallFailed,
    },
    out: List(),
  }
```

### GMS must complete inside the user app sandbox with zero privileged grants before Play Store installation starts

```quint
pure def canGmsDone(s: PlayStoreState, reqId: int, ok: bool, inDataApp: bool, privGrants: int, by: Actor): bool =
  by == Phone and s.phase == InstallingGms and reqId == s.lastTicket and privGrants >= 0

pure def gmsDone(s: PlayStoreState, reqId: int, ok: bool, inDataApp: bool, privGrants: int, by: Actor): PlayMoved =
  if (ok and inDataApp and privGrants == 0) {
    state: {
      ...s,
      phase: InstallingStore,
      gmsInstalled: true,
      failure: NoFailure,
    },
    out: List(InstallPlayPackage({ reqId: s.lastTicket, pkg: PkgStore })),
  } else {
    state: {
      ...s,
      phase: Failed,
      googlePrivAppGrants: privGrants,
      sandboxedInDataApp: inDataApp,
      failure: if (privGrants > 0 or not(inDataApp)) PrivilegedGrantDetected else GmsInstallFailed,
    },
    out: List(),
  }
```

### Completing Play Store inside the user app sandbox with zero privileged grants marks Sandboxed Google Play installed

```quint
pure def canStoreDone(s: PlayStoreState, reqId: int, ok: bool, inDataApp: bool, privGrants: int, by: Actor): bool =
  by == Phone and s.phase == InstallingStore and reqId == s.lastTicket and privGrants >= 0

pure def storeDone(s: PlayStoreState, reqId: int, ok: bool, inDataApp: bool, privGrants: int, by: Actor): PlayMoved =
  if (ok and inDataApp and privGrants == 0) {
    state: {
      ...s,
      phase: Installed,
      storeInstalled: true,
      failure: NoFailure,
    },
    out: List(),
  } else {
    state: {
      ...s,
      phase: Failed,
      googlePrivAppGrants: privGrants,
      sandboxedInDataApp: inDataApp,
      failure: if (privGrants > 0 or not(inDataApp)) PrivilegedGrantDetected else StoreInstallFailed,
    },
    out: List(),
  }
```

### The owner can remove sandboxed Google Play packages and return to idle when no privileged grants exist

```quint
pure def canRequestUninstall(s: PlayStoreState, by: Actor): bool =
  by == Owner
    and not(s.removing)
    and s.googlePrivAppGrants == 0
    and (s.phase == Installed or (s.phase == Failed and (s.gsfInstalled or s.gmsInstalled or s.storeInstalled)))

pure def requestUninstall(s: PlayStoreState, by: Actor): PlayMoved =
  val nextTicket = s.lastTicket + 1
  {
    state: { ...s, removing: true, lastTicket: nextTicket },
    out: List(UninstallPlaySuite({ reqId: nextTicket })),
  }

pure def canUninstallDone(s: PlayStoreState, reqId: int, ok: bool, by: Actor): bool =
  by == Phone and s.removing and reqId == s.lastTicket

pure def uninstallDone(s: PlayStoreState, reqId: int, ok: bool, by: Actor): PlayMoved =
  if (ok) {
    state: {
      ...s,
      phase: Idle,
      removing: false,
      manifestVerified: false,
      gsfInstalled: false,
      gmsInstalled: false,
      storeInstalled: false,
      sandboxedInDataApp: true,
      failure: NoFailure,
    },
    out: List(),
  } else {
    state: {
      ...s,
      phase: Failed,
      removing: false,
      failure: UninstallFailed,
    },
    out: List(),
  }
```

## Story: Enforce zero privileged Google grants and strict dependency order

> As the owner, I want formal proof that Google packages are never installed
> out of GSF -> GMS -> Play Store order, never installed without verification,
> and never allowed when any privileged Google grant is present.

### Zero privileged Google grants and `/data/app` sandboxing always hold during installation and once installed

```quint
pure def alwaysZeroPrivGrantsWhenActive(s: PlayStoreState): bool =
  s.googlePrivAppGrants >= 0
    and s.lastTicket >= 0
    and (isMidInstall(s.phase) implies not(s.removing))
    and ((isMidInstall(s.phase) or s.phase == Installed) implies (
      s.googlePrivAppGrants == 0 and s.sandboxedInDataApp and s.gmsCompatReady
    ))
```

### Installed packages strictly preserve the GSF -> GMS -> Play Store dependency chain and match the active install phase

```quint
pure def alwaysStrictInstallOrder(s: PlayStoreState): bool =
  (s.gmsInstalled implies s.gsfInstalled)
    and (s.storeInstalled implies s.gmsInstalled)
    and (s.phase == Verifying implies (not(s.manifestVerified) and not(s.gsfInstalled) and not(s.gmsInstalled) and not(s.storeInstalled)))
    and (s.phase == InstallingGsf implies (s.manifestVerified and not(s.gsfInstalled) and not(s.gmsInstalled) and not(s.storeInstalled)))
    and (s.phase == InstallingGms implies (s.manifestVerified and s.gsfInstalled and not(s.gmsInstalled) and not(s.storeInstalled)))
    and (s.phase == InstallingStore implies (s.manifestVerified and s.gsfInstalled and s.gmsInstalled and not(s.storeInstalled)))
    and (s.phase == Installed implies (s.manifestVerified and s.gsfInstalled and s.gmsInstalled and s.storeInstalled))
```

### Every emitted package install effect obeys exact verified GSF -> GMS -> Play Store ordering with zero privileged grants

```quint
pure def stepExactInstallOrdering(
  before: PlayStoreState,
  via: str,
  after: PlayStoreState,
  out: List[PlayEffect],
): bool =
  out.every(e => match e {
    | InstallPlayPackage(p) =>
      after.googlePrivAppGrants == 0
        and after.sandboxedInDataApp
        and after.manifestVerified
        and (
          if (p.pkg == PkgGsf)
            via == "verificationDone" and before.phase == Verifying and after.phase == InstallingGsf and not(after.gsfInstalled)
          else if (p.pkg == PkgGms)
            via == "gsfDone" and before.phase == InstallingGsf and after.phase == InstallingGms and after.gsfInstalled and not(after.gmsInstalled)
          else
            via == "gmsDone" and before.phase == InstallingGms and after.phase == InstallingStore and after.gsfInstalled and after.gmsInstalled and not(after.storeInstalled)
        )
    | _ => true
  })
```

### Any privileged Google grant or missing GmsCompat always refuses starting installation

```quint
pure def lawPrivilegedGrantRefusesInstall(s: PlayStoreState, by: Actor): bool =
  (s.googlePrivAppGrants > 0 or not(s.sandboxedInDataApp) or not(s.gmsCompatReady))
    implies not(canRequestInstall(s, by))
```

### The full verified install flow, verification refusal, privileged-grant refusal, and clean uninstall are all reachable

```quint
pure def sometimesInstalled(s: PlayStoreState): bool =
  s.phase == Installed and s.gsfInstalled and s.gmsInstalled and s.storeInstalled and s.googlePrivAppGrants == 0

pure def sometimesFailedVerification(s: PlayStoreState): bool =
  s.phase == Failed and s.failure == VerificationFailed

pure def sometimesFailedPrivGrant(s: PlayStoreState): bool =
  s.phase == Failed and s.failure == PrivilegedGrantDetected

pure def sometimesUninstalled(s: PlayStoreState): bool =
  s.phase == Idle and s.gmsCompatReady and not(s.gsfInstalled) and s.lastTicket >= 2

pure val eval_witness_sometimesInstalled = (
  ("requestRefresh", Phone),
  ("reportStatus", 1, true, false, false, false, 0, true, Phone),
  ("requestInstall", Owner),
  ("verificationDone", 2, true, 0, Phone),
  ("gsfDone", 2, true, true, 0, Phone),
  ("gmsDone", 2, true, true, 0, Phone),
  ("storeDone", 2, true, true, 0, Phone),
)

pure val eval_witness_sometimesFailedVerification = (
  ("requestRefresh", Phone),
  ("reportStatus", 1, true, false, false, false, 0, true, Phone),
  ("requestInstall", Owner),
  ("verificationDone", 2, false, 0, Phone),
)

pure val eval_witness_sometimesFailedPrivGrant = (
  ("requestRefresh", Phone),
  ("reportStatus", 1, true, true, false, false, 1, true, Phone),
)

pure val eval_witness_sometimesUninstalled = (
  ("requestRefresh", Phone),
  ("reportStatus", 1, true, true, true, true, 0, true, Phone),
  ("requestUninstall", Owner),
  ("uninstallDone", 2, true, Phone),
)
```
