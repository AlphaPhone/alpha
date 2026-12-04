# Image

How Alpha reaches a phone inside its own image: the launcher staged into an
AOSP product, the Cuttlefish x86_64 phone for validation or the Pixel 10a
(stallion) for the hardware; what the image grants the launcher; the image
carried to a Pixel by cable, with a way back; and the licences of what
ships. Every image gives the launcher, at first boot, every permission, role
and access it uses, each one the owner can still revoke, so that a fresh
phone asks for nothing; the owner decided this on 2026-12-03. How a release
is built, signed and published, and the OS image's own update channel, are
[Release](../../release/); this area is what Alpha's
`pnpm aosp` (`apps/app/scripts/aosp.ts`) checks on top of eliza's image
tools (eliza's `spec/os/image/` and `spec/os/update/`), with Alpha's product
files in `apps/app/aosp/`. A staged product, a signed release and the record
of either are staging evidence: an image boot, an applied update and the
owner's acceptance are each shown by their own step, never by these.

- [Licences](./licences.md): what Alpha ships, the licence of each part, and what a licence flags

## Story: Stage Alpha into an image

> As Alpha's release owner, I want to stage the launcher into a Cuttlefish
> or Pixel 10a product, as a development build of my own or as a production
> build of a reviewed release, so that nothing half-reviewed reaches a
> production image.

### A stage puts the launcher into the Cuttlefish phone or the Pixel 10a, as a development or a production build, with the listener and source patches it names

A listener image is one that activates the Sense listener: a stage given
the listener's qualification record, or a production stage given the
listener. The branding packet is the source and asset packet of Alpha's
system screens. A stage names its source patches from the chip, ops,
generic assist, protected power, Soong memory and Sense policy patches. The
Pixel build and signing guests use the same reviewed platform patches.

```quint
type Target = Cuttlefish | Pixel10a
type Mode = Development | Production
type Patch = Chip | Ops | Assist | ProtectedPower | SoongMemory | SensePolicy
type Stage = { target: Target, mode: Mode, descriptorReviewed: bool, productComplete: bool, listener: bool, qualified: bool, speechPinned: bool, patches: List[Patch], branding: bool }
type StageProblem = NoReviewedDescriptor | ProductIncomplete | ListenerImageOffThePixel
  | ListenerImageIncomplete | SensePolicyWithoutAListenerImage | PowerAndAssistTogether | BrandingOutsideAPixelProduction

pure def listenerImage(s: Stage): bool = s.qualified or (s.mode == Production and s.listener)
pure def problemIf(found: bool, problem: StageProblem): Set[StageProblem] = if (found) Set(problem) else Set()

pure val developmentStage: Stage = { target: Cuttlefish, mode: Development, descriptorReviewed: false, productComplete: false, listener: false, qualified: false, speechPinned: false, patches: List(), branding: false }
pure val listenerStage: Stage = { target: Pixel10a, mode: Production, descriptorReviewed: true, productComplete: true, listener: true, qualified: true, speechPinned: true,
  patches: List(Chip, Ops, ProtectedPower, SensePolicy), branding: false }
pure val sValues = Set(developmentStage, { ...developmentStage, target: Pixel10a },
  { ...developmentStage, mode: Production }, { ...developmentStage, mode: Production, descriptorReviewed: true, productComplete: true },
  listenerStage, { ...listenerStage, mode: Development }, { ...listenerStage, target: Cuttlefish }, { ...listenerStage, patches: List(Chip, Ops, SensePolicy) },
  { ...listenerStage, patches: List(Chip, Ops, ProtectedPower, SensePolicy, Assist) },
  { ...listenerStage, speechPinned: false }, { ...developmentStage, patches: List(SensePolicy) }, { ...listenerStage, qualified: false, branding: true },
  { ...developmentStage, branding: true }, { ...developmentStage, target: Pixel10a, patches: List(SoongMemory, Assist) })
```

### A production stage, and every listener image, needs a reviewed launcher descriptor and a product with no field unset

A development stage describes the launcher from the APK it is given.

```quint
pure def reviewedStage(s: Stage): bool = s.mode == Production or listenerImage(s)

pure def reviewProblems(s: Stage): Set[StageProblem] =
  problemIf(reviewedStage(s) and not(s.descriptorReviewed), NoReviewedDescriptor)
    .union(problemIf(reviewedStage(s) and not(s.productComplete), ProductIncomplete))
```

### A listener image is a Pixel 10a stage with the listener, its qualification record and the chip, ops, protected power and Sense policy patches

Alpha also requires the reviewed voice host and model digests. Eliza
verifies the listener APK's packaged speech bytes against those inputs
before qualifying the image. Android activates only the disabled plain
assist entry and the permission-protected Power child it admitted.

```quint
pure val listenerPatches: List[Patch] = List(Chip, Ops, ProtectedPower, SensePolicy)
pure def carriesListenerPatches(s: Stage): bool = listenerPatches.every(p => s.patches.includes(p))

pure def listenerProblems(s: Stage): Set[StageProblem] =
  problemIf(listenerImage(s) and s.target != Pixel10a, ListenerImageOffThePixel)
    .union(problemIf(listenerImage(s) and not(s.listener and s.qualified and s.speechPinned and carriesListenerPatches(s)), ListenerImageIncomplete))
```

### The Sense policy patch belongs only to a listener image, and the protected power and generic assist patches never come together

Both power patches change the same SystemUI source.

```quint
pure def patchProblems(s: Stage): Set[StageProblem] =
  problemIf(s.patches.includes(SensePolicy) and not(listenerImage(s)), SensePolicyWithoutAListenerImage)
    .union(problemIf(s.patches.includes(ProtectedPower) and s.patches.includes(Assist), PowerAndAssistTogether))
```

### The branding packet is staged only into a production Pixel 10a

```quint
pure def brandingProblems(s: Stage): Set[StageProblem] = problemIf(s.branding and not(s.mode == Production and s.target == Pixel10a), BrandingOutsideAPixelProduction)
```

### A stage is admitted only when no rule above refuses it, and a refusal names every problem

The stage is refused before any APK, descriptor or source is read.

```quint
pure def stageProblems(s: Stage): Set[StageProblem] =
  reviewProblems(s).union(listenerProblems(s)).union(patchProblems(s)).union(brandingProblems(s))

pure def stageAdmitted(s: Stage): bool = stageProblems(s).size() == 0

pure def lawAnAdmittedProductionStageWasReviewed(s: Stage): bool =
  (stageAdmitted(s) and s.mode == Production) implies (s.descriptorReviewed and s.productComplete)

pure def lawAnAdmittedListenerImageIsAQualifiedPixel(s: Stage): bool =
  (stageAdmitted(s) and listenerImage(s)) implies (s.target == Pixel10a and s.qualified and s.speechPinned and carriesListenerPatches(s))
```

## Story: Keep the phone and messages on Alpha's phone

> As the owner, I want my Alpha phone, a development one I built myself
> too, to start with Alpha as its phone and messages app, and to keep Alpha
> able to take my calls and texts across an image update, without an update
> taking back a choice I made.

### Every image gives the launcher Home, the assistant, dialer, SMS, Autofill, notification and Do Not Disturb access, and the power-save exemption

Every stage of either target writes them, a development stage too, so the
owner's own build starts as the image they will ship. Home is a
preferred-activity entry; the assistant, dialer, SMS and Autofill are
Android's own defaults, the assistant held through Alpha's voice
interaction service; notification and Do Not Disturb access are Android's
defaults for them; and the power-save exemption, which also exempts the
launcher's exact alarms, is a sysconfig entry. The role overrides enable
Alpha's call and message handlers at package scan, so Android still finds
Alpha eligible for the dialer and SMS roles after an image update, and the
image feature tells Alpha it runs on its own image. Android gives a role
default only to a role that no app holds, so a freshly flashed phone starts
with Alpha in every one, and an update never moves a role from the app the
owner gave it to. Holding the assistant role also lets the launcher draw
over other apps. The accessibility service has no image default: Alpha
switches it on itself once, at its first boot as a system app, and never
again after the owner turns it off.

```quint
type Access = HomeRole | AssistantRole | DialerRole | SmsRole | AutofillService | NotificationAccess | DoNotDisturbAccess | PowerSaveExemption | ImageFeature

pure val launcherAccess: List[Access] = List(HomeRole, AssistantRole, DialerRole, SmsRole, AutofillService, NotificationAccess, DoNotDisturbAccess, PowerSaveExemption, ImageFeature)
```

## Story: Let a handed-over phone update its launcher on its own

> As the owner of a phone handed to me, I want Alpha to install its own
> updates without first asking me to allow unknown apps, Settings to show
> my phone's IMEI and SIM serial, and Alpha's accessibility service on from
> the start, and no other privileged power for the launcher.

### On an image the launcher holds exactly three privileged permissions: its phone's own identifiers, the install of its own updates and the secure settings it switches on for itself

Android grants a privileged permission only to a system app the image
allow-lists, and grants it to an update only when the image's own launcher
holds it; so the image decides, not an update. The launcher is always a
privileged app on the product partition. With the secure settings Alpha
switches on its own accessibility service once.

```quint
pure val alphaPrivileged: List[str] = List("android.permission.READ_PRIVILEGED_PHONE_STATE", "android.permission.INSTALL_SELF_UPDATES", "android.permission.WRITE_SECURE_SETTINGS")

pure def privilegedAdmitted(named: List[str]): bool = named == alphaPrivileged

pure val namedValues = Set(List(), alphaPrivileged, List("android.permission.READ_PRIVILEGED_PHONE_STATE", "android.permission.INSTALL_SELF_UPDATES"),
  List("android.permission.INSTALL_SELF_UPDATES", "android.permission.READ_PRIVILEGED_PHONE_STATE", "android.permission.WRITE_SECURE_SETTINGS"), alphaPrivileged.concat(List("android.permission.INSTALL_PACKAGES")))

pure def lawNoOtherPrivilegeIsAdmitted(named: List[str]): bool =
  privilegedAdmitted(named) implies (named.length() > 0 and named.every(p => alphaPrivileged.includes(p)))
```

## Story: Start a fresh phone with nothing to allow

> As the owner, I want Alpha on a freshly flashed phone of our own image to
> already hold every permission and access it uses, so that its first start
> asks me for nothing, while I can still take any of them back in Android's
> Settings.

### The launcher holds at first boot every runtime permission it asks for, each revocable

A fresh phone whose launcher is the system shows no Android permission
dialog: the walkthrough's accesses, Contacts and phone state, messages,
calls and call history are granted before the owner first unlocks it, and
the owner can still revoke each in Android's Settings. Android applies a
first-boot grant only to a permission the image's own launcher asks for,
so the list is exactly what the launcher asks for, and eliza's stager takes
at most 32, each named once.

```quint
pure val firstBootGrants: List[str] = List(
  "android.permission.POST_NOTIFICATIONS", "android.permission.RECORD_AUDIO", "android.permission.CAMERA",
  "android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION",
  "android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR",
  "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
  "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS",
  "android.permission.READ_PHONE_STATE", "android.permission.READ_PHONE_NUMBERS",
  "android.permission.READ_SMS", "android.permission.SEND_SMS", "android.permission.RECEIVE_SMS", "android.permission.RECEIVE_MMS", "android.permission.RECEIVE_WAP_PUSH",
  "android.permission.CALL_PHONE", "android.permission.READ_CALL_LOG")

pure def grantsAdmitted(named: List[str]): bool = named == firstBootGrants

pure def lawTheFirstBootGrantsFitAndroidsLimit(named: List[str]): bool =
  grantsAdmitted(named) implies named.length() <= 32
```

### Every access the startup walkthrough offers is one the image grants

Each is a first-boot grant, but all-files access, which Android grants a
preinstalled app that asks for it. Location and notifications are switched
on by Android's own defaults. A walkthrough step added without a grant
fails this rule.

```quint
import steps as Steps from "../startup/steps"

type Mechanism = FirstBootGrant({ permission: str }) | PreinstalledGrant({ permission: str }) | NoMechanism

pure val allFilesAccess = "android.permission.MANAGE_EXTERNAL_STORAGE"

pure def walkthroughMechanism(key: Steps::Key): Mechanism =
  if (key == Steps::Notifications) FirstBootGrant({ permission: "android.permission.POST_NOTIFICATIONS" })
  else if (key == Steps::Microphone) FirstBootGrant({ permission: "android.permission.RECORD_AUDIO" })
  else if (key == Steps::Camera) FirstBootGrant({ permission: "android.permission.CAMERA" })
  else if (key == Steps::Location) FirstBootGrant({ permission: "android.permission.ACCESS_FINE_LOCATION" })
  else if (key == Steps::Calendar) FirstBootGrant({ permission: "android.permission.READ_CALENDAR" })
  else if (key == Steps::Photos) FirstBootGrant({ permission: "android.permission.READ_MEDIA_IMAGES" })
  else if (key == Steps::Files) PreinstalledGrant({ permission: allFilesAccess })
  else NoMechanism

pure def granted(m: Mechanism): bool = match m {
  | FirstBootGrant(g) => firstBootGrants.includes(g.permission)
  | PreinstalledGrant(p) => p.permission == allFilesAccess
  | NoMechanism => false
}

pure def lawEveryWalkthroughAccessIsGranted(key: Steps::Key): bool = Steps::everyKey.contains(key) implies granted(walkthroughMechanism(key))
```

### Both staging commands stage the same launcher policy, and refuse a launcher that is not a product priv-app or misses a grant

`pnpm aosp stage` and `pnpm aosp suite stage` write the launcher and its
policy through the same steps, and check the result against the launcher
APK: each permission it asks for is classed by the protection Android's own
manifest gives it, in the source the image is built from. Android grants a
normal permission at install. A privileged one must be one of Alpha's three,
and the dangerous ones exactly the first-boot grants. One that Android
gates behind an app-op must have the way the image allows it: the
preinstalled grant for all-files access, the assistant role for drawing
over other apps, Android's own default for full-screen intents and special
foreground services, or the owner's own choice. The policy itself must hold
every access above. A refusal names every problem.

```quint
type Protection = NormalPermission | DangerousPermission | PrivilegedPermission | AppOpPermission | OtherPermission
type Requested = { name: str, protection: Protection }
type AppOpWay = ByPreinstall | ByAssistantRole | ByDefault | OwnersChoice | NoWay
type StagedLauncher = { productPrivApp: bool, allowList: List[str], grants: List[str], access: List[Access], requested: List[Requested] }
type LauncherProblem = NotAProductPrivApp | AllowListNotAlphas | PrivilegeUnlisted | DangerousNotGranted | GrantNotRequested | AppOpWithoutAWay | AccessMissing

pure def appOpWay(permission: str): AppOpWay =
  if (permission == allFilesAccess) ByPreinstall
  else if (permission == "android.permission.SYSTEM_ALERT_WINDOW") ByAssistantRole
  else if (permission == "android.permission.USE_FULL_SCREEN_INTENT" or permission == "android.permission.FOREGROUND_SERVICE_SPECIAL_USE") ByDefault
  else if (permission == "android.permission.REQUEST_INSTALL_PACKAGES") OwnersChoice
  else NoWay

pure def requestedOf(l: StagedLauncher, protection: Protection): List[str] = l.requested.select(r => r.protection == protection).listMap(r => r.name)

pure def launcherProblemIf(found: bool, problem: LauncherProblem): List[LauncherProblem] = if (found) List(problem) else List()

pure def launcherProblems(l: StagedLauncher): List[LauncherProblem] =
  launcherProblemIf(not(l.productPrivApp), NotAProductPrivApp)
    .concat(launcherProblemIf(not(privilegedAdmitted(l.allowList)), AllowListNotAlphas))
    .concat(launcherProblemIf(requestedOf(l, PrivilegedPermission).some(p => not(l.allowList.includes(p))), PrivilegeUnlisted))
    .concat(launcherProblemIf(not(grantsAdmitted(l.grants)) or requestedOf(l, DangerousPermission).some(p => not(l.grants.includes(p))), DangerousNotGranted))
    .concat(launcherProblemIf(l.grants.some(p => not(requestedOf(l, DangerousPermission).includes(p))), GrantNotRequested))
    .concat(launcherProblemIf(requestedOf(l, AppOpPermission).some(p => appOpWay(p) == NoWay), AppOpWithoutAWay))
    .concat(launcherProblemIf(launcherAccess.some(a => not(l.access.includes(a))), AccessMissing))

pure def launcherAdmitted(l: StagedLauncher): bool = launcherProblems(l).length() == 0

pure val heldLauncher: StagedLauncher = { productPrivApp: true, allowList: alphaPrivileged, grants: firstBootGrants, access: launcherAccess,
  requested: firstBootGrants.listMap(p => { name: p, protection: DangerousPermission }).concat(alphaPrivileged.listMap(p => { name: p, protection: PrivilegedPermission }))
    .concat(List({ name: allFilesAccess, protection: AppOpPermission }, { name: "android.permission.INTERNET", protection: NormalPermission })) }

pure val lValues = Set(heldLauncher, { ...heldLauncher, productPrivApp: false }, { ...heldLauncher, allowList: List() },
  { ...heldLauncher, requested: heldLauncher.requested.append({ name: "android.permission.SCHEDULE_EXACT_ALARM", protection: PrivilegedPermission }) },
  { ...heldLauncher, requested: heldLauncher.requested.append({ name: "android.permission.BODY_SENSORS", protection: DangerousPermission }) },
  { ...heldLauncher, requested: heldLauncher.requested.append({ name: "android.permission.PACKAGE_USAGE_STATS", protection: AppOpPermission }) },
  { ...heldLauncher, requested: heldLauncher.requested.select(r => r.name != "android.permission.CALL_PHONE") },
  { ...heldLauncher, access: launcherAccess.select(a => a != NotificationAccess) })

pure def lawAnAdmittedLauncherHoldsEverythingItAsksFor(l: StagedLauncher): bool =
  launcherAdmitted(l) implies (l.productPrivApp and l.allowList == alphaPrivileged and l.grants == firstBootGrants and launcherAccess.every(a => l.access.includes(a))
    and l.requested.every(r => (r.protection == PrivilegedPermission implies l.allowList.includes(r.name))
      and (r.protection == DangerousPermission implies l.grants.includes(r.name))
      and (r.protection == AppOpPermission implies appOpWay(r.name) != NoWay)))
```

### The owner keeps two choices: installing other apps, and Sense listening while the screen is off

Alpha installs its own updates without asking, so the permission to install
other apps is asked for only when the owner installs one; whether Sense
keeps listening is the owner's choice in Alpha, never the image's.

```quint
pure val ownersChoices: List[str] = List("android.permission.REQUEST_INSTALL_PACKAGES")

pure val permissionValues = Set("android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.CAMERA", "android.permission.SYSTEM_ALERT_WINDOW")

pure def lawTheOwnersChoicesAreNeverGranted(permission: str): bool =
  ownersChoices.includes(permission) implies (not(firstBootGrants.includes(permission)) and appOpWay(permission) == OwnersChoice)
```

## Story: Update an Alpha Pixel by cable, and get back

> As Alpha's release owner, I want to put a signed Alpha release on a Pixel
> by cable from Alpha's one channel and fall back to the installed build, or
> to Google's stock image, when the update fails, so that no phone is left
> without a working system.

### Alpha has one update channel, stable, for alpha_stallion_phone on stallion, and refuses downgrades

`apps/app/aosp/pixel10a-ota-channel.json` is that channel, the file form of
the profile [OS](../../release/os.md) pins; eliza's operator checks every
candidate and fallback against it.

```quint
import os as Os from "../../release/os"

type Channel = { name: str, product: str, device: str, downgradeAllowed: bool }

pure val alphaChannel: Channel = { name: "stable", product: Os::pinned.product, device: Os::pinned.device, downgradeAllowed: Os::pinned.downgrade }

pure def channelIsAlphas(c: Channel): bool = c == alphaChannel

pure val cValues = Set(alphaChannel, { ...alphaChannel, downgradeAllowed: true }, { ...alphaChannel, product: "alpha_cf_x86_64_phone" })

pure def lawAlphasChannelNeverDowngrades(c: Channel): bool = channelIsAlphas(c) implies not(c.downgradeAllowed)
```

### A launcher replaced by cable on a pilot phone passes only as Pilot says: the run recorded, and the agent back

The launcher itself is replaced by cable on a pilot phone as
[Pilot](../../release/pilot.md) sets out; `pnpm release pilot` reports the
run as passed only then.

```quint
import pilot as P from "../../release/pilot"

pure def pilotPassed(p: P::Pilot): bool = P::runPassed(p)
```

### Each operator command reads Alpha's channel and the stallion stock source lock where it reads one and the operator named none

Checking, applying, archiving the stock image and retaining a known-good
release read the channel; archiving and verifying the stock image read the
stock source lock. Status and fallback read only the device's journal.

```quint
type OtaCommand = Check | Apply | Status | Fallback | StockArchive | VerifyStock | RetainKnownGood

pure def readsChannel(command: OtaCommand): bool = command == Check or command == Apply or command == StockArchive or command == RetainKnownGood
pure def readsSourceLock(command: OtaCommand): bool = command == StockArchive or command == VerifyStock

pure def lawAFallbackReadsOnlyTheJournal(command: OtaCommand): bool =
  (command == Status or command == Fallback) implies not(readsChannel(command) or readsSourceLock(command))
```

## Story: Sign Alpha's releases with one key

> As Alpha's release owner, I want every Alpha APK and image signed by the
> one key I enrolled, with no rotation, so that a phone takes an update only
> from Alpha and a key never silently changes.

### Alpha signs with one release key and never rotates it: a signer record that still carries a rotation is refused

This is the signer record's side of [Release](../../release/)'s one signer
and no rotation. Phones of Alpha's version 49, signed by the old key, are
wiped rather than updated in place, so nothing reads a rotation lineage any
more; a record that names one is refused rather than ignored.

```quint
import release as Rel from "../../release"

type SignerRecord = { rotation: bool }

pure def signerRecordAdmitted(r: SignerRecord): bool = Rel::oneKey(1, r.rotation)

pure val rValues = Set({ rotation: true }, { rotation: false })

pure def lawARotationIsNeverSigned(r: SignerRecord): bool = r.rotation implies not(signerRecordAdmitted(r))
```
