# OS

Every new Alpha operating system image ships with system updates enabled. Its
updater reads the approved HTTPS manifest for that image's channel and accepts
updates for its product, device and signing identity. The OS channel is separate
from the [launcher update channel](./index.md). The release owner qualifies the
channel on a spare before building a fleet image. Missing qualification stops
the build. Previously shipped images with a disabled updater are the starting
point for recovery drills and field migration.

## Story: Enrol the image's updater

> As the release owner, I want every new image to include an enabled updater
> for its qualified channel, so its owner can receive subsequent system updates.

### The channel is pinned to its manifest, hosts, product, device, OTA certificate and AVB key, with no key rotation, no data wipe and no downgrade

The production manifest is `alpha-os-update.json` under the release tagged `os-stable`
of Alpha's repository, AlphaPhone/alpha, where the launcher channel
also lives ([Release](./index.md)). A production-key factory image with its
updater enabled reads that address. Already-enrolled test-key pilots keep their
original channel and trust profile.

```quint
type Profile = {
  manifest: str, hosts: str, product: str, device: str, certificate: str, avb: str, rotate: bool, wipe: bool, downgrade: bool,
}
type Gate = SignedImage | ChannelGate | Trust | Selinux | Engine | PhysicalRecovery | CacheRetention | CandidateRecovery
type Drill = SignedUpdate | InterruptedUpdate | CompatibleRollback | StockRecovery
type Result = NotRun | Passed | DrillFailed
type Apply = Steady | Checked | Applying | Interrupted
type ImageRecord = { build: int, product: str, device: str, certificate: str, avb: str, wipe: bool }
type Drills = { signedUpdate: Result, interruptedUpdate: Result, compatibleRollback: Result, stockRecovery: Result }
type Ran = { signedRan: bool, interruptedRan: bool, rollbackRan: bool, stockRan: bool }
type Gates = {
  signedImage: bool, channel: bool, trust: bool, selinux: bool, engine: bool, recovery: bool,
  cacheRetention: bool, candidateRecovery: bool,
}
type OsPublishStage = OsIdle | OsUploaded | OsVerified | OsPublished | OsAbandoned
type OsChannel = {
  stage: OsPublishStage, candidateTimestamp: int, pointerTimestamp: int,
  verified: bool, pointerRead: bool, reused: bool,
}
type Os = {
  staged: bool, enabled: bool, gates: Gates,
  installed: int, target: ImageRecord, apply: Apply, resumed: bool, knownGood: int, applied: Set[int],
  seen: Ran, drills: Drills, channel: OsChannel,
}

pure val pinned: Profile = {
  manifest: "https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-update.json",
  hosts: "github.com release-assets.githubusercontent.com objects.githubusercontent.com",
  product: "alpha_stallion_phone", device: "stallion",
  certificate: "66046a0729fe8d14b9bb53051b2225b396f7bcb07b2a757eac6fc799b1aee11e",
  avb: "ef17e93cb331c37187cb15c666c09b3861d539f8b24662f4fa3fd7314d806daa",
  rotate: false, wipe: false, downgrade: false,
}
pure val noGates: Gates = {
  signedImage: false, channel: false, trust: false, selinux: false, engine: false, recovery: false,
  cacheRetention: false, candidateRecovery: false,
}
pure val stock: ImageRecord = { build: 0, product: "", device: "", certificate: "", avb: "", wipe: false }
pure val initialOsChannel: OsChannel = {
  stage: OsIdle, candidateTimestamp: 0, pointerTimestamp: 0, verified: false, pointerRead: false, reused: false,
}
pure val initial: Os = {
  staged: false, enabled: false, gates: noGates,
  installed: 0, target: stock, apply: Steady, resumed: false, knownGood: 0, applied: Set(),
  seen: { signedRan: false, interruptedRan: false, rollbackRan: false, stockRan: false },
  drills: { signedUpdate: NotRun, interruptedUpdate: NotRun, compatibleRollback: NotRun, stockRecovery: NotRun },
  channel: initialOsChannel,
}

pure def result(s: Os, drill: Drill): Result =
  if (drill == SignedUpdate) s.drills.signedUpdate
  else if (drill == InterruptedUpdate) s.drills.interruptedUpdate
  else if (drill == CompatibleRollback) s.drills.compatibleRollback
  else s.drills.stockRecovery

pure def ran(s: Os, drill: Drill): bool =
  if (drill == SignedUpdate) s.seen.signedRan
  else if (drill == InterruptedUpdate) s.seen.interruptedRan
  else if (drill == CompatibleRollback) s.seen.rollbackRan
  else s.seen.stockRan

pure def gatePassed(g: Gates, gate: Gate): bool =
  if (gate == SignedImage) g.signedImage else if (gate == ChannelGate) g.channel else if (gate == Trust) g.trust
  else if (gate == Selinux) g.selinux else if (gate == Engine) g.engine else if (gate == PhysicalRecovery) g.recovery
  else if (gate == CacheRetention) g.cacheRetention else g.candidateRecovery

pure def everyGate(g: Gates): bool =
  g.signedImage and g.channel and g.trust and g.selinux and g.engine and g.recovery and g.cacheRetention and g.candidateRecovery
```

### Enrolment is staged only with exactly the pinned profile, and staged disabled

```quint
pure def isPinned(p: Profile): bool =
  p.manifest == pinned.manifest and p.hosts == pinned.hosts and p.product == pinned.product and p.device == pinned.device
    and p.certificate == pinned.certificate and p.avb == pinned.avb and not(p.rotate) and not(p.wipe) and not(p.downgrade)

pure def canStage(s: Os, profile: Profile): bool = not(s.staged) and isPinned(profile)

pure def stage(s: Os, profile: Profile): Os = { ...s, staged: true, enabled: false }
```

### A gate passes once, and physical recovery only after all four drills passed

```quint
pure def allDrillsPassed(s: Os): bool =
  s.drills.signedUpdate == Passed and s.drills.interruptedUpdate == Passed
    and s.drills.compatibleRollback == Passed and s.drills.stockRecovery == Passed

pure def canPass(s: Os, gate: Gate): bool =
  s.staged and not(gatePassed(s.gates, gate)) and (gate == PhysicalRecovery implies allDrillsPassed(s))

pure def pass(s: Os, gate: Gate): Os =
  val g = s.gates
  {
    ...s,
    gates: if (gate == SignedImage) { ...g, signedImage: true } else if (gate == ChannelGate) { ...g, channel: true }
      else if (gate == Trust) { ...g, trust: true } else if (gate == Selinux) { ...g, selinux: true }
      else if (gate == Engine) { ...g, engine: true } else if (gate == PhysicalRecovery) { ...g, recovery: true }
      else if (gate == CacheRetention) { ...g, cacheRetention: true } else { ...g, candidateRecovery: true },
  }
```

### The updater is enabled only when every gate has passed

```quint
pure def canEnable(s: Os): bool = s.staged and not(s.enabled) and everyGate(s.gates)

pure def enable(s: Os): Os = { ...s, enabled: true }

pure def alwaysEnabledOnlyAfterEveryGate(s: Os): bool =
  s.enabled implies (s.staged and everyGate(s.gates))
```

### A production release enrols its updater only after a qualification that enabled it with every gate and drill passed, kept a known-good release of the pinned product and keys that wipes nothing, and applied a newer published release

The release owner's reviewed ledger is replayed from the start. Later
production releases carry the updater enrolled only when the replay ends
steady, with the updater on, every gate and all four drills passed, the
known-good release being the baseline the owner reviewed, and the published
update one that the qualification applied and that is newer than the
baseline.

```quint
pure def qualifiedForEnrollment(s: Os, baseline: ImageRecord, published: int): bool =
  s.enabled and everyGate(s.gates) and allDrillsPassed(s) and s.apply == Steady
    and s.knownGood > 0 and s.knownGood == baseline.build and baseline.product == pinned.product and baseline.device == pinned.device
    and baseline.certificate == pinned.certificate and baseline.avb == pinned.avb and not(baseline.wipe)
    and s.applied.contains(published) and published > baseline.build
```

### A private Pixel qualification image requires every disabled-device drill and an applied published release

The release owner's reviewed ledger for the designated spare is replayed
from the start. A private qualification image is built only when the replay
ends steady, with enrolment staged and the updater still off, all four drills
passed, the known-good release being the baseline the owner reviewed, of the
pinned product, device and keys and wiping nothing, and the published update
one that the spare applied at or after that baseline's build.

```quint
pure def qualifiedForPrivateQualification(s: Os, baseline: ImageRecord, published: int): bool =
  s.staged and not(s.enabled) and allDrillsPassed(s) and s.apply == Steady
    and baseline.build > 0 and s.knownGood == baseline.build
    and baseline.product == pinned.product and baseline.device == pinned.device
    and baseline.certificate == pinned.certificate and baseline.avb == pinned.avb and not(baseline.wipe)
    and published >= baseline.build and s.applied.contains(published)
```

### A private bridge qualifies only the retained v1508 to public v1532 installation

The owner may apply a separately signed, source-specific incremental package to
the designated spare to qualify this one historical pair. Its source is the
retained v1508 signed release. Its complete installed target must equal the
original public v1532 signed release. The public manifest and its publisher's
receipt still name the original full OTA. The installer journal records the
different incremental archive, the new slot and a preserving boot. Every
existing drill and gate continues to apply. Compatible rollback can restore the original
unconfirmed slot with data preserved. Once v1532 has booted and slot fallback is
unavailable, the owner may instead wipe the spare with the signed compatible
v1508 factory and verify that v1508 boots. An intentional factory wipe counts
only as known-good recovery. The historical installation still must preserve data.
Fleet enrolment using this
historical bridge additionally requires two independent preserving, successful
full updates: a cable sideload from a signed image with the corrected recovery,
and an unattended update from Android's scheduled system updater.

```quint
type RetainedBridge = {
  sourceRecord: str, targetRecord: str, publicFull: str, appliedArchive: str,
  protectedSigner: bool, partitionsVerified: bool, preservingInstall: bool,
  physicalDrills: bool, slotRollback: bool, wipedKnownGoodFactory: bool, correctedCableFull: bool, unattendedFull: bool
}

pure def qualifiesRetainedBridge(b: RetainedBridge, fleet: bool): bool =
  b.sourceRecord == "0194e29e493c6412122fc8354deeda27b4e424076065d725c36b51f8a8d335ec"
    and b.targetRecord == "dea12da8a177c8b1826f217ae1bf2b865fb3d9f2ae66ab4bdd90238ce430a813"
    and b.publicFull == "5dc1957565831ce6358bd0465d87bb9869ebf8fc063672d1e32351f0e7cd2bc2"
    and b.appliedArchive != "" and b.appliedArchive != b.publicFull
    and b.protectedSigner and b.partitionsVerified and b.preservingInstall and b.physicalDrills
    and b.slotRollback != b.wipedKnownGoodFactory
    and (not(fleet) or (b.correctedCableFull and b.unattendedFull))
```

### Physical recovery has passed only with all four drills passed

```quint
pure def alwaysRecoveryRestsOnTheDrills(s: Os): bool =
  s.gates.recovery implies allDrillsPassed(s)
```

### Enrolment can be staged and still disabled

```quint
pure def sometimesStagedDisabled(s: Os): bool = s.staged and not(s.enabled) and s.gates.trust
```

## Story: Update an image by hand

> As the release owner, I want to update a phone's image only to a newer,
> compatible release of the same product and keys, with a journal that lets
> me recover if it is interrupted.

### Two release records are compatible only from the installed build to a newer one of the pinned product, device and keys that wipes nothing

```quint
pure def compatible(s: Os, base: ImageRecord, goal: ImageRecord): bool =
  base.build == s.installed and goal.build > base.build and goal.product == pinned.product and goal.device == pinned.device
    and goal.certificate == pinned.certificate and goal.avb == pinned.avb and not(goal.wipe)

pure def canCheck(s: Os, base: ImageRecord, goal: ImageRecord): bool = s.apply == Steady and compatible(s, base, goal)

pure def check(s: Os, base: ImageRecord, goal: ImageRecord): Os = { ...s, apply: Checked, target: goal, resumed: false }
```

### A checked update is applied with a journal, can be interrupted, and resumes from the journal

```quint
pure def canStartApply(s: Os): bool = s.apply == Checked

pure def startApply(s: Os): Os = { ...s, apply: Applying }

pure def canInterrupt(s: Os): bool = s.apply == Applying

pure def interrupt(s: Os): Os = { ...s, apply: Interrupted }

pure def canResume(s: Os): bool = s.apply == Interrupted

pure def resume(s: Os): Os = { ...s, apply: Applying, resumed: true }
```

### A finished update installs its target; a signed update has then been run, and an interrupted one recovered

```quint
pure def canFinish(s: Os): bool = s.apply == Applying

pure def finish(s: Os): Os =
  {
    ...s, apply: Steady, installed: s.target.build, applied: s.applied.union(Set(s.target.build)),
    seen: { ...s.seen, signedRan: true, interruptedRan: s.seen.interruptedRan or s.resumed },
  }
```

### An update in progress always targets a newer compatible release with the pinned keys and no wipe

```quint
pure def alwaysNoDowngradeRotationOrWipe(s: Os): bool =
  s.apply != Steady implies
    (s.target.build > s.installed and s.target.product == pinned.product and s.target.device == pinned.device
      and s.target.certificate == pinned.certificate and s.target.avb == pinned.avb and not(s.target.wipe))
```

### A build is installed only by finishing an update or by falling back

```quint
pure def stepTheImageChangesOnlyByUpdateOrFallback(before: Os, via: str, after: Os): bool =
  after.installed != before.installed implies (via == "finish" or via == "fallback")
```

## Story: Recover an image

> As the release owner, I want a phone whose update went wrong brought back
> to the stock factory image or to the last release I kept as good.

### A release is kept as known-good only once it has been installed

```quint
pure def canRetainKnownGood(s: Os): bool = s.apply == Steady and s.installed != 0

pure def retainKnownGood(s: Os): Os = { ...s, knownGood: s.installed }

pure def alwaysKnownGoodWasInstalled(s: Os): bool = s.knownGood == 0 or s.applied.contains(s.knownGood)
```

### The phone runs the stock image or a release that was applied to it

Discovered by the proof: without it, a release that was never applied could
be kept as known-good.

```quint
pure def alwaysInstalledWasApplied(s: Os): bool = s.installed == 0 or s.applied.contains(s.installed)
```

### A phone falls back, when steady or interrupted, to the pinned stock factory image or to the known-good release

Only the stock factory image whose digest the channel pins is flashed; any
other archive is refused. Falling back from an interrupted update recovers
it.

```quint
pure val stockFactoryImage = "d1d2550268de9fd4bfdd4ff0910cc4471fec6ba361506278c25f34f312106675"

pure def canFallback(s: Os, toStock: bool, image: str): bool =
  (s.apply == Steady or s.apply == Interrupted)
    and (if (toStock) image == stockFactoryImage else s.knownGood != 0)

pure def fallback(s: Os, toStock: bool, image: str): Os =
  {
    ...s, apply: Steady, installed: if (toStock) 0 else s.knownGood,
    seen: {
      signedRan: s.seen.signedRan, stockRan: s.seen.stockRan or toStock, rollbackRan: s.seen.rollbackRan or not(toStock),
      interruptedRan: s.seen.interruptedRan or s.apply == Interrupted,
    },
  }
```

### A phone can fall back from an interrupted update

```quint
pure def sometimesCanFallBackFromInterruption(s: Os): bool =
  val recovered = fallback(s, true, stockFactoryImage)
  s.apply == Interrupted and canFallback(s, true, stockFactoryImage)
    and recovered.apply == Steady and recovered.installed == stock.build and recovered.seen.interruptedRan
```

## Story: Run the drills

> As the release owner, I want each recovery drill to say "not run" until I
> have actually run it on a phone.

### A drill's result is recorded by the release owner only once that drill has been run, and a failed drill takes back physical recovery and turns the updater off

```quint
pure def canRecordDrill(s: Os, drill: Drill): bool = ran(s, drill)

pure def recordDrill(s: Os, drill: Drill, passed: bool): Os =
  val r = if (passed) Passed else DrillFailed
  val d = s.drills
  {
    ...s,
    drills: if (drill == SignedUpdate) { ...d, signedUpdate: r } else if (drill == InterruptedUpdate) { ...d, interruptedUpdate: r }
      else if (drill == CompatibleRollback) { ...d, compatibleRollback: r } else { ...d, stockRecovery: r },
    gates: if (passed) s.gates else { ...s.gates, recovery: false },
    enabled: s.enabled and passed,
  }
```

### A drill that has not been run says "not run"

```quint
pure def alwaysNotRunUntilRun(s: Os): bool =
  (s.drills.signedUpdate != NotRun implies s.seen.signedRan)
    and (s.drills.interruptedUpdate != NotRun implies s.seen.interruptedRan)
    and (s.drills.compatibleRollback != NotRun implies s.seen.rollbackRan)
    and (s.drills.stockRecovery != NotRun implies s.seen.stockRan)
```

### Every drill can pass

```quint
pure def sometimesAllDrillsPassed(s: Os): bool = allDrillsPassed(s)
```

### The updater can be enabled

```quint
pure def sometimesEnabled(s: Os): bool = s.enabled
```

## Story: Sign a preserving OS update

> As the release owner, I want a pilot image update signed only from the
> exact build I reviewed, keeping every key and the phone's data, so that a
> phone that takes it keeps everything it had.

### A preserving update is signed only from a plan that names exactly one reviewed build, by a reviewed producer, with the pinned tools, for Alpha's product and device

The plan names the unsigned build's bytes, the commits that produced it, its
fingerprint and build time, the OTA tools' bytes, and the one private place
the signed update goes. Signing starts only from a plan whose text has the
digest the release owner reviewed, and only on the build and tools whose
bytes have the digests the plan names.

```quint
type OsPlan = { reviewed: int, producer: bool, tools: bool, product: bool, output: bool, inputs: bool }

pure def osPlanAdmitted(plan: OsPlan): bool =
  plan.reviewed == 1 and plan.producer and plan.tools and plan.product and plan.output and plan.inputs

pure def lawTwoReviewedBuildsAreNoBinding(plan: OsPlan): bool = plan.reviewed != 1 implies not(osPlanAdmitted(plan))
```

### The build keeps its own APK signers and verified-boot keys, replaces no data or trust-state partition, and brings no signing hook of its own

```quint
type OsBuild = { signersKept: bool, bootKeysKept: bool, abUpdate: bool, dataPartitions: bool, hooks: bool, identity: bool }

pure def osBuildAdmitted(unsigned: OsBuild): bool =
  unsigned.signersKept and unsigned.bootKeysKept and unsigned.abUpdate and not(unsigned.dataPartitions) and not(unsigned.hooks) and unsigned.identity

pure def lawABuildThatReplacesDataIsNeverSigned(unsigned: OsBuild): bool = unsigned.dataPartitions implies not(osBuildAdmitted(unsigned))
```

### Every new image has an enabled updater for its reviewed channel

The builder requires a reviewed channel before producing an Alpha OS image.
Signing checks the privileged updater APK in the target files. The compiled
enable flag, product, device, manifest URL, download hosts and trusted OTA
certificate must all match that channel. This applies to local builds, native
suite images, factory downloads, full updates and private qualification images.
A preserving update for a pilot uses the channel enrolled on those phones.

```quint
pure def osImageAdmitted(unsigned: OsBuild, updaterOnReviewedChannel: bool): bool =
  osBuildAdmitted(unsigned) and updaterOnReviewedChannel

pure def lawEveryNewImageHasAWorkingUpdateChannel(unsigned: OsBuild, updaterOnReviewedChannel: bool): bool =
  osImageAdmitted(unsigned, updaterOnReviewedChannel) implies updaterOnReviewedChannel
```

### The signed update is kept only when one certificate, the enrolled release key's, signs it whole, for the planned build and time, with no wipe and no downgrade

The release key is read only into memory that never reaches a disk, and is
proven to pair with the enrolled certificate before it signs. The signed
update is retained privately, never over an object already there; it is
not yet qualified for any phone.

```quint
type OsSigned = { enrolled: bool, oneSigner: bool, postBuild: bool, postTime: bool, wipes: bool, downgrades: bool }

pure def osSignedKept(signed: OsSigned): bool =
  signed.enrolled and signed.oneSigner and signed.postBuild and signed.postTime and not(signed.wipes) and not(signed.downgrades)

pure def lawAWipingUpdateIsNeverKept(signed: OsSigned): bool = signed.wipes implies not(osSignedKept(signed))
```

## Story: Publish a signed OS update

> As the release owner, I want every production-signed OS update published to
> the OS channel without waiting on me, and only after its immutable archive
> verifies anonymously for size, digest, enrolled release certificate, target
> identity and monotonic build time, so that phones on the channel never see a
> broken, wiping or downgrading manifest.

### Alpha keeps test-key pilots on os-pilot and publishes production releases on os-stable

`alpha-os-update.json` names an HTTPS archive on the pinned hosts reachable
within at most three redirects, matching the on-device updater's redirect cap,
and bounded to 12 GiB by the updater. GitHub accepts only whole OTA archives
smaller than 2 GiB. The protected publisher starts the production channel
after verifying the first release against the enrolled trust profile and
confirming absent public and private predecessors. An existing versioned
Pixel release or a production fingerprint on the old pilot channel requires
its signed history to be reconciled first. Each later release must pass the SDK's install checks against the exact preceding protected signed
record, including the security patch level and every rollback location.
An interrupted publisher finishes its reserved release and verifies the
whole OTA and the versioned downloads before another release advances.
A withdrawn or replaced public manifest with no matching pending publication
holds the channel for a release owner.

```quint
pure val osChannelRepository = "AlphaPhone/alpha"
pure val osChannelRepositoryId = 1396333361
pure val osChannelTag = "os-pilot"
pure val stableOsChannelTag = "os-stable"
pure val osChannelManifest = "alpha-os-update.json"
pure val maxOsRedirects = 3
pure val maxOsBytes = 12884901888
pure val osEarlierRepositories = Set("eliza-research/alpha", "eliza-research/alphaphone", "alphacompute/alpha", "alphacompute/alphaphone")

pure def osKeptBy(repository: str): bool = repository == osChannelRepository or osEarlierRepositories.contains(repository)

pure def osPredecessorMatches(tag: str, expected: str, observed: str): bool =
  if (expected == "") tag != stableOsChannelTag else expected == observed
```

### A standalone public OS update serves only the test-key pilot, and the production pointer requires an armed release

The test-key pilot accepts only a `userdebug/test-keys` archive. The production
channel accepts only `user/release-keys`. Before writing its public pointer, the
publisher verifies the exact manifest bytes of the armed, unfinished reservation,
the protected predecessor and the signer's finished factory and OTA policy receipt.

```quint
pure def osChannelAcceptsFlavor(tag: str, flavor: str): bool =
  (tag == osChannelTag and flavor == "userdebug/test-keys") or (tag == stableOsChannelTag and flavor == "user/release-keys")

pure def osPointerWriteAllowed(tag: str, flavor: str, reserved: bool, policyVerified: bool): bool =
  osChannelAcceptsFlavor(tag, flavor) and (tag == osChannelTag or (reserved and policyVerified))

pure def lawStablePointerNeedsVerifiedReservation(existing: bool): bool =
  not(osPointerWriteAllowed(stableOsChannelTag, "user/release-keys", false, existing))
  and not(osPointerWriteAllowed(stableOsChannelTag, "user/release-keys", existing, false))
```

### An OS manifest is admitted only for schema 1, the pinned product, device and enrolled release key, over anonymous HTTPS on an allowed host within three redirects, up to 12 GiB, with no wipe and no downgrade

```quint
type OsManifest = {
  schema: int, product: str, device: str, https: bool, credentials: bool, allowedHost: bool,
  redirects: int, sha256Valid: bool, bytes: int, fingerprintValid: bool, timestamp: int,
  signedByEnrolled: bool, wipes: bool, downgrades: bool,
}

pure def osManifestValid(m: OsManifest): bool =
  m.schema == 1 and m.product == pinned.product and m.device == pinned.device
    and m.https and not(m.credentials) and m.allowedHost
    and m.redirects >= 0 and m.redirects <= maxOsRedirects
    and m.sha256Valid and m.bytes > 0 and m.bytes <= maxOsBytes
    and m.fingerprintValid and m.timestamp > 0
    and m.signedByEnrolled and not(m.wipes) and not(m.downgrades)

pure def lawOsManifestExceedingRedirectsIsRefused(manifest: OsManifest): bool =
  manifest.redirects > maxOsRedirects implies not(osManifestValid(manifest))

pure def lawWipingOrDowngradingOsManifestIsRefused(manifest: OsManifest): bool =
  (manifest.wipes or manifest.downgrades) implies not(osManifestValid(manifest))
```

### Observing the live OS manifest raises the channel's pointer timestamp and never lowers it

```quint
pure def canObserveOsPointer(s: Os, observedTimestamp: int): bool =
  observedTimestamp > s.channel.pointerTimestamp and (s.channel.stage != OsPublished or s.channel.pointerRead)

pure def observeOsPointer(s: Os, observedTimestamp: int): Os =
  val wasPublished = s.channel.stage == OsPublished
  {
    ...s,
    channel: {
      ...s.channel,
      stage: if (wasPublished) OsIdle else s.channel.stage,
      verified: if (wasPublished) false else s.channel.verified,
      pointerRead: false,
      pointerTimestamp: observedTimestamp,
    },
  }
```

### An admitted OS archive is uploaded immutably above the channel's current timestamp; an existing object of the same name is reused, never overwritten

A production signing is uploaded as soon as it is signed: no recovery drill,
known-good record or enrolment stands in front of it. Both standalone and
combined releases publish the entire signed OTA as one GitHub asset. At 2 GiB or larger, publication stops before uploading anything
or changing the public OS manifest. Factory image parts belong to the
versioned download page. The phone still admits OS manifests up to 12 GiB.

```quint
pure def osGithubBytesFit(bytes: int): bool = bytes > 0 and bytes < 2147483648

pure def canUploadOs(s: Os, manifest: OsManifest, existing: bool): bool =
  (s.channel.stage == OsIdle or s.channel.stage == OsAbandoned or (s.channel.stage == OsPublished and s.channel.pointerRead))
    and osManifestValid(manifest) and osGithubBytesFit(manifest.bytes) and manifest.timestamp > s.channel.pointerTimestamp

pure def lawAnOversizedGithubOtaCannotBeUploaded(s: Os, manifest: OsManifest, existing: bool): bool =
  manifest.bytes >= 2147483648 implies not(canUploadOs(s, manifest, existing))

pure def uploadOs(s: Os, manifest: OsManifest, existing: bool): Os =
  {
    ...s,
    channel: {
      ...s.channel,
      stage: OsUploaded, candidateTimestamp: manifest.timestamp,
      verified: false, pointerRead: false, reused: existing,
    },
  }
```

### The anonymous OS download must verify exact size, digest and enrolled certificate before the manifest pointer moves, and an unverified upload can be abandoned

```quint
pure def canVerifyOsDownload(s: Os, exact: bool): bool = s.channel.stage == OsUploaded

pure def verifyOsDownload(s: Os, exact: bool): Os =
  if (exact) { ...s, channel: { ...s.channel, stage: OsVerified, verified: true } } else s

pure def canAbandonOs(s: Os): bool = s.channel.stage == OsUploaded or s.channel.stage == OsVerified

pure def abandonOs(s: Os): Os =
  { ...s, channel: { ...s.channel, stage: OsAbandoned, verified: false, pointerRead: false } }
```

### The OS manifest moves only after the download verified, with the archive present, the channel unchanged and the candidate newer than the pointer; reading the manifest back settles, repairs or abandons it

```quint
pure def canMoveOsPointer(s: Os, present: bool, unchanged: bool): bool =
  s.channel.stage == OsVerified and s.channel.verified and present and unchanged
    and s.channel.candidateTimestamp > s.channel.pointerTimestamp

pure def moveOsPointer(s: Os, present: bool, unchanged: bool): Os =
  { ...s, channel: { ...s.channel, stage: OsPublished, pointerRead: false } }

pure def canReadBackOs(s: Os, namedTimestamp: int): bool =
  s.channel.stage == OsPublished and not(s.channel.pointerRead) and namedTimestamp >= s.channel.pointerTimestamp

pure def readBackOs(s: Os, namedTimestamp: int): Os =
  if (namedTimestamp == s.channel.candidateTimestamp)
    { ...s, channel: { ...s.channel, pointerTimestamp: namedTimestamp, pointerRead: true } }
  else if (namedTimestamp < s.channel.candidateTimestamp)
    { ...s, channel: { ...s.channel, stage: OsVerified, pointerTimestamp: namedTimestamp } }
  else
    { ...s, channel: { ...s.channel, stage: OsAbandoned, verified: false, pointerTimestamp: namedTimestamp } }
```

### The OS manifest pointer only moves after its archive verified anonymously

```quint
pure def alwaysOsPointerFollowsVerifiedDownload(s: Os): bool =
  (s.channel.stage == OsVerified or s.channel.stage == OsPublished) implies s.channel.verified
```

### An OS manifest read back as naming this release matches its candidate timestamp

```quint
pure def alwaysOsReadBackMatchesCandidate(s: Os): bool =
  s.channel.pointerRead implies (s.channel.stage == OsPublished and s.channel.pointerTimestamp == s.channel.candidateTimestamp)
```

### The published OS timestamp never falls, and moves only from a verified newer candidate

```quint
pure def stepOsPointerTimestampOnlyAdvances(before: Os, via: str, after: Os): bool =
  after.channel.pointerTimestamp >= before.channel.pointerTimestamp
    and (via == "moveOsPointer" implies (before.channel.verified and before.channel.candidateTimestamp > before.channel.pointerTimestamp))
```

### The OS channel is healthy only when its live manifest is valid and at least the last observed timestamp

```quint
pure def osChannelHealthy(manifest: OsManifest, liveTimestamp: int): bool =
  osManifestValid(manifest) and manifest.timestamp >= liveTimestamp

pure def lawUnverifiedOsManifestIsUnhealthy(manifest: OsManifest, liveTimestamp: int): bool =
  not(manifest.signedByEnrolled) implies not(osChannelHealthy(manifest, liveTimestamp))
```

### An OS update can be published, abandoned or repaired

```quint
pure def sometimesOsPublished(s: Os): bool = s.channel.stage == OsPublished and s.channel.pointerRead

pure def sometimesOsAbandoned(s: Os): bool = s.channel.stage == OsAbandoned

pure def sometimesOsCanBeRepaired(s: Os): bool =
  val namedBeforeRetry = s.channel.pointerTimestamp
  val candidateBuildTime = s.channel.candidateTimestamp
  val repairState = readBackOs(s, namedBeforeRetry)
  val retryState = moveOsPointer(repairState, true, true)
  val confirmedState = readBackOs(retryState, candidateBuildTime)
  namedBeforeRetry > 0 and namedBeforeRetry < candidateBuildTime and canReadBackOs(s, namedBeforeRetry)
    and repairState.channel.stage == OsVerified and repairState.channel.pointerTimestamp == namedBeforeRetry
    and canMoveOsPointer(repairState, true, true) and canReadBackOs(retryState, candidateBuildTime)
    and confirmedState.channel.pointerRead and confirmedState.channel.pointerTimestamp == candidateBuildTime
```

### What the simulator tries

```quint
pure val wrong: Profile = { ...pinned, rotate: true }
pure val profileValues = Set(pinned).union(Set(wrong)).union(Set({ ...pinned, wipe: true }))
pure def release(build: int): ImageRecord =
  { build: build, product: pinned.product, device: pinned.device, certificate: pinned.certificate, avb: pinned.avb, wipe: false }
pure val baseValues = Set(stock).union(Set(release(1))).union(Set(release(2)))
pure val goalValues =
  Set(release(1)).union(Set(release(2))).union(Set({ ...release(2), wipe: true }))
    .union(Set({ ...release(2), certificate: "rotated" }))
pure val imageValues = Set(stockFactoryImage).union(Set("another archive"))
pure val reviewedPlan: OsPlan = { reviewed: 1, producer: true, tools: true, product: true, output: true, inputs: true }
pure val planValues = Set(reviewedPlan, { ...reviewedPlan, reviewed: 2 }, { ...reviewedPlan, tools: false })
pure val keptBuild: OsBuild = { signersKept: true, bootKeysKept: true, abUpdate: true, dataPartitions: false, hooks: false, identity: true }
pure val unsignedValues = Set(keptBuild, { ...keptBuild, dataPartitions: true }, { ...keptBuild, signersKept: false })
pure val signedUpdate: OsSigned = { enrolled: true, oneSigner: true, postBuild: true, postTime: true, wipes: false, downgrades: false }
pure val signedValues = Set(signedUpdate, { ...signedUpdate, wipes: true }, { ...signedUpdate, enrolled: false })
pure val goodOsManifest: OsManifest = {
  schema: 1, product: pinned.product, device: pinned.device, https: true, credentials: false, allowedHost: true,
  redirects: 1, sha256Valid: true, bytes: 4096, fingerprintValid: true, timestamp: 10,
  signedByEnrolled: true, wipes: false, downgrades: false,
}
pure val manifestValues =
  Set(goodOsManifest)
    .union(Set({ ...goodOsManifest, timestamp: 20 }))
    .union(Set({ ...goodOsManifest, redirects: 4 }))
    .union(Set({ ...goodOsManifest, wipes: true }))
    .union(Set({ ...goodOsManifest, downgrades: true }))
    .union(Set({ ...goodOsManifest, signedByEnrolled: false }))
pure val observedTimestampValues = Set(0, 5, 10, 25)
pure val namedTimestampValues = Set(0, 5, 10, 20, 25)
pure val liveTimestampValues = Set(0, 10, 25)
pure val eval_witness_sometimesCanFallBackFromInterruption = (("check", stock, release(1)), "startApply", "interrupt")
pure val eval_witness_sometimesOsCanBeRepaired = (("observeOsPointer", 5), ("uploadOs", goodOsManifest, false), ("verifyOsDownload", true), ("moveOsPointer", true, true))
pure val weight_pass = 12
pure val weight_recordDrill = 6
pure val weight_enable = 4
pure val weight_stage = 4
```
