# Image

How Alpha reaches a phone inside its own image: the launcher staged into an
AOSP product, the Cuttlefish x86_64 phone for validation or the Pixel 10a
(stallion) for the hardware; what the image grants the launcher; the image
carried to a Pixel by cable, with a way back; and the licences of what
ships. On first boot the image assigns the system defaults to the apps that
provide each feature. The launcher image puts those features in Alpha.
The native suite assigns them across Launcher3, Core and the individual apps.
A fresh native installation shows Alpha's Calendar, Camera, Clock, Contacts,
Files, Messages, Phone, Photos and Browser. The image excludes their stock
counterparts, QuickSearchBox and the WebView browser shell. The WebView
engine and Android's document picker remain available without a second
Files icon. The assistant and Ask Alpha sheet open through Android and
Alpha actions, with neither a launcher icon nor a first-boot shortcut.
The owner chose these first-boot defaults on 2026-12-03. The owner can take back each runtime permission, role and
access in Android's Settings, but not the three privileged permissions or
the power-save exemption, which only another image changes. How a release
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

### The native Pixel build keeps each admitted app intact through signing

For a split Pixel image the release compares Headless Core and every
required app with the checksums from the separately verified suite.
Each app must appear once, at the expected path in its assigned partition,
with the same bytes in the unsigned and signed target files. The signing
job checks the build against the original suite before starting. Publication
checks that both jobs agree on the staged manifest and the admitted checksum
list. A missing, relocated, repeated or changed app stops the release.

Before replacing the launcher for a release, staging checks the package
identity and resolved version code of Core and every native app against
the admitted suite. A defaulted version still has a resolved code. A
separately requested code must agree with it. Missing or inconsistent
release metadata leaves the original launcher in place.

```quint
pure def suiteMemberIntact(copies: int, correctPath: bool, matchesUnsigned: bool, matchesSigned: bool): bool =
  copies == 1 and correctPath and matchesUnsigned and matchesSigned
pure def lawSuiteNeedsBothArchives(copies: int, correctPath: bool, matchesUnsigned: bool, matchesSigned: bool): bool =
  (copies != 1 or not(correctPath) or not(matchesUnsigned) or not(matchesSigned)) implies
    not(suiteMemberIntact(copies, correctPath, matchesUnsigned, matchesSigned))
```

## Story: Keep the phone and messages on Alpha's phone

> As the owner, I want my Alpha phone, a development one I built myself
> too, to start with Alpha as its phone and messages app, and to keep Alpha
> able to take my calls and texts across an image update, without an update
> taking back a choice I made.

### The image assigns Home and communication roles to the installed handlers and gives Core its service defaults

Every stage of either target writes them, a development stage too, so the
owner's own build starts as the image they will ship. Home is a
preferred-activity entry, which Android's Home role does not read: the role
falls to the launcher as the Home rule below says. The assistant, dialer,
SMS and Autofill are
Android's own defaults, the assistant held through Alpha's voice
interaction service; notification and Do Not Disturb access are Android's
defaults for them; and the power-save exemption, which also exempts the
launcher's exact alarms, is a sysconfig entry. That entry puts Alpha on
Android's system allow-list, which Settings shows as not changeable, as it
already shows the battery use of the default dialer and SMS app, so the
exemption lasts until another image. The role overrides enable
Alpha's call and message handlers at package scan, so Android still finds
Alpha eligible for the dialer and SMS roles after an image update, and the
image feature tells Alpha it runs on its own image. Android gives a role
default only to a role that no app holds, so a freshly flashed phone starts
with Alpha in every one, and an update never moves a role from the app the
owner gave it to. Holding the assistant role also lets the launcher draw
over other apps. The accessibility service has no image default: Alpha
switches it on itself once, during the phone's first boot, and never on a
later boot, so neither cleared storage nor an image update turns it back on
after the owner turned it off. The one image whose Alpha Core is not its
Home app is the suite image below. Launcher3 holds Home, and the native
suite also delegates calls and texts to their own installed handlers.

```quint
type Access = HomeHeld | AssistantHeld | DialerHeld | SmsHeld | AutofillHeld | ListenerAccessHeld | DndAccessHeld | PowerSaveHeld | ImageFeatureHeld

pure val launcherAccess: List[Access] = List(HomeHeld, AssistantHeld, DialerHeld, SmsHeld, AutofillHeld, ListenerAccessHeld, DndAccessHeld, PowerSaveHeld, ImageFeatureHeld)
```

### Headless Core requires Launcher3 and delegates dialer and SMS to Phone and Messages on the native suite

`pnpm aosp suite stage --with-launcher3` may stage an Alpha Core with no
MAIN/HOME/DEFAULT activity. Launcher3 then holds Home, and the core keeps
the assistant, dialer, SMS, Autofill, notification and Do Not Disturb
access, the power-save exemption and the image feature, written and checked
as for any launcher, and the suite manifest leaves Home out of the core's
default roles. When the native UI suite is staged alongside a headless core,
`AlphaNextRolesOverlay` names Alpha's native Phone (`ai.alphacompute.native.phone`)
and Messages (`ai.alphacompute.native.messages`) apps as Android's default
dialer and SMS apps instead of the headless core, the core keeps its legacy
telephony components disabled, and the core holds the assistant, Autofill,
notification and Do Not Disturb access, the power-save exemption and the image
feature. The native Browser and Notes apps hold their respective roles.
Staging rejects a headless core without `--with-launcher3` so every image
has a Home app.

```quint
type CoreShape = HomeCore | HeadlessCore

pure def coreAccess(core: CoreShape, nativeSuite: bool): List[Access] =
  if (core == HeadlessCore and nativeSuite)
    launcherAccess.select(a => a != HomeHeld and a != DialerHeld and a != SmsHeld)
  else if (core == HeadlessCore)
    launcherAccess.select(a => a != HomeHeld)
  else
    launcherAccess

pure def coreAdmitted(core: CoreShape, withLauncher3: bool): bool = core == HomeCore or withLauncher3

pure def lawAnAdmittedImageHasAHomeApp(core: CoreShape, withLauncher3: bool, nativeSuite: bool): bool =
  coreAdmitted(core, withLauncher3) implies (coreAccess(core, nativeSuite).includes(HomeHeld) or withLauncher3)

pure def lawAHeadlessCoreKeepsEveryAccessButHome(access: Access): bool =
  coreAccess(HeadlessCore, false).includes(access) iff (launcherAccess.includes(access) and access != HomeHeld)

pure def lawANativeSuiteHeadlessCoreHandsDialerAndSmsToNativeApps(access: Access): bool =
  coreAccess(HeadlessCore, true).includes(access)
    iff (launcherAccess.includes(access) and access != HomeHeld and access != DialerHeld and access != SmsHeld)
```

### A fresh native installation sets up the keyboard and protects private notifications

Pixel 10a images use Alpha's compact dark LatinIME. Suite staging for this
target leaves HeliBoard out of the defaults and refuses an explicit request
to include it. On a Cuttlefish image with HeliBoard, Android can choose it
before setup only for the primary user with both the selected keyboard and
enabled list empty. The service must be the enabled, non-auxiliary system
keyboard from the pinned HeliBoard package. Android retains its normal
fallback when that service is unavailable. LatinIME remains installed.
An update, a second user or a keyboard switch must preserve existing choices.

Fresh installations default to gesture navigation. The native Cuttlefish
first-boot check requires Android to report gesture navigation for the
active user. An unreadable mode or button navigation fails that check.

On a fresh secure lock screen the phone can show that a notification arrived
while keeping its private text hidden. Android listener approval alone gives
no consent to collect or summarize content. The boot check reads the actual
roles, enabled services and defaults on the device without changing them.
A staged package or an inactive overlay cannot establish that a setting took effect.

```quint
pure def useInitialKeyboard(primary: bool, fresh: bool, selected: bool, hasEnabledIme: bool, trusted: bool): bool =
  primary and fresh and not(selected) and not(hasEnabledIme) and trusted

pure def lawPreserveKeyboardChoices(primary: bool, fresh: bool, selected: bool, hasEnabledIme: bool, trusted: bool): bool =
  (selected or hasEnabledIme or not(primary) or not(fresh) or not(trusted)) implies
    not(useInitialKeyboard(primary, fresh, selected, hasEnabledIme, trusted))

pure def lawChooseTheAvailableInitialKeyboard(trusted: bool): bool =
  useInitialKeyboard(true, true, false, false, trusted) iff trusted
```

### Once setup is done, a built image's Home falls to its Home app alone: Alpha's core, or Launcher3 beside a headless core

Android queries the installed apps, including those inside APEX modules, for
enabled activities and aliases that match
MAIN, HOME and DEFAULT without data. Each component is one result, even when
two filters on that component match. The package that handles the Settings
intent is excluded. The highest-priority component must be unique and
exported. Two distinct components at that priority leave Home undecided,
even when they belong to the same app.

On a fresh image the unique Home must be Provision's DefaultActivity, which
also handles setup. When that component disables itself, the unique Home must
be Alpha, or Launcher3 if the core is headless. A setup category on another
component does not remove it. The check refuses a product whose relevant
manifest settings or filter priorities it cannot resolve. The Pixel patch
lowers Quickstep to -1. It remains available as an owner's choice.

```quint
type HomeOwner = ProvisionHome | CoreHome | StockLauncher3 | OtherHome
type HomeCandidate = { owner: HomeOwner, priority: int, exported: bool }

pure def homeFallsTo(candidates: List[HomeCandidate], owner: HomeOwner): bool =
  candidates.some(c => c.owner == owner and c.exported
    and candidates.select(d => d.priority >= c.priority).length() == 1)

pure def homeAfterSetup(candidates: List[HomeCandidate]): List[HomeCandidate] =
  candidates.select(c => c.owner != ProvisionHome)

pure def expectedHome(core: CoreShape): HomeOwner = if (core == HeadlessCore) StockLauncher3 else CoreHome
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
switches on its own accessibility service once, during the phone's first
boot. The owner cannot revoke a privileged permission; only another image
changes them.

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
> asks me for nothing, while I can still take back in Android's Settings
> each one a person can.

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
preinstalled app that asks for it. The phone's own location setting and
notifications are on by Android's defaults; the image grants Alpha's
permission to use each. A walkthrough step added without a grant fails this
rule.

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
policy through the same steps, and check the result with eliza's launcher
check (eliza's `spec/os/image/provisioning.md`, "Story: Check that my
launcher holds everything it asks for"). It classes each permission the
launcher asks for by the protection Android's own manifest gives it, in the
source the image is built from, and holds it only when it is a privileged
product app with a way to hold each one and every access it is told to
require. Alpha requires every access above and names installing other apps
the owner's choice. Beyond that check the allow-list is exactly Alpha's
three privileged permissions and the grants exactly the first-boot grants.
A refusal names every problem.

```quint
type StagedLauncher = { held: bool, allowList: List[str], grants: List[str] }
type LauncherProblem = HoldingRefused | AllowListNotAlphas | GrantsNotAlphas

pure def launcherProblemIf(found: bool, problem: LauncherProblem): List[LauncherProblem] = if (found) List(problem) else List()

pure def launcherProblems(l: StagedLauncher): List[LauncherProblem] =
  launcherProblemIf(not(l.held), HoldingRefused)
    .concat(launcherProblemIf(not(privilegedAdmitted(l.allowList)), AllowListNotAlphas))
    .concat(launcherProblemIf(not(grantsAdmitted(l.grants)), GrantsNotAlphas))

pure val heldLauncher: StagedLauncher = { held: true, allowList: alphaPrivileged, grants: firstBootGrants }

pure val lValues = Set(heldLauncher, { ...heldLauncher, held: false }, { ...heldLauncher, allowList: List() },
  { ...heldLauncher, grants: firstBootGrants.select(p => p != "android.permission.CALL_PHONE") })

pure def lawAnAdmittedLauncherHoldsAlphasPolicy(l: StagedLauncher): bool =
  launcherProblems(l).length() == 0 implies (l.held and l.allowList == alphaPrivileged and l.grants == firstBootGrants)
```

### The owner keeps the choice of installing other apps

Alpha installs its own updates without asking, so the image never grants
the permission to install other apps; Android asks the owner for it only
when the owner installs one.

```quint
pure val ownersChoices: List[str] = List("android.permission.REQUEST_INSTALL_PACKAGES")

pure val permissionValues = Set("android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.CAMERA", "android.permission.SYSTEM_ALERT_WINDOW")

pure def lawTheOwnersChoicesAreNeverGranted(permission: str): bool =
  ownersChoices.includes(permission) implies not(firstBootGrants.includes(permission))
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

> As Alpha's release owner, I want the launcher on the download page and
> inside the Pixel image signed by the same enrolled application key, so the
> phone can update Alpha across releases without rotating that key.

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
