# Signal

The owner's Signal account on the phone. The resident agent holds the linked
Signal session: on macOS Dev Mode it speaks Signal's protocol directly through
`@signalapp/libsignal-client`, and on Android 17 arm64 it speaks through
Headless Core's loopback `AlphaSignalBridge` over `org.signal:libsignal-android`
and `org.signal:libsignal-client` with a per-launch bearer token. The agent
reads and searches chats, raises notices and proposes outgoing sends for owner
review, and its `/api/signal/account/*` routes answer the phone's first-party
Signal app (`ai.alphacompute.signal`). This spec holds what the phone and the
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

### Signal says it is not on the phone while the agent answers that it has no Signal, instead of waiting for a link

An agent without Signal account routes answers status with HTTP 404. The phone
then says Signal is not on this phone yet and retries while Signal is open so
linking appears as soon as an agent with Signal answers.

```quint
pure def signalOffered(status: int): bool = status != 404
pure def lawSignalAbsentOnlyForNoRoute(status: int): bool = not(signalOffered(status)) implies status == 404
```

### The open chat is read again when its row in the list names a newer message than the chat shows

While Signal is open, refreshing the chat list compares each row's newest
message timestamp against the open chat's newest shown timestamp, reading the
open chat again only when a newer message arrived.

```quint
pure def signalChatBehind(listed: int, shown: int): bool = listed > shown
pure def lawSignalReadsAgainOnlyForNewer(listed: int, shown: int): bool = signalChatBehind(listed, shown) implies listed > shown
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

### The Android Signal bridge admits a request only from loopback with the matching per-launch bearer token

Headless Core binds `AlphaSignalBridge` strictly on `127.0.0.1` and passes a
fresh random bearer token to `AlphaLocalAgentRunner` for each launch. Any
non-loopback request or missing or mismatched token is refused.

```quint
pure def signalBridgeAdmits(loopback: bool, tokenMatch: bool): bool = loopback and tokenMatch
pure def lawSignalBridgeRequiresLoopbackAndToken(loopback: bool, tokenMatch: bool): bool =
  signalBridgeAdmits(loopback, tokenMatch) implies (loopback and tokenMatch)
```

### An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal

Agent actions (`SIGNAL_SEND_MESSAGE`) create a pending review proposal instead
of transmitting directly. Only an explicit owner approval of a pending proposal
dispatches the encrypted Signal message; declining or leaving it pending sends
nothing.

```quint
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
> on my phone, I want the onboarding hub to offer all three entry paths, every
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

```quint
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

### The onboarding hub shows create-account, link-device, and migrate paths whenever Signal is offered and not yet authenticated

Whenever the agent answers Signal status without HTTP 404 and the stage is not
`Authenticated`, the phone presents the onboarding hub with choices to create a
new account, link an existing account as a secondary device, or transfer and
restore an existing account.

```quint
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

The phone shares bounded Signal context with the integrated Ask Alpha panel and
assistant bridge only when the account is authenticated, the active Signal
surface is not sensitive, and the owner's privacy preferences allow
`SignalContext`.

```quint
pure def signalAlphaContextAllowed(authenticated: bool, sensitive: bool, privacyShareAllowed: bool): bool =
  authenticated and not(sensitive) and privacyShareAllowed
pure def lawSignalAlphaContextNeverLeaksSensitiveSurface(authenticated: bool, sensitive: bool, privacyShareAllowed: bool): bool =
  signalAlphaContextAllowed(authenticated, sensitive, privacyShareAllowed) implies (authenticated and not(sensitive) and privacyShareAllowed)
```

### The signed Signal activity offers the labels of its current ordinary view and keeps message changes behind review

With See screen on, Ask Alpha describes the mounted chat list or the current
ordinary conversation on the signed phone. It can fill **Search Signal**,
press **Search in chat**, and fill **Search messages in chat**
when the search is open. It can clear a visible search and switch to a
visible inactive chat filter without sharing counts. Typing and filling
use the same search request. After the owner reviews the exact request, it can
fill **Signal message** or **Add a caption (optional)**, or press **Back to
chats**, which can discard an unsent draft. Descriptions keep queries,
conversation details, draft text and attachments on the phone. During setup,
an unavailable view, a photo preview, a pending send review, or while the
conversation's history loads or shows a verification thread, no controls are offered.
Syncing from the phone, sending, approving a proposal, unlinking, choosing
attachments and AI reply generation use Signal's own owner controls.

```quint
pure def signalScreenAvailable(authenticated: bool, withheld: bool, signedCurrent: bool): bool =
  authenticated and not(withheld) and signedCurrent
pure def signalScreenControlAllowed(available: bool, kind: str, reviewed: bool): bool =
  available and (kind == "search" or kind == "refresh" or (reviewed and (kind == "draft" or kind == "back")))
pure def lawSignalScreenActionsPreserveOwnerReview(available: bool, kind: str, reviewed: bool): bool =
  signalScreenControlAllowed(available, kind, reviewed) implies
    (available and (kind == "search" or kind == "refresh" or reviewed) and kind != "send")
```
