# Slack

The owner's Slack workspaces on the phone. The agent holds each account:
eliza's `@elizaos/plugin-slack` signs it in, keeps it sealed under the
agent's state, counts what is unread, raises notices and drafts what the
agent would post, and its routes answer the phone (`spec/slack/` in
eliza). The phone shows them through eliza's Slack client and screen
machine (`@elizaos/plugin-slack-client`), in Alpha's look: the
workspaces, the sections of conversations and a search of them, a
conversation and its thread, the owner's own messages, a new direct
message, and the drafts that wait for the owner's approval. This spec
holds only what the phone decides beyond them.

## Story: Connect a Slack workspace from my phone

> As the owner, I want to connect a Slack workspace by approving Alpha in
> Slack in my phone's browser, and come back to it signed in.

### The phone hands the agent only the return of the sign-in the agent started, and only one that carries a code

The agent starts each sign-in and names its state. The standalone Slack
build asks for its own return path. The launcher uses the default. The
phone opens Slack's consent in the system browser through `AlphaSlackOAuth`
and hands the agent the code with the state of the sign-in it is still
waiting for. A matching denial or failure shows that sign-in failed.
The screen offers to stop waiting and lets the owner connect again. A late
browser return from an abandoned attempt starts no exchange. An exchange
already sent to the agent can finish, and its late reply does not refresh
the sign-in screen.

```quint
pure def slackHandsBack(ticket: int, activeTicket: int, started: str, returned: str, code: str): bool =
  ticket == activeTicket and started != "" and returned == started and code != ""
pure def lawSlackHandsBackOnlyItsOwnSignIn(ticket: int, activeTicket: int, started: str, returned: str, code: str): bool =
  slackHandsBack(ticket, activeTicket, started, returned, code) implies
    (ticket == activeTicket and returned == started and started != "" and code != "")
```

### Android brings the owner back to the Slack surface that opened consent

On a browser with Auth Tab support, Alpha opens Slack's consent in an Auth
Tab. The tab closes and returns control on Slack's callback. Closing it
without consent settles the attempt that opened it. Other browsers open
consent in a regular browser tab. Their return link brings the initiating
Alpha app to the foreground once the pending attempt accepts it. The
launcher and standalone app have separate return paths. Canceling from
Alpha retires the screen's attempt and sends that same state to retire the
native request. A delayed acknowledgment leaves any new attempt alone.
Both delivery channels require the pending route, one matching state and
either one code or one provider error. A matching return consumes the
pending attempt.
A duplicate, an unrelated Android intent or a dismissal from an older tab
cannot settle another attempt.

```quint
type SlackBrowserSurface = SlackLauncher | SlackStandalone | UnknownSlackSurface
type SlackConsentBrowser = SlackAuthTab | SlackSystemBrowser
type SlackReturnAnswer = SlackCode | SlackDenial | InvalidSlackAnswer
type SlackBrowserPending = { awaiting: bool, surface: SlackBrowserSurface, browser: SlackConsentBrowser, nonce: str }
type SlackBrowserReturn = { surface: SlackBrowserSurface, nonce: str, singleState: bool, answer: SlackReturnAnswer }

pure val pendingValues = Set(
  { awaiting: true, surface: SlackLauncher, browser: SlackAuthTab, nonce: "launcher" },
  { awaiting: true, surface: SlackStandalone, browser: SlackSystemBrowser, nonce: "standalone" },
  { awaiting: false, surface: SlackLauncher, browser: SlackAuthTab, nonce: "launcher" },
)

pure val responseValues = Set(
  { surface: SlackLauncher, nonce: "launcher", singleState: true, answer: SlackCode },
  { surface: SlackLauncher, nonce: "launcher", singleState: false, answer: SlackCode },
  { surface: SlackLauncher, nonce: "retired", singleState: true, answer: SlackCode },
  { surface: SlackStandalone, nonce: "standalone", singleState: true, answer: SlackDenial },
  { surface: SlackStandalone, nonce: "standalone", singleState: true, answer: InvalidSlackAnswer },
  { surface: UnknownSlackSurface, nonce: "launcher", singleState: true, answer: SlackCode },
)

pure def slackBrowserTakes(pending: SlackBrowserPending, response: SlackBrowserReturn): bool =
  pending.awaiting and pending.surface != UnknownSlackSurface and pending.surface == response.surface
    and pending.nonce != "" and response.singleState and pending.nonce == response.nonce
    and response.answer != InvalidSlackAnswer

pure def slackBrowserAfterReturn(pending: SlackBrowserPending, response: SlackBrowserReturn): SlackBrowserPending =
  if (slackBrowserTakes(pending, response)) { ...pending, awaiting: false } else pending

pure def slackBrowserAfterCancel(pending: SlackBrowserPending, sameOpening: bool): SlackBrowserPending =
  if (sameOpening) { ...pending, awaiting: false } else pending

pure def slackBrowserAfterClose(pending: SlackBrowserPending, sameOpening: bool): SlackBrowserPending =
  slackBrowserAfterCancel(pending, sameOpening and pending.browser == SlackAuthTab)

pure def lawSlackBrowserReturnIsOwnedAndTakenOnce(pending: SlackBrowserPending, response: SlackBrowserReturn): bool =
  if (slackBrowserTakes(pending, response))
    pending.surface == response.surface and pending.nonce == response.nonce
      and not(slackBrowserTakes(slackBrowserAfterReturn(pending, response), response))
  else slackBrowserAfterReturn(pending, response) == pending

pure def lawSlackBrowserCloseStaysWithItsOpening(pending: SlackBrowserPending, sameOpening: bool): bool =
  (not(sameOpening) or pending.browser == SlackSystemBrowser)
    implies slackBrowserAfterClose(pending, sameOpening) == pending

pure def lawSlackBrowserCancelRetiresOnlyItsOpening(pending: SlackBrowserPending, sameOpening: bool): bool =
  if (sameOpening) not(slackBrowserAfterCancel(pending, sameOpening).awaiting)
  else slackBrowserAfterCancel(pending, sameOpening) == pending
```

### When Slack hands its sign-in to Slack's own app, the launcher opens the waiting consent again once

Slack's sign-in in the phone's browser can end on a page that hands the
session to Slack's own app through a `slack:` link instead of going on to
the consent. The launcher takes that link. It reads nothing from it and
keeps nothing of it. While a consent waits, the launcher opens that same
consent again in the browser, which is now signed in, so the owner
approves Alpha there and its return brings them back to Slack in Alpha. It
does so once for each consent, so a page that keeps handing off cannot
send the owner round in a loop; a second hand-off, or one with no consent
waiting, brings Alpha to the front. A hand-off settles no attempt and
starts none.

```quint
pure def slackHandoffReopens(pending: SlackBrowserPending, reopened: bool): bool =
  pending.awaiting and pending.surface != UnknownSlackSurface and not(reopened)

pure def lawSlackHandoffReopensOnlyAWaitingConsentOnce(pending: SlackBrowserPending, reopened: bool): bool =
  (slackHandoffReopens(pending, reopened) implies (pending.awaiting and not(reopened)))
    and not(slackHandoffReopens(pending, true))
```

### The web return offers to reopen Alpha without carrying the sign-in

An HTTPS return reached by a browser page can open Alpha on Android through
a clean launch link. The page clears the callback query and fragment from
its address. It passes no sign-in data to Alpha, and any new sign-in begins
in the app.

```quint
pure val slackBrowserHelpOpens: str = "alphaphone://slack/open"
```

## Story: See what changed in Slack while it is open

> As the owner, I want a conversation, a list or a draft that changed to
> show its change while Slack is open, without asking for it.

In standalone Slack, a loaded thread offers Back to channel while its reply
draft is empty. Ask Alpha uses the same Back control as the owner. Returning
is confirmed when the conversation in the same workspace and channel is
drawn again with the history that opened the thread. Typing or reopening a
thread retires an earlier offer. Its fixed title and Back label are shared,
while workspace and channel names, the messages and reply draft stay on the phone.

In standalone Slack, Ask Alpha can press **Slack options** on a loaded,
unfiltered workspace list and **Conversation options** in an ordinary
conversation with an empty draft. The owner sees the usual menu. The
press succeeds only when that button opens its own menu in the same
workspace and conversation. Changing the visit, searching, typing or
opening another layer retires the offer. Only the fixed menu title is
shared. Choosing an item stays with the owner.

In that conversation, **Attach media** opens the usual picker. Ask Alpha
can press **Close attachments** only while the picker is untouched. The
same empty composer in the same workspace and conversation must return.
Choosing a file or photo ends the offer immediately. Only fixed control
labels and the title Attachments leave the phone. The recipient, file,
preview, caption and upload stay with the owner.
Only the current choice can supply a preview. Closing the picker or
leaving the conversation retires that choice. A late file or upload
result cannot change or close a picker opened again.

On the same loaded, unfiltered list, Ask Alpha can press **New message**
to open the empty person search. In the launcher, the sheet keeps Ask
Alpha in reach above the keyboard. It can fill **Find a person** and press
**Close new message**. Typing uses Slack’s usual workspace directory
search. A fill confirms the text drawn in the field. A close confirms
the return to that list. An edit, a different list or account, a pending
review or reopening the sheet retires the previous controls. Only the
fixed title and control labels reach Ask Alpha. The search text and
people stay private. Only the owner can choose a person to open a
direct message.

In native Slack, a screen reader's **Show message actions** on a channel
message or thread reply opens the same menu as a long press on that
message. A regular tap leaves the menu closed. The thread button still
opens the thread directly. Even with large text and a long sender name,
the reply button and the existing thread stay reachable. The thread
arrow follows the reading direction.

The signed native Slack app also offers the visible workspace search,
section filters, the options menu and the person search in **New message**.
A loaded ordinary channel or thread offers **Message** for a reviewed,
unsent draft. Back is available only with an empty draft. A new workspace,
channel, thread or edit retires the old controls. Signing in, signing out,
loading history, verification conversations and pending approvals on the
list withhold their controls. The channel names, search terms, drafts and
history stay out of the screen description.

On a loaded channel with an empty composer, Ask Alpha can press **Open
thread** when exactly one existing thread's replies button is fully visible.
The action uses the same parent message as the owner's tap. A changed
channel, workspace, message or draft retires it. Slack confirms only after
the same thread visit has loaded ordinary replies and shows **Back to
channel**. Late replies cannot replace those of a reopened thread. The
offer includes no message text, names or identifiers.

### While Slack is open the phone asks the agent what changed after the newest event it saw, and never goes back

The agent numbers each change it keeps. The phone asks for the changes
after the newest number it has seen, and takes a larger number only, so
an answer that comes late never makes it ask again for what it saw.

Only the most recent request for workspaces can replace the list.
If an account now belongs to a different team or person, Slack drops
the old workspace and its directory before showing the replacement.
Changing the name in **Find a person** clears the previous choices
immediately. Only the latest search in the same workspace for the
same signed-in person can put people back on the screen.

```quint
pure def slackSeenThrough(seen: int, answered: int): int = if (answered > seen) answered else seen
pure def lawSlackNeverAsksForOlderEvents(seen: int, answered: int): bool =
  slackSeenThrough(seen, answered) >= seen and slackSeenThrough(seen, answered) >= answered
```

### Typing keeps the Slack composer flush at the bottom, and sending scrolls all the way to the newest message

When the owner focuses or types in a Slack channel or thread composer, the
composer drops extra bottom dock and safe-area clearance so the message input
sits cleanly at the bottom edge with no blank gap below it.

When the owner sends a message, thread reply or attachment in Slack, the
conversation pins to the bottom and scrolls all the way to the newest message
once it renders, even if the owner had scrolled up before sending. When already
near the bottom, incoming messages keep the newest message fully in view.

```quint
pure def slackPinsToBottom(nearBottom: bool, sent: bool): bool = nearBottom or sent
pure def lawSlackSendAlwaysPinsToBottom(nearBottom: bool): bool = slackPinsToBottom(nearBottom, true)
```

## Story: Search my Slack workspace

> As the owner, I want to search my conversations and messages as I type,
> without Slack being asked again for every key I press.

### A search goes to the agent once typing pauses, and clearing it shows the conversations at once

Each key typed into the search asks eliza's screen machine afresh, under a
new ticket, so an answer to what was typed before is refused. The phone
asks the agent for the conversations and messages that match only once
no key has been typed for the [typing pause](../../kit/read.md), and only
for the newest ticket. A cleared search, or a section or workspace chosen,
reads the conversations at once: a search waits the whole typing pause
when something is typed, and not at all when it is cleared.

In a linked standalone Slack workspace, Ask Alpha can fill **Search Slack**
and press **Clear search** in the same workspace and section. A request is
confirmed when its accepted results or the empty state are visible. Changing
the query, section or workspace retires the previous action. The offer
contains the fixed control labels and leaves the query and results private.

In the launcher and standalone Slack, Ask Alpha knows the **Unread** and
**Mentions** tabs by name. The owner sees their counts, which stay out of
the screen report. Standalone Slack offers these tabs on the loaded
workspace list while the search is empty and no draft awaits review.
A press succeeds when the requested tab is selected.

```quint
import read as R from "../../kit/read"

pure def slackSearchWait(query: str): int = if (query == "") 0 else R::typingPause

pure def slackSearchGoesOut(ticket: int, newest: int): bool = ticket == newest

pure def lawSlackSearchWaitsForTypingOnlyWhenTyped(query: str): bool =
  (query == "" implies slackSearchWait(query) == 0) and (query != "" implies slackSearchWait(query) == R::typingPause)
```

## Story: Know who a message mentions

> As the owner, I want a person a Slack message mentions to read as their
> name with their picture, and to open who they are from it.

### A mention reads as the person the workspace's directory names, as the label Slack gave it until then, and never as their member id; only a person the directory found opens a profile

Slack writes a mention as the member's id, sometimes with a label. A
mention reads as the name the agent's directory of that workspace gives,
with the person's picture where the directory has one and their initials
where it has none; no other mention shows a picture. A mention the
directory has not named reads as the label Slack wrote with it. For
Slack's own member ids `USLACK` and `USLACKBOT`, a missing label defaults
to Slack and Slackbot respectively. The same fallback applies to an
unnamed sender or direct conversation with that member. With no label,
a mention reads as still being looked up until the directory answers,
then as an unknown member if it does not know them. Tapping a
mention the directory found opens that person's profile: their picture,
their name and handle, and, unless the owner is already in their direct
conversation, a way to message them directly. No other mention opens
anything. A message the owner edits reads its mentions the same way in the
composer, and keeps them as mentions when it is saved.

```quint
type SlackMentionReads = SlackMentionNamed | SlackMentionLabelled | SlackMentionLooking | SlackMentionUnknown
pure def slackMentionReads(answered: bool, found: bool, labelled: bool): SlackMentionReads =
  if (answered and found) SlackMentionNamed
  else if (labelled) SlackMentionLabelled
  else if (answered) SlackMentionUnknown
  else SlackMentionLooking
pure def slackMentionOpensProfile(answered: bool, found: bool): bool = answered and found
pure def lawSlackMentionNamedExactlyWhenItOpensAProfile(answered: bool, found: bool, labelled: bool): bool =
  (slackMentionReads(answered, found, labelled) == SlackMentionNamed) == slackMentionOpensProfile(answered, found)
```

### The phone asks the agent's directory about each member a shown message mentions once per workspace, and keeps its answer

Each conversation, thread and search result the screen shows names the
members it mentions. The phone asks the directory of that workspace about
each one it has not asked about yet, one at a time, and keeps what the
directory answered under that workspace, so a member mentioned again, in
any conversation of it, reads at once. An ask that gets no answer is asked again the next time
a message mentions that member.

```quint
pure def slackAsksDirectory(asked: bool): bool = not(asked)
pure def slackAskedAfter(asked: bool, answered: bool): bool = asked and answered
```

## Story: Open Slack from its notice

> As the owner, when I tap a Slack notice I want Slack to open on what it
> is about: the conversation, the reply in its thread, or the draft that
> waits for my approval.

### A Slack notice opens its conversation in its workspace, and its thread for a reply in one, while the agent holds that workspace; any other opens the list where the drafts wait

The agent's notice names a workspace and a conversation, and the thread
for a reply in one; a draft's notice names the draft. Tapping one opens
Slack. Where the agent holds that workspace, by Slack's own read of the
workspaces first when the screen has not read them yet, Slack chooses it
and opens the conversation, and its thread when the notice names one, as
the owner would from the list, which reads it. A draft's notice, or one
of a workspace the agent no longer holds, closes what was open and shows
the list, above which every draft waiting for the owner's approval is
shown. A tap that started Alpha opens the same once Slack can be shown.

```quint
type SlackNoticeOpens = SlackOpensList | SlackOpensConversation | SlackOpensThread
pure def slackNoticeOpens(held: bool, conversation: bool, thread: bool): SlackNoticeOpens =
  if (not(held and conversation)) SlackOpensList else if (thread) SlackOpensThread else SlackOpensConversation
pure def lawSlackNoticeOpensAConversationOnlyInAHeldWorkspace(held: bool, conversation: bool, thread: bool): bool =
  slackNoticeOpens(held, conversation, thread) != SlackOpensList implies (held and conversation)
```

## Story: Sign in to Slack again now that my agent holds it

> As the owner, I want my phone to keep no Slack sign-in of its own now
> that my agent holds my workspaces, and to sign in once more through it.

### The phone erases the Slack sign-ins it kept itself, and Slack asks the owner to connect a workspace through the agent

The phone once kept each workspace's Slack grant in its own secure store.
The agent holds them now, so the phone erases that slot whenever Alpha
starts, which erases nothing once it is gone, and Slack shows the owner
how to connect a workspace again. Android erases the slot an earlier
phone shared between Slack and Telegram (`retiredSharedSignIn`) the
same way, for both apps, rather than moving its grants on.

```quint
pure val retiredSlackSignIn: str = "messaging-sessions:slack:v2"
pure val retiredSharedSignIn: str = "messaging-sessions:v1"
```
