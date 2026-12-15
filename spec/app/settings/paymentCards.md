# Saved payment cards

Settings → Privacy → Password manager can also list and manage the owner's
saved payment cards through Android's encrypted `ElizaPasswords` vault, so
Alpha can autofill payment cards on verified HTTPS checkout pages and
certificate-pinned apps without exposing card numbers or security codes to the
WebView.

Only metadata (`id`, `revision`, `label`, `brand`, `last4`, `expiryMonth`,
`expiryYear`) ever enters Settings, and only while the Password manager page is
unlocked and in front. Adding or editing a card opens Android's own
`FLAG_SECURE` card editor, and deleting a card requires confirmation against
the exact listed `id` and `revision`. Leaving the page or locking the vault
immediately clears all listed card metadata.

## Story: Manage saved payment cards from Password manager

> As the owner, I want to view metadata for my saved payment cards when
> Password manager is unlocked, add or edit a card in Android's native editor,
> and delete a card after confirming, while ensuring card numbers never enter
> the WebView and metadata disappears as soon as the vault locks or leaves the
> foreground.

### Card metadata is loaded only while the vault is unlocked and in front, and every action binds to the current visit

Every vault presence or lock change advances `visit`, invalidating in-flight
reads and native editor callbacks from earlier visits. Leaving the foreground
or locking the vault clears all card rows, pending removal confirmations, and
notices immediately. A button belongs to the visit where it was shown.
A fresh confirmation supersedes a cancelled one. The editor can report a save,
a cancellation or a failure. Only a confirmed deletion can report removal.

```quint
type CardRow = {
  id: str,
  revision: int,
  label: str,
  brand: str,
  last4: str,
  expiryMonth: int,
  expiryYear: int,
}

type CardRemoval = NoCardRemoval | CardRemovalSelected({ id: str, revision: int })
type CardNotice = CardQuiet | CardSaved | CardRemoved | CardFailed
type CardAction = CardIdle | CardEditing | CardDeleting
type CardActionOutcome = OutcomeQuiet | OutcomeSaved | OutcomeRemoved | OutcomeFailed

type CardEffect =
  | LoadCards({ visit: int })
  | OpenNewCardEditor({ visit: int })
  | OpenEditCardEditor({ visit: int, id: str, revision: int })
  | RemoveSavedCard({ visit: int, id: str, revision: int })

type PaymentCardsState = {
  unlocked: bool,
  front: bool,
  visit: int,
  loading: bool,
  cardWork: CardAction,
  rows: List[CardRow],
  remove: CardRemoval,
  notice: CardNotice,
}

type PaymentCardsStep = { state: PaymentCardsState, out: List[CardEffect] }

pure val initial: PaymentCardsState = {
  unlocked: false,
  front: false,
  visit: 0,
  loading: false,
  cardWork: CardIdle,
  rows: List(),
  remove: NoCardRemoval,
  notice: CardQuiet,
}

pure def cardReady(s: PaymentCardsState): bool =
  s.unlocked and s.front and not(s.loading) and s.cardWork == CardIdle

pure def hasCard(rows: List[CardRow], id: str, revision: int): bool =
  rows.some(row => row.id == id and row.revision == revision)

pure def canSyncVault(s: PaymentCardsState, unlocked: bool, front: bool): bool =
  unlocked != s.unlocked or front != s.front

pure def syncVault(s: PaymentCardsState, unlocked: bool, front: bool): PaymentCardsStep = {
  val nextVisit = s.visit + 1
  if (unlocked and front) {
    state: {
      unlocked: true,
      front: true,
      visit: nextVisit,
      loading: true,
      cardWork: CardIdle,
      rows: List(),
      remove: NoCardRemoval,
      notice: CardQuiet,
    },
    out: List(LoadCards({ visit: nextVisit })),
  } else {
    state: {
      unlocked: unlocked,
      front: front,
      visit: nextVisit,
      loading: false,
      cardWork: CardIdle,
      rows: List(),
      remove: NoCardRemoval,
      notice: CardQuiet,
    },
    out: List(),
  }
}

pure def canCardsLoaded(s: PaymentCardsState, visit: int, rows: List[CardRow], ok: bool): bool =
  s.unlocked and s.front and s.loading and visit == s.visit

pure def cardsLoaded(s: PaymentCardsState, visit: int, rows: List[CardRow], ok: bool): PaymentCardsStep = {
  state: {
    ...s,
    loading: false,
    rows: if (ok) rows else List(),
    remove: NoCardRemoval,
    notice: if (ok) s.notice else CardFailed,
  },
  out: List(),
}

pure def canOpenNewCard(s: PaymentCardsState, visit: int): bool =
  visit == s.visit and cardReady(s) and s.remove == NoCardRemoval

pure def openNewCard(s: PaymentCardsState, visit: int): PaymentCardsStep = {
  val nextVisit = s.visit + 1
  {
    state: { ...s, visit: nextVisit, cardWork: CardEditing, notice: CardQuiet },
    out: List(OpenNewCardEditor({ visit: nextVisit })),
  }
}

pure def canOpenEditCard(s: PaymentCardsState, visit: int, id: str, revision: int): bool =
  visit == s.visit and cardReady(s) and s.remove == NoCardRemoval and hasCard(s.rows, id, revision)

pure def openEditCard(s: PaymentCardsState, visit: int, id: str, revision: int): PaymentCardsStep = {
  val nextVisit = s.visit + 1
  {
    state: { ...s, visit: nextVisit, cardWork: CardEditing, notice: CardQuiet },
    out: List(OpenEditCardEditor({ visit: nextVisit, id: id, revision: revision })),
  }
}

pure def canReviewRemoveCard(s: PaymentCardsState, visit: int, id: str, revision: int): bool =
  visit == s.visit and cardReady(s) and s.remove == NoCardRemoval and hasCard(s.rows, id, revision)

pure def reviewRemoveCard(s: PaymentCardsState, visit: int, id: str, revision: int): PaymentCardsStep = {
  state: { ...s, visit: s.visit + 1, remove: CardRemovalSelected({ id: id, revision: revision }) },
  out: List(),
}

pure def canCancelRemoveCard(s: PaymentCardsState, visit: int): bool =
  visit == s.visit and s.remove != NoCardRemoval

pure def cancelRemoveCard(s: PaymentCardsState, visit: int): PaymentCardsStep = {
  state: { ...s, remove: NoCardRemoval },
  out: List(),
}

pure def canConfirmRemoveCard(s: PaymentCardsState, visit: int, id: str, revision: int): bool =
  visit == s.visit and cardReady(s) and s.remove == CardRemovalSelected({ id: id, revision: revision }) and hasCard(s.rows, id, revision)

pure def confirmRemoveCard(s: PaymentCardsState, visit: int, id: str, revision: int): PaymentCardsStep = {
  val nextVisit = s.visit + 1
  {
    state: { ...s, visit: nextVisit, cardWork: CardDeleting, remove: NoCardRemoval, notice: CardQuiet },
    out: List(RemoveSavedCard({ visit: nextVisit, id: id, revision: revision })),
  }
}

pure def canFinishCardAction(s: PaymentCardsState, visit: int, result: CardActionOutcome): bool =
  s.unlocked and s.front and visit == s.visit and
    ((s.cardWork == CardEditing and result != OutcomeRemoved) or
     (s.cardWork == CardDeleting and (result == OutcomeRemoved or result == OutcomeFailed)))

pure def finishCardAction(s: PaymentCardsState, visit: int, result: CardActionOutcome): PaymentCardsStep = {
  val nextVisit = s.visit + 1
  val nextNotice = match result {
    | OutcomeQuiet => CardQuiet
    | OutcomeSaved => CardSaved
    | OutcomeRemoved => CardRemoved
    | OutcomeFailed => CardFailed
  }
  if (result == OutcomeSaved or result == OutcomeRemoved) {
    state: { ...s, visit: nextVisit, cardWork: CardIdle, loading: true, rows: List(), remove: NoCardRemoval, notice: nextNotice },
    out: List(LoadCards({ visit: nextVisit })),
  } else {
    state: { ...s, cardWork: CardIdle, notice: nextNotice },
    out: List(),
  }
}
```

### Card metadata and removal confirmations stay bound to an unlocked foreground visit

```quint
pure val sampleCard: CardRow = {
  id: "card-1",
  revision: 1,
  label: "Personal Visa",
  brand: "Visa",
  last4: "4242",
  expiryMonth: 12,
  expiryYear: 2029,
}
pure val visitValues = Set(0, 1, 2, 3, 4)
pure val idValues = Set("card-1", "card-2")
pure val revisionValues = Set(1, 2)
pure val rowsValues = Set(List(), List(sampleCard))

pure def alwaysVisitNonNegative(s: PaymentCardsState): bool =
  s.visit >= 0

pure def alwaysCardsOnlyWhenUnlockedInFront(s: PaymentCardsState): bool =
  (s.rows.length() > 0 or s.loading or s.cardWork != CardIdle or s.notice != CardQuiet) implies (s.unlocked and s.front)

pure def alwaysCardRemovalMatchesListedRow(s: PaymentCardsState): bool = {
  val target = s.remove
  match target {
    | NoCardRemoval => true
    | CardRemovalSelected(x) => s.unlocked and s.front and hasCard(s.rows, x.id, x.revision)
  }
}

pure def stepVisitMonotonic(before: PaymentCardsState, after: PaymentCardsState): bool =
  after.visit >= before.visit

pure def stepCardEffectsBoundToVisit(before: PaymentCardsState, after: PaymentCardsState, out: List[CardEffect]): bool =
  out.every(eff => match eff {
    | LoadCards(c) => after.unlocked and after.front and after.loading and c.visit == after.visit
    | OpenNewCardEditor(c) => after.unlocked and after.front and after.cardWork == CardEditing and c.visit == after.visit
    | OpenEditCardEditor(c) => after.unlocked and after.front and after.cardWork == CardEditing and c.visit == after.visit
        and hasCard(before.rows, c.id, c.revision)
    | RemoveSavedCard(c) => after.unlocked and after.front and after.cardWork == CardDeleting and c.visit == after.visit
        and before.remove == CardRemovalSelected({ id: c.id, revision: c.revision }) and hasCard(before.rows, c.id, c.revision)
  })

pure def stepOnlyDeletionReportsRemoval(before: PaymentCardsState, via: str, after: PaymentCardsState): bool =
  (via == "finishCardAction" and after.notice == CardRemoved) implies before.cardWork == CardDeleting

pure def lawStaleCardButtonsRefused(s: PaymentCardsState, visit: int, id: str, revision: int): bool =
  visit != s.visit implies (not(canOpenNewCard(s, visit)) and not(canOpenEditCard(s, visit, id, revision))
    and not(canReviewRemoveCard(s, visit, id, revision)) and not(canConfirmRemoveCard(s, visit, id, revision))
    and not(canCancelRemoveCard(s, visit)))

pure def lawStaleCardLoadRefused(s: PaymentCardsState, visit: int, rows: List[CardRow], ok: bool): bool =
  visit != s.visit implies not(canCardsLoaded(s, visit, rows, ok))

pure def lawStaleCardFinishRefused(s: PaymentCardsState, visit: int, result: CardActionOutcome): bool =
  visit != s.visit implies not(canFinishCardAction(s, visit, result))
```

### Listing, saving and confirmed card removal are reachable

```quint
pure def sometimesCardsListed(s: PaymentCardsState): bool =
  cardReady(s) and s.rows.length() > 0

pure def sometimesCardRemovedAfterConfirmation(s: PaymentCardsState): bool =
  cardReady(s) and s.notice == CardRemoved

pure def sometimesCardSaved(s: PaymentCardsState): bool =
  cardReady(s) and s.notice == CardSaved and s.rows.length() > 0

pure val eval_witness_sometimesCardSaved = (
  ("syncVault", true, true),
  ("cardsLoaded", 1, List(), true),
  ("openNewCard", 1),
  ("finishCardAction", 2, OutcomeSaved),
  ("cardsLoaded", 3, List(sampleCard), true)
)

pure val eval_witness_sometimesCardsListed = (
  ("syncVault", true, true),
  ("cardsLoaded", 1, List(sampleCard), true)
)

pure val eval_witness_sometimesCardRemovedAfterConfirmation = (
  ("syncVault", true, true),
  ("cardsLoaded", 1, List(sampleCard), true),
  ("reviewRemoveCard", 1, "card-1", 1),
  ("confirmRemoveCard", 2, "card-1", 1),
  ("finishCardAction", 3, OutcomeRemoved),
  ("cardsLoaded", 4, List(), true)
)
```
