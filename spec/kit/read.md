# Read

Something Alpha reads from outside: the phone, the resident agent or the
cloud. An answer can arrive late or not at all, so each asking takes a new
ticket and only the newest ticket's answer counts.

## Story: Read from outside

> As the owner, I want what I see to be the answer to the last thing asked,
> never an older answer that arrived late.

### A read is idle, loading, loaded or failed, under the ticket of its last asking

```quint
type Status = Idle | Loading | Loaded | Failed
type Read = { status: Status, ticket: int }

pure val unread: Read = { status: Idle, ticket: 0 }
```

### Asking again takes the next ticket, whatever came before

```quint
pure def ask(r: Read): Read = { status: Loading, ticket: r.ticket + 1 }
```

### Only the newest ticket's answer is taken, once

```quint
pure def canAnswer(r: Read, ticket: int): bool = r.status == Loading and ticket == r.ticket

pure def answer(r: Read, ok: bool): Read = { ...r, status: if (ok) Loaded else Failed }
```

### An answer to an older asking is refused

```quint
pure def lawAnOlderAnswerIsRefused(ticket: int, earlier: int, ok: bool): bool =
  earlier <= ticket implies not(canAnswer(ask({ status: Loading, ticket: ticket }), earlier))
```

### An answer is not taken twice

```quint
pure def lawAnAnswerIsTakenOnce(ticket: int, ok: bool): bool =
  not(canAnswer(answer({ status: Loading, ticket: ticket }, ok), ticket))
```

### A read left behind returns to idle under its ticket, and one retired while loading fails

```quint
pure def drop(r: Read): Read = { ...r, status: Idle }

pure def retire(r: Read): Read = if (r.status == Loading) { ...r, status: Failed } else r
```

### A dropped or retired read refuses later answers and keeps its ticket

```quint
pure def lawADroppedOrRetiredReadRefusesAnswers(status: Status, ticket: int, offered: int): bool =
  val r = { status: status, ticket: ticket }
  val d = drop(r)
  val t = retire(r)
  not(canAnswer(d, offered)) and d.ticket == ticket
    and not(canAnswer(t, offered)) and t.ticket == ticket
    and (status != Loading implies t == r)
```

### A read asked while the owner types goes out only once typing pauses, and an answer to an earlier asking is refused at once

A search field asks again at each key. The asking takes its ticket at once,
so whatever answers an earlier asking is refused, but the read is sent only
once no key has been typed for `typingPause` milliseconds. The wait is behind as
soon as the read is asked again, answered, dropped or retired.

```quint
type TypingPause = { ticket: int, at: int }

pure val noTypingPause: TypingPause = { ticket: 0, at: 0 }

pure val typingPause = 300

pure def pauseTyping(r: Read, now: int): TypingPause = { ticket: r.ticket, at: now + typingPause }

pure def pausedForTyping(w: TypingPause, r: Read): bool = r.status == Loading and w.ticket == r.ticket

pure def typingPaused(w: TypingPause, r: Read, now: int): bool = pausedForTyping(w, r) and now >= w.at

pure def lawATypingPauseIsBehindOnceAskedAgain(ticket: int, at: int): bool =
  not(pausedForTyping({ ticket: ticket, at: at }, ask({ status: Loading, ticket: ticket })))
```
