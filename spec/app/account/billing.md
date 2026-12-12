# Billing

The owner uses Stripe in the browser to subscribe to Plus or Pro,
manage billing or pay an invoice a plan change needs. On return, Alpha
confirms a checkout with Cloud and checks the
[Plan](./plan.md), which this machine asks for with `CheckPlan`. Changing
and cancelling a plan are in [Plan changes](./change.md), whose
`PayInvoice` is `payInvoice` here; codes are in [Codes](./codes.md). The
plan's standing arrives as an event parameter from [Plan](./plan.md), the
current sign-in from [Session](./session.md), and `elsewhere`, whether a
plan change or a code is under way or has an unknown outcome, from those
two machines. In native Settings, another checkout reservation for this
sign-in also counts as work elsewhere. Welcome and Settings share this
guard before sending a request. If the owner leaves before dispatch, Alpha
releases the reservation. After dispatch, only the matching attempt can
release it early. A restart keeps an opaque reservation number, a digest
of the sign-in and the deadline. This prevents a second purchase without
keeping the payment link or credentials. Only the original live visit can
use its checkout receipt.

## Story: Pay in the browser

> As the owner, I want to see the plans and their prices, buy Plus or Pro
> or manage billing on Stripe's page, and find Alpha up to date when I come
> back, or when I give up waiting. If the browser cannot open or the
> payment cannot be confirmed, I want Alpha to check that same checkout
> without opening another one.

### Billing holds the plans offered, the browser visit and what it is for, the checkout waiting to be confirmed, and what to tell the owner

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import outside as O from "./outside"
import plan as P from "./plan"

type Goal = Subscribe | Portal | Pay
type ReviewChoice = NoPurchaseReview | PurchaseReview({ ticket: int, tier: P::Tier, number: int })
type Paid = Settled | NotPaid | NotKnown | Expired
type Notice = Quiet | PlanActive | NotYetPaid | CheckoutExpired | ConfirmUnknown | CheckoutUnavailable | BrowserUnopened
type Effect =
  ReadOffers({ check: int }) | OpenCheckout({ visit: int, tier: P::Tier }) | OpenPortal({ visit: int, signIn: int })
  | OpenInvoice({ visit: int }) | ConfirmCheckout({ attempt: int }) | CheckPlan
type Checkout = { signIn: int, command: str, session: str }
type Billing = {
  review: ReviewChoice, reviewNumber: int, offers: R::Read, visit: O::Visit, goal: Goal, chosen: P::Tier, resumedFor: int,
  pending: bool, pendingEnds: int, checkout: Checkout, confirm: A::Attempt, unsettled: bool, notice: Notice,
}
type Moved = { state: Billing, out: List[Effect] }

pure val noCheckout: Checkout = { signIn: 0, command: "", session: "" }

pure val initial: Billing = {
  review: NoPurchaseReview, reviewNumber: 0, offers: R::unread, visit: O::novisit, goal: Subscribe, chosen: P::Plus, resumedFor: 0,
  pending: false, pendingEnds: 0, checkout: noCheckout, confirm: A::plan(0), unsettled: false, notice: Quiet,
}

pure val signInValues = Set(0, 1)
pure val visitValues = Set(1, 2)
pure val ticketValues = Set(1, 2, 3)
pure val reviewedValues = Set(1, 2, 3)
pure val attemptValues = Set(1, 2)
pure val nowValues = Set(10, 200, 5000, 100000, 1800000, 86401000)
pure val expiresAtValues = Set(0, 1000, 86400000)
pure val commandValues = Set("", "command1", "command2")
pure val sessionValues = Set("", "session1", "session2")
pure val weight_checkoutOpened = 12
pure val standingValues = Set(P::Unfunded, P::Declined, P::Member, P::Unavailable)
pure val weight_returned = 5
pure val weight_checkoutConfirmed = 10
```

### Nothing new starts while a visit is open, a checkout's confirmation is out or its outcome unknown, or anything else is under way

```quint
pure def quiet(b: Billing): bool = not(b.visit.open) and not(b.pending) and not(b.unsettled) and b.confirm.outcome != A::Sent

pure def alwaysTheVisitIsWellFormed(b: Billing): bool = O::valid(b.visit) and (b.pending implies b.goal == Subscribe)
```

### The plans and their prices are read from Cloud, and only the newest reading is taken

The owner opens Plans in the Account sheet to see the monthly prices
and unlimited usage included with Alpha subscriptions. The read must still belong to the same
authenticated Account visit when it finishes. Closing Plans or leaving
Account retires the read. Opening Plans alone starts no checkout.

```quint
pure def canAskOffers(b: Billing, signIn: int): bool = signIn > 0 and b.offers.status != R::Loading

pure def askOffers(b: Billing, signIn: int): Moved = { state: { ...b, review: NoPurchaseReview, offers: R::ask(b.offers) }, out: List(ReadOffers({ check: b.offers.ticket + 1 })) }

pure def canOffersRead(b: Billing, ticket: int): bool = R::canAnswer(b.offers, ticket)

pure def offersRead(b: Billing, ticket: int, ok: bool): Billing = { ...b, offers: R::answer(b.offers, ok) }
```

### The plans can be loading

```quint
pure def sometimesPlansLoading(b: Billing): bool = b.offers.status == R::Loading and not(b.visit.open)
```

### The plans can be unavailable

```quint
pure def sometimesPlansUnavailable(b: Billing): bool = b.offers.status == R::Failed
```

### Reviewing the exact offer costs nothing until the owner continues

The selected tier and the current offer ticket identify the price shown
for confirmation. Each review has its own number. Closing Plans or a fresh read discards that selection.
The app rechecks the same offer and the same owner before starting checkout.

```quint
pure def canReviewPlan(b: Billing, tier: P::Tier, ticket: int): bool =
  quiet(b) and b.offers.status == R::Loaded and b.offers.ticket == ticket

pure def reviewPlan(b: Billing, tier: P::Tier, ticket: int): Billing =
  { ...b, review: PurchaseReview({ ticket: ticket, tier: tier, number: b.reviewNumber + 1 }), reviewNumber: b.reviewNumber + 1 }

pure def canClosePurchaseReview(b: Billing): bool = b.review != NoPurchaseReview

pure def closePurchaseReview(b: Billing): Billing = { ...b, review: NoPurchaseReview }

pure def retireOffers(b: Billing): Billing =
  { ...b, review: NoPurchaseReview, offers: O::retire(b.offers) }
```

### Only an owner Cloud says has no plan subscribes, from the plans shown, on Stripe's page, one visit at a time

A member changes plan in [Plan changes](./change.md). A plan that is
being checked, unavailable, kept offline or lapsed is unknown, and while
it is unknown nothing that could buy twice is offered. A card in the
conversation only opens the funding sheet ([Plan](./plan.md)).

```quint
pure val checkoutLife = 86400000

pure def canChoosePlan(b: Billing, tier: P::Tier, reviewed: int, signIn: int, standing: P::Standing, origin: O::Origin, elsewhere: bool, now: int): bool =
  signIn > 0 and O::acts(origin) and (standing == P::Unfunded or standing == P::Declined) and b.offers.status == R::Loaded
    and quiet(b) and not(elsewhere) and b.review == PurchaseReview({ ticket: b.offers.ticket, tier: tier, number: reviewed })

pure def choosePlan(b: Billing, tier: P::Tier, reviewed: int, signIn: int, standing: P::Standing, origin: O::Origin, elsewhere: bool, now: int): Moved =
  { state: { ...b, review: NoPurchaseReview, visit: O::go(b.visit, now), goal: Subscribe, chosen: tier, pending: true, pendingEnds: now + checkoutLife, checkout: { ...noCheckout, signIn: signIn }, notice: Quiet },
    out: List(OpenCheckout({ visit: b.visit.number + 1, tier: tier })) }

pure def lawAnUnknownPlanOffersNoCheckout(standing: P::Standing, origin: O::Origin): bool =
  val ready = { ...initial, review: PurchaseReview({ ticket: 1, tier: P::Plus, number: 0 }), offers: { status: R::Loaded, ticket: 1 } }
  canChoosePlan(ready, P::Plus, 0, 1, standing, origin, false, 0) iff ((standing == P::Unfunded or standing == P::Declined) and origin == O::ByOwner)
```

### Cloud opens only the current sign-in's exact checkout before its deadline

The first request reserves the browser visit. No confirmation is sent before
Cloud names the command and session for that visit. A reply after leaving,
changing sign-in or reaching the deadline does not open anything. The
provider may give the checkout a shorter lifetime than Alpha's one-day
upper bound. The receipt holds no checkout link or payment details.

```quint
pure def canCheckoutOpened(b: Billing, visit: int, signIn: int, command: str, session: str, expiresAt: int, now: int): bool =
  O::canReturn(b.visit, visit) and b.pending and b.checkout.signIn == signIn and signIn > 0 and b.checkout.session == ""
    and command != "" and session != "" and now < expiresAt and now < b.pendingEnds

pure def checkoutOpened(b: Billing, visit: int, signIn: int, command: str, session: str, expiresAt: int, now: int): Billing =
  { ...b, checkout: { signIn: signIn, command: command, session: session },
    pendingEnds: if (expiresAt < b.pendingEnds) expiresAt else b.pendingEnds }

pure def lawAnOlderCheckoutOpeningIsRefused(b: Billing, visit: int, signIn: int, command: str, session: str, expiresAt: int, now: int): bool =
  visit != b.visit.number or signIn != b.checkout.signIn implies not(canCheckoutOpened(b, visit, signIn, command, session, expiresAt, now))
```

### A start that did not open is told as unavailable or unconfirmed

A definite refusal ends the visit. When Cloud may have opened a checkout
but did not confirm it, Alpha keeps that payment fenced to its deadline
and reads the plan again. Neither result claims payment.

```quint
pure def canCheckoutUnopened(b: Billing, visit: int, signIn: int, unknown: bool): bool =
  O::canReturn(b.visit, visit) and b.pending and b.checkout.signIn == signIn and b.checkout.session == ""

pure def checkoutUnopened(b: Billing, visit: int, signIn: int, unknown: bool): Moved =
  { state: { ...b, visit: O::back(b.visit), pending: unknown, unsettled: unknown,
      checkout: if (unknown) b.checkout else noCheckout,
      notice: if (unknown) ConfirmUnknown else CheckoutUnavailable },
    out: List(CheckPlan) }
```

### A checkout Cloud already completed closes its visit and waits for the plan read

When Cloud answers the current sign-in's reserved visit with a completed
command, Alpha closes the visit without opening a browser or confirming a
session. It requests the plan and holds further purchases until Cloud
answers that read. The plan read determines membership.

```quint
pure def canCheckoutCompleted(b: Billing, visit: int, signIn: int, command: str): bool =
  canCheckoutUnopened(b, visit, signIn, false) and signIn > 0 and command != "" and b.checkout.command == ""

pure def checkoutCompleted(b: Billing, visit: int, signIn: int, command: str): Moved =
  { state: { ...b, visit: O::back(b.visit), pending: false, checkout: noCheckout, unsettled: true, notice: Quiet },
    out: List(CheckPlan) }

pure def lawACompletedCheckoutOnlyRequestsThePlan(b: Billing, visit: int, signIn: int, command: str): bool =
  val done = checkoutCompleted(b, visit, signIn, command)
  canCheckoutCompleted(b, visit, signIn, command) implies (
    visit == b.visit.number and signIn == b.checkout.signIn and command != "" and
    not(done.state.visit.open) and not(done.state.pending) and done.state.unsettled and
    done.state.checkout == noCheckout and done.state.notice == Quiet and done.out == List(CheckPlan))
```

### Only the signed-in owner can open the billing portal for an eligible account

Manage billing opens a fresh Stripe portal where the owner can check
invoices and manage payment details. Alpha offers it for the current
owner's subscription or billing history. Cloud checks the customer and
requires a recent sign-in. Alpha checks the same owner and visit before
opening the page. It requests no amount and starts no checkout.

```quint
pure def canManageBilling(b: Billing, signIn: int, origin: O::Origin, elsewhere: bool, eligible: bool, now: int): bool =
  signIn > 0 and O::acts(origin) and eligible and quiet(b) and not(elsewhere)

pure def manageBilling(b: Billing, signIn: int, origin: O::Origin, elsewhere: bool, eligible: bool, now: int): Moved =
  { state: { ...b, review: NoPurchaseReview, visit: O::go(b.visit, now), goal: Portal, pending: false, checkout: noCheckout, notice: Quiet },
    out: List(OpenPortal({ visit: b.visit.number + 1, signIn: signIn })) }

pure val eval_refuse_canManageBilling = { signIn: 1, origin: O::ByCard, elsewhere: false, eligible: true, now: 10 }

pure def lawOnlyTheOwnerCanOpenThePortal(b: Billing, signIn: int, origin: O::Origin, elsewhere: bool, eligible: bool, now: int): bool =
  val opened = manageBilling(b, signIn, origin, elsewhere, eligible, now)
  canManageBilling(b, signIn, origin, elsewhere, eligible, now) implies
    (signIn > 0 and origin == O::ByOwner and eligible and not(elsewhere) and quiet(b)
      and opened.state.goal == Portal and opened.state.visit.open and not(opened.state.pending)
      and opened.state.checkout == noCheckout and opened.out == List(OpenPortal({ visit: opened.state.visit.number, signIn: signIn })))
```

### A payment a plan change needs opens Stripe's invoice page

Like the other payments, it waits for earlier checkouts to settle.

```quint
pure def canPayInvoice(b: Billing, now: int): bool = quiet(b)

pure def payInvoice(b: Billing, now: int): Moved =
  { state: { ...b, visit: O::go(b.visit, now), goal: Pay, pending: false }, out: List(OpenInvoice({ visit: b.visit.number + 1 })) }
```

### Coming back from the browser, giving up on it, or waiting too long for it, confirms a checkout of this sign-in with Cloud and checks the plan; the return itself changes nothing

Only the open visit's return is taken, once. A subscription's browser
return must name the exact Cloud session already opened for this sign-in.
A cancel return has no session and can only prompt Alpha's foreground
check. A checkout waiting to be confirmed is confirmed once for each return,
until Cloud says it was paid or its deadline passes.

While Alpha checks the offer or waits for Cloud to name a checkout,
the owner sees that Stripe is opening. There is no Stripe visit to stop
or payment to check yet. If this wait times out, Alpha reports that the
outcome is unknown and rechecks the plan. The reservation prevents a
second purchase until the checkout deadline. A late response cannot
open Stripe.

```quint
pure val visitLimit = 1800000

pure def confirming(now: int, b: Billing): Moved =
  if (not(b.pending) or b.unsettled or b.confirm.outcome == A::Sent) { state: b, out: List(CheckPlan) }
  else if (now >= b.pendingEnds) { state: { ...b, visit: O::back(b.visit), pending: false, checkout: noCheckout, notice: CheckoutExpired }, out: List(CheckPlan) }
  else if (b.checkout.session == "") { state: b, out: List(CheckPlan) }
  else
    { state: { ...b, confirm: A::dispatch(A::record(A::plan(b.confirm.id + 1))) },
      out: List(ConfirmCheckout({ attempt: b.confirm.id + 1 }), CheckPlan) }

pure def canReturned(b: Billing, visit: int, signIn: int, session: str, now: int): bool =
  O::canReturn(b.visit, visit) and
    (if (b.goal == Subscribe) signIn > 0 and b.checkout.signIn == signIn and session != "" and b.checkout.session == session
      else session == "")

pure def returned(b: Billing, visit: int, signIn: int, session: str, now: int): Moved = confirming(now, { ...b, visit: O::back(b.visit) })

pure def lawASubscriptionReturnUsesTheOpenedSession(b: Billing, visit: int, signIn: int, session: str, now: int): bool =
  b.goal == Subscribe and canReturned(b, visit, signIn, session, now) implies
    signIn > 0 and signIn == b.checkout.signIn and session != "" and session == b.checkout.session

pure def canStopWaiting(b: Billing, now: int): bool =
  b.visit.open and (not(b.pending) or b.checkout.session != "")

pure def stopWaiting(b: Billing, now: int): Moved = confirming(now, { ...b, visit: O::back(b.visit) })

pure def canVisitTimedOut(b: Billing, now: int): bool = O::overdue(b.visit, now, visitLimit)

pure def visitTimedOut(b: Billing, now: int): Moved =
  if (b.pending and b.checkout.session == "" and now < b.pendingEnds)
    checkoutUnopened(b, b.visit.number, b.checkout.signIn, true)
  else confirming(now, { ...b, visit: O::back(b.visit) })

pure def lawCheckingStatusCannotLoseAReservedCheckout(b: Billing, now: int): bool =
  val after = visitTimedOut(b, now)
  b.pending and b.checkout.session == "" and now < b.pendingEnds implies (
    not(canStopWaiting(b, now)) and (canVisitTimedOut(b, now) implies
      (not(after.state.visit.open) and after.state.pending and after.state.unsettled
        and after.state.notice == ConfirmUnknown and after.out == List(CheckPlan))))
```

### Coming back to Alpha with a visit open confirms and checks once for that visit

The return may still come. If Stripe has already closed or Alpha has
stopped waiting, the owner can recheck the known checkout until its
deadline. A recheck never starts a payment. Coming back from the portal
or an invoice closes the visit and checks the plan once. Those visits
have no checkout session to confirm.

```quint
pure def canResumed(b: Billing, now: int): bool =
  b.visit.open and b.resumedFor != b.visit.number and (not(b.pending) or b.checkout.session != "")

pure def resumed(b: Billing, now: int): Moved =
  if (b.goal == Subscribe) confirming(now, { ...b, resumedFor: b.visit.number })
  else { state: { ...b, visit: O::back(b.visit), resumedFor: b.visit.number }, out: List(CheckPlan) }

pure def lawReturningFromThePortalOnlyChecksThePlan(b: Billing, now: int): bool =
  val after = resumed(b, now)
  b.goal == Portal and canResumed(b, now) implies
    (not(after.state.visit.open) and after.state.confirm == b.confirm and after.out == List(CheckPlan))

pure def canCheckPayment(b: Billing, now: int): bool =
  b.pending and b.checkout.session != "" and b.confirm.outcome != A::Sent and not(b.unsettled)

pure def checkPayment(b: Billing, now: int): Moved = confirming(now, b)
```

### A page the phone could not open in the browser is said so, and ends its visit as coming back does

A checkout, portal or invoice page that did not open still checks the
plan and confirms any checkout, as a return does. A past invoice's page
that did not open is said so too, with no visit to end.

```quint
pure def canUnopened(b: Billing, visit: int, signIn: int, session: str, now: int): bool = canReturned(b, visit, signIn, session, now)

pure def unopened(b: Billing, visit: int, signIn: int, session: str, now: int): Moved =
  val back = returned(b, visit, signIn, session, now)
  { state: { ...back.state, notice: BrowserUnopened }, out: back.out }

pure def linkUnopened(b: Billing): Billing = { ...b, notice: BrowserUnopened }
```

### A visit is only ever acted on by confirming its checkout and checking the plan

```quint
pure def acting(via: str): bool =
  via == "returned" or via == "unopened" or via == "stopWaiting" or via == "visitTimedOut" or via == "resumed" or via == "returnedCold" or via == "checkPayment"

pure def stepAReturnIsCheckedNotTrusted(before: Billing, via: str, after: Billing, out: List[Effect]): bool =
  acting(via) implies (out.some(e => match e { | CheckPlan => true | _ => false }) and out.every(e => match e { | CheckPlan => true | ConfirmCheckout(c) => true | _ => false }))

pure def stepACheckoutIsConfirmedOnceForEachReturn(before: Billing, via: str, after: Billing, out: List[Effect]): bool =
  out.every(e => match e {
    | ConfirmCheckout(c) => acting(via) and before.pending and before.confirm.outcome != A::Sent and c.attempt == before.confirm.id + 1
        and after.confirm.outcome == A::Sent and after.confirm.id == c.attempt
    | _ => true
  })
```

### A visit never keeps the owner waiting for good

```quint
pure def leadsToAVisitEnds(b: Billing, later: Billing): bool =
  b.visit.open implies (not(later.visit.open) or later.visit.number > b.visit.number)

pure val fair_visitTimedOut = "weak"
```

### Cloud's answer to a confirmation is told as it is: paid ends the checkout, not yet paid keeps it for the next return, and an unknown answer holds every new payment until the plan has been checked

A page that did not open stays said: only Cloud's word that the checkout
was paid takes its place. The phone keeps the checkout after an unknown
answer and checks the plan for the same sign-in before asking again.
A paid or expired checkout closes the visit even if the phone checked
when it resumed and the browser has yet to return. A later return can
neither confirm that checkout again nor start another payment.

```quint
pure def canCheckoutConfirmed(b: Billing, attempt: int, signIn: int, command: str): bool =
  A::canConclude(b.confirm, attempt) and signIn > 0 and b.checkout.signIn == signIn
    and command != "" and b.checkout.command == command

pure def checkoutConfirmed(b: Billing, attempt: int, signIn: int, command: str, result: Paid): Moved =
  val keep = b.pending and (result == NotPaid or result == NotKnown)
  { state: { ...b, confirm: A::conclude(b.confirm, result == Settled, result != NotKnown),
      visit: if (keep) b.visit else O::back(b.visit), pending: keep,
      checkout: if (keep) b.checkout else noCheckout, unsettled: b.unsettled or result == NotKnown,
      notice: if (result == Settled) PlanActive else if (b.notice == BrowserUnopened) BrowserUnopened
        else if (result == NotPaid) NotYetPaid else if (result == Expired) CheckoutExpired else ConfirmUnknown },
    out: List(CheckPlan) }

pure def lawATerminalAnswerEndsTheVisit(b: Billing, attempt: int, signIn: int, command: str, result: Paid): bool =
  val after = checkoutConfirmed(b, attempt, signIn, command, result).state
  val terminal = canCheckoutConfirmed(b, attempt, signIn, command) and (result == Settled or result == Expired)
  terminal implies (not(after.visit.open) and not(after.pending) and after.checkout == noCheckout)

pure def canPlanAnswered(b: Billing): bool = b.unsettled

pure def planAnswered(b: Billing): Billing = { ...b, unsettled: false }

pure val eval_witness_canPlanAnswered = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Plus, 1),
  ("choosePlan", P::Plus, 1, 1, P::Unfunded, O::ByOwner, false, 10),
  ("checkoutCompleted", 1, 1, "command1"), "planAnswered"
)

pure def asksCloud(out: List[Effect]): bool =
  out.some(e => match e { | OpenCheckout(x) => true | OpenPortal(x) => true | ConfirmCheckout(x) => true | _ => false })

pure def stepNothingIsBoughtWhileAnOutcomeIsUnknown(before: Billing, after: Billing, out: List[Effect]): bool =
  before.unsettled implies not(asksCloud(out))

pure def stepOnlyCloudSaysACheckoutWasPaid(before: Billing, via: str, after: Billing): bool =
  (after.notice == PlanActive and before.notice != PlanActive) implies (via == "checkoutConfirmed" and after.confirm.outcome == A::Confirmed)
```

### A page that did not open is never told as anything but paid by Cloud's answer to its checkout

The confirmation a page that did not open still sends may come back not
yet paid, expired or unknown. The owner never saw Stripe's page, so they
are still told that it did not open; only an answer that the same
checkout was paid tells them their plan is active.

```quint
pure def stepAnUnopenedPageIsToldUntilPaid(before: Billing, via: str, after: Billing): bool =
  (via == "checkoutConfirmed" and before.notice == BrowserUnopened) implies
    (after.notice == BrowserUnopened or (after.notice == PlanActive and after.confirm.outcome == A::Confirmed))
```

### A checkout waiting longer than a day is dropped

Cloud's earlier deadline also drops the checkout.

```quint
pure def canCheckoutExpired(b: Billing, now: int): bool = b.pending and b.confirm.outcome != A::Sent and now >= b.pendingEnds

pure def checkoutExpired(b: Billing, now: int): Billing = { ...b, visit: O::back(b.visit), pending: false, checkout: noCheckout, notice: CheckoutExpired }

pure def canDismissNotice(b: Billing): bool = b.notice != Quiet

pure def dismissNotice(b: Billing): Billing = { ...b, notice: Quiet }
```

### A checkout for Pro can be under way

```quint
pure def sometimesAtCheckoutForPro(b: Billing): bool = b.visit.open and b.goal == Subscribe and b.chosen == P::Pro
```

### The owner can manage billing in the browser

```quint
pure def sometimesManagingBilling(b: Billing): bool = b.visit.open and b.goal == Portal

pure val eval_witness_sometimesManagingBilling = ("manageBilling", 1, O::ByOwner, false, true, 10)
```

### An invoice can be paid in the browser

```quint
pure def sometimesPayingAnInvoice(b: Billing): bool = b.visit.open and b.goal == Pay
```

### Coming back to Alpha can confirm a checkout while Stripe's page is still open

```quint
pure def sometimesResumedWhileAway(b: Billing): bool = b.visit.open and b.resumedFor == b.visit.number and b.confirm.outcome == A::Sent

pure val eval_witness_sometimesResumedWhileAway = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Pro, 1),
  ("choosePlan", P::Pro, 1, 1, P::Unfunded, O::ByOwner, false, 10),
  ("checkoutOpened", 1, 1, "command1", "session1", 86400000, 200),
  ("resumed", 5000)
)

pure def sometimesConfirmedOnResume(b: Billing): bool =
  b.notice == PlanActive and b.resumedFor == b.visit.number and not(b.pending) and not(b.visit.open)

pure val eval_witness_sometimesConfirmedOnResume = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Pro, 1),
  ("choosePlan", P::Pro, 1, 1, P::Unfunded, O::ByOwner, false, 10),
  ("checkoutOpened", 1, 1, "command1", "session1", 86400000, 200),
  ("resumed", 5000), ("checkoutConfirmed", 1, 1, "command1", Settled)
)
```

### A checkout can be confirmed on return

```quint
pure def sometimesConfirmedOnReturn(b: Billing): bool = b.notice == PlanActive and not(b.pending) and not(b.visit.open)

pure val eval_witness_sometimesConfirmedOnReturn = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Plus, 1),
  ("choosePlan", P::Plus, 1, 1, P::Unfunded, O::ByOwner, false, 10),
  ("checkoutOpened", 1, 1, "command1", "session1", 86400000, 200),
  ("returned", 1, 1, "session1", 5000),
  ("checkoutConfirmed", 1, 1, "command1", Settled)
)
```

### A checkout not yet paid waits for the next return

```quint
pure def sometimesNotYetPaid(b: Billing): bool = b.notice == NotYetPaid and b.pending
```

### A checkout waiting to be confirmed can expire

```quint
pure def sometimesACheckoutExpired(b: Billing): bool = b.notice == CheckoutExpired and not(b.pending)
```

### A page can fail to open in the browser

```quint
pure def sometimesAPageDidNotOpen(b: Billing): bool = b.notice == BrowserUnopened and not(b.visit.open)
```

### A checkout whose page did not open can wait for its next check, still said

```quint
pure def sometimesAnUnopenedCheckoutWaits(b: Billing): bool =
  b.notice == BrowserUnopened and b.goal == Subscribe and b.pending and b.confirm.outcome == A::Refused

pure val eval_witness_sometimesAnUnopenedCheckoutWaits = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Plus, 1),
  ("choosePlan", P::Plus, 1, 1, P::Unfunded, O::ByOwner, false, 10),
  ("checkoutOpened", 1, 1, "command1", "session1", 86400000, 200),
  ("unopened", 1, 1, "session1", 5000),
  ("checkoutConfirmed", 1, 1, "command1", NotPaid)
)
```

### A confirmation's outcome can be unknown until the plan is checked

```quint
pure def sometimesAConfirmationIsUnknown(b: Billing): bool = b.unsettled and b.confirm.outcome == A::Unknown

pure val eval_witness_sometimesAConfirmationIsUnknown = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Plus, 1),
  ("choosePlan", P::Plus, 1, 1, P::Unfunded, O::ByOwner, false, 10),
  ("checkoutOpened", 1, 1, "command1", "session1", 86400000, 200),
  ("returned", 1, 1, "session1", 5000),
  ("checkoutConfirmed", 1, 1, "command1", NotKnown)
)
```

## Story: Keep billing to its sign-in

> As the owner, I want nothing I started for one account to carry over to
> another, a payment under way when Alpha restarts to be checked rather
> than lost, and nothing of it to survive erasing Alpha.

### A new sign-in, or signing out, ends the visit and the checkout waiting, and leaves nothing under way or to tell

A confirmation in flight for the earlier sign-in ends unknown without
holding the new one; its answer is refused. An owner check for an older
visit cannot interrupt a newer one.

```quint
pure def canReset(b: Billing, signIn: int): bool = signIn >= 0

pure val eval_refuse_canReset = { signIn: -1 }

pure def reset(b: Billing, signIn: int): Billing =
  { ...b, review: NoPurchaseReview, visit: O::ended(b.visit), pending: false, checkout: noCheckout, unsettled: false, notice: Quiet, offers: O::retire(b.offers),
    confirm: if (b.confirm.outcome == A::Sent) A::conclude(b.confirm, false, false) else b.confirm }

pure def canCheckoutOwnerLost(b: Billing, visit: int, signIn: int): bool =
  b.pending and visit == b.visit.number and signIn > 0 and signIn == b.checkout.signIn

pure def checkoutOwnerLost(b: Billing, visit: int, signIn: int): Billing = reset(b, 0)

pure val eval_witness_canCheckoutOwnerLost = (
  ("askOffers", 1), ("offersRead", 1, true), ("reviewPlan", P::Pro, 1),
  ("choosePlan", P::Pro, 1, 1, P::Declined, O::ByOwner, false, 10),
  ("checkoutUnopened", 1, 1, true), ("checkoutOwnerLost", 1, 1)
)

pure def stepANewSignInLeavesNothingUnderWay(before: Billing, via: str, after: Billing): bool =
  via == "reset" implies and {
    not(after.visit.open), not(after.visit.orphan), not(after.pending), not(after.unsettled), after.notice == Quiet,
    after.confirm.outcome != A::Sent, after.offers.status != R::Loading,
  }

pure def lawAnEarlierSignInsVisitIsRefused(number: int, now: int): bool =
  val open = { ...initial, visit: { open: true, number: number, orphan: false, at: now }, pending: true }
  not(canReturned(reset(open, 2), number, 1, "session1", now)) and not(canReturnedCold(reset(open, 2), number))
```

### A restart orphans the open visit, drops the checkout waiting, and holds new payments until the plan is checked when a confirmation's answer was lost

```quint
pure def restart(b: Billing): Moved =
  val lost = b.confirm.outcome == A::Sent
  { state: { ...b, review: NoPurchaseReview, visit: O::orphaned(b.visit), pending: false, checkout: noCheckout, offers: O::retire(b.offers),
      confirm: if (lost) A::conclude(b.confirm, false, false) else b.confirm,
      unsettled: b.unsettled or lost, notice: if (lost) ConfirmUnknown else b.notice },
    out: List(CheckPlan) }
```

### The return of a visit orphaned by a restart grants nothing and checks the plan

```quint
pure def canReturnedCold(b: Billing, visit: int): bool = O::canReturnCold(b.visit, visit)

pure def returnedCold(b: Billing, visit: int): Moved = { state: { ...b, visit: O::coldBack(b.visit) }, out: List(CheckPlan) }
```

### A visit can be orphaned by a restart

An older build saved a portal visit as a funding visit with an amount.
Alpha discards that amount, keeps the visit number and applies the same
restart rules. Restart never opens a page or retries a purchase.

```quint
pure def sometimesOrphanedByARestart(b: Billing): bool = b.visit.orphan and b.goal == Portal

pure val eval_witness_sometimesOrphanedByARestart = (("manageBilling", 1, O::ByOwner, false, true, 10), "restart")
```

### Erasing Alpha ends every visit and refuses every answer still in flight

```quint
pure def erase(b: Billing): Billing =
  { ...b, review: NoPurchaseReview, visit: O::ended(b.visit), pending: false, checkout: noCheckout, offers: O::retire(b.offers), confirm: A::plan(b.confirm.id + 1),
    unsettled: false, notice: Quiet }
```
