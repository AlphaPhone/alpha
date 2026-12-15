# Mail notices

New mail noticed while Inbox is closed: the shell configures the phone's
mail history worker (`@elizaos/plugin-inbox-client`) with the grant of
the account selected in the [list](./index.md) and the current owner's
cloud identity. The native worker owns the durable checkpoint,
notification permission, background checks and exact taps. Inbox shows
the worker's reported status in Settings, opens Android notification
settings from the same row, and validates the opened message before
spending an Ask Alpha tap.

## Story: Hear about new mail

> As the owner, I want to choose which mailbox sends notices, see when
> mail checks fall behind and turn off notices even after losing access.

### Only a connected mailbox with mail access and notification permission can start checks, and a selected mailbox can always stop them

Native Inbox shows the worker's status for the current owner and mailbox.
A disconnected account or a grant without Gmail triage access cannot start
checks. Before replacing another mailbox, Inbox tells the owner which
choice will change. An unknown status or a status that names both this
mailbox and another as selected offers no action. A missed check or a gap
in the mail history remains visible. After a change, Inbox asks the worker
again and reports a failure if the choice did not take effect.

```quint
pure def canChangeMailWatch(selected: bool, otherMailbox: bool, connected: bool, triage: bool, allowed: bool): bool =
  if (selected) not(otherMailbox) else connected and triage and allowed

pure def lawLostAccessStillAllowsWithdrawal(connected: bool, triage: bool, allowed: bool): bool =
  canChangeMailWatch(true, false, connected, triage, allowed)

pure def lawEnrollmentNeedsMailAndNotices(otherMailbox: bool, connected: bool, triage: bool, allowed: bool): bool =
  canChangeMailWatch(false, otherMailbox, connected, triage, allowed) implies (connected and triage and allowed)
```

## Story: Open my message from a notice

> As the owner, I want tapping a notice to open that message in Inbox,
> under the account it came for, and an Ask Alpha tap to check that the
> opened email still matches the notice before spending the tap.

### An unclaimed native tap expires without changing the current mailbox

Core offers a tap to the current resident session for 30 seconds.
Inbox starts its own 30-second deadline when it receives the offer.
Waiting for Core to bind counts toward that deadline. A later visit to
the same mailbox cannot reuse an earlier reader. Losing the binding,
an expired tap or an unreadable message returns the owner to Inbox
with feedback. A cold Inbox still loads its ordinary list. A current
access denial clears cached mail and asks the owner to reconnect.
A message that quotes an error code does not revoke access.

```quint
pure def mayClaimMailTap(sameSession: bool, sameReader: bool, ageMs: int): bool =
  sameSession and sameReader and ageMs >= 0 and ageMs < 30000

pure def lawOldMailTapStaysClosed(sameSession: bool, sameReader: bool, ageMs: int): bool =
  (not(sameSession) or not(sameReader) or ageMs < 0 or ageMs >= 30000) implies
    not(mayClaimMailTap(sameSession, sameReader, ageMs))
```

### Ask Alpha from a notice checks the same email again before spending the tap

The Ask Alpha action opens that message and offers to add its full plain
text to the resident conversation. Confirming reads the message again,
checks the account, message, latest reviewed content, resident
conversation and pending tap, then spends that tap once. Cancel releases
the pending Ask action, returns to the opened email, and leaves the
notification available. The owner sends the resulting question from the
usual Ask Alpha composer.

The standalone web Inbox opens the same message but cannot attach it to
system chat. It releases the Ask action without spending it and offers
the same choice to open chat without the email as the message menu.

```quint
type NoticeReview = { tap: bool, account: bool, reader: bool, revision: bool }

pure def reviewStillNamesTheNotice(review: NoticeReview): bool =
  review.tap and review.account and review.reader and review.revision
```
