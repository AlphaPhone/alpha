# Updates

How Alpha learns that a newer version of itself exists, and when it may
start installing it. Alpha reads its update channel's manifest every fifteen
minutes while it is on screen, keeps the offer that fits this phone, shows
it in Settings, and starts an automatic update only while the owner and the
phone are idle. A page that opens or is open during an update is
[Page](./page.md). How a release reaches the channel is
[Release](../../release/).

## Story: Read the update channel

> As the owner, I want Alpha to read its update channel, understand only a
> complete manifest, and never offer me another phone's build.

### A release names its variant, signer, version, download address, digest, size, version name and notes

The manifest describes each release by its variant (the integrated launcher is
the variant this web settings machine installs, while Android's native updater
also selects Core releases for Headless Core installations and ignores other
variants), the digest of the
certificate that signs it, its version, its download address (whether it is
HTTPS, carries credentials, and its length), the digest and size of the APK,
and the lengths of its version name and notes, with the name and notes
themselves as the feed gives them. A digest or signer is a positive number
standing for 64 lowercase hexadecimal characters; anything else is 0. A feed is
one release, or an index of releases, with the digest of the manifest's bytes.

```quint
import read as R from "../../kit/read"
import release as Rel from "../../release"

type Variant = Launcher | OtherVariant
type Release = {
  variant: Variant, signer: int, version: int, digest: int, bytes: int,
  https: bool, credentials: bool, url: int, name: int, notes: int, versionName: str, releaseNotes: str,
}
type Feed = { index: bool, releases: List[Release], manifest: int }

pure val noRelease: Release = {
  variant: OtherVariant, signer: 0, version: 0, digest: 0, bytes: 0,
  https: false, credentials: false, url: 0, name: 0, notes: 0, versionName: "", releaseNotes: "",
}
pure val maxBytes = Rel::maxApkBytes
pure val maxUrl = 2048
pure val maxReleases = 16
pure val maxName = Rel::maxName
pure val maxNotes = Rel::maxNotes
```

### A release is well formed only with a signer, a version, an HTTPS address of at most 2048 characters without credentials, a digest, and a size of at most 2 GiB

```quint
pure def wellFormed(r: Release): bool =
  r.signer > 0 and r.version > 0 and r.digest > 0 and r.bytes > 0 and r.bytes <= maxBytes
    and r.https and not(r.credentials) and r.url > 0 and r.url <= maxUrl
```

### A manifest is complete when it is one well-formed release, or an index of 1 to 16 well-formed releases, no two with the same variant and signer

```quint
pure def sameKind(rs: List[Release], r: Release): int =
  rs.foldl(0, (n, q) => if (q.variant == r.variant and q.signer == r.signer) n + 1 else n)

pure def complete(f: Feed): bool =
  val n = f.releases.length()
  (if (f.index) n >= 1 and n <= maxReleases else n == 1)
    and f.releases.every(r => wellFormed(r) and sameKind(f.releases, r) == 1)
```

### An index of more than 16 releases is not complete

```quint
pure def lawAtMostSixteenReleases(feed: Feed): bool =
  feed.releases.length() > maxReleases implies not(complete(feed))
```

### An index that names one variant and signer twice is not complete

```quint
pure def lawARepeatedReleaseIsNotComplete(release: Release, manifest: int): bool =
  not(complete({ index: true, releases: List(release, release), manifest: manifest }))
```

### Of a complete manifest, Alpha keeps only the well-formed launcher release signed by the phone's own signing root

Another variant, another signer, or a release that is not well formed is
never kept, whatever else the manifest offers.

```quint
type Offer = { release: Release, manifest: int }

pure val noOffer: Offer = { release: noRelease, manifest: 0 }

pure def saved(o: Offer): bool = o.release.version > 0

pure def launcherFor(rs: List[Release], signer: int): Release =
  rs.foldl(noRelease, (found, r) => if (r.variant == Launcher and r.signer == signer) r else found)

pure def offerFrom(f: Feed, signer: int): Offer =
  val r = launcherFor(f.releases, signer)
  if (r.variant == Launcher and r.signer == signer and signer > 0 and wellFormed(r)) { release: r, manifest: f.manifest }
  else noOffer
```

### Each installed flavor selects only the well-formed release matching its own flavor and signing root

Headless Core and the integrated launcher share an application ID and signing
certificate, so a complete manifest may carry both alongside other variants.
Android's updater distinguishes `LauncherApk` and `CoreApk` releases, selects
only the well-formed release whose flavor matches the installed package flavor
and signing root, and ignores other variants in a complete index.

```quint
type PackageFlavor = LauncherApk | CoreApk | OtherApk
type FlavorRelease = { flavor: PackageFlavor, signer: int, version: int, wellFormed: bool }

pure val noFlavorRelease: FlavorRelease = { flavor: OtherApk, signer: 0, version: 0, wellFormed: false }

pure def installableFlavor(v: PackageFlavor): bool = v == LauncherApk or v == CoreApk

pure def releaseForFlavor(rs: List[FlavorRelease], flavor: PackageFlavor, signer: int): FlavorRelease =
  rs.foldl(noFlavorRelease, (found, r) => if (r.flavor == flavor and r.signer == signer) r else found)

pure def offerForFlavor(rs: List[FlavorRelease], flavor: PackageFlavor, signer: int): FlavorRelease =
  val r = releaseForFlavor(rs, flavor, signer)
  if (installableFlavor(flavor) and r.flavor == flavor and r.signer == signer and signer > 0 and r.version > 0 and r.wellFormed) r
  else noFlavorRelease

pure def lawOfferForFlavorMatchesInstalledFlavorAndSigner(flavorReleases: List[FlavorRelease], flavor: PackageFlavor, signer: int): bool =
  val r = offerForFlavor(flavorReleases, flavor, signer)
  r.version > 0 implies (installableFlavor(flavor) and r.flavor == flavor and r.signer == signer and r.wellFormed)
```

### Alpha notes the newest launcher release a complete manifest offers builds signed by another root

A build signed with a key of its own, such as one a developer installed over
the cable, never takes the channel's release: Android refuses an update
signed by another key. Alpha keeps the highest version offered to other
roots, so that Settings can say so in place of "nothing new".

```quint
pure def otherBuilds(rs: List[Release], signer: int): int =
  rs.foldl(0, (top, r) => if (r.variant == Launcher and r.signer != signer and r.version > top) r.version else top)
```

### A version name is shown only when it has 1 to 64 characters, and notes only when they have at most 500

A version name with a control character in it counts as no name. Settings
shows the offer's version name beside its version, and its notes under it.

```quint
pure def nameShown(r: Release): bool = r.name >= 1 and r.name <= maxName

pure def notesShown(r: Release): bool = r.notes <= maxNotes

pure def offerName(s: Updates): str = if (nameShown(s.offer.release)) s.offer.release.versionName else ""

pure def offerNotes(s: Updates): str =
  if (s.offer.release.notes > 0 and notesShown(s.offer.release)) s.offer.release.releaseNotes else ""
```

## Story: Keep the offer that fits this phone

> As the owner, I want to see an update only when it is newer than what I
> have and made for this phone, and to keep it when a check goes wrong.

### Alpha holds what the phone reports, the owner's activity, the check, the saved offer and whether an install is under way

The phone reports the installed version, its signing root and the install
permission. The owner's activity is reported by the shell and the other
areas; whether Alpha is in front (not behind another app or Ask Alpha's
own surface) and whether a call is up are reported by the phone. A voice
turn and a recording in chat or Messages are reported by voice, a Notes
recording by Notes, and a step of the connection to the agent and the
sign-in card by the account. The page reads no audio mode: audio counts as
normal while no call is up, and Alpha's updater itself reads Android's
audio mode, the window's focus (which the notification shade takes) and the
lock before it commits. `asked` says the running
check is Check for updates', from Settings or Ask Alpha, started by it or
taken over; `note` is what Settings says after such a check.
`misses` counts the checks that failed in a row, `deferrals` the automatic
updates Android put off in a row, and `retryAt` is when the next may start.
`others` is the highest launcher version the last understood manifest
offered to another signing root, and 0 when it offered none.
Times are Alpha's, in milliseconds.

```quint
type Permission = Unsupported | Required | Starting | Supported
type UpdateCheck = Never | Fine | Missed
type Note = Silent | Ready | NothingNew | CouldNotCheck | Installing | NoLongerOffered | NeedsPermission | CouldNotStart
type Activity = {
  home: bool, open: bool, typing: bool, voice: bool, dialog: bool, busy: bool, recording: bool, front: bool, call: bool, audio: bool,
}
type Updates = {
  installed: int, signer: int, permission: Permission, visible: bool, activity: Activity,
  check: R::Read, asked: bool, checked: UpdateCheck, checkedAt: int, misses: int,
  offer: Offer, installing: bool, automatic: bool, note: Note, deferrals: int, retryAt: int, others: int,
}

pure val unknownActivity: Activity = {
  home: false, open: false, typing: false, voice: false, dialog: false, busy: false, recording: false, front: false, call: false, audio: false,
}
pure val initial: Updates = {
  installed: 0, signer: 0, permission: Unsupported, visible: false, activity: unknownActivity,
  check: R::unread, asked: false, checked: Never, checkedAt: 0, misses: 0,
  offer: noOffer, installing: false, automatic: false, note: Silent, deferrals: 0, retryAt: 0, others: 0,
}
```

### An offer applies only once the phone has reported, to the root it reports, while its version is above the installed one

```quint
pure def applies(s: Updates): bool =
  saved(s.offer) and s.installed > 0 and s.offer.release.signer == s.signer and s.offer.release.version > s.installed
```

### Between restarts the installed version never goes down, the signing root never changes, and a reported required or supported install permission remains settled

A running Alpha is one installed package, so while it runs a report of a
lower version or another root is refused. A page lives within one boot, so
once the phone has reported the permission as required or supported it
keeps one of those two statuses during that run. What a restart finds is
another matter: the owner
may have removed Alpha's updates in Android's settings, or flashed an image
whose Alpha is older or signed by another key, so the first report after a
restart is taken as it is, and a saved offer signed for another root than
the one reported is dropped.

```quint
pure def booted(p: Permission): bool = p == Required or p == Supported

pure def canObservePhone(s: Updates, installed: int, signer: int, permission: Permission): bool =
  installed >= s.installed and signer > 0 and (s.signer == 0 or signer == s.signer)
    and (booted(s.permission) implies booted(permission))

pure def observePhone(s: Updates, installed: int, signer: int, permission: Permission): Updates =
  {
    ...s, installed: installed, signer: signer, permission: permission,
    offer: if (saved(s.offer) and s.offer.release.signer != signer) noOffer else s.offer,
  }

pure def stepTheInstalledVersionOnlyAdvances(before: Updates, via: str, after: Updates): bool =
  via != "restart" implies
    (after.installed >= before.installed and (before.signer != 0 implies after.signer == before.signer)
      and (booted(before.permission) implies booted(after.permission)))
```

### The saved offer is always the launcher signed by this phone's root, or waits for the phone's first report after a restart

It is always a well-formed release.

```quint
pure def alwaysTheOfferIsThisPhones(s: Updates): bool =
  saved(s.offer) implies
    (s.offer.release.variant == Launcher and wellFormed(s.offer.release)
      and (s.signer == 0 or s.offer.release.signer == s.signer))
```

### An offer can apply

```quint
pure def sometimesAnOfferApplies(s: Updates): bool = applies(s)
```

## Story: Start again where Alpha left off

> As the owner, I want Alpha, after a restart, to remember the update it
> found and when it last checked, and never to wait on a check or an install
> it can no longer finish.

### A restart keeps the saved offer, the last check, the failed checks and the deferrals, reads the installed version, the signing root and the permission again, and forgets the owner's activity, a check or install under way, the note and what the channel offered other builds

The installed version, the signing root, the permission and the activity
are read again, after a reboot too, when Android may be starting once more
and the installed Alpha may be another. Until the phone has reported, no
offer applies. A check under way is ended without an answer, so its late
answer is refused. It does not count as a failed check: the last check, its
time and the failed checks stay as they were. An offer kept from before
waits for a check that succeeds before an automatic update. A state kept
before Alpha counted the failed checks is read with one failed check if its
last check failed, and with none otherwise.

```quint
pure def restart(s: Updates): Updates =
  {
    ...initial, checked: s.checked, checkedAt: s.checkedAt, misses: s.misses,
    offer: { ...s.offer, manifest: 0 }, check: if (s.check.status == R::Loading) R::answer(s.check, false) else s.check,
    deferrals: s.deferrals, retryAt: s.retryAt,
  }
```

### An offer kept across a restart can wait for a check

```quint
pure def sometimesKeptAcrossARestart(s: Updates): bool =
  applies(s) and s.offer.manifest == 0 and s.permission == Unsupported and not(s.visible) and s.checked == Fine

pure val eval_witness_sometimesKeptAcrossARestart = (
  ("observePhone", 1, 1, Supported),
  ("show", true),
  "checkNow",
  ("answer", 1, Answered({ index: false, releases: List(good(1, 2)), manifest: 7 }), 0),
  "restart",
  ("observePhone", 1, 1, Unsupported)
)
```

## Story: Check for updates

> As the owner, I want Alpha to look for updates on its own while I use it,
> and to check at once when I ask, without two checks at the same time.

### Alpha knows whether it is on screen and what the owner is doing

```quint
pure def show(s: Updates, visible: bool): Updates = { ...s, visible: visible }

pure def observeActivity(s: Updates, activity: Activity): Updates = { ...s, activity: activity }
```

### A check is due fifteen minutes after one that was answered, a minute after one that failed, and at once before the first or when the clock went back

Each further failure in a row doubles the wait, up to fifteen minutes, as
for an automatic update Android put off: a channel that cannot be reached is
not asked every minute for as long as Alpha is on screen.

```quint
pure val interval = 900000
pure val retry = 60000

pure def dueAfter(checked: UpdateCheck, misses: int, checkedAt: int, now: int): bool =
  checked == Never or now < checkedAt or now - checkedAt >= (if (checked == Missed) backoff(misses) else interval)
```

### An answered check is not repeated within fifteen minutes

```quint
pure def lawAnAnsweredCheckWaitsFifteenMinutes(misses: int, checkedAt: int, now: int): bool =
  (now >= checkedAt and now - checkedAt < interval) implies not(dueAfter(Fine, misses, checkedAt, now))
```

### A failed check is tried again after one minute, not before

```quint
pure def lawAFailedCheckRetriesAfterAMinute(checkedAt: int): bool =
  dueAfter(Missed, 1, checkedAt, checkedAt + retry) and not(dueAfter(Missed, 1, checkedAt, checkedAt + retry - 1))
```

### Checks that keep failing are tried again after a minute, then two, four and eight, and then every fifteen

```quint
pure def lawRepeatedFailuresWaitLonger(misses: int, checkedAt: int): bool =
  (misses >= 1 and misses < maxDeferrals) implies not(dueAfter(Missed, misses + 1, checkedAt, checkedAt + backoff(misses)))

pure def alwaysMissesAreBounded(s: Updates): bool = s.misses >= 0 and s.misses <= maxDeferrals and (s.checked == Missed implies s.misses >= 1)
```

### A check can fail twice in a row

```quint
pure def sometimesTwoChecksFailedInARow(s: Updates): bool = s.misses >= 2
```

### Alpha checks on its own only while on screen, once the phone has reported its signing root, when a check is due, and never during another check or an install

A due check is allowed as soon as Alpha is back on screen; eliza's scheduler
(`scheduleLauncherUpdates`) starts it on that return to Home, even when it was
reading the clock as Alpha came back. A manifest read before the phone has
said which root signs Alpha could keep no release, so that check waits for
the report, at first launch and after a restart alike.

```quint
type Effect =
  | CheckFeed({ ticket: int })
  | StartInstall({ version: int, digest: int, bytes: int, signer: int, manifest: int, automatic: bool })
  | OpenInstallSettings
type Acted = { state: Updates, out: List[Effect] }

pure def free(s: Updates): bool = s.check.status != R::Loading and not(s.installing)

pure def canPoll(s: Updates, now: int): bool =
  s.visible and s.signer > 0 and dueAfter(s.checked, s.misses, s.checkedAt, now) and free(s)

pure def poll(s: Updates, now: int): Acted =
  val c = R::ask(s.check)
  { state: { ...s, check: c, asked: false }, out: List(CheckFeed({ ticket: c.ticket })) }
```

### Check for updates checks at once, takes over a check Alpha started on its own, and waits during an install or its own check

Ask Alpha showing the Alpha updates view starts the same check, with
Settings on General at the update rows, where its answer shows as the
press's would. A check Alpha started on its own may already be under way:
Check for updates, from Settings or from Ask Alpha, then takes that check
as its own instead of being refused, so its answer says what it found.

```quint
pure def canCheckNow(s: Updates): bool = not(s.installing) and not(s.check.status == R::Loading and s.asked)

pure def checkNow(s: Updates): Acted =
  val c = R::ask(s.check)
  if (s.check.status == R::Loading) { state: { ...s, asked: true, note: Silent }, out: List() }
  else { state: { ...s, check: c, asked: true, note: Silent }, out: List(CheckFeed({ ticket: c.ticket })) }
```


### Only one check is ever under way, and never during an install

```quint
pure def alwaysOneThingAtATime(s: Updates): bool = not(s.installing and s.check.status == R::Loading)

pure def stepACheckStartsOnlyWhenFree(before: Updates, after: Updates, out: List[Effect]): bool =
  out.every(e => match e { | CheckFeed(c) => free(before) | _ => true })
```

### Only the answer to the newest check is taken: a complete manifest replaces the offer, a withdrawn one removes it, and anything else keeps it

The channel answers with a manifest, says it is withdrawn (the manifest is
gone), or cannot be read. A manifest that is not complete counts as
unreadable. When the check came from Settings, Settings then says whether
a compatible update is ready, none was offered, the channel's newer release
is signed for another build, or the check failed. A check Alpha started on
its own leaves what Settings says unchanged.

```quint
type Reply = Withdrawn | Unreadable | Answered(Feed)

pure def understood(reply: Reply): bool = match reply {
  | Unreadable => false
  | Answered(f) => complete({ index: f.index, releases: f.releases, manifest: f.manifest })
  | _ => true
}

pure def canAnswer(s: Updates, ticket: int): bool = R::canAnswer(s.check, ticket)

pure def answer(s: Updates, ticket: int, reply: Reply, now: int): Updates =
  val ok = understood(reply)
  val kept = { ...s.offer, manifest: 0 }
  val offer = match reply {
    | Withdrawn => noOffer
    | Unreadable => kept
    | Answered(f) => if (ok) offerFrom({ index: f.index, releases: f.releases, manifest: f.manifest }, s.signer) else kept
  }
  val misses = if (ok) 0 else if (s.misses >= maxDeferrals) maxDeferrals else s.misses + 1
  val others = match reply {
    | Withdrawn => 0
    | Unreadable => s.others
    | Answered(f) => if (ok and s.signer > 0) otherBuilds(f.releases, s.signer) else s.others
  }
  val after = {
    ...s, check: R::answer(s.check, ok), checked: if (ok) Fine else Missed, checkedAt: now, misses: misses, offer: offer, others: others,
  }
  { ...after, note: if (not(s.asked)) s.note else if (not(ok)) CouldNotCheck else if (applies(after)) Ready else NothingNew }
```

### A check that fails never replaces the saved offer

The offer stays in Settings, but an automatic update waits for a check that
succeeds again.

```quint
pure def stepAFailedCheckKeepsTheOffer(before: Updates, via: str, after: Updates): bool =
  (via == "answer" and after.checked == Missed) implies
    (after.offer.release == before.offer.release and after.offer.manifest == 0)
```

### A failed check can leave the saved offer in place

```quint
pure def sometimesAFailedCheckKeptTheOffer(s: Updates): bool = s.checked == Missed and saved(s.offer)
```

### Settings can say that no compatible update was offered, that the newer one is signed for another build, or that the check failed

```quint
pure def sometimesNothingNew(s: Updates): bool = s.note == NothingNew

pure def sometimesSignedForAnotherBuild(s: Updates): bool = s.note == NothingNew and signedForAnotherBuild(s)

pure val eval_witness_sometimesSignedForAnotherBuild = (
  ("observePhone", 1, 1, Supported),
  ("show", true),
  "checkNow",
  ("answer", 1, Answered({ index: false, releases: List(good(2, 3)), manifest: 7 }), 0)
)

pure def sometimesCouldNotCheck(s: Updates): bool = s.note == CouldNotCheck
```

## Story: Install an update

> As the owner, I want to install an update from Settings, and Alpha to
> install one on its own only when I am not using the phone.

### The owner is idle only on Home with nothing open, not typing, no voice, no dialog and the connection not busy, and the phone is quiet only with Alpha in front, no call and normal audio

Open is an app, Ask Alpha raised, a sheet or menu, a screen with
a step of its own such as Home being edited, or anything else holding the
phone. A review card and a chat that is not at rest show only in Ask Alpha
raised or over Home as a sheet, so they are open too; the notification
shade is drawn by Android over Alpha without telling the page, so Alpha's
updater reads it as the window's focus at its re-check.
A recording under way is not idle either.

```quint
pure def ownerIdle(a: Activity): bool =
  a.home and not(a.open) and not(a.typing) and not(a.voice) and not(a.dialog) and not(a.busy) and not(a.recording)

pure def phoneQuiet(a: Activity): bool = a.front and not(a.call) and a.audio
```

### A signed-out phone resting on its untouched sign-in card is idle; a card touched in any way is an open screen

The required sign-in card of a phone that is signed out rests on Home at
its first step, with nothing typed and nothing in flight, and focuses its
own empty field. That is neither an open screen nor typing, so a phone
handed to someone new still updates on its own; any entry, a later step or
work in flight blocks. Only the card's own field is focused on a Home with
nothing open, so the focus a resting card reports is never the owner's
typing.

```quint
type SignInCard = NoCard | Resting | Touched

pure def withSignIn(activity: Activity, card: SignInCard): Activity =
  if (card == Touched) { ...activity, open: true }
  else if (card == Resting) { ...activity, typing: false }
  else activity

pure def lawARestingCardIsNoActivity(activity: Activity): bool =
  withSignIn(activity, Resting) == { ...activity, typing: false }

pure def lawARestingCardsFocusKeepsHomeIdle(activity: Activity): bool =
  ownerIdle({ ...activity, typing: false }) implies ownerIdle(withSignIn({ ...activity, typing: true }, Resting))

pure def lawATouchedCardBlocks(activity: Activity): bool =
  not(ownerIdle(withSignIn(activity, Touched)))
```

### Any one activity keeps an automatic update from starting

```quint
pure def lawAnyActivityBlocks(activity: Activity): bool =
  (not(activity.home) or activity.open or activity.typing or activity.voice or activity.dialog or activity.busy
    or activity.recording or not(activity.front) or activity.call or not(activity.audio))
    implies not(ownerIdle(activity) and phoneQuiet(activity))
```

### A page lets a hands-off update go ahead while the owner is idle with no call and normal audio, on screen or asleep

When Android asks a page whether an update Alpha started on its own may go
ahead ([Page](./page.md)), the page answers for what only it knows: the
owner's activity, a call and the audio. Whether Alpha is in front is
Android's to read, and differs by lane: its updater checks that Alpha's Home
holds the window's focus before an update started on screen commits, and
commits a background update only while the phone is asleep, when no page is
in front. A page that asked to be in front would refuse every background
update.

```quint
pure def restsForAnUpdate(a: Activity): bool = ownerIdle(a) and not(a.call) and a.audio

pure def lawAnIdleQuietPhoneRestsForAnUpdate(activity: Activity): bool =
  (ownerIdle(activity) and phoneQuiet(activity)) implies restsForAnUpdate(activity)

pure def lawAsleepOnHomeRestsForAnUpdate(activity: Activity): bool =
  restsForAnUpdate(activity) == restsForAnUpdate({ ...activity, front: false })
```

### Install update installs the offer that applies, unless Android's install permission is missing or Alpha is busy

Starting a manual download clears the previous status, including when
the owner retries after cancelling Android’s installer.

```quint
pure def offered(s: Updates, automatic: bool): Effect =
  StartInstall({
    version: s.offer.release.version, digest: s.offer.release.digest, bytes: s.offer.release.bytes,
    signer: s.offer.release.signer, manifest: s.offer.manifest, automatic: automatic,
  })

pure def canInstall(s: Updates): bool = applies(s) and free(s) and s.permission != Required

pure def install(s: Updates): Acted =
  { state: { ...s, installing: true, automatic: false, note: Silent }, out: List(offered(s, false)) }
```

### An automatic update starts only on screen, with the owner idle, the phone quiet, Android's permission, and an offer from a check that succeeded

An automatic update Android put off waits for its retry time first.

```quint
pure def canStartAutomatically(s: Updates, now: int): bool =
  s.visible and ownerIdle(s.activity) and phoneQuiet(s.activity) and s.permission == Supported
    and applies(s) and s.offer.manifest > 0 and free(s) and now >= s.retryAt

pure def startAutomatically(s: Updates, now: int): Acted =
  { state: { ...s, installing: true, automatic: true }, out: List(offered(s, true)) }
```

### An install is only ever of the offer that applies, never while a check or another install is under way

```quint
pure def stepAnInstallIsOfTheOfferThatApplies(before: Updates, after: Updates, out: List[Effect]): bool =
  out.every(e => match e {
    | StartInstall(i) =>
      applies(before) and free(before) and i.version == before.offer.release.version
        and i.version > before.installed and i.digest == before.offer.release.digest
        and i.signer == before.signer and i.manifest == before.offer.manifest
    | _ => true
  })
```

### An automatic install starts only while the owner is idle, the phone quiet and Android allows it

```quint
pure def stepAnAutomaticInstallWaitsForIdle(before: Updates, after: Updates, out: List[Effect]): bool =
  out.every(e => match e {
    | StartInstall(i) =>
      i.automatic implies (before.visible and ownerIdle(before.activity) and phoneQuiet(before.activity)
        and before.permission == Supported and i.manifest > 0)
    | _ => true
  })
```

### When the install ends, is put off, or finds its offer changed or withdrawn, Alpha is free again

Android puts an install off while it is still starting, while its
permission is missing, where it cannot install Alpha's updates itself, or
for a reason of its own. The first three report Android's permission, with
starting and unsupported reports kept only before the phone has finished
starting. A changed offer, and one Android took, waits for a new check before an
automatic update, so that Alpha never hands Android the same release twice
from one check, whether the owner or Alpha started the first; a withdrawn
one is removed, and a check falls due at once.

```quint
type Ending = Finished | Deferred | OfferChanged | OfferWithdrawn | WhileStarting | WithoutPermission | WithoutSupport

pure def putOff(ending: Ending): bool =
  ending == Deferred or ending == WhileStarting or ending == WithoutPermission or ending == WithoutSupport

pure def permissionAfter(p: Permission, ending: Ending): Permission =
  if (ending == WithoutPermission) Required
  else if (ending == WithoutSupport and not(booted(p))) Unsupported
  else if (ending == WhileStarting and not(booted(p))) Starting
  else p

pure def canEndInstall(s: Updates): bool = s.installing

pure def endInstall(s: Updates, ending: Ending, now: int): Updates =
  val offer = if (ending == OfferWithdrawn) noOffer
    else if (ending == OfferChanged or ending == Finished) { ...s.offer, manifest: 0 } else s.offer
  val deferred = s.automatic and putOff(ending)
  val deferrals = if (not(deferred)) 0 else if (s.deferrals >= maxDeferrals) maxDeferrals else s.deferrals + 1
  {
    ...s, installing: false, automatic: false, offer: offer, deferrals: deferrals,
    retryAt: if (deferred) now + backoff(deferrals) else s.retryAt,
    permission: permissionAfter(s.permission, ending),
    checked: if (ending == OfferWithdrawn) Never else s.checked,
    note: if (s.automatic) s.note else installNote(ending),
  }
```

### An install Android took is not started again automatically before a new check

```quint
pure def lawATakenInstallWaitsForACheck(s: Updates, now: int): bool =
  not(canStartAutomatically(endInstall(s, Finished, now), now))
```

### After Install update, Settings says whether Android took the update, the offer is gone, Android's permission is missing, or it could not start

```quint
pure def installNote(ending: Ending): Note =
  if (ending == Finished) Installing
  else if (ending == OfferWithdrawn) NoLongerOffered
  else if (ending == WithoutPermission) NeedsPermission
  else CouldNotStart
```

### An install Android refused for its permission offers Allow automatic updates at once

```quint
pure def stepARefusalForThePermissionOffersAllow(before: Updates, via: str, after: Updates): bool =
  (via == "endInstall" and after.note == NeedsPermission and before.note != NeedsPermission) implies canAllowAutomatic(after)
```

### An automatic update Android put off is tried again after a minute, then two, four and eight, and then every fifteen

Android puts one off while it is still starting, while its permission is
missing, where it cannot install Alpha's updates itself, or while the phone
is busy; trying again at once would only be put
off again.

```quint
pure val maxDeferrals = 5

pure def backoff(deferrals: int): int =
  if (deferrals <= 1) retry else if (deferrals == 2) 2 * retry else if (deferrals == 3) 4 * retry
  else if (deferrals == 4) 8 * retry else interval

pure def lawTheBackoffIsAMinuteToFifteen(deferrals: int): bool = backoff(deferrals) >= retry and backoff(deferrals) <= interval

pure def alwaysDeferralsAreBounded(s: Updates): bool = s.deferrals >= 0 and s.deferrals <= maxDeferrals
```

### An automatic update can wait to be tried again

```quint
pure def sometimesWaitingToRetry(s: Updates): bool = s.deferrals > 0 and not(s.installing)

pure val eval_witness_sometimesWaitingToRetry = (
  ("observePhone", 1, 1, Supported),
  ("show", true),
  ("observeActivity", quiet),
  "checkNow",
  ("answer", 1, Answered({ index: false, releases: List(good(1, 2)), manifest: 7 }), 0),
  ("startAutomatically", 0),
  ("endInstall", Deferred, 0)
)
```

### A background update commits only on Android 12 or newer after startup, while the phone is unlocked, asleep, quiet and silently updatable

When Alpha is not on screen, Android's background updater checks and stages a
release only on an unmetered network when the battery is not low. Once Alpha
is ready, Android checks every commit condition, including silent self-update
authority, before acquiring the agent pause, before stopping the agent, and
before committing. An owner who has allowed installs from Alpha can receive an
unattended update of Alpha itself when the launcher holds Android’s unattended
update permission and the incoming APK targets a version Android allows. This
also applies when another installer originally installed Alpha. Android can
still require the owner to finish the update in Settings. If a check refuses
the update, the package stays cached
and Android opens no install prompt. If Alpha has already acquired the pause,
it releases it when it abandons the install.

```quint
type BackgroundEnv = {
  sdk31Plus: bool, booted30s: bool, unlocked: bool, screenOff: bool,
  audioQuiet: bool, inCall: bool, capturing: bool, silentEligible: bool,
}

pure def backgroundAdmitted(e: BackgroundEnv): bool =
  e.sdk31Plus and e.booted30s and e.unlocked and e.screenOff
    and e.audioQuiet and not(e.inCall) and not(e.capturing) and e.silentEligible

pure def lawBackgroundNeedsSilentAuthority(e: BackgroundEnv): bool =
  backgroundAdmitted(e) implies e.silentEligible

pure def lawAnyMissingConditionBlocksBackgroundCommit(e: BackgroundEnv): bool =
  (not(e.sdk31Plus) or not(e.booted30s) or not(e.unlocked) or not(e.screenOff)
    or not(e.audioQuiet) or e.inCall or e.capturing or not(e.silentEligible))
    implies not(backgroundAdmitted(e))
```

### Background updates skip a release after three install failures, while a manual install still tries it

Android counts hard install failures per release. Once a release reaches three
failures, background updates skip it until a newer version or different package
digest is offered; tapping Install update in Settings ignores background
quarantine and clears the failure record.

```quint
pure val maxBackgroundFailures = 3

pure def backgroundQuarantined(failures: int): bool = failures >= maxBackgroundFailures

pure def backgroundCanCommit(e: BackgroundEnv, failures: int): bool =
  backgroundAdmitted(e) and not(backgroundQuarantined(failures))

pure def lawBackgroundQuarantinesAtThreeFailures(e: BackgroundEnv, failures: int): bool =
  (failures >= maxBackgroundFailures implies not(backgroundCanCommit(e, failures)))
    and (failures < maxBackgroundFailures implies (backgroundCanCommit(e, failures) == backgroundAdmitted(e)))

pure def lawManualInstallIgnoresBackgroundQuarantine(s: Updates, failures: int): bool =
  backgroundQuarantined(failures) implies (canInstall(s) == (applies(s) and free(s) and s.permission != Required))
```

### A staged APK is admitted only when its parsed package flavor matches the installed flavor

Before creating an Android install session, Alpha classifies both the installed
package and the staged APK from their manifest components: Headless Core has a
non-exported main activity, an exported IPC-protected floating overlay service
and an exported autofill service, while the integrated launcher has an exported
main activity without that overlay. Any staged archive whose parsed flavor
differs from the installed flavor, or is unrecognized, is refused and deleted.

```quint
pure def archiveFlavorAdmitted(installedFlavor: PackageFlavor, archiveFlavor: PackageFlavor): bool =
  installableFlavor(installedFlavor) and archiveFlavor == installedFlavor

pure def lawCrossedOrUnknownArchiveFlavorIsRefused(installedFlavor: PackageFlavor, archiveFlavor: PackageFlavor): bool =
  (not(installableFlavor(installedFlavor)) or archiveFlavor != installedFlavor)
    implies not(archiveFlavorAdmitted(installedFlavor, archiveFlavor))
```

### Every check and every install ends, so Settings never waits on one for ever

A check that never answers within a minute is answered as unreadable, by
the shell's own deadline. An install is ended by Alpha's updater itself,
which gives up on a download, a verification or a staging that has not
finished within six hours; the shell never ends one the updater still runs.

```quint
pure def leadsToTheCheckEnds(s: Updates, later: Updates): bool =
  s.check.status == R::Loading implies later.check.status != R::Loading

pure def leadsToTheInstallEnds(s: Updates, later: Updates): bool = s.installing implies not(later.installing)

pure val fair_answer = "weak"
pure val fair_endInstall = "weak"
```

### An automatic install can start

```quint
pure def sometimesAnAutomaticInstall(s: Updates): bool = s.installing and s.automatic
```

### Install update can be under way

```quint
pure def sometimesAManualInstall(s: Updates): bool = s.installing and not(s.automatic)
```

## Story: Allow automatic updates

> As the owner, I want to see whether Alpha may update itself, and to be
> taken to Android's setting when it may not.

### Android's install permission is unsupported, required, starting or supported

Unsupported is an Android older than 12. Required means Alpha may neither
update itself nor ask Android to install. Starting means the phone booted
less than 30 seconds ago. Supported means the owner allowed installs from
Alpha, or the launcher is the one an Alpha image installed, which Android
grants the install of its own updates without asking: a phone handed to
someone new updates on its own, while a launcher installed by hand asks
once. The permission comes from the phone in `observePhone`. While the phone
reports starting, Alpha reads it again once the 30-second window has passed
so automatic updates do not wait for a visibility change. Reading the phone is
eliza's (`followLauncher`): if the phone cannot report its installed version or
the signing root cannot be kept, it tries again after one, two, four and eight
minutes, then every fifteen minutes until it succeeds.

When the owner shares the current General page, Ask Alpha can report the
Automatic updates row alongside the update check control. Allowed,
Starting and a request to allow updates describe the launcher's install
permission. An earlier check, another page or an incomplete screen
cannot establish that permission. Reading the row changes nothing.

```quint
pure def automaticStatus(s: Updates): str =
  if (s.permission == Supported) "Allowed" else if (s.permission == Starting) "Starting" else ""
```

### Allow automatic updates is offered only while the permission is required, and opens Android's setting

```quint
pure def canAllowAutomatic(s: Updates): bool = s.permission == Required

pure def allowAutomatic(s: Updates): Acted = { state: s, out: List(OpenInstallSettings) }
```

### Android's setting is opened only when the permission is required

```quint
pure def stepSettingsOpenOnlyWhenRequired(before: Updates, after: Updates, out: List[Effect]): bool =
  out.every(e => match e { | OpenInstallSettings => before.permission == Required | _ => true })
```

### Allow automatic updates can be offered beside an update

```quint
pure def sometimesPermissionRequired(s: Updates): bool = s.permission == Required and applies(s)
```

## Story: Settings rows

> As the owner, I want Settings to show the update rows plainly: the
> permission, the update to install, Check for updates, and what the last
> check found.

### Settings shows Install update with the offered version while an offer applies, and its label says when it is downloading

```quint
pure def installRowShown(s: Updates): bool = applies(s)

pure def downloading(s: Updates): bool = s.installing and not(s.automatic)

pure def installLabel(s: Updates): str = if (downloading(s)) "Downloading update" else "Install update"
```

### Check for updates says when it is checking

Only a check asked for in Settings changes its label; one Alpha started on
its own does not.

```quint
pure def checking(s: Updates): bool = s.check.status == R::Loading and s.asked

pure def checkLabel(s: Updates): str = if (checking(s)) "Checking for updates" else "Check for updates"
```

### After a check from Settings, the status row says what it found

After Install update, it says what came of the request. Android can
still ask for confirmation or accept a cancellation after taking the
request. Only a new reading of the installed version confirms an upgrade.
Settings flags a failed check, missing permission, an install that
could not start or a newer release signed for another build.

When native Settings loses contact with Core during installation, or Core
returns no valid answer about whether installation is pending, Settings
keeps watching the same installation while the page is visible. It cannot
start a second install on the strength of a missing answer. A refresh
holds Android confirmation until Core confirms the current request. A
cancelled or failed refresh leaves the owner free to try again.

```quint
pure def noteText(s: Updates): str =
  if (s.note == Ready) "A compatible update is ready below."
  else if (s.note == NothingNew and signedForAnotherBuild(s))
    "The update channel’s newer version is signed with a different key than this build of Alpha, so Android can’t install it here."
  else if (s.note == NothingNew) "No compatible update was offered."
  else if (s.note == CouldNotCheck) "Couldn’t check for updates. Try again."
  else if (s.note == Installing) "Update requested."
  else if (s.note == NoLongerOffered) "The update is no longer offered."
  else if (s.note == NeedsPermission) "Allow Alpha to install updates, then try again."
  else if (s.note == CouldNotStart) "The update couldn’t start. Try again."
  else ""

pure def signedForAnotherBuild(s: Updates): bool = not(applies(s)) and s.others > s.installed

pure def noteIsTrouble(s: Updates): bool =
  s.note == CouldNotCheck or s.note == NeedsPermission or s.note == CouldNotStart
    or (s.note == NothingNew and signedForAnotherBuild(s))
```

### Native Settings shows when no compatible Core update is offered

An explicit request from the signed Core app to open Alpha updates on
Android 15 or later starts one channel check when the destination becomes
active. Settings verifies the caller for each launch, including later
intents delivered to the same activity. A restored screen, ordinary visit
or unverified link only refreshes local status. A pending installation or
unavailable Core prevents another check. A check cannot start an install
or open the Android system updater.

Settings identifies the installed Core app separately from Android. A
current or available result requires the installed Core build and a live
reply from its update coordinator. When the connection drops or the build
changes, clear idle offers and results while preserving any installation
already in progress. A running APK needs no restart unless the coordinator
explicitly requests one. An offer alone establishes neither the uploaded
APK's signature nor readiness for automatic OS updates.

When Headless Core checks a complete channel response that has no well-formed
Core release for its signing root, Core answers without a selected offer and
native Settings reports "No compatible Core update offered" with no install
action instead of picking another flavor's release.

```quint
pure def coreSettingsHeadline(hasSelectedOffer: bool, upToDate: bool): str =
  if (hasSelectedOffer and not(upToDate)) "Update available"
  else if (hasSelectedOffer) "Alpha Core is up to date"
  else "No compatible Core update offered"

pure def lawMissingCoreOfferShowsNoCompatibleCoreUpdate(upToDate: bool): bool =
  coreSettingsHeadline(false, upToDate) == "No compatible Core update offered"
```

## Story: Ask Alpha about my version and updates

> As the owner, I want Alpha to tell me which version I am on and what its
> update channel last offered this phone, as Settings would show it.

### Each turn tells the agent the installed build and what the last check found: an update that installs here, nothing newer, a newer build signed with another key, a check that failed, or an install under way

What Alpha holds is told beside every turn
([Assistant context](../assistant/context.md), "A turn carries what the
phone reads of itself as it is sent: the battery, the volumes, the
appearance, the text size, the account signed in and Alpha's version and
update"), so the agent answers "Am I up to date?", "How do I install it?"
and "What version am I on?" from it, and an update signed with another key
is said to be one Android cannot install on this phone. When the latest check
failed, Alpha says so even if Settings still shows an offer saved earlier.
Before the first check nothing is said of an update.

```quint
type Finding = Unchecked | Installable | NothingNewer | OtherKey | CheckFailed | InstallingIt

pure def finding(s: Updates): Finding =
  if (s.installing) InstallingIt
  else if (s.checked == Missed) CheckFailed
  else if (applies(s)) Installable
  else if (signedForAnotherBuild(s)) OtherKey
  else if (s.checked == Fine) NothingNewer
  else Unchecked

pure def lawAnUpdateIsToldInstallableOnlyWhenItApplies(s: Updates): bool =
  finding(s) == Installable implies (applies(s) and installRowShown(s))

pure def lawAFailedLatestCheckIsTold(s: Updates): bool =
  (s.checked == Missed and not(s.installing)) implies finding(s) == CheckFailed
```

### What the simulator tries

```quint
pure def good(signer: int, version: int): Release =
  { variant: Launcher, signer: signer, version: version, digest: version, bytes: 1,
    https: true, credentials: false, url: 40, name: 4, notes: 0, versionName: "1.21", releaseNotes: "" }

pure val installedValues = Set(0, 1, 2, 3)
pure val signerValues = Set(1, 2)
pure val flavorValues = Set(LauncherApk, CoreApk, OtherApk)
pure val installedFlavorValues = Set(LauncherApk, CoreApk, OtherApk)
pure val archiveFlavorValues = Set(LauncherApk, CoreApk, OtherApk)
pure val flavorReleasesValues =
  Set(List({ flavor: LauncherApk, signer: 1, version: 2, wellFormed: true }, { flavor: CoreApk, signer: 1, version: 3, wellFormed: true }, { flavor: OtherApk, signer: 1, version: 4, wellFormed: true }))
    .union(Set(List({ flavor: LauncherApk, signer: 1, version: 2, wellFormed: true })))
    .union(Set(List({ flavor: CoreApk, signer: 2, version: 3, wellFormed: true })))
    .union(Set(List({ flavor: CoreApk, signer: 1, version: 3, wellFormed: false })))
pure val upToDateValues = Set(false, true)
pure val ticketValues = 1.to(20)
pure val nowValues = Set(0, 30000, 60000, 900000, 2000000)
pure val quiet: Activity = { ...unknownActivity, home: true, front: true, audio: true }
pure val activityValues =
  Set(quiet)
    .union(Set({ ...quiet, typing: true }))
    .union(Set({ ...quiet, call: true }))
    .union(Set({ ...quiet, dialog: true }))
    .union(Set({ ...quiet, front: false }))
    .union(Set({ ...quiet, recording: true }))
    .union(Set(unknownActivity))
pure val releaseValues = Set(good(1, 2)).union(Set({ ...good(1, 2), https: false })).union(Set(noRelease))
pure val manifestValues = Set(7, 8)
pure val feedValues =
  Set({ index: false, releases: List(good(1, 2)), manifest: 7 })
    .union(Set({ index: true, releases: List(good(1, 2), good(2, 3)), manifest: 8 }))
    .union(Set({ index: true, releases: List(
      good(1, 1), good(2, 1), good(3, 1), good(4, 1), good(5, 1), good(6, 1), good(7, 1), good(8, 1), good(9, 1),
      good(10, 1), good(11, 1), good(12, 1), good(13, 1), good(14, 1), good(15, 1), good(16, 1), good(17, 1)), manifest: 9 }))
pure val replyValues =
  Set(Withdrawn).union(Set(Unreadable))
    .union(Set(Answered({ index: false, releases: List(good(1, 2)), manifest: 7 })))
    .union(Set(Answered({ index: true, releases: List(good(1, 3), good(2, 4)), manifest: 8 })))
    .union(Set(Answered({ index: true, releases: List(good(1, 3), good(1, 3)), manifest: 9 })))
    .union(Set(Answered({ index: false, releases: List({ ...good(1, 4), https: false }), manifest: 10 })))
    .union(Set(Answered({ index: false, releases: List({ ...good(1, 4), variant: OtherVariant }), manifest: 11 })))
    .union(Set(Answered({ index: true, releases: List(), manifest: 12 })))
pure val quietBackground: BackgroundEnv = {
  sdk31Plus: true, booted30s: true, unlocked: true, screenOff: true,
  audioQuiet: true, inCall: false, capturing: false, silentEligible: true,
}
pure val eValues =
  Set(quietBackground)
    .union(Set({ ...quietBackground, sdk31Plus: false }))
    .union(Set({ ...quietBackground, booted30s: false }))
    .union(Set({ ...quietBackground, unlocked: false }))
    .union(Set({ ...quietBackground, screenOff: false }))
    .union(Set({ ...quietBackground, audioQuiet: false }))
    .union(Set({ ...quietBackground, inCall: true }))
    .union(Set({ ...quietBackground, capturing: true }))
    .union(Set({ ...quietBackground, silentEligible: false }))
pure val failuresValues = Set(0, 1, 2, 3, 4)
```
