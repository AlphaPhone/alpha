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
> each chat's newest messages as they come, with the account and chat
> photos Telegram makes available while my agent holds the account.

### The chats show only while the agent says the account is signed in, and sign-in shows otherwise

From the ordinary signed-in list in the launcher or standalone Telegram, Ask Alpha can
press New chat, fill Username or phone number in that sheet, and press
Close new chat. The launcher keeps Ask Alpha in the sheet while the
owner types. It confirms a fill only while that exact edit is still
drawn in the same field. If the owner changes the name and then restores
it, the earlier fill stays unconfirmed. Closing clears the unsubmitted draft and returns to
the same mounted list and filter. Only the owner's Open starts a contact
lookup. A change of sign-in clears the draft and any sign-out confirmation
and prevents a queued lookup or sign-out from acting on the new account.
The screen offer uses the fixed labels and keeps account identity, the
draft and chat rows private.

In the standalone app, Ask Alpha can press **Telegram options** on the
loaded chat list with an empty search and no draft or review open. The
same account, filter, list and search edit must still be current when
the button's own menu appears. Only the menu title is shared. The
account name, menu actions and chats underneath stay private.

The signed native Telegram activity offers its mounted search, ordinary
chat filters and **New chat**. The native dialog offers **Username
(e.g. @alex)** and **Cancel**, and the owner uses **Open** to resolve the
username. A reply can open a chat only while the original dialog and
the same edit are current. Closing and reopening the dialog or editing
the username cancels that opening, even if the final text matches.
In an ordinary loaded conversation **Search in chat** opens
or closes **Search messages in chat**. Opening is confirmed once the
field appears. A search or clear can be confirmed only on the same field
while it stays in front, even if a menu is opened and closed before
the results arrive. On the native chat list and in
that conversation, **Clear search** belongs to the visible search field
and appears only when the field has text and the button is fully visible.
It leaves the list filter or the open chat in place. Clearing in a chat
drops its matches locally. An earlier search cannot restore them, even
if the owner types the same query again. A writable conversation can offer
**Message** while the composer is idle. The owner reviews each fill of
that unsent draft and each press of **Back to chats**, which can discard
it. Account setup, verification threads, pending send reviews and
conversation history still loading withhold their controls. Descriptions
share the labels without account details, queries, draft text or messages.

In standalone Telegram, a screen reader's **Show message actions** opens
the same menu as a long press on that message. A regular tap leaves the
menu closed. Copying text requires choosing **Copy text** in the menu.
In a chat where the owner cannot post, reactions remain visible without
offering a tap to react. The menu still withholds reactions, Reply, Pin
and Edit there.

When the owner opens an ordinary direct chat's profile in standalone
Telegram, Ask Alpha can see the fixed Profile title and press Close profile.
Closing returns to the same chat and timeline and retires any pending profile
read. Profile details and the provider actions in the sheet stay with the owner.

When the owner opens an attachment in an ordinary direct chat in standalone
Telegram, Ask Alpha can see File and press Close file when no copy is being
saved. The same message, attachment, chat and timeline remain. The file's name,
metadata and contents stay private, and the retry and save controls stay with
the owner.

```quint
pure def telegramShowsChats(stage: str): bool = stage == "Authenticated"
pure def lawTelegramChatsNeedTheSignIn(stage: str): bool = telegramShowsChats(stage) implies stage == "Authenticated"
```

### A Telegram photo belongs to the current sign-in and photo version

Telegram asks its agent for the owner's and displayed chats' current
photos. It keeps those images in memory while signed in, and clears them
when the sign-in changes. It shows a photo only when the answer belongs to
that sign-in and the peer's currently advertised version. When Telegram
offers no photo, or the image cannot be loaded, the usual avatar remains.

```quint
pure def telegramPhotoIsCurrent(signedIn: bool, session: int, currentSession: int, version: str, currentVersion: str): bool =
  signedIn and session == currentSession and version != "" and version == currentVersion

pure def lawTelegramPhotoNeedsCurrentSignInAndVersion(signedIn: bool, session: int, currentSession: int, version: str, currentVersion: str): bool =
  telegramPhotoIsCurrent(signedIn, session, currentSession, version, currentVersion) implies
    (signedIn and session == currentSession and currentVersion != "" and version == currentVersion)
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
the chat reads its newest page again, and the older pages the owner had
loaded. If one of those fails to load, the chat is read again with the
next read of the list. Otherwise it is left as the owner sees it.

```quint
pure def telegramChatBehind(listed: int, shown: int): bool = listed > shown
pure def lawTelegramReadsAgainOnlyForNewer(listed: int, shown: int): bool = telegramChatBehind(listed, shown) implies listed > shown
```

### A search goes to the agent once typing pauses, and clearing it shows the chats at once

The phone hands eliza's chat list a search typed into Telegram, and asks
the agent for the messages that match, only once no key has been typed
for the [typing pause](../../kit/read.md), and only for the newest thing
typed, so the agent is not asked again for every key. A cleared search,
or a filter or folder chosen, shows the chats at once: a search waits the
whole typing pause when something is typed, and not at all when it is
cleared.

On the standalone linked chat list, Ask Alpha can fill Search Telegram
or press Clear search alongside the public filters. Telegram confirms the
field and accepted chat-list read in that same account and filter. Clearing
restores the unfiltered result for that filter and retires older matches.
The screen offer carries no account, query or results.

On a settled standalone chat list with a next page, Ask Alpha can press
Load more in the current account and filter. The existing page read consumes
that cursor once. Telegram confirms the press only when that read adds an
actual displayed chat and preserves the preceding rows in order. Account,
filter and cursor identities and the chat rows stay with the owner.

In a settled authenticated chat in standalone Telegram, Ask Alpha can
open Chat options, press Search in chat, fill that field, press Clear chat
search, or press Close chat search. The query uses the open chat's existing
debounced search. Clearing keeps the same field open, empties it and drops its
results without another request. Clearing or closing retires the pending
answer. The same chat and timeline remain open. The screen descriptions
use the fixed menu, field, clear and close labels. Chat identities, query
text and results stay with the owner. Opening a photo, profile, profile
editor or forwarding sheet withdraws the underlying chat controls and
context. The same applies while saving a profile, forwarding or pinning.

In a loaded standalone chat that accepts messages, with an empty composer
and no reply, edit or search open, Ask Alpha can press **Attach media**.
The untouched picker offers only **Close attachments**. Closing must
return to that same empty composer and account. Starting any file, photo
or voice choice ends the offer. Only the fixed title Attachments and
control labels reach Ask Alpha. Chat identity, files, captions, recording
and sending stay with the owner.
Closing the picker, leaving the chat or hiding Telegram stops voice
capture. A late microphone grant releases its tracks without recording.
Only the current choice can supply a preview. A late file, recording or
send result cannot change or close a picker opened again.

```quint
import read as R from "../../kit/read"

pure def telegramSearchWait(query: str): int = if (query == "") 0 else R::typingPause

pure def telegramSearchGoesOut(typed: int, newest: int): bool = typed == newest

pure def lawTelegramSearchWaitsForTypingOnlyWhenTyped(query: str): bool =
  (query == "" implies telegramSearchWait(query) == 0) and (query != "" implies telegramSearchWait(query) == R::typingPause)
```

## Story: Open Telegram from its notice

> As the owner, when I tap a Telegram notice I want Telegram to open on
> the chat it is about, or on the message my agent proposes to send.

### A Telegram notice opens its chat while the account is signed in and the list holds the chat; any other opens the chats, above which the agent's proposal waits

The agent's notice names a chat, or a proposal of the agent's waiting for
the owner's approval. Tapping one opens Telegram and reads the sign-in and
the list again. A chat's notice opens that chat, as the owner would from
the list, which reads it, while the account is signed in and the list
holds the chat. A proposal's notice, or a chat's notice otherwise, closes
the open chat and shows the chats, above which the proposal waiting for
the owner is shown.

```quint
type TelegramNoticeOpens = TelegramOpensChats | TelegramOpensChat
pure def telegramNoticeOpens(signedIn: bool, chat: bool, listed: bool): TelegramNoticeOpens =
  if (signedIn and chat and listed) TelegramOpensChat else TelegramOpensChats
pure def lawTelegramNoticeOpensOnlyAListedChat(signedIn: bool, chat: bool, listed: bool): bool =
  telegramNoticeOpens(signedIn, chat, listed) == TelegramOpensChat implies (signedIn and chat and listed)
```

## Story: Sign in to Telegram through my agent

> As the owner, I want my phone to keep no Telegram session of its own while
> my agent holds my account, and to sign in through it.

### The phone clears device-stored Telegram sign-in slots, and Telegram asks the owner to sign in through the agent

The agent holds the exported Telegram session. On startup, the phone clears
any device-stored Telegram sign-in slot (`clearedTelegramSignIn`), which is a
no-op once absent, and Telegram shows the owner the agent's sign-in. Any
shared messaging sign-in slot is cleared as Slack's spec says
([Slack](../slack/index.md), "The phone clears device-stored Slack sign-in
slots, and Slack asks the owner to connect a workspace through the agent").

```quint
pure val clearedTelegramSignIn: str = "messaging-sessions:telegram:v2"
```
