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
phone opens Slack's consent in the system browser through `AlphaSlackOAuth`,
and hands the agent the code that comes back with the state of the sign-in
it is still waiting for. For an active attempt, a different state or an
absent code produces a sign-in failure. Android can leave the phone waiting
when the owner closes the browser, so the screen offers to stop waiting and
lets the owner connect again. A late browser return from an abandoned
attempt starts no exchange. An exchange already sent to the agent can
finish, and its late reply does not refresh the sign-in screen.

```quint
pure def slackHandsBack(ticket: int, activeTicket: int, started: str, returned: str, code: str): bool =
  ticket == activeTicket and started != "" and returned == started and code != ""
pure def lawSlackHandsBackOnlyItsOwnSignIn(ticket: int, activeTicket: int, started: str, returned: str, code: str): bool =
  slackHandsBack(ticket, activeTicket, started, returned, code) implies
    (ticket == activeTicket and returned == started and started != "" and code != "")
```

## Story: See what changed in Slack while it is open

> As the owner, I want a conversation, a list or a draft that changed to
> show its change while Slack is open, without asking for it.

### While Slack is open the phone asks the agent what changed after the newest event it saw, and never goes back

The agent numbers each change it keeps. The phone asks for the changes
after the newest number it has seen, and takes a larger number only, so
an answer that comes late never makes it ask again for what it saw.

```quint
pure def slackSeenThrough(seen: int, answered: int): int = if (answered > seen) answered else seen
pure def lawSlackNeverAsksForOlderEvents(seen: int, answered: int): bool =
  slackSeenThrough(seen, answered) >= seen and slackSeenThrough(seen, answered) >= answered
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
shown.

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
