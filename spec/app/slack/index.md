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
and hands the agent the code that comes back with that state. A return that names
another state, or brings no code, as when the owner declines, is not
handed over: the phone says the sign-in did not finish. An owner who
leaves the browser without answering is never reported by Android, so
while the phone waits it offers to stop waiting, and the owner can
connect again; a sign-in the owner stopped waiting for no longer changes
what Slack shows.

```quint
pure def slackHandsBack(started: str, returned: str, code: str): bool = started != "" and returned == started and code != ""
pure def lawSlackHandsBackOnlyItsOwnSignIn(started: str, returned: str, code: str): bool =
  slackHandsBack(started, returned, code) implies (returned == started and started != "" and code != "")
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
