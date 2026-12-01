# Telegram

The owner's Telegram account on the phone. The agent holds it: eliza's
`@elizaos/plugin-telegram` signs it in with a phone number, a code, a
two-factor password or a QR code, keeps its session under the agent's
state, reads and writes chats, raises notices and proposes what the agent
would send, and its routes answer the phone (`spec/telegram/` in eliza).
The phone shows it through eliza's Telegram client, its chat list and
conversation machines (`@elizaos/plugin-telegram-client`), in Alpha's
look: each sign-in step, the chats with their filters, folders, search and
counts, a conversation with replies, edits, a reviewed delete, reactions
and mute, a new chat by name, and the proposal that waits for the owner.
This spec holds only what the phone decides beyond them.

## Story: Use my Telegram account on my phone

> As the owner, I want to sign in once on my phone, then see my chats and
> each chat's newest messages as they come, while my agent holds the
> account.

### The chats show only while the agent says the account is signed in, and sign-in shows otherwise

```quint
pure def telegramShowsChats(stage: str): bool = stage == "Authenticated"
pure def lawTelegramChatsNeedTheSignIn(stage: str): bool = telegramShowsChats(stage) implies stage == "Authenticated"
```

### Telegram says it is not on the phone while the agent answers that it has no Telegram, instead of waiting for a sign-in

An agent whose pack does not carry eliza's Telegram module answers the
account's status as a route it does not have. The phone then says Telegram
is not on this phone yet, and keeps asking while Telegram is open, so the
sign-in shows as soon as an agent that carries it answers.

```quint
pure def telegramOffered(status: int): bool = status != 404
pure def lawTelegramAbsentOnlyForNoRoute(status: int): bool = not(telegramOffered(status)) implies status == 404
```

### The open chat is read again when its row in the list names a newer message than the chat shows

The list and the open chat are read again while Telegram is open. When
the chat's row then names a message newer than the newest the chat shows,
the chat reads its newest page again; otherwise it is left as the owner
sees it.

```quint
pure def telegramChatBehind(listed: int, shown: int): bool = listed > shown
pure def lawTelegramReadsAgainOnlyForNewer(listed: int, shown: int): bool = telegramChatBehind(listed, shown) implies listed > shown
```

## Story: Sign in to Telegram again now that my agent holds it

> As the owner, I want my phone to keep no Telegram session of its own now
> that my agent holds my account, and to sign in once more through it.

### The phone erases the Telegram session it kept itself, and Telegram asks the owner to sign in through the agent

The phone once kept the exported Telegram session in its own secure store.
The agent holds the session now, so the phone erases that slot whenever
Alpha starts, which erases nothing once it is gone, and Telegram shows the
owner the agent's sign-in. The slot an earlier phone shared between Slack
and Telegram is erased as Slack's spec says
([Slack](../slack/index.md), "The phone erases the Slack sign-ins it kept
itself…").

```quint
pure val retiredTelegramSignIn: str = "messaging-sessions:telegram:v2"
```
