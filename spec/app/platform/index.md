# Platform

Alpha's boundary with everything outside its page: the phone's plugins, the
resident agent that runs on the phone, the cloud, what the build allows, and
what the phone kept across a restart. Every area reaches the world only
through the services of `apps/app/src/platform/`, whose phone layer is
eliza's own client of each plugin, so the rules here hold for all of them.
What those clients and the phone's host decide is eliza's and is not stated
again here: how the agent service starts, restarts and stops the agent, and
holds its records for review after a storage failure; which routes, headers
and streams its channel admits; how its runtime client waits for a starting
agent, numbers its generations and reads a refusal; and how eliza's cloud
client reads the cloud's refusals.

- [Feed](./feed.md): a live feed of the agent's events for one screen
- [Adoption](./adoption.md): what the earlier Alpha kept, carried into the new stores

## Story: Reach the phone's native capabilities

> As the owner, I want every feature to use my phone's own capabilities
> where this build has them, and to say plainly where it does not, so that
> nothing pretends to work on a device that cannot do it.

### Alpha is the browser page off the phone, the Alpha image where the phone's host says so, and the launcher otherwise

While Ask Alpha or another window has input focus over a standalone
Android app, Notes, Workflows, Digests and Files Trash skip their
half-minute list reads. The next scheduled read can run when focus
returns. Only that schedule depends on window focus. The app still
responds to owner changes, real data changes and explicit refreshes.

On Android a registered telephony plugin is usable only when the phone's
host confirms image provisioning. The standalone communications apps ask
Core for that same decision. A missing or failed check leaves them
unavailable. A standalone app waits for the first decision before opening
the view or its call controls. A new provisioning check retires the old
controls immediately. Until the latest check succeeds, the assistant
can receive at most the fixed unavailable notice for that app. A late
answer to a superseded check cannot restore a control.

A page outside the phone's host registers nothing.

```quint
type Variant = Launcher | Image | Browser

pure def variantOf(onPhone: bool, telephony: bool, admitted: bool): Variant =
  if (not(onPhone)) Browser else if (telephony and admitted) Image else Launcher

pure def lawTheImageNeedsTelephonyAndAdmission(onPhone: bool, telephony: bool, admitted: bool): bool =
  (variantOf(onPhone, telephony, admitted) == Image) iff (onPhone and telephony and admitted)

pure def lawThePageOffThePhoneIsTheBrowser(telephony: bool, admitted: bool): bool =
  variantOf(false, telephony, admitted) == Browser
```

### A capability is offered only on a variant whose host registers its plugin

Only an admitted image offers Phone, Messages and Contacts. Registration
alone does not open them. Contacts also needs its own plugin. The other
phone capabilities depend on their respective plugins. The browser
page has none and reports that the phone capability is absent.

```quint
type Reach = AnyPhone | ImageOnly

pure def reachable(reach: Reach, build: Variant): bool = match reach {
  | AnyPhone => build != Browser
  | ImageOnly => build == Image
}

pure def lawImageCapabilitiesNeverReachTheLauncher(reach: Reach): bool =
  reachable(reach, Launcher) implies reach == AnyPhone

pure def lawTheBrowserReachesNoPlugin(reach: Reach): bool = not(reachable(reach, Browser))

pure def lawTheImageReachesEveryPlugin(reach: Reach): bool = reachable(reach, Image)
```

### On-device Safari co-pilot and Photo Graph stay gated to hosts that register their native plugins

A phone host admits Safari co-pilot or Photo Graph only when it runs as a
native phone host and registers that plugin; a browser page or a phone host
without that plugin treats the capability as absent.

```quint
pure def nativeExtensionAdmitted(onPhone: bool, pluginRegistered: bool): bool =
  onPhone and pluginRegistered

pure def lawBrowserNeverAdmitsNativeExtensions(pluginRegistered: bool): bool =
  not(nativeExtensionAdmitted(false, pluginRegistered))

pure def lawUnregisteredExtensionNeverAdmitted(onPhone: bool): bool =
  not(nativeExtensionAdmitted(onPhone, false))
```

## Story: Talk to the resident agent

> As the owner, I want my requests to go to the agent running on my phone,
> naming my phone as I asked, and to be told honestly whether a request
> that broke may still have reached it.

Inbox, Slack, Telegram, Signal, Wallet and Workflows wait for a verified
owner session before showing account data. If a connection is still
pending after five seconds in the foreground, the unlocked app retries
once. **Retry** replaces the connection and its status subscription without
repeating any request. If Alpha responds without a usable session,
**Open Alpha Settings** opens the signed Settings app for the owner to
review setup. It never signs in or changes a setting.

For these apps and Drive, signed Core can say **Sign in to Alpha** when
the unlocked phone uses Cloud and its local store confirms a settled
sign-out. The Settings button then opens Account. This hint grants no
session or access and carries no account details. A new status or a
lost connection replaces it. A timeout alone never implies sign-out.

### The agent hears the device headers a request names, on the phone as in a browser

A request or a streamed turn names the phone to the agent with eliza's
device headers and client id. Alpha hands every header a request names to
eliza's runtime client, which admits or refuses them by its own rule, and
on to the phone's agent plugin or the agent's address: none is dropped on
the way, so the agent on the phone and the one a browser reaches hear the
same request. A request whose headers eliza's client refuses is never sent.

```quint
type Way = ThroughThePhone | ThroughTheAddress

pure def headersHeard(named: bool, admitted: bool, way: Way): bool = named and admitted

pure def lawTheWayChangesNothingTheAgentHears(named: bool, admitted: bool): bool =
  headersHeard(named, admitted, ThroughThePhone) == headersHeard(named, admitted, ThroughTheAddress)

pure def lawARefusedHeaderIsNeverHeard(named: bool, way: Way): bool = not(headersHeard(named, false, way))
```

### A stream the phone ended before its first answer was never sent; one that broke after it may have reached the agent

The phone's agent plugin ends a stream as `failed`, with its channel's
code, only before it relays anything to the agent. Such a stream is a
request that never left Alpha. A stream that errs, is withdrawn or stops
once the agent's answer has begun has an outcome Alpha cannot know.

```quint
type Ending = Finished | Errored | Withdrawn | RefusedByThePhone
type Delivery = Delivered | NeverSent | MaybeSent

pure def deliveryOf(answered: bool, ending: Ending): Delivery =
  if (not(answered) and ending == RefusedByThePhone) NeverSent
  else if (answered and ending == Finished) Delivered
  else MaybeSent

pure def lawOnlyARefusalBeforeTheAnswerIsNeverSent(answered: bool, ending: Ending): bool =
  deliveryOf(answered, ending) == NeverSent iff (not(answered) and ending == RefusedByThePhone)

pure def lawABrokenAnswerIsNeverCalledDelivered(ending: Ending): bool =
  ending != Finished implies deliveryOf(true, ending) == MaybeSent
```

### A streamed answer the phone relays never grows past two mebibytes

A chunk that would take the body past the limit ends the stream as broken,
and the stream is withdrawn from the phone.

```quint
pure val bodyLimit = 2097152

pure def chunkTaken(held: int, bytes: int): bool = bytes >= 0 and held + bytes <= bodyLimit

pure val heldValues = Set(0, 1048576, 2097152)
pure val bytesValues = Set(-1, 0, 1, 1048576)

pure def lawTheBodyIsBounded(held: int, bytes: int): bool =
  (held >= 0 and chunkTaken(held, bytes)) implies (held + bytes >= 0 and held + bytes <= bodyLimit)
```

### A request or stream Alpha stops waiting for is withdrawn from the phone, and may still have reached the agent

Alpha stops waiting when the screen that asked goes, when the caller
withdraws, when a request is not answered in time, or when a stream says
nothing for longer than its listener allows. The phone is then asked to
abort the request or stream by the id Alpha gave it, and a stream's
listeners are removed, so nothing of it keeps running for a page that no
longer reads it. Whether or not its answer had begun, the agent may have
heard it: only the phone's refusal before the answer says a request never
left Alpha.

```quint
pure def lawAWithdrawnStreamMayHaveBeenSent(answered: bool): bool = deliveryOf(answered, Withdrawn) == MaybeSent

pure def lawAStreamThatErredMayHaveBeenSent(answered: bool): bool = deliveryOf(answered, Errored) == MaybeSent
```

### A failed view request is recorded by its step and a fingerprint of its id, never by its path or body

When the agent refuses a `POST` that claims a step on a screen, reports its
result, or prepares a view's navigation, Alpha's log says which of the
three it was and, where the body named a generated id, the first sixteen
hex digits of that id's SHA-256, so a failure can be matched with the
agent's own log. The path, the body and the id itself are never written.
Any other failed request is logged as before, with nothing of this.

```quint
type ViewStep = NotAView | ClaimStep | ResultStep | PrepareStep

pure def fingerprintWritten(kind: ViewStep, generatedId: bool, bodySmall: bool): bool =
  kind != NotAView and generatedId and bodySmall

pure def lawOnlyAViewStepIsFingerprinted(generatedId: bool, bodySmall: bool): bool =
  not(fingerprintWritten(NotAView, generatedId, bodySmall))

pure def lawAnIdNotGeneratedIsNeverWritten(kind: ViewStep, bodySmall: bool): bool =
  not(fingerprintWritten(kind, false, bodySmall))
```

### A route the phone's gate does not carry reads as the agent's own 404

eliza's route gate on the phone refuses a route the agent's pack does not
list before it reaches the agent (`RouteRefused`). Alpha reads that
refusal as the answer the agent itself gives in a browser for a route it
does not have, `404`, through eliza's agent client as through a plain
request, so an area tells an agent without that plugin from an unreachable
one. Such a request never left the phone, so what it asked is known not to
have been done. Every answer keeps the agent's own status.

```quint
pure val noRouteStatus = 404

pure def agentStatusOf(gateRefused: bool, status: int): int = if (gateRefused) noRouteStatus else status

pure def lawARefusedRouteReadsAs404(status: int): bool = agentStatusOf(true, status) == 404

pure def lawOtherwiseTheAgentsStatusStands(status: int): bool = agentStatusOf(false, status) == status
```

## Story: Be told when to try again

> As the owner, I want a request the agent or the cloud turned away for
> now to say how long to wait, and never to invent a wait it was not given.

### A refusal carries a wait only when the other side answered 429 with a whole number of seconds, at most a day

The wait is the `Retry-After` the cloud or the agent's address gave, or
the one eliza's runtime client read from the agent's refusal. Every other
refusal keeps only its status.

```quint
pure val maxWaitSeconds = 86400

pure def waitAdvised(status: int, given: bool, seconds: int): bool =
  status == 429 and given and seconds >= 0 and seconds <= maxWaitSeconds

pure val statusValues = Set(200, 401, 429, 503)
pure val secondsValues = Set(-1, 0, 30, 86401)

pure def lawAWaitIsAdvisedOnlyOn429(status: int, given: bool, seconds: int): bool =
  waitAdvised(status, given, seconds) implies status == 429

pure def lawAnAdvisedWaitIsWithinADay(status: int, given: bool, seconds: int): bool =
  waitAdvised(status, given, seconds) implies (seconds >= 0 and seconds <= maxWaitSeconds)

pure def lawAnUngivenWaitIsNeverAdvised(status: int, seconds: int): bool = not(waitAdvised(status, false, seconds))
```

### A refusal carries the time the other side named for its allowance to come back, and a reader takes it only while it lies ahead

The cloud names when an exhausted allowance resets as `resetAt`, an ISO
instant or epoch milliseconds, at the top of its refusal's body or under
its `error`. The refusal keeps it, in epoch milliseconds, so a reader can
say when the allowance is back even where no wait was given; the reader
takes it only while it lies after the time it was told.

```quint
pure def resetAhead(named: bool, resetAt: int, now: int): bool = named and resetAt > now

pure val resetAtValues = Set(0, 1000, 5000)

pure def lawAResetIsNeverInThePast(named: bool, resetAt: int, now: int): bool =
  resetAhead(named, resetAt, now) implies resetAt > now

pure def lawAnUnnamedResetIsNeverTaken(resetAt: int, now: int): bool = not(resetAhead(false, resetAt, now))
```

### Only a 2xx answer is the reply; every other status is a refusal

An answer of the agent or the cloud whose status is not 2xx is never read
as what was asked for: it is a refusal with its status, and the wait the
rule above admits.

```quint
pure def replied(status: int): bool = status >= 200 and status < 300

pure def lawA2xxIsTheReply(status: int): bool = replied(status) iff (status >= 200 and status <= 299)
```

## Story: Be told when I must sign in

> As the owner, I want a cloud request my phone holds back because I am
> signed out to say so, as the cloud itself would, so that Alpha asks me to
> sign in rather than calling the cloud unreachable.

### A cloud request the phone holds back for want of a sign-in reads as the cloud's own 401

The phone's cloud plugin holds the account's key and sends nothing for an
account that is signed out or must sign in again. Alpha reads that as the
cloud's 401, through eliza's cloud client as through a plain read, so an
area tells a signed-out owner from an unreachable cloud. Such a request
never left the phone, so what it asked is known not to have been done. Every
other answer keeps the cloud's own status.

```quint
pure val signInStatus = 401

pure def cloudStatusOf(heldForSignIn: bool, status: int): int = if (heldForSignIn) signInStatus else status

pure def lawAHoldForSignInReadsAs401(status: int): bool = cloudStatusOf(true, status) == 401

pure def lawOtherwiseTheCloudsStatusStands(status: int): bool = cloudStatusOf(false, status) == status
```

### A mail or calendar request the phone holds back for want of its mail lease reads as the cloud's own refusal of the device key there, never as a sign-out

A phone signed in before mail leases existed holds a key and no lease, so
its cloud plugin sends no mail or calendar request (eliza's
`mail-lease-upgrade-required`), and the owner is still signed in. Alpha
reads that as the answer the cloud gives the device key on a mail route,
`403` with reason `device_key_not_allowed`, through eliza's cloud client as
through a plain read, so an area tells a phone that needs one more sign-in
for mail from an owner who signed out, and forgets nothing it keeps. A
session-bound billing request held back for want of re-authentication
(eliza's `reauth-required` with an expected session credential) reads as
`428`, never as a sign-out. Such requests never left the phone.

```quint
type Hold = HeldForSignIn | HeldForMailLease | HeldForBillingReauth
type HeldAnswer = { status: int, reason: str }

pure val leaseRefusalStatus = 403
pure val leaseRefusalCode = "access_denied"
pure val leaseRefusalReason = "device_key_not_allowed"
pure val billingReauthStatus = 428

pure def heldAnswer(hold: Hold): HeldAnswer =
  if (hold == HeldForSignIn) { status: signInStatus, reason: "" }
  else if (hold == HeldForBillingReauth) { status: billingReauthStatus, reason: "" }
  else { status: leaseRefusalStatus, reason: leaseRefusalReason }

pure def lawAHoldForTheLeaseIsNeverASignOut(hold: Hold): bool =
  (hold == HeldForMailLease) implies (heldAnswer(hold).status != signInStatus and heldAnswer(hold).reason == leaseRefusalReason)

pure def lawAHoldForBillingReauthReadsAs428(hold: Hold): bool =
  (hold == HeldForBillingReauth) implies (heldAnswer(hold).status == billingReauthStatus and heldAnswer(hold).status != signInStatus)
```

### The owner's tap on a mail sign-in control starts the phone's one more sign-in for mail where the phone wants it, then reads again once

The controls are the ones Inbox already shows when it cannot read mail for
want of a sign-in, the mail lease included: Sign in and
Reconnect Gmail. A tap on one
first asks the phone for the sign-in that gives this phone its mail lease
(eliza's `upgradeMailLease`, a Google sign-in in the browser), which the
phone starts only for a phone signed in before mail leases existed, and
only because the owner tapped. Once the owner has signed in, the screen
reads again, once. If the owner cancels, or the sign-in ends without one,
the screen stays as it was and says nothing more. Where the phone wants no
such sign-in, the control does what it always did. The lease is the
phone's, so Calendar's Google row, which offers no control while it could
not check, reads Google again by itself the next time Calendar reads.

```quint
type MailSignIn = SignedInForMail | MailSignInEnded | MailSignInNotWanted
type AfterTap = ReadAgain | StayAsItWas | AsAlways

pure def afterMailSignIn(answer: MailSignIn): AfterTap = match answer {
  | SignedInForMail => ReadAgain
  | MailSignInEnded => StayAsItWas
  | MailSignInNotWanted => AsAlways
}

pure def lawOnlyASignInReadsAgain(answer: MailSignIn): bool = (afterMailSignIn(answer) == ReadAgain) iff (answer == SignedInForMail)

pure def lawAnEndedSignInLeavesTheScreenAsItWas(answer: MailSignIn): bool = (answer == MailSignInEnded) implies (afterMailSignIn(answer) == StayAsItWas)
```

## Story: Send while my phone has a network

> As the owner, I want a message to go out whenever Android says my phone
> is connected, even when the page thinks it is offline.

### A request is refused for want of a network only when Android confirms the app's network is down

The page's own offline hint is never trusted: where Android has said
nothing, the request goes out and its own answer says how it went. Android
says it by eliza's Wi-Fi plugin, whose read of the active network is online
when that network offers Internet, whatever kind it is. Only a request to
the cloud needs the network: the resident agent runs on the phone and is
reached without one. A cloud request refused for want of a network never
left the phone. A map tile does not ask Android first: a map asks for many
at once, and each tile's own answer says how it went.

```quint
type Net = NetUnknown | NetOnline | NetOffline

pure def refusedOffline(network: Net): bool = network == NetOffline

pure def lawOnlyAConfirmedOfflineRefuses(network: Net): bool = refusedOffline(network) iff network == NetOffline

pure def asksAndroidFirst(mapTile: bool): bool = not(mapTile)

pure def lawAMapTileNeverWaitsOnAndroid(network: Net): bool = asksAndroidFirst(true) == false
```

## Story: Know roughly where my phone is without GPS

> As the owner, I want Alpha to know roughly where my phone is when GPS has
> no fix, indoors or right after a restart, without asking a lookup service
> more often than my position can change.

### A network position is asked only when one is needed now, reused for fifteen minutes, and kept for an hour while the same networks are seen

Alpha's network location plugin looks the phone up once, from the Wi-Fi and
cell networks it sees, only when a caller needs a position now: a Maps
action, a locate card, the agent's warm-up. A position it found is given
again without asking for fifteen minutes. After that, while the position
is less than an hour old, the plugin is asked whether the networks it sees
are the ones that position was found from, and nothing is sent where they
are; the position then stands until it is an hour old. A lookup that failed
is not tried again for two minutes, and meanwhile the last position that
still stands is given. Where the phone has no such plugin, no position is
looked up.

```quint
pure val reuseFor = 900000
pure val standsFor = 3600000
pure val retryAfter = 120000

type Lookup = NoLookup | Reused | Waited | AskedIfUnchanged | Asked

pure def stands(known: bool, now: int, found: int): bool = known and now >= found and now - found <= standsFor

pure def lookupOf(plugin: bool, known: bool, fingerprinted: bool, now: int, found: int, checked: int, retryFrom: int): Lookup =
  if (not(plugin)) NoLookup
  else if (stands(known, now, found) and now - checked < reuseFor) Reused
  else if (now < retryFrom) Waited
  else if (stands(known, now, found) and fingerprinted) AskedIfUnchanged
  else Asked

pure val nowValues = Set(0, 60000, 900000, 3600001)
pure val foundValues = Set(0, 60000, 3600002)
pure val checkedValues = Set(0, 60000)
pure val retryFromValues = Set(0, 120000)

pure def lawNothingIsAskedWithinFifteenMinutes(known: bool, fingerprinted: bool, now: int, found: int, checked: int, retryFrom: int): bool =
  (stands(known, now, found) and now - checked < reuseFor) implies lookupOf(true, known, fingerprinted, now, found, checked, retryFrom) == Reused

pure def lawAFailedLookupWaitsTwoMinutes(known: bool, fingerprinted: bool, now: int, found: int, checked: int, retryFrom: int): bool =
  lookupOf(true, known, fingerprinted, now, found, checked, retryFrom) == Asked implies now >= retryFrom

pure def lawNoPluginNoLookup(known: bool, fingerprinted: bool, now: int, found: int, checked: int, retryFrom: int): bool =
  lookupOf(false, known, fingerprinted, now, found, checked, retryFrom) == NoLookup

pure def lawAPositionOverAnHourOldIsNeverReused(fingerprinted: bool, now: int, found: int, checked: int, retryFrom: int): bool =
  now - found > standsFor implies lookupOf(true, true, fingerprinted, now, found, checked, retryFrom) != Reused
```

### With too few networks seen, the plugin asks for the position of the phone's address alone, and that answer is never confirmed unchanged

Right after a restart Android may list no Wi-Fi yet and only cells the
lookup cannot use. The plugin then sends a request naming no network,
which the service answers from the request's address, at city level,
rather than refusing. Such an answer names no networks, so it has no
fingerprint: a later lookup asks afresh rather than whether it is
unchanged.

```quint
pure def confirmedUnchanged(fingerprint: str, seen: str): bool = fingerprint != "" and fingerprint == seen

pure val fingerprintValues = Set("", "a1", "b2")
pure val seenValues = Set("", "a1")

pure def lawAnAddressOnlyAnswerIsNeverConfirmed(seen: str): bool = not(confirmedUnchanged("", seen))

pure def lawOnlyTheSameNetworksConfirm(fingerprint: str, seen: str): bool =
  confirmedUnchanged(fingerprint, seen) implies fingerprint == seen
```

### A network position is taken only where it lies on the globe, has an accuracy, and is neither from the future nor over an hour old

Degrees are counted in millionths. An answer that breaks any of these is a
failed lookup.

```quint
pure def positionTaken(lat: int, lng: int, accuracy: int, taken: int, now: int): bool =
  lat >= -90000000 and lat <= 90000000 and lng >= -180000000 and lng <= 180000000
    and accuracy > 0 and taken <= now and now - taken <= standsFor

pure val latValues = Set(-90000001, 0, 51500000)
pure val lngValues = Set(-180000001, 0, 120000000)
pure val accuracyValues = Set(0, 25, 3000)
pure val takenValues = Set(0, 60000, 3600001)

pure def lawAFutureAnswerIsRefused(lat: int, lng: int, accuracy: int, now: int): bool =
  not(positionTaken(lat, lng, accuracy, now + 1, now))

pure def lawAnAnswerWithoutAccuracyIsRefused(lat: int, lng: int, taken: int, now: int): bool =
  not(positionTaken(lat, lng, 0, taken, now))
```

## Story: Come back to my phone where I left it

> As the owner, I want coming back to Alpha to refresh what I see once,
> and a screen I already left never to react to my return.

### Alpha hears it came back to the front once for each return, and a screen that has gone hears nothing more

Android may tell the page it shows more than once for one return. Only a
change from hidden to shown is a return, and only a change from shown to
hidden is leaving; a second word of the same is no news. A screen hears
the page's returns only while it is open: what it listened with goes with
it, and a word Android gives after that reaches nothing of it.

```quint
pure def news(wasShowing: bool, nowShowing: bool): bool = wasShowing != nowShowing

pure def lawASecondWordOfTheSameIsNoNews(showing: bool): bool = not(news(showing, showing))

pure def lawAReturnIsHeardOnlyFromHidden(wasShowing: bool): bool = news(wasShowing, true) iff not(wasShowing)
```

## Story: Hear what my agent tells me on my phone

> As the owner, I want what my agent tells me, such as a new Slack or
> Telegram message, a draft waiting for my approval, or what a workflow I
> scheduled or my check-in found, to reach my phone's notifications for the
> account I am signed in with, and tapping one to open what it is about.

### The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's

Before showing an agent notice in the Android shade, both builds check
the title and body together. For a verification code, credential, device
link or financial alert, the owner sees a generic update instead of either
field. Opening that update still requires the original account and tap.

The phone mounts eliza's projection of the agent's notices
(`NativeNotificationProjection`) for the account signed in, under a
fingerprint of that account. Signing out, another account signing in, or
the account's key expiring retires it: every notice it showed comes down,
and the next account's notices are shown only once that is done. The phone
keeps which account's notices may be up across restarts, so a start finds
and takes down what an account no longer signed in left. A step that fails,
taking notices down or showing them, is tried again at the next change of
account and each time Alpha comes to the front. With no account signed in,
nothing is shown. If the same account returns before the phone has taken
its earlier notices down, those notices must still come down. Until that
finishes the phone rejects taps and posts no new notices for that visit.

The account's place in the agent's inbox survives a restart. What the
phone may show belongs to one sign-in. Renewing the live key keeps that
sign-in, as does a restart. Signing in again starts a different one, even
for the same account. Before a cold tap can open, the sign-in the phone
saved must match. If that proof is missing or belongs to an older visit,
the phone takes the earlier notices down before publishing the next
visit. Even when the saved marker is missing, old receipts for the
current sign-in must come down before the phone can admit its taps.

If the phone cannot read who is signed in, it refuses access. Unless
that visit has expired, it keeps the marker and a waiting tap. A fresh
read can restore that same visit.
A sign-out callback asks for that read, so a late callback cannot clear
the replacement account. When a new key is announced, the phone checks
the deadline it armed for the previous version. A renewal announced
before that deadline keeps the notices, even if the timer runs late.
At or after the deadline, the phone retires the earlier visit's notices
before admitting taps, even when the same sign-in has already renewed.
An announcement for the same or an older version cannot end a newer one.
The phone remembers an observed expiry across restarts until the old
notices have come down. A broken notice feed reconnects even if the
agent stays ready and no app comes to the front.
A failed read, write or withdrawal is retried after 30 seconds, doubling
the delay on repeated failure up to 15 minutes. Recovery resets the delay.

```quint
pure val previousWaitValues = Set(0, 30, 60, 120, 240, 480, 900)

pure def noticeRetrySeconds(previousWait: int, recovered: bool): int =
  if (recovered) 0 else if (previousWait <= 0) 30 else if (previousWait >= 450) 900 else previousWait * 2

pure def lawNoticeRecoveryResetsTheNextRetry(previousWait: int): bool =
  noticeRetrySeconds(noticeRetrySeconds(previousWait, true), false) == 30

pure def lawNoticeRetryDoublesUpToFifteenMinutes(previousWait: int): bool =
  val seconds = noticeRetrySeconds(previousWait, false)
  (seconds <= 900 and (previousWait > 0 implies (seconds >= previousWait or seconds == 900))) and
    ((previousWait > 0 and previousWait * 2 <= 900) implies seconds == previousWait * 2)

pure def agentNoticesShownFor(shown: int, signedIn: int, retired: bool): int =
  if (signedIn == shown) shown else if (retired) signedIn else 0

pure def agentNoticeVisit(shown: int, signedIn: int, ended: bool, retired: bool): int =
  if (ended and not(retired)) 0 else agentNoticesShownFor(shown, signedIn, retired)

pure def coldNoticeIsCurrent(shown: int, signedIn: int, savedVisit: int, visit: int): bool =
  shown > 0 and shown == signedIn and savedVisit > 0 and savedVisit == visit

type AgentNoticeCustody = { kept: int, admit: bool }

pure def agentNoticeCustody(previous: int, observed: int, readable: bool, expired: int): AgentNoticeCustody =
  { kept: if (previous == expired) 0 else if (readable) observed else previous,
    admit: readable and observed > 0 and observed == previous and expired != observed }

pure def lawUnreadableCustodyPreservesButBlocks(previous: int, observed: int, expired: int): bool =
  previous != expired implies agentNoticeCustody(previous, observed, false, expired) == { kept: previous, admit: false }

pure def lawLateCallbackCannotEndANewerVisit(visit: int, expired: int): bool =
  visit > 0 and expired != visit implies agentNoticeCustody(visit, visit, true, expired).admit

pure def announcedExpiry(visit: int, version: int, replacement: int, remaining: int): int =
  if (replacement > version and remaining <= 0) visit else 0

pure def lawExpiredRenewalBlocksThePreviousTap(visit: int, version: int, remaining: int): bool =
  visit > 0 and remaining <= 0 implies
    not(agentNoticeCustody(visit, visit, true, announcedExpiry(visit, version, version + 1, remaining)).admit)

pure def lawEarlyRenewalOrStaleAnnouncementKeepsTheVisit(visit: int, version: int, replacement: int, remaining: int): bool =
  visit > 0 and (replacement <= version or remaining > 0) implies
    agentNoticeCustody(visit, visit, true, announcedExpiry(visit, version, replacement, remaining)).admit

pure def lawRestartRejectsAPreviousSignIn(owner: int, savedVisit: int, visit: int): bool =
  savedVisit != visit implies not(coldNoticeIsCurrent(owner, owner, savedVisit, visit))

pure def lawRestartKeepsACurrentTap(owner: int, visit: int): bool =
  owner > 0 and visit > 0 implies coldNoticeIsCurrent(owner, owner, visit, visit)

pure def lawReturningToTheSameAccountWaitsForRetirement(owner: int): bool =
  agentNoticeVisit(owner, owner, true, false) == 0

pure def lawRenewingALiveVisitKeepsItsNotices(owner: int): bool =
  agentNoticeVisit(owner, owner, false, false) == owner

pure def lawAgentNoticesShowOnlyTheAccountSignedIn(shown: int, signedIn: int, retired: bool): bool =
  agentNoticesShownFor(shown, signedIn, retired) == 0 or agentNoticesShownFor(shown, signedIn, retired) == signedIn

pure def lawAnotherAccountWaitsForTheRetirement(shown: int, signedIn: int): bool =
  signedIn != shown implies agentNoticesShownFor(shown, signedIn, false) == 0
```

### The phone shows only agent notices whose links the installed build can open

Both Classic and the split image admit a Slack conversation, thread or
draft, a Telegram chat or proposal, and the owner's chat with the agent
(eliza's `/chat` link, with the conversation and message when named).
The chat link is how a scheduled prompt's result and a check-in reach
the owner ([eliza's triggers](https://github.com/elizaOS/eliza/blob/develop/spec/agent/schedule/triggers.md),
"A run that stored a reply leaves the owner one notice that opens its
conversation").

The split image also admits the exact links `/reminders` and `/calendar`.
These open the respective native apps. A reminder category or group
without an accepted link does not create a second alert. Workflows
already shows its own approvals and results. Other links and notices
without a link stay out of the agent's projection.

```quint
type NoticeApp = NoticeForSlack | NoticeForTelegram | NoticeForAsk | NoticeForReminders | NoticeForCalendar | NoticeForNoApp

pure def showAgentPreview(admitted: bool, sensitive: bool): bool =
  admitted and not(sensitive)

pure def lawAgentPreviewRequiresSafeText(admitted: bool, sensitive: bool): bool =
  showAgentPreview(admitted, sensitive) iff (admitted and not(sensitive))

pure def agentNoticeShown(app: NoticeApp, split: bool): bool =
  app == NoticeForSlack or app == NoticeForTelegram or app == NoticeForAsk
    or (split and (app == NoticeForReminders or app == NoticeForCalendar))

pure def lawANoticeNoAppOpensIsNeverShown(app: NoticeApp, split: bool): bool =
  agentNoticeShown(app, split) iff (app != NoticeForNoApp
    and (split or (app != NoticeForReminders and app != NoticeForCalendar)))
```

### A tap opens what its notice is about only when the phone showed that notice for the account signed in now

eliza checks the tap before Alpha reads it: a notice the phone showed for
another account, or one whose tap was already spent, opens nothing. A tap
that passes names the app's view, and that app decides what it opens
([Slack](../slack/index.md), "Story: Open Slack from its notice";
[Telegram](../telegram/index.md), "Story: Open Telegram from its
notice"). A tap on a chat notice raises Ask Alpha in full and opens the
conversation the notice names, at the message it names, so a scheduled
prompt's result shows even while another chat was open
([chats](../assistant/chats.md), "A hit opens its conversation around its
message, and another conversation only while the turn and the composer are
free"). Alpha keeps only the newest tap until its app takes it.

```quint
pure def agentNoticeTapOpens(postedFor: int, signedIn: int, unspent: bool): bool = signedIn > 0 and postedFor == signedIn and unspent

pure def lawATapOpensOnlyForTheAccountSignedIn(postedFor: int, signedIn: int, unspent: bool): bool =
  agentNoticeTapOpens(postedFor, signedIn, unspent) implies (postedFor == signedIn and signedIn > 0)
```

## Story: Keep my phone's state across restarts

> As the owner, I want what each screen kept to be there after a restart,
> and a kept value Alpha can no longer read to be set aside rather than
> lost.

### A kept value that is no longer a state is set aside where nothing is held, and its machine starts afresh

A machine's state is kept under its spec's path and the version its area
raises when the state's shape changes. What is kept there and is no longer a
state, after such a change or a change of one of its rules, is copied aside
beside its key, into the first of its places for copies that holds nothing,
and the machine starts afresh, so one area's state never keeps Alpha from
opening. A copy waiting there is never written over: where every place is
taken, the value stays where it was and the machine runs in memory, as it
does where the store cannot be read at all. Erasing Alpha's data removes the
copies with the rest.

```quint
type Kept = KeptState | KeptUnreadable | KeptNothing

pure def setAside(kept: Kept, placeHeld: bool): bool = kept == KeptUnreadable and not(placeHeld)

pure def lawAHeldCopyIsNeverWrittenOver(kept: Kept): bool = not(setAside(kept, true))

pure def lawOnlyAnUnreadableValueIsSetAside(kept: Kept, placeHeld: bool): bool = setAside(kept, placeHeld) implies kept == KeptUnreadable
```

### A state kept in a shape an earlier build wrote is read in today's shape, with what the owner kept in it

A machine's state gains and loses fields while its version stays the same.
A state an earlier build kept is read with each field it lacks at the value
a fresh machine starts with, or at the value its record's own spec reads
from the rest of the state, and without each field the state no longer
has; nothing else in it changes, so the owner's choices in it are there
after the restart. Only a value that is still not a state after that is set
aside, as a value of a wrong kind always is.

```quint
type Written = InTodaysShape | InAnEarlierShape | NotAState

pure def keptAs(written: Written): Kept = if (written == NotAState) KeptUnreadable else KeptState

pure def lawAnEarlierShapeIsNeverSetAside(placeHeld: bool): bool = not(setAside(keptAs(InAnEarlierShape), placeHeld))

pure def lawAValueOfAWrongKindIsStillSetAside(placeHeld: bool): bool = setAside(keptAs(NotAState), placeHeld) iff not(placeHeld)
```

## Story: Ship only what this build allows

> As the owner, I want the phone I use to contain no test mocks, fixtures
> or developer tools, and a simulated action never to touch anything real.

### Mocks, fixtures and developer surfaces exist only when the build allows test mocks

A build made with `ELIZA_DEV_ALLOW_TEST_MOCKS=1` may load fixtures and the
fake world. The developer device controls also need the development
server, a page off the phone and the explicit `?tools=1` query; that query
alone admits nothing.

```quint
pure def fixturesAllowed(testMocks: bool): bool = testMocks

pure def toolsShown(testMocks: bool, devServer: bool, onPhone: bool, asked: bool): bool =
  testMocks and devServer and not(onPhone) and asked

pure def lawAProductionBuildLoadsNoFixture(devServer: bool, onPhone: bool, asked: bool): bool =
  not(fixturesAllowed(false)) and not(toolsShown(false, devServer, onPhone, asked))

pure def lawToolsNeverShowOnThePhone(testMocks: bool, devServer: bool, asked: bool): bool =
  not(toolsShown(testMocks, devServer, true, asked))
```

### A built page runs only its own scripts

The built page carries a Content-Security-Policy as the first element of
its head, so it covers every route the page serves: scripts and WebAssembly
only from the page's own origin, never an inline or evaluated script, no
plugin object and no base element. The development server is not held to
it.

```quint
pure def scriptRuns(ownOrigin: bool, inline: bool, evaluated: bool): bool = ownOrigin and not(inline) and not(evaluated)

pure def lawOnlyThePagesOwnScriptsRun(inline: bool, evaluated: bool): bool =
  (inline or evaluated) implies not(scriptRuns(true, inline, evaluated))

pure def lawAnotherOriginsScriptNeverRuns(inline: bool, evaluated: bool): bool = not(scriptRuns(false, inline, evaluated))
```

### A simulated action only ever changes simulated state

A fixture's call, message, payment or navigation changes the fixture and
nothing else; outside a test-mocks build there is no simulated state to
change.

```quint
type Acting = Simulated | ForReal

pure def actingOf(fixture: bool): Acting = if (fixture) Simulated else ForReal

pure def lawAFixtureNeverActsForReal(fixture: bool): bool = fixture implies actingOf(fixture) == Simulated

pure def lawSimulationNeedsTestMocks(testMocks: bool): bool = (actingOf(fixturesAllowed(testMocks)) == Simulated) implies testMocks
```

## Story: See my saved change on the page I have open

> As a developer of Alpha, I want a change I save to Alpha's code to reach
> the page the development server shows without reloading it, still on the
> screen I was on, with what I typed and where I was there, and with
> machines built from the code I saved. Building Android while I work
> keeps the same page open.

### Only the newest save's Alpha is drawn, once it is ready, and the one it replaces is let go after it

After each save the development server sends the page the new code, and the
page boots Alpha again beside the Alpha it shows, opening each screen that
Alpha had opened. The new Alpha is drawn in place of the one shown only
once its shell holds a state, its page has decided whether it mounts its
editors and those screens are open, and only if no later save has booted
another meanwhile; an Alpha a later save overtakes is let go without being
drawn. The Alpha it replaces is let go once the new one is drawn. The page
is never reloaded for a save, so a screen drawn by both keeps what it
holds, and every machine is the new code's, its kept state read back as a
restart reads it.

```quint
pure def drawnWhenReady(shown: int, newest: int, ready: int): int = if (ready == newest) ready else shown

pure def lawAnOvertakenAlphaIsNeverDrawn(shown: int, newest: int, ready: int): bool =
  ready != newest implies drawnWhenReady(shown, newest, ready) == shown

pure def lawTheNewestSaveIsDrawnOnceReady(shown: int, newest: int): bool = drawnWhenReady(shown, newest, newest) == newest
```
