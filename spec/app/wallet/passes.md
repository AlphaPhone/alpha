# Passes

Boarding passes, event tickets, loyalty and membership cards, transit passes,
and safe banking quick-links held locally on the owner's device beside the
crypto wallet. Alpha Wallet parses open `.pkpass` archives and manual pass
entries, renders scannable barcodes with brightness boost, coordinates NFC
pass tap handoffs where hardware allows, and opens banking quick-links in
Alpha Browser. Alpha Wallet never stores raw payment card numbers (PAN) or
CVV security codes: EMV network tokenization requires certified issuer custody,
so raw payment card data is always refused.

## Story: Hold my passes, boarding passes, tickets, loyalty cards, and safe bank links

> As the owner, I want to keep my boarding passes, event tickets, loyalty and
> membership cards, transit passes, and banking quick-links in Alpha Wallet
> without ever storing raw credit or debit card numbers.

### Wallet passes track the active tab, stored pass summaries, selection, brightness boost, NFC tap state, and last notice

Each pass records its kind, title, subtitle, barcode format, whether it carries
an NFC tap payload, whether it is pinned or archived, and whether raw payment
card data was detected during parsing. Bank links carry no barcode and no NFC
payload.

```quint
type Tab = CryptoTab | PassesTab
type PassKind = BoardingPass | EventTicket | LoyaltyCard | MembershipCard | TransitPass | BankLink
type BarcodeFormat = NoBarcode | Qr | Pdf417 | Aztec | Code128
type NfcState = NfcIdle | NfcReady | NfcTapped | NfcUnavailable
type Notice = Quiet | Added | Imported | ImportFailed | PanRejected | Deleted | NotSaved | LinkOpened | LinkRefused

type PassSummary = {
  id: str, kind: PassKind, title: str, subtitle: str,
  barcodeFormat: BarcodeFormat, hasNfc: bool,
  pinned: bool, archived: bool, rawPanPresent: bool,
}

type Effect =
  PersistPasses({ said: Notice })
  | RequestBrightness({ boosted: bool })
  | StartNfcTap({ id: str })
  | StopNfcTap
  | OpenBankLink({ id: str })

type Passes = {
  tab: Tab,
  items: List[PassSummary],
  selected: str,
  adding: bool,
  brightnessBoosted: bool,
  nfc: NfcState,
  openingLink: bool,
  notice: Notice,
}

type Moved = { state: Passes, out: List[Effect] }

pure val initial: Passes = {
  tab: CryptoTab,
  items: List(),
  selected: "",
  adding: false,
  brightnessBoosted: false,
  nfc: NfcIdle,
  openingLink: false,
  notice: Quiet,
}

pure def validPass(p: PassSummary): bool =
  p.id != "" and p.title != "" and not(p.rawPanPresent)
    and (p.archived implies not(p.pinned))
    and (p.kind == BankLink implies (p.barcodeFormat == NoBarcode and not(p.hasNfc)))

pure def hasId(items: List[PassSummary], id: str): bool =
  items.some(p => p.id == id)

pure def nfcAllowed(items: List[PassSummary], id: str): bool =
  id != "" and items.some(p => p.id == id and p.hasNfc)

pure def hasBarcode(items: List[PassSummary], id: str): bool =
  id != "" and items.some(p => p.id == id and p.barcodeFormat != NoBarcode)

pure def isBankLink(items: List[PassSummary], id: str): bool =
  id != "" and items.some(p => p.id == id and p.kind == BankLink)
```

### What the simulator tries

```quint
pure val passValues = Set(
  { id: "bp1", kind: BoardingPass, title: "SFO to NRT", subtitle: "Gate G12", barcodeFormat: Pdf417, hasNfc: false, pinned: false, archived: false, rawPanPresent: false },
  { id: "tk1", kind: EventTicket, title: "GTC Keynote", subtitle: "Row A", barcodeFormat: Qr, hasNfc: true, pinned: false, archived: false, rawPanPresent: false },
  { id: "lc1", kind: LoyaltyCard, title: "Blue Bottle", subtitle: "Member 4412", barcodeFormat: Code128, hasNfc: true, pinned: false, archived: false, rawPanPresent: false },
  { id: "bk1", kind: BankLink, title: "Mercury", subtitle: "app.mercury.com", barcodeFormat: NoBarcode, hasNfc: false, pinned: false, archived: false, rawPanPresent: false },
  { id: "bad1", kind: LoyaltyCard, title: "Card", subtitle: "PAN", barcodeFormat: Code128, hasNfc: false, pinned: false, archived: false, rawPanPresent: true })

pure val idValues = Set("", "bp1", "tk1", "lc1", "bk1")
pure val loadedValues = Set(
  List(),
  List(
    { id: "bp1", kind: BoardingPass, title: "SFO to NRT", subtitle: "Gate G12", barcodeFormat: Pdf417, hasNfc: false, pinned: true, archived: false, rawPanPresent: false },
    { id: "bk1", kind: BankLink, title: "Mercury", subtitle: "app.mercury.com", barcodeFormat: NoBarcode, hasNfc: false, pinned: false, archived: false, rawPanPresent: false }))
```

### Switching tabs closes open pass sheets and restores screen brightness and NFC

```quint
pure def canSwitchTab(s: Passes, tab: Tab): bool = tab != s.tab

pure def switchTab(s: Passes, tab: Tab): Moved =
  if (tab == CryptoTab) {
    state: { ...s, tab: CryptoTab, selected: "", adding: false, brightnessBoosted: false, nfc: NfcIdle },
    out: (if (s.brightnessBoosted) List(RequestBrightness({ boosted: false })) else List())
      .concat(if (s.nfc != NfcIdle) List(StopNfcTap) else List()),
  } else {
    state: { ...s, tab: PassesTab },
    out: List(),
  }
```

### Saved passes are hydrated only when every entry is valid and free of raw payment card data

Saved passes are taken only into an empty wallet, and only when every
entry is valid, free of raw payment card data, and has an ID no other
saved pass shares.

```quint
pure def allUniqueIds(items: List[PassSummary]): bool =
  items.every(p => items.select(q => q.id == p.id).length() == 1)

pure def canHydrate(s: Passes, loaded: List[PassSummary]): bool =
  s.items.length() == 0 and loaded.every(p => validPass(p)) and allUniqueIds(loaded)

pure def hydrate(s: Passes, loaded: List[PassSummary]): Passes =
  { ...s, items: loaded }
```

## Story: Add or import a pass while rejecting raw payment card numbers

> As the owner, I want to import a `.pkpass` file or add a loyalty card,
> ticket, boarding pass, or bank link, and be told plainly if raw card numbers
> are refused.

### The add sheet opens on the Passes tab when no pass detail is open

Ask Alpha may press **Add pass** on the current Passes & Cards tab and
confirm that the manual sheet opened. In an empty manual draft it may choose
another visible kind from **Boarding pass**, **Event ticket**, **Loyalty card**,
**Membership**, and **Transit pass**. A press confirms the new selection and
the same blank fields in the same sheet. It may fill **Pass title**,
**Issuer**, and **Subtitle** while each is blank and the other draft fields
are untouched. Each fill confirms the same retained field, refuses
payment-card data and keeps the entered value in the draft. **Close add
pass** returns to the same tab when the default draft is pristine. The
owner closes or saves a changed draft and owns the barcode, NFC, import,
banking and custom controls.

```quint
pure def canOpenAdd(s: Passes): bool = s.tab == PassesTab and not(s.adding) and s.selected == ""

pure def openAdd(s: Passes): Passes = { ...s, adding: true, notice: Quiet }

pure def canCloseAdd(s: Passes): bool = s.adding

pure def closeAdd(s: Passes): Passes = { ...s, adding: false }
```

### Valid passes with unique IDs and no raw payment card data are added and persisted; raw PAN entries are rejected without changing stored passes

```quint
pure def canAddPass(s: Passes, pass: PassSummary, fromImport: bool): bool =
  validPass(pass) and not(hasId(s.items, pass.id))

pure def addPass(s: Passes, pass: PassSummary, fromImport: bool): Moved =
  {
    state: { ...s, items: s.items.append(pass), adding: false, notice: Quiet },
    out: List(PersistPasses({ said: if (fromImport) Imported else Added })),
  }

pure def canRejectPan(s: Passes): bool = s.notice != PanRejected

pure def rejectPan(s: Passes): Passes = { ...s, notice: PanRejected }

pure def canReportImportFailed(s: Passes): bool = s.notice != ImportFailed

pure def reportImportFailed(s: Passes): Passes = { ...s, notice: ImportFailed }

pure def canDismissNotice(s: Passes): bool = s.notice != Quiet

pure def dismissNotice(s: Passes): Passes = { ...s, notice: Quiet }
```

### A pass is told as added, imported or removed only once the phone kept the change, and a change it could not keep is told

A change the phone could not keep stays on screen until Alpha restarts, and
the next change saves the whole list again.

```quint
pure def canPassesKept(s: Passes, ok: bool, said: Notice): bool =
  Set(Quiet, Added, Imported, Deleted).contains(said)

pure def passesKept(s: Passes, ok: bool, said: Notice): Passes =
  { ...s, notice: if (not(ok)) NotSaved else if (said != Quiet or s.notice == NotSaved) said else s.notice }

pure def stepOnlyAKeptChangeIsTold(before: Passes, via: str, after: Passes): bool =
  (after.notice != before.notice and Set(Added, Imported, Deleted, NotSaved).contains(after.notice)) implies via == "passesKept"
```

### Stored passes never contain raw payment card PAN data

Every stored pass is free of raw payment card data and is valid: it has a
non-empty ID and title, it is never both archived and pinned, and a bank
link carries no barcode and no NFC payload. No two stored passes share an
ID.

```quint
pure def alwaysNoRawPanStored(s: Passes): bool =
  s.items.every(p => not(p.rawPanPresent))

pure def alwaysValidPassesOnly(s: Passes): bool =
  s.items.every(p => validPass(p))

pure def alwaysUniquePassIds(s: Passes): bool =
  allUniqueIds(s.items)
```

## Story: Present a pass with scannable barcode, brightness boost, and NFC tap

> As the owner, I want to open a pass to show its scannable barcode at full
> brightness, trigger NFC tap where supported, and restore brightness when I
> close it.

### Opening a pass selects it, closes the add sheet, and boosts brightness when the pass has a barcode

On the Passes tab, opening an existing pass that is not already open
selects it, closes the add sheet and stops any NFC tap. Brightness is
boosted if that pass has a barcode and restored if it has none. Closing
the pass detail clears the selection, restores brightness and stops NFC.
While a pass is open, the owner can turn the brightness boost on or off.
While this same pass detail is in front, Ask Alpha describes it as **Pass
details** and can press its **Close pass** control. The app confirms the
close after the same Passes & Cards deck returns. A replaced pass or sheet
retires the offer. Pass details, barcodes, NFC, bank addresses, and the
owner's other pass controls stay private.
Copy code uses the barcode on the pass currently in front for the same
owner. Wallet marks the clip sensitive and checks its fresh label before
showing success. A failed copy clears the check mark and allows a retry.
Closing or replacing the pass clears that feedback.

```quint
pure def canSelectPass(s: Passes, id: str): bool =
  s.tab == PassesTab and hasId(s.items, id) and s.selected != id

pure def selectPass(s: Passes, id: str): Moved =
  val boost = hasBarcode(s.items, id)
  val stopNfc = if (s.nfc != NfcIdle) List(StopNfcTap) else List()
  val bright = if (boost != s.brightnessBoosted) List(RequestBrightness({ boosted: boost })) else List()
  {
    state: { ...s, selected: id, adding: false, brightnessBoosted: boost, nfc: NfcIdle },
    out: stopNfc.concat(bright),
  }

pure def canCloseDetail(s: Passes): bool = s.selected != ""

pure def closeDetail(s: Passes): Moved =
  val stopNfc = if (s.nfc != NfcIdle) List(StopNfcTap) else List()
  val bright = if (s.brightnessBoosted) List(RequestBrightness({ boosted: false })) else List()
  {
    state: { ...s, selected: "", brightnessBoosted: false, nfc: NfcIdle },
    out: stopNfc.concat(bright),
  }

pure def canToggleBrightness(s: Passes): bool = s.selected != ""

pure def toggleBrightness(s: Passes): Moved =
  val boosted = not(s.brightnessBoosted)
  {
    state: { ...s, brightnessBoosted: boosted },
    out: List(RequestBrightness({ boosted: boosted })),
  }
```

### The boost is shown as on only while the phone takes it

The phone answers each request for the brightness now wanted. When it did
not take the boost, as with automatic brightness or without permission to
change it, the boost is shown as off, the brightness the phone had is asked
for again, and the owner can try once more.

```quint
pure def canBrightnessSettled(s: Passes, boosted: bool, ok: bool): bool = s.brightnessBoosted == boosted

pure def brightnessSettled(s: Passes, boosted: bool, ok: bool): Moved =
  if (boosted and not(ok)) {
    state: { ...s, brightnessBoosted: false },
    out: List(RequestBrightness({ boosted: false })),
  } else { state: s, out: List() }
```

### NFC tap handoff starts only for a selected pass that carries an NFC payload

```quint
pure def canStartNfcTap(s: Passes): bool =
  nfcAllowed(s.items, s.selected) and s.nfc != NfcReady

pure def startNfcTap(s: Passes): Moved =
  {
    state: { ...s, nfc: NfcReady },
    out: List(StartNfcTap({ id: s.selected })),
  }

pure def canNfcSettled(s: Passes, available: bool): bool = s.nfc == NfcReady

pure def nfcSettled(s: Passes, available: bool): Passes =
  { ...s, nfc: if (available) NfcTapped else NfcUnavailable }

pure def canStopNfcTap(s: Passes): bool = s.nfc != NfcIdle

pure def stopNfcTap(s: Passes): Moved =
  { state: { ...s, nfc: NfcIdle }, out: List(StopNfcTap) }
```

### Brightness boost and NFC tap stay active only while an existing pass is selected

A selection always names an existing pass. The brightness boost stays on
only while a pass is selected, and an NFC tap only while the selected pass
carries an NFC payload.

```quint
pure def alwaysSelectedExists(s: Passes): bool =
  s.selected != "" implies hasId(s.items, s.selected)

pure def alwaysBrightnessOnlyWhenSelected(s: Passes): bool =
  s.brightnessBoosted implies s.selected != ""

pure def alwaysNfcOnlyForSelectedNfcPass(s: Passes): bool =
  s.nfc != NfcIdle implies nfcAllowed(s.items, s.selected)
```

## Story: Pin, archive, delete passes, and open safe banking quick-links

> As the owner, I want to pin frequently used passes, archive expired ones,
> delete passes I no longer need, and open my bank's web portal in Alpha
> Browser.

### Pinning applies to active passes; archiving unpins the pass; deleting cleans up selection, brightness, and NFC

```quint
pure def replacePass(items: List[PassSummary], id: str, pinned: bool, archived: bool): List[PassSummary] =
  items.foldl(List(), (acc, p) => acc.append(if (p.id == id) { ...p, pinned: pinned, archived: archived } else p))

pure def canPinPass(s: Passes, id: str, pinned: bool): bool =
  s.items.some(p => p.id == id and not(p.archived) and p.pinned != pinned)

pure def pinPass(s: Passes, id: str, pinned: bool): Moved =
  {
    state: { ...s, items: replacePass(s.items, id, pinned, false) },
    out: List(PersistPasses({ said: Quiet })),
  }

pure def canArchivePass(s: Passes, id: str, archived: bool): bool =
  s.items.some(p => p.id == id and p.archived != archived)

pure def archivePass(s: Passes, id: str, archived: bool): Moved =
  {
    state: { ...s, items: replacePass(s.items, id, false, archived) },
    out: List(PersistPasses({ said: Quiet })),
  }

pure def canDeletePass(s: Passes, id: str): bool = hasId(s.items, id)

pure def deletePass(s: Passes, id: str): Moved =
  val remaining = s.items.select(p => p.id != id)
  val closing = s.selected == id
  val stopNfc = if (closing and s.nfc != NfcIdle) List(StopNfcTap) else List()
  val bright = if (closing and s.brightnessBoosted) List(RequestBrightness({ boosted: false })) else List()
  {
    state: {
      ...s,
      items: remaining,
      selected: if (closing) "" else s.selected,
      brightnessBoosted: if (closing) false else s.brightnessBoosted,
      nfc: if (closing) NfcIdle else s.nfc,
      notice: Quiet,
    },
    out: List(PersistPasses({ said: Deleted })).concat(stopNfc).concat(bright),
  }

pure def alwaysArchivedNeverPinned(s: Passes): bool =
  s.items.every(p => p.archived implies not(p.pinned))
```

### Safe banking quick-links open only for BankLink passes and report the handoff result

```quint
pure def canOpenBankLink(s: Passes, id: str): bool = isBankLink(s.items, id) and not(s.openingLink)

pure def openBankLink(s: Passes, id: str): Moved =
  { state: { ...s, openingLink: true, notice: Quiet }, out: List(OpenBankLink({ id: id })) }

pure def canBankLinkResult(s: Passes, ok: bool): bool = s.openingLink

pure def bankLinkResult(s: Passes, ok: bool): Passes =
  { ...s, openingLink: false, notice: if (ok) LinkOpened else LinkRefused }

pure def stepBankLinkOpensOnlyBankLinks(before: Passes, via: str, after: Passes, out: List[Effect]): bool =
  out.every(e => match e { | OpenBankLink(o) => isBankLink(before.items, o.id) | _ => true })
```

### Reachability of core pass lifecycle states

```quint
pure def sometimesPassAdded(s: Passes): bool = s.items.length() > 0 and s.notice == Added

pure def sometimesPanRejected(s: Passes): bool = s.notice == PanRejected

pure def sometimesBrightnessBoosted(s: Passes): bool = s.brightnessBoosted

pure def sometimesNfcTapped(s: Passes): bool = s.nfc == NfcTapped

pure def sometimesPassArchived(s: Passes): bool = s.items.some(p => p.archived)

pure def sometimesBankLinkOpened(s: Passes): bool = s.notice == LinkOpened
```
