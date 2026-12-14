# Browser autofill assist

When the owner opens a normal, committed HTTPS page in Alpha Browser, Alpha
asks Android's encrypted `ElizaPasswords` vault a boolean-only question
(`matchingLogin(origin)`) so the Browser never receives usernames, passwords,
or entry identifiers. When a saved login matches the committed origin, Browser
surfaces a calm assist pill (`Fill <host> login`) that guides or opens
autofill; leaving the page, switching to a private tab, or covering the page
immediately clears the pill.

## Story: Offer saved login autofill on a committed HTTPS site

> As the owner, I want Browser to tell me when I have a saved login for the
> committed HTTPS site in front, without exposing any credential details to the
> Browser, and to hide that offer on private tabs, non-HTTPS pages, or when I
> navigate away.

### Browser probes only committed HTTPS normal tabs in front and ignores stale answers

Every tab, privacy, load, overlay, or origin change advances `ticket` and
clears any prior offer. Only an uncovered, non-private, committed HTTPS page
with a non-empty origin emits `ProbeOrigin`; stale answers from earlier tickets
are refused.

```quint
type AutofillOffer = NoOffer | OfferLogin({ host: str })
type AutofillEffect = ProbeOrigin({ ticket: int, origin: str })

type AutofillState = {
  tab: int,
  privateTab: bool,
  committedHttps: bool,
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
  committedHttps: false,
  uncovered: false,
  origin: "",
  host: "",
  ticket: 0,
  probing: false,
  matched: false,
  dismissed: false,
}

pure def pageEligible(privateTab: bool, committedHttps: bool, uncovered: bool, origin: str, host: str): bool =
  not(privateTab) and committedHttps and uncovered and origin != "" and host != ""

pure def offerOf(s: AutofillState): AutofillOffer =
  if (pageEligible(s.privateTab, s.committedHttps, s.uncovered, s.origin, s.host) and s.matched and not(s.dismissed)) {
    OfferLogin({ host: s.host })
  } else {
    NoOffer
  }

pure def canSyncPage(s: AutofillState, tab: int, privateTab: bool, committedHttps: bool, uncovered: bool, origin: str, host: str): bool =
  tab != s.tab or privateTab != s.privateTab or committedHttps != s.committedHttps or uncovered != s.uncovered or origin != s.origin or host != s.host

pure def syncPage(s: AutofillState, tab: int, privateTab: bool, committedHttps: bool, uncovered: bool, origin: str, host: str): AutofillStep = {
  val nextTicket = s.ticket + 1
  val eligible = pageEligible(privateTab, committedHttps, uncovered, origin, host)
  {
    state: {
      tab: tab,
      privateTab: privateTab,
      committedHttps: committedHttps,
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
  s.probing and ticket == s.ticket and pageEligible(s.privateTab, s.committedHttps, s.uncovered, s.origin, s.host)

pure def probeAnswered(s: AutofillState, ticket: int, matched: bool): AutofillStep = {
  state: { ...s, probing: false, matched: matched },
  out: List(),
}

pure def canDismissOffer(s: AutofillState): bool =
  offerOf(s) != NoOffer

pure def dismissOffer(s: AutofillState): AutofillStep = {
  state: { ...s, dismissed: true },
  out: List(),
}
```

### Private, non-HTTPS, or covered tabs never probe or show an autofill offer

```quint
pure val tabValues = Set(0, 1, 2)
pure val ticketValues = Set(0, 1, 2, 3)
pure val originValues = Set("", "https://example.com")
pure val hostValues = Set("", "example.com")

pure def alwaysTicketNonNegative(s: AutofillState): bool =
  s.ticket >= 0

pure def alwaysOfferRequiresEligiblePage(s: AutofillState): bool =
  offerOf(s) != NoOffer implies (pageEligible(s.privateTab, s.committedHttps, s.uncovered, s.origin, s.host) and s.matched and not(s.dismissed))

pure def alwaysPrivateTabNeverProbesOrOffers(s: AutofillState): bool =
  s.privateTab implies (not(s.probing) and offerOf(s) == NoOffer)

pure def stepTicketMonotonic(before: AutofillState, after: AutofillState): bool =
  after.ticket >= before.ticket

pure def stepProbeEffectRequiresEligiblePage(before: AutofillState, after: AutofillState, out: List[AutofillEffect]): bool =
  out.every(eff => match eff {
    | ProbeOrigin(p) => p.ticket == after.ticket and p.origin == after.origin and pageEligible(after.privateTab, after.committedHttps, after.uncovered, after.origin, after.host)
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
  ("syncPage", 1, false, true, true, "https://example.com", "example.com"),
  ("probeAnswered", 1, true)
)

pure val eval_witness_sometimesLoginOfferDismissed = (
  ("syncPage", 1, false, true, true, "https://example.com", "example.com"),
  ("probeAnswered", 1, true),
  ("dismissOffer")
)
```
