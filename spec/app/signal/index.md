# Signal

The owner's Signal account on the phone. The resident agent holds the linked
Signal session: on macOS Dev Mode it speaks Signal's protocol directly through
`@signalapp/libsignal-client`, and on Android 17 arm64 it speaks through
Headless Core's loopback `AlphaSignalBridge` over `org.signal:libsignal-android`
and `org.signal:libsignal-client` with a per-launch bearer token. The agent
reads and searches chats, raises notices and proposes outgoing sends for owner
review, and its `/api/signal/account/*` routes answer the phone's first-party
split Signal app (`ai.alphacompute.native.signal`). This spec holds what the phone and the
local bridge decide.

## Story: Link and use my Signal account on my phone

> As the owner, I want to link my Signal account once by scanning a device-link
> QR code from my primary Signal phone, then read and search my chats and see
> newest messages as they arrive while my agent holds the linked session.

### The chats show only while the agent says the account is linked, and linking shows otherwise

When the account is not authenticated, Signal shows its sensitive onboarding
and linking surfaces so no ambient screen context leaves the phone. Chats,
timelines, search and composer show only once the agent reports the account
authenticated (`Authenticated`).

```quint
pure def signalShowsChats(stage: str): bool = stage == "Authenticated"
pure def lawSignalChatsNeedTheLink(stage: str): bool = signalShowsChats(stage) implies stage == "Authenticated"
```

In standalone Signal, a screen reader's **Show message actions** opens the
same menu as a long press on that message. A regular tap leaves the menu
closed. Deleted messages offer neither action. In a chat search, tapping a
match or choosing **Return to conversation** leaves the search. Only a
long press on a match with text offers **Copy message**.

### The split composer requires message text even when sending attachments

The native composer asks for a caption before sending an attachment.
It checks that the text contains a nonblank character and fits in 4,096
UTF-16 code units before uploading anything. The same text limit applies
when sending without an attachment. Before sending media the phone checks
that the chat is accepted, the owner may post and any key change has been
reviewed. It checks again after uploading. Voice notes retain their audio
type. A recording that ends after leaving the thread cannot send.

```quint
pure def signalComposerReady(nonblank: bool, units: int): bool =
  nonblank and units > 0 and units <= 4096
pure def lawSignalSendNeedsBoundedText(nonblank: bool, units: int): bool =
  signalComposerReady(nonblank, units) implies (nonblank and units >= 1 and units <= 4096)
```

### A recorded voice message waits for review and a caption in the split app

Recording starts only from a writable chat in the foreground. Granting
microphone access leaves the microphone off until the owner taps Voice
again. A pending reply, edit, upload or attachment prevents a new recording.
Leaving the activity, switching chats or accounts, or revoking permission
discards an unfinished recording and closes its preview.

The phone records up to 90 seconds. Stop opens a review with Play, Attach
and Cancel. Attach is unavailable during playback. It adds a voice note
to this chat's composer without sending. Only an explicit Send with a
valid caption can dispatch it. Cancel and recording errors send nothing.

```quint
pure def signalVoiceMayStart(currentVisit: bool, permitted: bool, ready: bool, tapped: bool): bool =
  currentVisit and permitted and ready and tapped
pure def signalVoiceMayAttach(currentVisit: bool, permitted: bool, ready: bool, stage: str, playing: bool): bool =
  currentVisit and permitted and ready and stage == "Review" and not(playing)
pure def lawSignalNoImplicitRecording(currentVisit: bool, permitted: bool, ready: bool, tapped: bool): bool =
  (not(currentVisit) or not(permitted) or not(ready) or not(tapped)) implies
    not(signalVoiceMayStart(currentVisit, permitted, ready, tapped))
pure def lawSignalNoLateVoiceAttachment(currentVisit: bool, permitted: bool, ready: bool, stage: str, playing: bool): bool =
  signalVoiceMayAttach(currentVisit, permitted, ready, stage, playing) implies
    (currentVisit and permitted and ready and stage == "Review" and not(playing))
```

### Signal says it is not on the phone while the agent answers that it has no Signal, instead of waiting for a link

An agent without Signal account routes answers status with HTTP 404. The phone
then says Signal is not on this phone yet and retries while Signal is open so
linking appears as soon as an agent with Signal answers.

```quint
pure def signalOffered(status: int): bool = status != 404
pure def lawSignalAbsentOnlyForNoRoute(status: int): bool = not(signalOffered(status)) implies status == 404
```

### Listed chats order pinned chats first and then newest message sent first

In the chat list (including **All**), active pinned chats appear above unpinned
chats. Within each group, conversations are ordered by their newest message
timestamp descending so the most recently sent or received message sits at the
top. Chats without local messages keep their relative order below chats with
messages.

```quint
pure def signalChatBefore(pinnedA: bool, archivedA: bool, lastAtA: int, pinnedB: bool, archivedB: bool, lastAtB: int): bool = {
  val pinA = pinnedA and not(archivedA)
  val pinB = pinnedB and not(archivedB)
  if (pinA != pinB) pinA
  else lastAtA > lastAtB
}
pure def lawSignalChatsOrderPinnedThenNewest(pinnedA: bool, archivedA: bool, lastAtA: int, pinnedB: bool, archivedB: bool, lastAtB: int): bool =
  ((pinnedA and not(archivedA)) == (pinnedB and not(archivedB)) and lastAtA > lastAtB) implies
    signalChatBefore(pinnedA, archivedA, lastAtA, pinnedB, archivedB, lastAtB)
```

### The open chat is read again when its row in the list names a newer message than the chat shows

While Signal is open, refreshing the chat list compares each row's newest
message timestamp against the open chat's newest shown timestamp. By that
comparison, the open chat is read again only when a newer message arrived.
Reading it again reads its newest page and the older pages the owner had
loaded; if one of those fails to load, the chat is read again with the next
refresh.

The native app also reads the open chat again after each confirmed send, and on
each refresh while its last read failed, its accepted row still counts unread
messages, or the chosen filter leaves its row out of the list. A message sent
just before the owner's own can arrive after it, and a chat opened from search
need not match the filter.

```quint
pure def signalChatBehind(listed: int, shown: int): bool = listed > shown
pure def lawSignalReadsAgainOnlyForNewer(listed: int, shown: int): bool = signalChatBehind(listed, shown) implies listed > shown
```

### Marking through the displayed message leaves later arrivals unread

**Mark listed chats read** acts on the unread, accepted chats in the
current list. For each, use the positive message ID from that chat's
displayed preview. Leave a chat without such a preview alone and tell
the owner if any marks could not be made. After an account change,
skip queued marks and discard the old result.

The Android bridge marks incoming messages through the requested
timestamp, inclusive. It accepts a positive timestamp or a list preview
for that same chat. A missing, invalid or mismatched cutoff changes
nothing. The reply identifies the chat and cutoff and counts both the messages
newly marked and the unread messages left by that same update. Repeating
a request without new arrivals marks nothing more. Sending a read
receipt to the other person remains subject to the owner's privacy choice.

```quint
pure def signalMayMarkListed(sameChat: bool, message: int): bool =
  sameChat and message > 0

pure def lawSignalMarkNeedsMatchingPreview(sameChat: bool, message: int): bool =
  (not(sameChat) or message <= 0) implies not(signalMayMarkListed(sameChat, message))

pure def signalStillUnread(unread: bool, received: int, through: int): bool =
  unread and (through <= 0 or received > through)

pure def lawSignalReadKeepsLaterMessages(unread: bool, received: int, through: int): bool =
  (through <= 0 or received > through) implies (signalStillUnread(unread, received, through) == unread)

pure def lawSignalReadClearsThroughOnce(unread: bool, received: int, through: int): bool = {
  val left = signalStillUnread(unread, received, through)
  ((through > 0 and received <= through) implies not(left)) and
    (signalStillUnread(left, received, through) == left)
}
```

### A search goes to the agent once typing pauses, and clearing it shows the chats at once

Signal waits for the [typing pause](../../kit/read.md) before querying the
agent for matches, and runs only the newest typed query. Clearing the search
shows the unfiltered chat list immediately with zero wait.

```quint
import read as R from "../../kit/read"

pure def signalSearchWait(query: str): int = if (query == "") 0 else R::typingPause

pure def signalSearchGoesOut(typed: int, newest: int): bool = typed == newest

pure def lawSignalSearchWaitsForTypingOnlyWhenTyped(query: str): bool =
  (query == "" implies signalSearchWait(query) == 0) and (query != "" implies signalSearchWait(query) == R::typingPause)
```

## Story: Protect the local Signal bridge and agent send proposals

> As the owner, I want the Android `libsignal` loopback bridge to accept only
> authenticated local requests from my resident agent, and I want every
> agent-proposed Signal message to wait for my explicit approval before sending.
> When I switch Alpha accounts, my linked chats stay with the account that
> linked them, even when another agent starts immediately.

### The Android Signal bridge admits a request only from loopback with the matching per-launch bearer token

Headless Core binds `AlphaSignalBridge` strictly on `127.0.0.1` and passes a
fresh random bearer token to `AlphaLocalAgentRunner` for each launch. Any
non-loopback request or missing or mismatched token is refused. Each
resident launch also checks that the same unlocked Android user and
Alpha owner still hold the session. Changing identity or retiring a launch
withdraws access. A late response from the previous launch is discarded.

Each owner scope has a separate encrypted store and a separate Android
Keystore key. The phone leaves an older store without a verified owner
intact and requests a fresh link before showing chats. On this bridge a
successful sign-out requires confirmation that the current launch cleared
its linked account. A late linking callback cannot undo the sign-out.

```quint
pure def signalBridgeAdmits(loopback: bool, tokenMatch: bool, currentOwner: bool, liveLaunch: bool): bool =
  loopback and tokenMatch and currentOwner and liveLaunch

pure def lawSignalBridgeRequiresLoopbackAndToken(loopback: bool, tokenMatch: bool, currentOwner: bool, liveLaunch: bool): bool =
  signalBridgeAdmits(loopback, tokenMatch, currentOwner, liveLaunch) implies (loopback and tokenMatch)

pure def lawSignalRetiredLaunchLosesAccess(currentOwner: bool, liveLaunch: bool): bool =
  (not(currentOwner) or not(liveLaunch)) implies not(signalBridgeAdmits(true, true, currentOwner, liveLaunch))
```

### An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal

Agent actions (`SIGNAL_SEND_MESSAGE`) create a pending review proposal instead
of transmitting directly. Only an explicit owner approval of a pending proposal
dispatches the encrypted Signal message. Declining or leaving it pending
sends nothing. An answer belongs to the proposal that was displayed.
A replacement or a second tap while an answer is in flight cannot
submit that answer again. Only a matching proposal id and an explicit
`Delivered` for approval or `NotDelivered` for decline confirm the
decision. A stale or uncertain receipt leaves the outcome unconfirmed.
Editing a proposed message opens its chat with the proposed text and
leaves the proposal pending. The owner can still decline or approve it.
After rotation or a visit to another app, Signal verifies the linked
identity again before showing chats or suppressing a foreground notice.

```quint
pure def signalMayAnswer(currentProposal: bool, inFlight: bool): bool = currentProposal and not(inFlight)
pure def signalAnswerConfirmed(sameId: bool, approved: bool, told: str): bool =
  sameId and (if (approved) told == "Delivered" else told == "NotDelivered")
pure def lawSignalRejectsLateApproval(currentProposal: bool, inFlight: bool): bool =
  (not(currentProposal) or inFlight) implies not(signalMayAnswer(currentProposal, inFlight))
pure def lawSignalDecisionNeedsReceipt(sameId: bool, approved: bool, told: str): bool =
  signalAnswerConfirmed(sameId, approved, told) implies
    (sameId and (told == "Delivered" or told == "NotDelivered") and ((told == "Delivered") == approved))

pure def signalProposalDispatches(pending: bool, ownerApproved: bool): bool = pending and ownerApproved
pure def lawSignalSendNeverAutoDispatches(pending: bool, ownerApproved: bool): bool =
  signalProposalDispatches(pending, ownerApproved) implies (pending and ownerApproved)
```

## Story: Open Signal from its notice

> As the owner, when I tap a Signal notice I want Signal to open on the chat
> it is about, or on the chat list where my agent's send proposal waits.

### A Signal notice opens its chat while the account is linked and the list holds the chat; any other opens the chats, above which the agent's proposal waits

```quint
type SignalNoticeOpens = SignalOpensChats | SignalOpensChat
pure def signalNoticeOpens(signedIn: bool, chat: bool, listed: bool): SignalNoticeOpens =
  if (signedIn and chat and listed) SignalOpensChat else SignalOpensChats
pure def lawSignalNoticeOpensOnlyAListedChat(signedIn: bool, chat: bool, listed: bool): bool =
  signalNoticeOpens(signedIn, chat, listed) == SignalOpensChat implies (signedIn and chat and listed)
```

## Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone

> As the owner, when I create a new Signal account, link a secondary or
> companion device, transfer or restore an account, or inspect a safety number
> on my phone, I want to see the paths supported by this device, every
> sensitive surface to stay shielded from ambient screen capture, and companion
> device linking to appear only when this phone is my primary Signal device.

### Any unauthenticated onboarding, safety-number, companion-linking, or migration surface is marked sensitive and withholds ambient context

Whenever the Signal account is not yet authenticated (onboarding hub, phone
registration, CAPTCHA handoff, SMS or voice verification, profile and PIN setup,
secondary QR linking, or migration via PIN, device transfer or encrypted backup),
or whenever an authenticated owner is inspecting a safety number, linking a
companion device, or running a migration or transfer sheet, the phone marks the
surface with `data-alpha-sensitive="true"` and withholds ambient Signal context
from `MessagingBridge`.

The safety sheet compares 60 digits from the two Signal identity keys.
Only the open review for the current owner, chat and unchanged key pair
can mark a contact verified. An unavailable identity, a code calculated
from account names, or a QR payload that disagrees with the digits cannot
authorize verification. A changed key requires a fresh comparison.

```quint
pure def signalMayVerifyIdentity(reviewOpen: bool, currentIdentity: bool, matchingFingerprint: bool): bool =
  reviewOpen and currentIdentity and matchingFingerprint
pure def lawSignalIdentityRequiresReview(reviewOpen: bool, currentIdentity: bool, matchingFingerprint: bool): bool =
  signalMayVerifyIdentity(reviewOpen, currentIdentity, matchingFingerprint) implies
    (reviewOpen and currentIdentity and matchingFingerprint)

pure def signalSensitiveSurface(stage: str, viewingSafety: bool, linkingCompanion: bool, migrating: bool): bool =
  stage != "Authenticated" or viewingSafety or linkingCompanion or migrating
pure def lawSignalUnauthenticatedSurfaceIsAlwaysSensitive(stage: str, viewingSafety: bool, linkingCompanion: bool, migrating: bool): bool =
  stage != "Authenticated" implies signalSensitiveSurface(stage, viewingSafety, linkingCompanion, migrating)
pure def lawSignalSensitiveSurfaceShieldsSecrets(stage: str, viewingSafety: bool, linkingCompanion: bool, migrating: bool): bool =
  (viewingSafety or linkingCompanion or migrating) implies signalSensitiveSurface(stage, viewingSafety, linkingCompanion, migrating)
```

### Only a primary authenticated Signal device offers companion device linking on the phone

Linking a secondary companion device (`sgnl://linkdevice?...`) is available only
when the agent reports the Signal account authenticated in `PrimaryDevice` mode.
A phone running in `LinkedDevice` mode or signed out never offers companion
device linking.

```quint
pure def signalPrimaryCanLinkCompanion(stage: str, mode: str): bool =
  stage == "Authenticated" and mode == "PrimaryDevice"
pure def lawSignalLinkedDeviceNeverOffersCompanionLink(stage: str, mode: str): bool =
  signalPrimaryCanLinkCompanion(stage, mode) implies (stage == "Authenticated" and mode == "PrimaryDevice")
```

### The onboarding hub offers linking and shows which setup paths the current provider supports

Whenever the agent answers Signal status without HTTP 404 and the stage is not
`Authenticated`, the phone offers to link an existing account. The local
Android bridge supports linking from a primary phone. It cannot register a
new primary account or transfer or restore one, so those options stay
unavailable. A provider that supports them may also offer those paths.
A device transfer can be confirmed only while the current provider is
waiting for a match and both devices display the same six-digit code.
A missing code has no substitute. Cancel remains available.

```quint
pure def signalTransferMayMatch(pending: bool, validCode: bool, sameDisplay: bool): bool =
  pending and validCode and sameDisplay
pure def lawSignalTransferNeedsCurrentCode(pending: bool, validCode: bool, sameDisplay: bool): bool =
  (not(pending) or not(validCode) or not(sameDisplay)) implies
    not(signalTransferMayMatch(pending, validCode, sameDisplay))

pure def signalShowsOnboardingHub(status: int, stage: str): bool =
  signalOffered(status) and not(signalShowsChats(stage))
pure def lawSignalOnboardingHubNeedsOfferAndNotAuthenticated(status: int, stage: str): bool =
  signalShowsOnboardingHub(status, stage) implies (status != 404 and stage != "Authenticated")
```

## Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views

> As the owner, I want to talk to Ask Alpha from my Signal chats list or an open
> thread so Alpha can summarize unread messages, search chats, or draft replies
> for my review, while withholding Signal context whenever I am on a sensitive
> view or have disallowed Signal context sharing.

### Ask Alpha receives Signal context only when authenticated, not on a sensitive surface, and Signal sharing is allowed

The phone shares bounded Signal context with Ask Alpha only when the account is
authenticated, the active Signal surface is not sensitive, and the owner's
privacy preferences allow `SignalContext`. Because Ask Alpha is already present
in the bottom bar, Signal does not place a redundant Ask Alpha icon in its top
bar or its `...` overflow menu. With sharing off the bridge retains no Signal
message excerpts. An account change clears the embedded conversation, preview,
drafts, pending reviews and attachments before loading the next account.

```quint
pure def signalAlphaContextAllowed(authenticated: bool, sensitive: bool, privacyShareAllowed: bool): bool =
  authenticated and not(sensitive) and privacyShareAllowed
pure def lawSignalAlphaContextNeverLeaksSensitiveSurface(authenticated: bool, sensitive: bool, privacyShareAllowed: bool): bool =
  signalAlphaContextAllowed(authenticated, sensitive, privacyShareAllowed) implies (authenticated and not(sensitive) and privacyShareAllowed)
```

### The signed Signal activity offers the labels of its current ordinary view and keeps message changes behind review

With See screen on, Ask Alpha describes the mounted chat list or the current
ordinary conversation on the signed phone. It can fill **Search Signal**,
press **Search in chat** and fill **Search messages in chat**
when the search is open. It can clear a visible search and switch to a
visible inactive chat filter without sharing counts. Typing and filling
use the same search request. After the owner reviews the exact request, it can
fill **Signal message** or **Add a caption to send**. An attachment needs a
caption before the owner can send it. Ask Alpha can press **Back to chats**
after review when the composer is empty or contains only an untouched
prefill. An edited draft or pending attachment keeps Back out of the
offer. Descriptions keep queries, conversation details, draft text and
attachments on the phone. During setup,
an unavailable view, a photo preview, a pending send review, or while the
conversation's history loads or shows a verification thread, no controls are offered.
Syncing from the phone, sending, approving a proposal, unlinking, choosing
attachments and AI reply generation use Signal's own owner controls.

Reply quotes keep the quoted text and hide raw Signal service IDs.
For an incoming group message without a name, the signed app can use a
direct chat title already in its current list when the linked phone
confirms that exactly one direct chat has that sender ID and title.
A stale list, changed identity or ambiguous match keeps the fallback.
Names stay local to this presentation. Stored messages do not change.

When a new link loses its connection before the initial sync request,
an empty account can retry on reconnect. The retry belongs to the same
link, respects the 15-second limit and stops after confirmed dispatch
or unlinking.

**Sync from phone** is a manual request on a linked device. The broker
requires the same active owner, session and connection. It limits requests
to one attempt every 15 seconds. Acceptance confirms dispatch of requests
for contacts, configuration and the blocked list. Signal reserves the old
groups request type. Older incoming group records remain readable. Phone
sync does not transfer conversation history.

Within one bounded contact sync, complementary rows for one unambiguous
Signal account ID may supply the inbox position, name and photo. A phone
number alone cannot supply fields for that ID. Conflicting bindings and
conflicting labels or pictures must not choose a winner by row order.
Service IDs are never names. A later sync can remove a contact photo.

A missing group context means a direct message. An invalid or repeated
group context must be rejected before routing received messages, edits
or linked-device copies. A read mirrored from a linked device may mark
only the thread containing the unique incoming message for that sender
and timestamp. Missing or ambiguous targets leave every thread alone.

On a primary device or when the host lacks this route, Signal refreshes
local chats and explains that phone sync is unavailable. A response from
a retired account or chat visit cannot change the current view.

```quint
pure def signalScreenAvailable(authenticated: bool, withheld: bool, signedCurrent: bool): bool =
  authenticated and not(withheld) and signedCurrent
pure def signalScreenControlAllowed(available: bool, kind: str, reviewed: bool): bool =
  available and (kind == "search" or kind == "filter"
    or (reviewed and (kind == "draft" or kind == "back")))
pure def lawSignalScreenActionsPreserveOwnerReview(available: bool, kind: str, reviewed: bool): bool =
  signalScreenControlAllowed(available, kind, reviewed) implies
    (available and (kind == "search" or kind == "filter" or reviewed)
      and kind != "send" and kind != "sync")
pure def lawSignalWithheldViewsHaveNoControls(kind: str, reviewed: bool, authenticated: bool, signedCurrent: bool): bool =
  not(signalScreenControlAllowed(signalScreenAvailable(authenticated, true, signedCurrent), kind, reviewed))
```
