# Browser autofill assist

In the launcher, Browser asks Android's encrypted `ElizaPasswords` vault one
question about a normal, committed HTTPS page. `matchingLogin(origin)`
returns a boolean. A match offers **Fill <host> login**. The owner can
open Password manager from that offer. An unlocked vault can report a match
even when Alpha Passwords is not the selected Autofill provider. Android
handles filling. Leaving the page, switching to a private tab or covering
the page retires the offer.

In the native suite, Passwords opens Settings without sending the site.
The separate Browser app never probes the vault or infers a match from
that shortcut. On a supported normal form, the selected Android Autofill
provider handles the request. Alpha's provider authenticates the owner
before looking up a login. Private WebViews exclude Autofill. A disabled
provider leaves the shortcut available without offering a match.

## Story: Offer saved login autofill on a committed HTTPS site

> As the owner, I want Browser to tell me when I have a saved login for the
> committed HTTPS site in front, without exposing any credential details to the
> Browser, and to hide that offer on private tabs, non-HTTPS pages, or when I
> navigate away.

### Browser probes only committed HTTPS normal tabs in front and ignores stale answers

In the launcher, the committed HTTPS document is identified by its load, native navigation
and revision, even on a return to the same origin. An empty identity means
there is no eligible document. Every change of tab, privacy, document,
cover or origin advances the ticket and clears the old offer. Only the
normal page in front with a host and origin can ask the vault. Raising
Ask Alpha, opening a blocking panel or hiding Browser retires that visit.
The answer, Password manager shortcut and dismissal belong to that ticket.
The offer stays out of screen descriptions and agent controls.

```quint
type AutofillOffer = NoOffer | OfferLogin({ host: str })
type AutofillEffect = ProbeOrigin({ ticket: int, origin: str })

type AutofillState = {
  tab: int,
  privateTab: bool,
  httpsDocument: str,
  uncovered: bool,
  origin: str,
  host: str,
  ticket: int,
  probing: bool,
  matched: bool,
  dismissed: bool,
}

type AutofillStep = { state: AutofillState, out: List[AutofillEffect] }

pure val initial: AutofillState = {
  tab: 0,
  privateTab: false,
  httpsDocument: "",
  uncovered: false,
  origin: "",
  host: "",
  ticket: 0,
  probing: false,
  matched: false,
  dismissed: false,
}

pure def pageEligible(privateTab: bool, httpsDocument: str, uncovered: bool, origin: str, host: str): bool =
  not(privateTab) and httpsDocument != "" and uncovered and origin != "" and host != ""

pure def offerOf(s: AutofillState): AutofillOffer =
  if (pageEligible(s.privateTab, s.httpsDocument, s.uncovered, s.origin, s.host) and s.matched and not(s.dismissed)) {
    OfferLogin({ host: s.host })
  } else {
    NoOffer
  }

pure def canSyncPage(s: AutofillState, tab: int, privateTab: bool, httpsDocument: str, uncovered: bool, origin: str, host: str): bool =
  tab != s.tab or privateTab != s.privateTab or httpsDocument != s.httpsDocument or uncovered != s.uncovered or origin != s.origin or host != s.host

pure def syncPage(s: AutofillState, tab: int, privateTab: bool, httpsDocument: str, uncovered: bool, origin: str, host: str): AutofillStep = {
  val nextTicket = s.ticket + 1
  val eligible = pageEligible(privateTab, httpsDocument, uncovered, origin, host)
  {
    state: {
      tab: tab,
      privateTab: privateTab,
      httpsDocument: httpsDocument,
      uncovered: uncovered,
      origin: origin,
      host: host,
      ticket: nextTicket,
      probing: eligible,
      matched: false,
      dismissed: false,
    },
    out: if (eligible) List(ProbeOrigin({ ticket: nextTicket, origin: origin })) else List(),
  }
}

pure def canProbeAnswered(s: AutofillState, ticket: int, matched: bool): bool =
  s.probing and ticket == s.ticket and pageEligible(s.privateTab, s.httpsDocument, s.uncovered, s.origin, s.host)

pure def probeAnswered(s: AutofillState, ticket: int, matched: bool): AutofillStep = {
  state: { ...s, probing: false, matched: matched },
  out: List(),
}

pure def canDismissOffer(s: AutofillState, ticket: int): bool =
  ticket == s.ticket and offerOf(s) != NoOffer

pure def dismissOffer(s: AutofillState, ticket: int): AutofillStep = {
  state: { ...s, dismissed: true },
  out: List(),
}
```

### Private, non-HTTPS, or covered tabs never probe or show an autofill offer

```quint
pure val tabValues = Set(0, 1, 2)
pure val ticketValues = Set(0, 1, 2, 3)
pure val httpsDocumentValues = Set("", "1:1:1", "2:2:2")
pure val originValues = Set("", "https://example.com")
pure val hostValues = Set("", "example.com")

pure def alwaysTicketNonNegative(s: AutofillState): bool =
  s.ticket >= 0

pure def alwaysOfferRequiresEligiblePage(s: AutofillState): bool =
  offerOf(s) != NoOffer implies (pageEligible(s.privateTab, s.httpsDocument, s.uncovered, s.origin, s.host) and s.matched and not(s.dismissed))

pure def alwaysPrivateTabNeverProbesOrOffers(s: AutofillState): bool =
  s.privateTab implies (not(s.probing) and offerOf(s) == NoOffer)

pure def alwaysProbingRequiresEligiblePage(s: AutofillState): bool =
  s.probing implies pageEligible(s.privateTab, s.httpsDocument, s.uncovered, s.origin, s.host)

pure def stepPageChangeRetiresTheOffer(before: AutofillState, via: str, after: AutofillState): bool =
  via == "syncPage" implies (after.ticket == before.ticket + 1 and not(after.matched) and offerOf(after) == NoOffer)

pure def stepTicketMonotonic(before: AutofillState, after: AutofillState): bool =
  after.ticket >= before.ticket

pure def stepProbeEffectRequiresEligiblePage(before: AutofillState, after: AutofillState, out: List[AutofillEffect]): bool =
  out.every(eff => match eff {
    | ProbeOrigin(p) => p.ticket == after.ticket and p.origin == after.origin and pageEligible(after.privateTab, after.httpsDocument, after.uncovered, after.origin, after.host)
  })

pure def lawStaleProbeRefused(s: AutofillState, ticket: int, matched: bool): bool =
  ticket != s.ticket implies not(canProbeAnswered(s, ticket, matched))
```

### Showing and dismissing a login autofill offer are reachable

```quint
pure def sometimesLoginOfferShown(s: AutofillState): bool =
  offerOf(s) != NoOffer

pure def sometimesLoginOfferDismissed(s: AutofillState): bool =
  s.matched and s.dismissed and offerOf(s) == NoOffer

pure val eval_witness_sometimesLoginOfferShown = (
  ("syncPage", 1, false, "1:1:1", true, "https://example.com", "example.com"),
  ("probeAnswered", 1, true)
)

pure val eval_witness_sometimesLoginOfferDismissed = (
  ("syncPage", 1, false, "1:1:1", true, "https://example.com", "example.com"),
  ("probeAnswered", 1, true),
  ("dismissOffer", 1)
)
```
