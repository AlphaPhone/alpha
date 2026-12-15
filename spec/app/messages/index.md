# Messages

The phone's SMS and MMS conversations, on an Alpha image that admits them:
the conversation list, one conversation, and the picker that starts a new
message. What the phone holds is kept in memory only while Messages is
showing, and each read takes a new ticket, so an answer for a list or a
conversation no longer showing is refused. Calling from a conversation opens
[Phone](../phone/) with the number filled in, and a person of a conversation
opens in [Contacts](../contacts/).

- [Composer](./composer.md): the open conversation's draft, Alpha's suggestion, the SIM, pictures and access for sending
- [Sending](./sending.md): one message sent once to each recipient, with an honest outcome

The shell tells the composer which conversation is open, and how many
recipients it has, when this machine opens one.

## Domain

### What Messages holds

Whether Messages is showing and which pane; SMS read access and address-book
access; the conversation list as last read, with its search, whether the
search field is open over the list, the filter chip, a search waiting for
typing to pause and "Older conversations"; the unread count the phone reports; the open
conversation's messages as last read; a "Delete message?" question and the
last removal; whether Alpha is the phone's SMS app; and the recipient
picker's choices, with their own wait for typing to pause. A New visit holds its own draft revision and recipient,
independently of any existing conversation. A page counts the messages read,
those whose send failed, and those whose content Alpha cannot show. Messages
also holds whether the open conversation lists its people, and the
conversation to come back to once a person handed to Contacts returns.

```quint
import read as R from "../../kit/read"
import permission as P from "../../kit/permission"
import attempt as A from "../../kit/attempt"

type Pane = Threads | Conversation | Picker | New
type Filter = AllThreads | UnreadThreads
type Need = SmsAccess | ContactsAccess
type Page = { rows: int, failed: int, partial: int }
type NewDraft = { visit: int, revision: int, recipient: int, picking: bool }
type Messages = {
  front: bool, pane: Pane, sms: P::Permission, book: P::Permission,
  list: R::Read, threads: int, moreThreads: bool, sought: bool, searching: bool, chip: Filter, unread: int, listWait: R::TypingPause,
  thread: int, page: R::Read, shown: Page, earlier: bool, smsApp: bool,
  confirming: bool, removal: A::Attempt,
  picker: R::Read, choices: int, moreChoices: bool, pickerWait: R::TypingPause, offeredPicture: int,
  newDraft: NewDraft, people: bool, returning: int,
}

pure val blankPage: Page = { rows: 0, failed: 0, partial: 0 }
pure val blankNew: NewDraft = { visit: 0, revision: 0, recipient: 0, picking: false }

pure val initial: Messages = {
  front: false, pane: Threads, sms: P::unasked, book: P::unasked,
  list: R::unread, threads: 0, moreThreads: false, sought: false, searching: false, chip: AllThreads, unread: 0, listWait: R::noTypingPause,
  thread: 0, page: R::unread, shown: blankPage, earlier: false, smsApp: false,
  confirming: false, removal: A::plan(0),
  picker: R::unread, choices: 0, moreChoices: false, pickerWait: R::noTypingPause, offeredPicture: 0,
  newDraft: blankNew, people: false, returning: 0,
}
```

### What Messages asks of the phone

A read of the conversation list, of one conversation or of the picker's
choices, each under its ticket and either afresh or further back; marking a
conversation's shown messages read; Android's prompts and Settings; a
message's text put on the clipboard; Phone opened with the number; the
messaging app opened for a message Alpha cannot show; the removal of one
message under its number; and one of the open conversation's people opened
in Contacts.

```quint
type Effect =
  | ReadThreads({ ticket: int, further: bool })
  | ReadConversation({ ticket: int, thread: int, further: bool })
  | ReadChoices({ ticket: int, further: bool })
  | MarkRead({ thread: int })
  | Prompt({ need: Need })
  | OpenSettings
  | CopyText
  | OpenPhone({ thread: int, ticket: int })
  | OpenMessagingApp
  | RemoveMessage({ id: int })
  | OpenPerson({ thread: int, at: int })

type Moved = { state: Messages, out: List[Effect] }

pure def removing(s: Messages): bool = s.removal.outcome == A::Sent

pure def markRead(thread: int): List[Effect] = List(MarkRead({ thread: thread }))

pure def removeMessage(id: int): List[Effect] = List(RemoveMessage({ id: id }))
```

### What the simulator tries

```quint
pure val ticketValues = Set(1, 2, 3)
pure val idValues = Set(1, 2, 3)
pure val threadValues = Set(0, 1, 2)
pure val visitValues = Set(1, 2, 3)
pure val revisionValues = Set(0, 1, 2, 3)
pure val onlyValues = Set(0, 1)
pure val countValues = Set(-1, 0, 1, 2)
pure val nowValues = Set(0, 300, 600)
pure val seenValues = Set(
  blankPage,
  { rows: 2, failed: 1, partial: 0 },
  { rows: 2, failed: 0, partial: 1 },
  { rows: 1, failed: 0, partial: 1 },
  { rows: 3, failed: 1, partial: 1 },
)
pure val weight_threadsRead = 4
pure val weight_pageRead = 5
pure val weight_choicesRead = 3
pure val weight_openThread = 3
pure val weight_askDelete = 2
pure val weight_confirmDelete = 3
pure val weight_removed = 3
```

## Story: See my conversations

> As the owner, I want my conversations listed with the unread ones marked,
> a search and an unread filter, older ones on request, and to be told
> plainly when there are none, when nothing matches, when they could not be
> read and when Alpha has no access.

### Messages reads the conversation list each time it comes to the front

```quint
pure def showingPane(s: Messages, pane: Pane): bool = s.front and s.pane == pane

pure def holdsChoices(s: Messages): bool = showingPane(s, Picker) or showingPane(s, New)

pure def readable(s: Messages): bool = P::allows(s.sms)

pure def askThreads(further: bool, s: Messages): Moved =
  val list = R::ask(s.list)
  { state: { ...s, list: list }, out: List(ReadThreads({ ticket: list.ticket, further: further })) }

pure def canShow(s: Messages): bool = not(s.front)

pure def show(s: Messages): Moved = askThreads(false, { ...s, front: true, pane: Threads })
```

### Moving to another pane, or leaving Messages, forgets what the phone said and refuses its late answers

Moving to another pane also forgets the conversation to come back to from
Contacts; leaving Messages keeps it, for Contacts to hand back.

```quint
pure def cleared(pane: Pane, s: Messages): Messages =
  { ...s, pane: pane, thread: 0, threads: 0, moreThreads: false, shown: blankPage, earlier: false, confirming: false,
    choices: 0, moreChoices: false, list: R::drop(s.list), page: R::drop(s.page), picker: R::drop(s.picker), offeredPicture: 0,
    newDraft: { ...blankNew, visit: s.newDraft.visit }, people: false, returning: 0 }

pure def canLeave(s: Messages): bool = s.front

pure def leave(s: Messages): Messages = { ...cleared(Threads, s), front: false, searching: false, returning: s.returning }
```

### The filter chip starts a new list at once, the search once typing pauses, and Retry reads it again

Each key typed into the search keeps the conversations shown and asks
afresh, so an answer to what was typed before is refused, but the phone is
read only once [typing pauses](../../kit/read.md), and the rows shown stay
until it answers. A cleared search lists the conversations at once.

In the standalone search, Ask Alpha can use Clear search on the current
settled query. The same search box stays open and empty while the newest
list for that cleared search comes back. Older reads still cannot replace
it. The query and its results stay private to Messages.

Ask Alpha can press the visible Retry button after a standalone conversation
list or search read fails with SMS access held. Retry keeps the current
search, and its outcome is confirmed when the next read is loaded in the
same view. A changed search or departed view retires the earlier offer.

```quint
pure def narrowed(s: Messages): bool = s.sought or s.chip != AllThreads

pure def relisted(sought: bool, chip: Filter, s: Messages): Moved =
  askThreads(false, { ...s, sought: sought, chip: chip, threads: 0, moreThreads: false })

pure def canPickChip(s: Messages, chip: Filter): bool = showingPane(s, Threads) and readable(s) and chip != s.chip

pure def pickChip(s: Messages, chip: Filter): Moved = relisted(s.sought, chip, s)

pure def canSearch(s: Messages, typed: bool): bool = showingPane(s, Threads) and readable(s) and (typed or s.sought)

pure def search(s: Messages, typed: bool, now: int): Moved =
  val list = R::ask(s.list)
  if (typed) { state: { ...s, sought: true, list: list, listWait: R::pauseTyping(list, now) }, out: List() }
  else relisted(false, s.chip, { ...s, listWait: R::noTypingPause })

pure def searchWaits(s: Messages): bool = showingPane(s, Threads) and R::pausedForTyping(s.listWait, s.list)

pure def canSearchDue(s: Messages, now: int): bool = showingPane(s, Threads) and R::typingPaused(s.listWait, s.list, now)

pure def searchDue(s: Messages, now: int): Moved =
  { state: { ...s, listWait: R::noTypingPause }, out: List(ReadThreads({ ticket: s.list.ticket, further: false })) }

pure def stepTypingReadsNothingAtOnce(before: Messages, via: str, after: Messages, out: List[Effect]): bool =
  (via == "search" and after.sought) implies out == List()

pure def sometimesASearchWaitsForTypingToPause(s: Messages): bool = searchWaits(s) and s.sought

pure def canRetryThreads(s: Messages): bool = showingPane(s, Threads) and s.list.status == R::Failed

pure def retryThreads(s: Messages): Moved = askThreads(false, s)
```

### Asking Alpha from the bar drops the search it typed and reads the whole list at once

The bar searches the list as it is typed, but what is sent from it goes to
Alpha as a question, not a search: sending it while a search is in force
drops that search at once, so the list is read again at once without it,
under the filter chip still picked (every conversation, or only the unread
ones), and no chip is left naming the question.

```quint
pure def canSearchAsked(s: Messages): bool = canSearch(s, false) and s.sought

pure def searchAsked(s: Messages): Moved = relisted(false, s.chip, { ...s, listWait: R::noTypingPause })

pure def stepAskingAlphaLeavesNoSearch(before: Messages, via: str, after: Messages): bool =
  via == "searchAsked" implies not(after.sought)
```

### The search field opens over the list, and Back closes it with what it typed

As in Sunday's v119, Search opens a search field in place of the list's
title, and Back, Android's or the field's own where one is drawn, closes
the field first. While SMS can be read, it also drops what it typed and
reads the list again at once, under the filter chip still picked. If SMS
access went while the field was open, Back only closes it: nothing is read,
and the search stays, to narrow the list when access returns. Only the next
Back leaves Messages. While Alpha is the phone's launcher the field
draws no Back of its own and runs the full width. As on the live v119
phone, the field opens empty, dropping a search the list still held, and a
conversation opened from its results leaves the field open under it, so
Back from the conversation returns to the same results and the next Back
closes the field.

```quint
pure def canOpenSearch(s: Messages): bool = showingPane(s, Threads) and readable(s) and not(s.searching)

pure def openSearch(s: Messages): Moved =
  val opened = { ...s, searching: true }
  if (s.sought) relisted(false, s.chip, opened) else { state: opened, out: List() }

pure def canCloseSearch(s: Messages): bool = showingPane(s, Threads) and s.searching

pure def closeSearch(s: Messages): Moved =
  val closed = { ...s, searching: false }
  if (s.sought and canSearch(s, false)) relisted(false, s.chip, closed) else { state: closed, out: List() }

pure def alwaysTheSearchIsOpenOnlyInFront(s: Messages): bool = s.searching implies s.front
```

### "Older conversations" reads further only when the phone said there are more

Ask Alpha can press the visible Older conversations button in the current
standalone unfiltered list. A successful read keeps the same mounted list
and its original rows in order as the next page appears. A changed search or
list visit retires the earlier offer. Conversation rows and search text stay
private to Messages.

```quint
pure def canOlderThreads(s: Messages): bool = showingPane(s, Threads) and s.moreThreads and s.list.status == R::Loaded

pure def olderThreads(s: Messages): Moved = askThreads(true, s)
```

### Only the newest read of the list is shown, with what Android says about SMS access

A read that fails or finds access missing shows no conversations. A
conversation is titled by the names of the contacts on the phone that hold
its numbers, and a number no contact holds is shown as it is.

```quint
pure def canThreadsRead(s: Messages, ticket: int, count: int): bool =
  showingPane(s, Threads) and R::canAnswer(s.list, ticket) and count >= 0

pure def threadsRead(s: Messages, ticket: int, ok: bool, grant: P::Grant, count: int, further: bool): Messages =
  val sms = P::observe(s.sms, grant)
  val good = ok and P::allows(sms)
  { ...s, sms: sms, list: R::answer(s.list, good), threads: if (good) count else 0, moreThreads: good and further and count > 0 }
```

### The phone reports how many conversations are unread, for the list and Home

Home shows the unread card while any conversation is unread.

```quint
pure def canUnreadReported(s: Messages, count: int): bool = count >= 0

pure def unreadReported(s: Messages, count: int): Messages = { ...s, unread: count }
```

### One tap on Home's unread card opens the conversation when exactly one is unread, and the list filtered to the unread ones when several are

`only` is the one unread conversation, or none.

```quint
pure def canOpenUnread(s: Messages, only: int): bool =
  showingPane(s, Threads) and readable(s) and s.unread > 0 and only >= 0 and (only > 0 implies s.unread == 1)

pure def openUnread(s: Messages, only: int): Moved =
  if (only > 0) openConversation(only, s) else relisted(false, UnreadThreads, s)
```

### No conversations, no matches, a failed read and missing access are told apart

```quint
pure def noThreads(s: Messages): bool =
  showingPane(s, Threads) and readable(s) and s.list.status == R::Loaded and s.threads == 0 and not(narrowed(s))
pure def noMatches(s: Messages): bool =
  showingPane(s, Threads) and readable(s) and s.list.status == R::Loaded and s.threads == 0 and narrowed(s)
pure def threadsFailed(s: Messages): bool = showingPane(s, Threads) and readable(s) and s.list.status == R::Failed
pure def smsNeeded(s: Messages): bool = s.front and not(readable(s))
```

### What the phone said is held only in the pane showing it, with the access it needs

Conversations are held only on the list and messages only in their
conversation. Contacts are held only on the foreground recipient picker
or the New message that owns its own recipient choices. A New visit can
show contacts inline before the owner picks To and can keep them while
the owner writes or closes the expanded chooser. Leaving the visit
forgets its choices and retires its read. "Older conversations", earlier
messages and more choices are offered only under rows.

```quint
pure def alwaysRowsOnlyWhileShowing(s: Messages): bool = and {
  s.threads >= 0, s.choices >= 0, s.unread >= 0,
  (s.threads > 0 or s.moreThreads) implies (showingPane(s, Threads) and readable(s)),
  s.moreThreads implies s.threads > 0,
  (s.shown.rows > 0 or s.earlier) implies (showingPane(s, Conversation) and readable(s)),
  s.earlier implies s.shown.rows > 0,
  (s.choices > 0 or s.moreChoices) implies (holdsChoices(s) and P::allows(s.book)),
  s.moreChoices implies s.choices > 0,
}
```

### The list can be empty, match nothing, fail, need access, and offer older conversations

```quint
pure def sometimesNoThreads(s: Messages): bool = noThreads(s)
pure def sometimesNoMatches(s: Messages): bool = noMatches(s) and s.chip == UnreadThreads
pure def sometimesThreadsFailed(s: Messages): bool = threadsFailed(s)
pure def sometimesSmsNeeded(s: Messages): bool = smsNeeded(s) and s.sms.asked
pure def sometimesOlderConversations(s: Messages): bool = s.moreThreads and s.list.status == R::Loaded
pure def sometimesUnreadForHome(s: Messages): bool = s.unread > 0 and not(s.front)
```

## Story: Give Alpha my messages and contacts

> As the owner, I want Alpha to ask for SMS access, and in the picker for
> my address book, once each, from a control I tap, and afterwards to send
> me to Settings.

### Alpha asks for SMS access, or in the picker for address-book access, only from the Allow control, and only once each

```quint
pure def permission(need: Need, s: Messages): P::Permission = if (need == SmsAccess) s.sms else s.book

pure def granted(need: Need, p: P::Permission, s: Messages): Messages =
  if (need == SmsAccess) { ...s, sms: p } else { ...s, book: p }

pure def canAllow(s: Messages, need: Need): bool =
  s.front and P::canAsk(permission(need, s)) and (need == SmsAccess or holdsChoices(s))

pure def allow(s: Messages, need: Need): Moved =
  { state: granted(need, P::ask(permission(need, s)), s), out: List(Prompt({ need: need })) }
```

### After asking, the control opens Android's Settings

```quint
pure def canGoToSettings(s: Messages, need: Need): bool = s.front and P::needsSettings(permission(need, s))

pure def goToSettings(s: Messages, need: Need): Moved = { state: s, out: List(OpenSettings) }
```

### Access that arrives reads the pane again, and access that goes forgets what it showed

```quint
pure def forgotten(need: Need, s: Messages): Messages =
  if (need == SmsAccess) { ...s, threads: 0, moreThreads: false, shown: blankPage, earlier: false, confirming: false }
  else { ...s, choices: 0, moreChoices: false }

pure def accessReported(s: Messages, need: Need, grant: P::Grant): Moved =
  val p = P::observe(permission(need, s), grant)
  val told = granted(need, p, s)
  val arrived = P::allows(p) and not(P::allows(permission(need, s)))
  if (not(P::allows(p))) { state: forgotten(need, told), out: List() }
  else if (arrived and need == SmsAccess and showingPane(s, Threads)) askThreads(false, told)
  else if (arrived and need == SmsAccess and showingPane(s, Conversation)) askPage(false, told)
  else if (arrived and need == ContactsAccess and holdsChoices(s)) askChoices(false, told)
  else { state: told, out: List() }
```

### Android's prompt is shown only when the owner taps Allow

```quint
pure def stepThePromptNeedsTheControl(before: Messages, via: str, after: Messages, out: List[Effect]): bool =
  out.some(e => match e { | Prompt(p) => true | _ => false }) implies via == "allow"
```

### Address-book access can be needed in the picker

```quint
pure def sometimesContactsNeeded(s: Messages): bool = showingPane(s, Picker) and not(P::allows(s.book)) and s.book.asked
```

## Story: Read a conversation

> As the owner, I want to open a conversation and read its messages, with
> their pictures, links, times and status, earlier ones on request, a failed
> message marked, and new messages shown as they arrive.

### Opening a conversation reads its messages from the phone

```quint
pure def askPage(further: bool, s: Messages): Moved =
  val page = R::ask(s.page)
  { state: { ...s, page: page }, out: List(ReadConversation({ ticket: page.ticket, thread: s.thread, further: further })) }

pure def openConversation(thread: int, s: Messages): Moved = askPage(false, { ...cleared(Conversation, s), thread: thread })

pure def canOpenThread(s: Messages, thread: int): bool = showingPane(s, Threads) and s.threads > 0 and thread > 0

pure def openThread(s: Messages, thread: int): Moved = openConversation(thread, s)
```

### Returning from Phone restores the conversation the Ask Alpha stage held

The stage remembers the conversation's registered thread number and the
list ticket from before the return. Messages reopens the thread on that
exact return, whether the list has already come to the front or is still
waiting to show. SMS access must still be available.

```quint
pure def canRestoreStageThread(s: Messages, thread: int, ticket: int): bool =
  s.pane == Threads and readable(s) and not(removing(s)) and thread > 0 and ticket > 0
    and (if (s.front) s.list.ticket == ticket + 1 and s.list.status != R::Idle else s.list.ticket == ticket)

pure def restoreStageThread(s: Messages, thread: int, ticket: int): Moved =
  openConversation(thread, { ...s, front: true })
```

### A message notification opens its exact conversation once access is available

The phone provides the thread identifier after an owner taps its private
notification. Alpha opens that thread even when the list is empty or
filtered. It keeps an active delete confirmation and only acknowledges the
notification after the conversation opens.

```quint
pure def canOpenNotice(s: Messages, thread: int): bool =
  s.front and readable(s) and thread > 0 and not(s.confirming) and not(removing(s))

pure def openNotice(s: Messages, thread: int): Moved =
  if (s.thread == thread) { state: s, out: List() } else openConversation(thread, s)

pure def stepNoticeOpensItsConversation(before: Messages, via: str, after: Messages): bool =
  via == "openNotice" implies (after.pane == Conversation and after.thread > 0 and readable(after)
    and not(before.confirming) and not(removing(before)))
```

### Back returns from a conversation or the picker to the list, and reads it again

In a New message the first Back closes its recipient picker. The next
returns to the list, keeping the owner's unsent New draft. In a
conversation that lists its people, the first Back closes the list.

“Go back to my conversations” in the launcher's New message uses that
same Back button. If the picker was open, the second press requires the
same editor and draft with the picker now closed. Ask Alpha reports the
list only after it appears. Nothing is sent.

In the standalone Messages app, the owner's draft field stays visible in a
conversation and in New message while the native Ask Alpha bar is visible.
When Android recreates the editor, the current revision wins over its initial
text. An unsent edit stays with its recipient and the account that wrote it.

```quint
pure def canBack(s: Messages): bool = s.front and s.pane != Threads and not(s.confirming)

pure def back(s: Messages): Moved = if (s.pane == New and s.newDraft.picking)
  { state: { ...s, newDraft: { ...s.newDraft, picking: false } }, out: List() }
  else if (s.people) { state: { ...s, people: false }, out: List() }
  else askThreads(false, cleared(Threads, s))
```

### Earlier messages are read only when the phone said there are more

```quint
pure def canEarlierMessages(s: Messages): bool = showingPane(s, Conversation) and s.earlier and s.page.status == R::Loaded

pure def earlierMessages(s: Messages): Moved = askPage(true, s)
```

### Only the newest read of the open conversation is shown, and it marks the shown messages read only where Alpha is the phone's SMS app

Each message shows its text, pictures, links, time and status as the phone
read them; a message whose send failed is marked. The phone says whether
the page showed unread incoming messages and whether Alpha holds the SMS
role, which Android requires to change what is read.

```quint
pure def fitsPage(p: Page): bool = p.failed >= 0 and p.partial >= 0 and p.failed + p.partial <= p.rows

pure def content(s: Messages): bool = s.shown.rows > s.shown.partial

pure def canPageRead(s: Messages, ticket: int, seen: Page): bool =
  showingPane(s, Conversation) and R::canAnswer(s.page, ticket) and fitsPage(seen)

pure def pageRead(s: Messages, ticket: int, ok: bool, grant: P::Grant, seen: Page, further: bool, unreadShown: bool, role: bool): Moved =
  val sms = P::observe(s.sms, grant)
  val good = ok and P::allows(sms)
  val page = if (good) seen else blankPage
  val read = { ...s, sms: sms, page: R::answer(s.page, good), shown: page, smsApp: role,
    earlier: good and further and page.rows > 0, confirming: s.confirming and page.rows > page.partial }
  if (unreadShown and role and page.rows > page.partial) { state: read, out: markRead(s.thread) }
  else { state: read, out: List() }
```

### A new message, or one sent, reads the list or the open conversation again

The rows already shown stay until the new read answers.

```quint
pure def canArrived(s: Messages): bool = s.front and (s.pane == Threads or s.pane == Conversation) and readable(s)

pure def arrived(s: Messages): Moved = if (s.pane == Threads) askThreads(false, s) else askPage(false, s)
```

### A conversation is open only in its pane, and a page holds no more failed or unreadable messages than it has

The selected thread is positive in Conversation and zero in every other
pane. The New draft has its own recipient, separate from the selected thread.

```quint
pure def alwaysAConversationIsOpenOnlyInItsPane(s: Messages): bool =
  (if (s.pane == Conversation) s.thread > 0 else s.thread == 0)
    and (s.pane != Threads implies s.front) and fitsPage(s.shown)
```

### Messages are marked read only from the open conversation's newest read that showed them, and only where Alpha is the SMS app

Listing conversations never marks anything read.

```quint
pure def stepMarkedReadOnlyWhenShown(before: Messages, via: str, after: Messages, out: List[Effect]): bool =
  out.some(e => match e { | MarkRead(m) => true | _ => false }) implies
    (via == "pageRead" and after.smsApp and content(after) and before.pane == Conversation
      and out == markRead(before.thread))
```

### A conversation can show a failed message, messages Alpha cannot show, earlier messages, and new ones being read

In native Messages, Ask Alpha can request an earlier page from the
visible list or an already-read ordinary conversation. A request that
loses its visit or permission cannot confirm. Loading history through
Ask Alpha must leave unread messages unread.

```quint
pure def sometimesFailedMessage(s: Messages): bool = s.shown.failed > 0 and s.earlier
pure def sometimesPartialMessages(s: Messages): bool = s.shown.partial > 0 and content(s)
pure def sometimesRereadKeepsRows(s: Messages): bool = s.shown.rows > 0 and s.page.status == R::Loading
pure def sometimesMarkedReadAsSmsApp(s: Messages): bool = s.smsApp and content(s) and s.page.ticket > 1
```

## Story: Act on a message

> As the owner, I want to copy a message, call the other person, open in
> the messaging app what Alpha cannot show, and delete a message only after
> I confirm it.

### A tap toggles message actions and a stationary hold opens them

A tap on a message opens or closes its actions. A stationary primary
press opens the actions while held and releasing it keeps them open.
Moving to scroll or cancelling the press opens no actions. Following an
inline link or selecting text leaves the message menu alone. Standalone
Messages hands Browser only the tapped web address, with no sender,
conversation or message text. A failed handoff leaves the conversation in
front and tells the owner the link could not be opened.

```quint
type MessageGesture = TapMessage | StationaryHold | HoldRelease | ScrollOrCancel | InlineLinkOrSelection

pure def actionsMenuAfter(menuOpen: bool, gesture: MessageGesture): bool =
  match gesture {
    | TapMessage => not(menuOpen)
    | StationaryHold => true
    | HoldRelease => menuOpen
    | ScrollOrCancel => menuOpen
    | InlineLinkOrSelection => menuOpen
  }

pure def lawScrollCancelOrLinkNeverOpensActions(gesture: MessageGesture): bool =
  (gesture == ScrollOrCancel or gesture == InlineLinkOrSelection) implies not(actionsMenuAfter(false, gesture))

pure def lawStationaryHoldOpensAndReleaseKeepsActions(menuOpen: bool): bool =
  actionsMenuAfter(actionsMenuAfter(menuOpen, StationaryHold), HoldRelease)
```

### Copy puts a message's text on the clipboard, Call opens Phone with the number, and a message Alpha cannot show opens in the messaging app; none changes anything here

Call hands off the current thread and page ticket. Phone opens the keypad
with the one participant's number and keeps Ask Alpha open at its current
height. The owner uses Phone's Call control to start a call.

```quint
pure def canCopy(s: Messages): bool = showingPane(s, Conversation) and content(s) and not(s.confirming)

pure def copy(s: Messages): Moved = { state: s, out: List(CopyText) }

pure def canCall(s: Messages): bool = showingPane(s, Conversation) and not(s.confirming)

pure def call(s: Messages): Moved = { state: s, out: List(OpenPhone({ thread: s.thread, ticket: s.page.ticket })) }

pure def canOpenElsewhere(s: Messages): bool = showingPane(s, Conversation) and s.shown.partial > 0 and not(s.confirming)

pure def openElsewhere(s: Messages): Moved = { state: s, out: List(OpenMessagingApp) }

pure def stepHandingOnChangesNothing(before: Messages, via: str, after: Messages): bool =
  (via == "copy" or via == "call" or via == "openElsewhere") implies after == before
```

### Keep clipboard feedback on the selected message's menu

The open action menu shows “Copied!” for 1.4 seconds after the phone
copies the selected message. If the phone rejects the write, the menu
says “Copy failed” and lets the owner try again. Closing the menu or
selecting another message clears its feedback.

```quint
type CopyFeedback = NoCopyFeedback | CopiedFeedback | CopyFailedFeedback

pure val copiedNoticeMs = 1400

pure def copyFeedbackShown(
  menuOpen: bool, sameMessage: bool, feedback: CopyFeedback, elapsedMs: int
): CopyFeedback =
  if (not(menuOpen) or not(sameMessage)) NoCopyFeedback
  else if (feedback == CopiedFeedback and elapsedMs >= copiedNoticeMs) NoCopyFeedback
  else feedback

pure def copyFeedbackAllowsRetry(feedback: CopyFeedback): bool = feedback == CopyFailedFeedback

pure def lawClosingOrSwitchingMessageClearsCopyFeedback(
  menuOpen: bool, sameMessage: bool, feedback: CopyFeedback, elapsedMs: int
): bool =
  (not(menuOpen) or not(sameMessage)) implies copyFeedbackShown(menuOpen, sameMessage, feedback, elapsedMs) == NoCopyFeedback
```

### "Delete message?" is asked over a message that is shown, and Keep closes it

It is not asked while the conversation lists its people.

```quint
pure def canAskDelete(s: Messages): bool =
  showingPane(s, Conversation) and content(s) and not(s.confirming) and not(removing(s)) and not(s.people)

pure def askDelete(s: Messages): Messages = { ...s, confirming: true }

pure def canKeep(s: Messages): bool = s.confirming

pure def keep(s: Messages): Messages = { ...s, confirming: false }
```

### Confirming removes the message under a new number, never during a call that may be an emergency call

`clear` is Phone's fact that no call which may be an emergency call is
live.

```quint
pure def canConfirmDelete(s: Messages, clear: bool): bool = s.confirming and not(removing(s)) and clear

pure def confirmDelete(s: Messages, clear: bool): Moved =
  val removal = A::dispatch(A::record(A::plan(s.removal.id + 1)))
  { state: { ...s, confirming: false, removal: removal }, out: removeMessage(removal.id) }
```

### The phone's answer ends the removal it names, and the conversation is read again unless it was refused

Android can queue the exact message for deletion. Alpha offers Undo for
that receipt while the Android window is open. The same receipt confirms
deletion or that the message was kept. When Alpha cannot read a settled
outcome, the outcome stays unknown.

```quint
pure def canRemoved(s: Messages, id: int): bool = A::canConclude(s.removal, id)

pure def removed(s: Messages, id: int, done: bool, known: bool): Moved =
  val after = { ...s, removal: A::conclude(s.removal, done, known) }
  if (after.removal.outcome != A::Refused and showingPane(s, Conversation) and readable(s)) askPage(false, after)
  else { state: after, out: List() }

pure def canRemovalLost(s: Messages): bool = removing(s)

pure def removalLost(s: Messages): Moved = removed(s, s.removal.id, false, false)
```

### A message is removed only by confirming, once

```quint
pure def stepRemovingNeedsTheConfirmation(before: Messages, via: str, after: Messages, out: List[Effect]): bool =
  out.some(e => match e { | RemoveMessage(r) => true | _ => false }) implies
    (via == "confirmDelete" and before.confirming and not(removing(before))
      and out == removeMessage(before.removal.id + 1))
```

### The question is asked only over a message that is shown, and a removal is never recorded without being sent

```quint
pure def alwaysDeleteIsAskedOverAMessage(s: Messages): bool =
  (s.confirming implies (showingPane(s, Conversation) and content(s) and not(removing(s))))
    and s.removal.id >= 0 and s.removal.outcome != A::Recorded
    and (s.removal.id == 0 implies s.removal.outcome == A::Planned)
```

### A removal under way ends

It ends with the phone's answer, or as unknown when Alpha stops waiting
for one.

```quint
pure def leadsToARemovalEnds(s: Messages, later: Messages): bool = removing(s) implies not(removing(later))

pure val fair_removed = "weak"
pure val fair_removalLost = "weak"
```

### A message can be deleted, refused, or end unknown

```quint
pure def sometimesDeleted(s: Messages): bool = s.removal.outcome == A::Confirmed and s.page.status == R::Loading
pure def sometimesDeleteRefused(s: Messages): bool = s.removal.outcome == A::Refused and content(s)
pure def sometimesDeleteUnknown(s: Messages): bool = s.removal.outcome == A::Unknown and showingPane(s, Conversation)
pure def sometimesDeleteAsked(s: Messages): bool = s.confirming and s.shown.failed > 0
```

## Story: Know who I'm writing with

> As the owner, I want to see who wrote each message in a group, and to go
> from a conversation to the contact of anyone in it, or add a number to my
> contacts, and then come back to the conversation.

### In a conversation with several people, each run of received messages names its sender

A run is the messages one person sent in a row, each within five minutes
of the one before. In a conversation with several people the first message
of a run received shows its sender's name, or their number where no contact
holds it, and its last shows their initials. A conversation with one person
and the owner's own messages show neither. The time and status of a message
show under the last message of its run, and under any message that failed
or is still being sent.

```quint
pure val runGapMs = 300000

pure def continuesRun(sameSender: bool, sinceMs: int): bool = sameSender and 0 <= sinceMs and sinceMs <= runGapMs

pure def namesSender(several: bool, incoming: bool, continuesPrevious: bool): bool =
  several and incoming and not(continuesPrevious)

pure def marksSender(several: bool, incoming: bool, continuedByNext: bool): bool =
  several and incoming and not(continuedByNext)

pure def stampsMessage(continuedByNext: bool, finished: bool): bool = not(continuedByNext) or not(finished)

pure def lawOnePersonNamesNoSender(incoming: bool, continuesPrevious: bool): bool =
  not(namesSender(false, incoming, continuesPrevious)) and not(marksSender(false, incoming, continuesPrevious))

pure def lawTheOwnersMessagesNameNoSender(several: bool, continuesPrevious: bool): bool =
  not(namesSender(several, false, continuesPrevious)) and not(marksSender(several, false, continuesPrevious))

pure def lawARunNeverOutlastsItsGap(sameSender: bool): bool = not(continuesRun(sameSender, runGapMs + 1)) and not(continuesRun(false, 0))
```

### The title of a conversation with one person opens them in Contacts, and a group's lists its people

Where the phone offers Contacts, tapping the title of a conversation with
one person opens their contact in Contacts, where it can be changed, or a new contact holding the number
where no contact holds it. Where Alpha may read contacts, a conversation with
one number no contact holds, other than a short code of six digits or
fewer, also offers Add contact under its title. Tapping
the title of a conversation with several people lists them, each by name or
number, and tapping one opens them the same way. `count` is the number of
people the phone listed for the conversation.

```quint
pure def isShortCode(digits: int): bool = digits <= 6

pure def canOpenPeople(s: Messages, count: int): bool =
  showingPane(s, Conversation) and count > 1 and not(s.people) and not(s.confirming)

pure def openPeople(s: Messages, count: int): Messages = { ...s, people: true }

pure def canClosePeople(s: Messages): bool = s.people

pure def closePeople(s: Messages): Messages = { ...s, people: false }

pure def canOpenPerson(s: Messages, at: int, count: int): bool =
  showingPane(s, Conversation) and not(s.confirming) and 0 <= at and at < count and (count > 1 implies s.people)

pure def openPerson(s: Messages, at: int, count: int): Moved =
  { state: { ...s, people: false, returning: s.thread }, out: List(OpenPerson({ thread: s.thread, at: at })) }

pure def alwaysPeopleAreListedOnlyInTheirConversation(s: Messages): bool =
  s.people implies (showingPane(s, Conversation) and not(s.confirming))

pure def stepOpeningAPersonOnlyRemembersTheConversation(before: Messages, via: str, after: Messages, out: List[Effect]): bool =
  out.some(e => match e { | OpenPerson(p) => true | _ => false }) implies
    (via == "openPerson" and before.pane == Conversation and after == { ...before, people: false, returning: before.thread }
      and out.length() == 1)
```

### Coming back from Contacts opens the conversation the person was opened from

When the contact or the new contact opened from a conversation is closed or
saved in Contacts, Contacts hands back and Messages opens that conversation
again, reading its messages and their names afresh; the phone's own contact
editor does not hand back. Messages holds that conversation only while it
shows it, while it is away, or on the list it comes back to, and moving to
any pane forgets it: Back from the conversation, opening any conversation,
or starting a new message.

```quint
pure def canReturnToPerson(s: Messages): bool = showingPane(s, Threads) and readable(s) and s.returning > 0 and not(removing(s))

pure def returnToPerson(s: Messages): Moved = openConversation(s.returning, s)

pure def stepComingBackOpensThatConversation(before: Messages, via: str, after: Messages): bool =
  via == "returnToPerson" implies (before.returning > 0 and after.pane == Conversation
    and after.thread == before.returning and after.returning == 0 and after.page.status == R::Loading)

pure def alwaysTheConversationToComeBackToIsHeldOnlyOnItsWay(s: Messages): bool =
  s.returning > 0 implies (s.pane == Threads or (s.pane == Conversation and s.thread == s.returning))
```

### A group can list its people, and a person handed to Contacts can be waited for

```quint
pure def sometimesPeopleListed(s: Messages): bool = s.people and s.shown.rows > 0
pure def sometimesAwayWithAPerson(s: Messages): bool = not(s.front) and s.returning > 0
```

## Story: Start a new message

> As the owner, I want to address a new message to one person or several,
> picking from my contacts as they are now or typing numbers, to see each
> recipient as a tag with their name, and to keep writing the same New
> message while addressing it.

### New message reads the contacts that have a number and brings back the owner's unsent New draft

The contacts are read afresh each time a New visit opens and each time its
To field opens, so a contact added in Contacts meanwhile is offered. A saved
New draft comes back with its text and pictures, and a kept recipient stays
only alongside kept text or pictures: a draft that holds recipients alone
opens with To empty.

With an empty current draft slot, standalone Messages asks Core to confirm
that the matching earlier encrypted slot is empty. Core answers only whether
that slot is present, empty or unavailable. If the earlier draft is present
or Core cannot confirm the read, Messages leaves the earlier draft and any
pending send intact. The same check applies when opening an empty draft for
an existing conversation.

Message from a contact card or voicemail opens this same New draft. Where To
is then empty it fills To with the selected number; where a recipient stayed
with kept text or pictures, it leaves that recipient and the text in place
and adds nothing. It leaves Send to the owner. The address belongs to the receiving
Messages route, and it can be saved only after that route has opened New.
In a standalone task the handoff carries the one selected number to
Messages, without a contact name, voicemail transcript, message body or
send request. It leaves the original record open. A second handoff cannot
replace a draft already open or change a recipient the owner kept.
If opening the draft or saving the address fails, the owner can retry while
that route and, once open, that New visit are still current.

```quint
pure def askChoices(further: bool, s: Messages): Moved =
  val picker = R::ask(s.picker)
  { state: { ...s, picker: picker }, out: List(ReadChoices({ ticket: picker.ticket, further: further })) }

pure def canNewMessage(s: Messages): bool = showingPane(s, Threads)

pure def newMessage(s: Messages): Moved = askChoices(false, cleared(Picker, s))

pure def canStartNewDraft(s: Messages, revision: int, thread: int): bool = canNewMessage(s) and revision >= 0 and thread >= 0

pure def startNewDraft(s: Messages, revision: int, thread: int): Moved =
  val draft = { visit: s.newDraft.visit + 1, revision: revision, recipient: thread, picking: false }
  askChoices(false, { ...cleared(New, s), newDraft: draft })

pure def holdsNewDraft(s: Messages, visit: int): bool = showingPane(s, New) and s.newDraft.visit == visit
```

### The current New address names the Messages stage beside Ask Alpha

The stage and its Full strip name the recipients of the open New draft. The
name is read only for its current validated numbers and while Contacts
access permits it. The phone shows the numbers themselves when it cannot
name them. Editing To keeps the same New draft and Ask Alpha history.

```quint
type NewStageLabel = NoStageRecipients | ContactNames | RawNumbers

pure def newStageLabel(
  inNew: bool, hasValidatedNumbers: bool, contactsPermitted: bool, namesResolved: bool
): NewStageLabel =
  if (not(inNew) or not(hasValidatedNumbers)) NoStageRecipients
  else if (contactsPermitted and namesResolved) ContactNames
  else RawNumbers

pure def lawNewStageShowsNumbersWithoutContactsAccess(inNew: bool, namesResolved: bool): bool =
  inNew implies newStageLabel(inNew, true, false, namesResolved) == RawNumbers
```

### A current Android text request opens New only when its saved draft is empty

Opening Messages from Android can fill To and the text of the next New
draft. The exact request opens an empty New visit from the Messages list
after the phone confirms that its saved draft is empty. Only the admitted
visit can save the request's address and text, after checking the request
and draft again. The phone acknowledges only the exact still-current
request whose fill was saved. Replacing a request leaves any admitted
save in place. If it was replaced before any save, its exact untouched
empty New visit returns to the list, where the phone can take the newer
request. An opening the owner has started using stays in front and the
phone leaves its draft to the owner. Send stays with the owner.

The encrypted New draft keeps the admitted request's token and revision
with the fill. That evidence stays available through owner edits and send
settlement. After a restart the phone can acknowledge the same still-current
request from that evidence without opening or filling the draft again.

```quint
pure def canOpenAndroidDraft(s: Messages, requestCurrent: bool, empty: bool, revision: int): bool =
  requestCurrent and empty and canStartNewDraft(s, revision, 0)

pure def openAndroidDraft(s: Messages, requestCurrent: bool, empty: bool, revision: int): Moved =
  startNewDraft(s, revision, 0)

pure def stepAndroidDraftOpensItsNewVisit(before: Messages, via: str, after: Messages): bool =
  via == "openAndroidDraft" implies (before.front and before.pane == Threads and after.front and after.pane == New
    and after.newDraft.visit == before.newDraft.visit + 1 and after.newDraft.revision >= 0
    and after.newDraft.recipient == 0 and not(after.newDraft.picking))

pure val eval_witness_canOpenAndroidDraft = ("show", ("openAndroidDraft", true, true, 0))

pure def canAbandonAndroidDraft(s: Messages, visit: int, revision: int, untouched: bool): bool =
  untouched and canBack(s) and holdsNewDraft(s, visit) and s.newDraft.revision == revision
    and s.newDraft.recipient == 0 and not(s.newDraft.picking)

pure def abandonAndroidDraft(s: Messages, visit: int, revision: int, untouched: bool): Moved = back(s)

pure val eval_witness_canAbandonAndroidDraft =
  ("show", ("openAndroidDraft", true, true, 0), ("abandonAndroidDraft", 1, 0, true))
```

### The owner can write before choosing To, then adjust To without moving or losing the message

The New draft's bytes and address are held together on the phone. The
view names the exact visit when editing it. An older view cannot displace
the current selection, mutate the draft, or close its recipient picker.

To shows each recipient as a tag: the contact's name where a contact holds
the number, else the number as the phone formats it, named afresh each time
it is shown. Choosing a contact's number, or a typed number the owner
confirms, adds it in the order chosen and keeps the contacts open for
another; a chosen number is marked in the list, and choosing it again
removes it. A contact with several numbers is offered once for each.
Tapping a tag selects it, with a control that removes it. Turning to the
message closes the contacts, and a number typed in To becomes a tag; Send
waits while To holds typing. Several recipients make one group message.

In a standalone New draft with empty Message and To fields and no recipient
or picture, Ask Alpha can offer to fill Message with reviewed single-line
text. The owner reviews the exact text before it is saved. The same New
draft displays the kept text and stays unaddressed. Its earlier offer
expires if the owner edits the draft or To, or leaves the visit.
The edit writes only the local draft and leaves focus in place. It can be
offered when the call state is unknown. A call reported live retires the
offer before the draft write.

```quint
pure def canEditNewDraft(s: Messages, visit: int, revision: int, thread: int): bool =
  holdsNewDraft(s, visit) and revision > s.newDraft.revision and thread >= 0

pure def editNewDraft(s: Messages, visit: int, revision: int, thread: int): Messages =
  { ...s, newDraft: { ...s.newDraft, revision: revision, recipient: thread } }

pure def canOpenNewContacts(s: Messages, visit: int): bool = holdsNewDraft(s, visit) and not(s.newDraft.picking)

pure def openNewContacts(s: Messages, visit: int): Moved =
  askChoices(false, { ...s, newDraft: { ...s.newDraft, picking: true } })

pure def canCloseNewContacts(s: Messages, visit: int): bool = holdsNewDraft(s, visit) and s.newDraft.picking

pure def closeNewContacts(s: Messages, visit: int): Messages = { ...s, newDraft: { ...s.newDraft, picking: false } }

pure def alwaysOnlyNewHoldsItsDraft(s: Messages): bool =
  s.newDraft.visit >= 0 and (s.pane != New implies s.newDraft == { ...blankNew, visit: s.newDraft.visit })

pure def stepNewAddressStaysInTheDraft(before: Messages, via: str, after: Messages): bool =
  via == "editNewDraft" implies (after.pane == New and after.thread == 0 and after.newDraft.visit == before.newDraft.visit)
```

### Backspace in an empty To field selects the last tag, and a second Backspace removes it

Backspace with a tag selected and nothing typed removes that tag. Any other
key, or Backspace while something is typed, changes no tag and lets go of a
selected one. `tags` is how many tags To holds, and `typed` whether
anything is typed after them.

```quint
type ToKey = Backspace | OtherKey
type TagChange = KeepTags | SelectLastTag | RemoveSelectedTag | UnselectTag

pure def tagChangeAfter(tags: int, selected: bool, typed: bool, pressed: ToKey): TagChange =
  if (pressed == Backspace and not(typed) and tags > 0 and selected) RemoveSelectedTag
  else if (pressed == Backspace and not(typed) and tags > 0) SelectLastTag
  else if (selected) UnselectTag
  else KeepTags

pure def lawASecondBackspaceRemovesTheLastTag(tags: int): bool =
  tags > 0 implies (tagChangeAfter(tags, false, false, Backspace) == SelectLastTag
    and tagChangeAfter(tags, true, false, Backspace) == RemoveSelectedTag)

pure def lawOnlyBackspaceInAnEmptyFieldRemovesATag(tags: int, selected: bool, typed: bool, pressed: ToKey): bool =
  tagChangeAfter(tags, selected, typed, pressed) == RemoveSelectedTag implies (pressed == Backspace and not(typed) and selected)
```

### Two numbers are one recipient when all their digits agree, or their last ten where at most one names its country

Where each number has at least ten digits and at most one of them starts
with +, their last ten digits decide; otherwise every digit must agree. A
number without digits is no one's. This decides whether To already holds a
number, which contacts are marked chosen, and which contact holds the number
of a conversation. `digits` and `otherDigits` count each number's digits.

```quint
pure def numbersMatch(digits: int, otherDigits: int, sameDigits: bool, sameLastTen: bool, bothInternational: bool): bool =
  digits > 0 and (sameDigits or (not(bothInternational) and digits >= 10 and otherDigits >= 10 and sameLastTen))

pure def lawANumberWithoutDigitsMatchesNone(otherDigits: int, sameDigits: bool, sameLastTen: bool, bothInternational: bool): bool =
  not(numbersMatch(0, otherDigits, sameDigits, sameLastTen, bothInternational))

pure def lawShortOrInternationalNumbersMatchOnlyWhole(digits: int, otherDigits: int, sameDigits: bool, sameLastTen: bool, bothInternational: bool): bool =
  (bothInternational or digits < 10 or otherDigits < 10)
    implies (numbersMatch(digits, otherDigits, sameDigits, sameLastTen, bothInternational) implies sameDigits)
```

### To takes a number once, up to the phone's limit, and says when it is full

A number To already holds is not added again. To holds at most as many
recipients as the phone sends one group message to, ten; once it holds
that many it says it is full and offers no further contact, and a typed or
pasted number that did not fit stays typed in To, where Send waits for it.
`held` is how many recipients To holds, `limit` the phone's limit, and
`already` whether To holds the number.

```quint
pure def addsRecipient(held: int, limit: int, already: bool): bool = not(already) and 0 <= held and held < limit

pure def toIsFull(held: int, limit: int): bool = held >= limit

pure def lawARecipientIsAddedOnce(held: int, limit: int): bool = not(addsRecipient(held, limit, true))

pure def lawAFullToTakesNoOne(held: int, limit: int, already: bool): bool =
  toIsFull(held, limit) implies not(addsRecipient(held, limit, already))
```

### Once a New message is sent and its draft cleared, Messages opens the conversation it went to

The conversation is the one the phone holds for exactly those recipients,
the existing one where they already have one.

```quint
pure def canFinishNewDraft(s: Messages, visit: int, revision: int, thread: int): bool =
  holdsNewDraft(s, visit) and s.newDraft.revision == revision and thread > 0 and s.newDraft.recipient == thread

pure def finishNewDraft(s: Messages, visit: int, revision: int, thread: int): Moved = openConversation(thread, s)

pure def stepASentNewMessageOpensItsConversation(before: Messages, via: str, after: Messages): bool =
  via == "finishNewDraft" implies (after.pane == Conversation and after.thread == before.newDraft.recipient
    and after.newDraft == { ...blankNew, visit: before.newDraft.visit })
```

### A search starts the choices afresh, the one typed in To once typing pauses, and more are read only when the phone said there are more

Retry and the To field's submit read at once. Each key typed into To
keeps the choices shown and asks afresh, so an answer to what was typed
before is refused, but the phone is read only once
[typing pauses](../../kit/read.md), and the choices shown stay until it
answers.

Ask Alpha can press More contacts in the standalone New draft with address
book access held and To still empty. The next page keeps the current picker
and earlier contact rows in order, without choosing a recipient. The contact
rows and address-book cursor stay private to Messages.

```quint
pure def canFindChoices(s: Messages): bool = holdsChoices(s) and P::allows(s.book)

pure def findChoices(s: Messages): Moved = askChoices(false, { ...s, choices: 0, moreChoices: false })

pure def canTypeChoices(s: Messages, now: int): bool = canFindChoices(s)

pure def typeChoices(s: Messages, now: int): Moved =
  val picker = R::ask(s.picker)
  { state: { ...s, picker: picker, pickerWait: R::pauseTyping(picker, now) }, out: List() }

pure def choicesWait(s: Messages): bool = holdsChoices(s) and R::pausedForTyping(s.pickerWait, s.picker)

pure def canChoicesDue(s: Messages, now: int): bool = holdsChoices(s) and R::typingPaused(s.pickerWait, s.picker, now)

pure def choicesDue(s: Messages, now: int): Moved =
  { state: { ...s, pickerWait: R::noTypingPause }, out: List(ReadChoices({ ticket: s.picker.ticket, further: false })) }

pure def stepTypingInToReadsNothingAtOnce(before: Messages, via: str, after: Messages, out: List[Effect]): bool =
  via == "typeChoices" implies out == List()

pure def sometimesTheChoicesWaitForTypingToPause(s: Messages): bool = choicesWait(s)

pure def canLoadMoreChoices(s: Messages): bool = holdsChoices(s) and s.moreChoices and s.picker.status == R::Loaded

pure def loadMoreChoices(s: Messages): Moved = askChoices(true, s)
```

### Only the newest read of the choices is shown, with what Android says about address-book access

```quint
pure def canChoicesRead(s: Messages, ticket: int, count: int): bool =
  holdsChoices(s) and R::canAnswer(s.picker, ticket) and count >= 0

pure def choicesRead(s: Messages, ticket: int, ok: bool, grant: P::Grant, count: int, further: bool): Messages =
  val book = P::observe(s.book, grant)
  val good = ok and P::allows(book)
  { ...s, book: book, picker: R::answer(s.picker, good), choices: if (good) count else 0, moreChoices: good and further and count > 0 }
```

### A read of the choices that found no one is told apart from a failed read and missing access

The picker or New message says there are no choices only when the
phone allows the address book and its newest read of the choices
answered with none.

```quint
pure def noChoices(s: Messages): bool =
  holdsChoices(s) and P::allows(s.book) and s.picker.status == R::Loaded and s.choices == 0
```

### Choosing a contact's number, or typing one, opens that conversation

`thread` is the phone's conversation for the number; a number is typed
without a choice only when the phone judged it a number.

```quint
pure def canChoose(s: Messages, thread: int, typed: bool): bool =
  showingPane(s, Picker) and thread > 0 and (typed or s.choices > 0)

pure def choose(s: Messages, thread: int, typed: bool): Moved = openConversation(thread, s)
```

### A picture from Files is offered in a new recipient picker and can join only its chosen empty draft

Files and Photos can offer a picture. The picker names it while the owner
chooses. Only choosing a recipient from that picker can give it to the composer. Back, showing a
different conversation, or leaving clears the offer. The composer checks
the chosen draft and the phone's picture messaging capability before it
takes the attachment. Sending still needs the owner's ordinary Send.

```quint
pure def canNewPictureMessage(s: Messages): bool = canNewMessage(s)

pure def newPictureMessage(s: Messages): Moved =
  askChoices(false, { ...cleared(Picker, s), offeredPicture: s.picker.ticket + 1 })

pure def canChoosePictureRecipient(s: Messages, thread: int, typed: bool): bool =
  s.offeredPicture > 0 and canChoose(s, thread, typed)

pure def choosePictureRecipient(s: Messages, thread: int, typed: bool): Moved =
  val opened = openConversation(thread, s)
  { ...opened, state: { ...opened.state, offeredPicture: s.offeredPicture } }

pure def canClearPictureOffer(s: Messages, ticket: int): bool = s.offeredPicture > 0 and s.offeredPicture == ticket

pure def clearPictureOffer(s: Messages, ticket: int): Messages = { ...s, offeredPicture: 0 }

pure def alwaysAnOfferedPictureBelongsToAPane(s: Messages): bool =
  s.offeredPicture > 0 implies s.front and (s.pane == Picker or s.pane == Conversation)

pure def stepOnlyThePicturePickerNamesTheReply(before: Messages, via: str, after: Messages): bool =
  (after.offeredPicture > 0 and after.pane == Conversation and before.pane != Conversation) implies
    (via == "choosePictureRecipient" and before.pane == Picker and before.offeredPicture == after.offeredPicture)
```

### The picker can offer more choices, and a chosen recipient opens a conversation

```quint
pure def sometimesMoreChoices(s: Messages): bool = s.moreChoices and s.picker.status == R::Loaded
pure def sometimesChosenConversation(s: Messages): bool = showingPane(s, Conversation) and s.picker.ticket > 0 and s.shown.rows > 0
```

## Story: Ask Alpha about my texts

> As the owner, I want to ask Alpha who messaged me today, whether I missed
> any messages, and for a summary of today's texts or of my texts with one
> person, and to get the answer from the texts on my phone at once, with
> nothing sent, changed or marked read.

### The agent reads only the recent texts the owner asked about, and changes nothing

When the owner's message asks about their texts, the agent's read
(`messages_read_recent`) runs at once, with no card to approve in Ask
Alpha, once the reply that offered it is complete: it sends, writes and
marks nothing, and what it shares goes only to the owner's own agent, which
answers that message from it. A read the owner asked to approve first shows
its card as the other reads do.

The read names a span (today, since the phone's local midnight; the last
seven days; or every text), may ask for unread texts only, and may name one
person. The phone starts with its newest conversations and the newest
texts in each. It can read up to eight pages at either level to reach
matching rows, and stops once the requested span or row limit is reached.
It shares at most
twelve conversations and the newest twenty texts of each, oldest first: a
text's direction, its local time, whether it is still unread and at most
500 characters of its words. It says when a conversation, or the phone,
holds more than it shared. An unread-only read shares received texts not
yet read, and no conversation without one. A conversation is named as the
list names it: its contacts' names, and readable numbers for the rest.

For a person the owner named, the phone looks in Contacts. One matching
contact with one number shares only that number’s one-to-one conversation.
No match reports that the contact was not found. Multiple choices report
ambiguity, even when just one of those numbers has an existing conversation.
Both answers share no texts. Without SMS access, off an Alpha image, or once Alpha
is no longer showing, nothing is read and the agent is told the read never
ran.

```quint
pure def textShared(inSpan: bool, incoming: bool, read: bool, unreadOnly: bool): bool =
  inSpan and (not(unreadOnly) or (incoming and not(read)))

pure def lawNothingOutsideTheAskedSpanIsShared(incoming: bool, read: bool, unreadOnly: bool): bool =
  not(textShared(false, incoming, read, unreadOnly))

pure def lawAnUnreadOnlyReadSharesOnlyReceivedTextsNotYetRead(inSpan: bool, incoming: bool, read: bool): bool =
  textShared(inSpan, incoming, read, true) implies (incoming and not(read))
```
