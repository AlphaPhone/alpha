(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc } = ui;

const PASS_FILTERS = ["All", "Boarding", "Tickets", "Loyalty", "Memberships", "Transit", "Banks"];
const PASS_TYPES = ["Boarding", "Tickets", "Loyalty", "Memberships", "Transit"];
const BARCODE_FORMATS = ["QR", "Code 128", "PDF417", "Aztec", "None"];
const POPULAR_BANKS = [
  { name: "Mercury", url: "https://app.mercury.com" },
  { name: "Chase", url: "https://secure.chase.com" },
  { name: "Bank of America", url: "https://www.bankofamerica.com" },
  { name: "Schwab", url: "https://client.schwab.com" },
];

const PAN_REJECT_MSG = "Payment card numbers cannot be stored in Alpha Wallet. Use a bank quick-link instead.";

function looksLikePaymentCard(text) {
  const s = String(text || "");
  if (/\b(?:cvv|cvc|security\s*code)\b/i.test(s)) return true;
  const digits = s.replace(/[\s-]/g, "");
  return /\d{13,19}/.test(digits);
}

const MANUAL_KINDS = {
  Loyalty: "Loyalty card", Boarding: "Boarding pass", Tickets: "Event ticket",
  Memberships: "Membership card", Transit: "Transit pass",
};
const PASS_FIELD_LIMITS = { "Pass title": 120, Issuer: 100, Subtitle: 140 };

P.acceptWalletFill = (label, value) => {
  if (!P.nativeSuite || !Object.hasOwn(PASS_FIELD_LIMITS, label) || typeof value !== "string" ||
      !value.trim() || value.length > PASS_FIELD_LIMITS[label] || /[\r\n]/.test(value)) return false;
  const cleaned = value.normalize("NFKC").replace(/\p{Cf}/gu, "");
  return !!cleaned.trim() && !/\b(?:cvv2?|cvc2?|cid|security\s*code)\b/i.test(cleaned) &&
    !/\p{Nd}{13,}/u.test(cleaned.replace(/[\s\p{Pd}.]/gu, ""));
};

function nativeWalletScreen(S) {
  const W = S.wallet;
  if (!P.nativeSuite || S.confirmDialog || W.reviewId || W.reviewOpening ||
      [W.receiveOpen, W.sendOpen, W.addPassOpen, W.passDetailId].filter(Boolean).length > 1) return {};
  const crypto = W.tab === "crypto";
  const passes = W.tab === "passes";
  const account = crypto && ["Ready", "Unavailable"].includes(W.custody) &&
    !["signed-out", "offline", "loading"].includes(S.scenario) && W.holdings.some(h => h.address);
  if (W.receiveOpen) return { receive: account };
  if (W.sendOpen) return { send: crypto && W.sendDraft.to === "" && W.sendDraft.amount === "" };
  if (W.passDetailId) return { detail: passes };
  if (!W.addPassOpen) return { sections: crypto || passes, account };
  const d = W.addPassDraft;
  if (!passes || W.addPassMode !== "card" || !Object.hasOwn(MANUAL_KINDS, d.passType) ||
      d.barcodeFormat !== "QR" || d.barcodeValue || d.nfcPayload || d.detailLabel || d.detailValue ||
      d.bankName || d.bankUrl) return {};
  return { manual: !d.title || !d.issuer || !d.subtitle, empty: !d.title && !d.issuer && !d.subtitle };
}

function nativeField(label, available) {
  if (!P.nativeSuite) return "";
  const attrs = ' aria-label="' + label + '" maxlength="' + PASS_FIELD_LIMITS[label] + '"';
  return available ? attrs + ' data-native-control="' + label + '" data-native-review="true"' : attrs;
}

function renderQrSvg(seedText, size = 148) {
  const seed = String(seedText || "alpha-wallet");
  let hash = 2166136261;
  for (let i = 0; i < seed.length; i++) {
    hash ^= seed.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  const n = 21;
  const cells = [];
  const finder = (ox, oy) => {
    for (let y = 0; y < 7; y++) {
      for (let x = 0; x < 7; x++) {
        const edge = x === 0 || y === 0 || x === 6 || y === 6;
        const inner = x >= 2 && x <= 4 && y >= 2 && y <= 4;
        if (edge || inner) cells.push(`<rect x="${ox + x}" y="${oy + y}" width="1" height="1"/>`);
      }
    }
  };
  finder(0, 0);
  finder(n - 7, 0);
  finder(0, n - 7);
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      const inFinder = (x < 8 && y < 8) || (x >= n - 8 && y < 8) || (x < 8 && y >= n - 8);
      if (inFinder) continue;
      hash = Math.imul(hash ^ (x * 31 + y * 17), 16777619) >>> 0;
      if ((hash & 3) === 0 || (hash & 7) === 3) {
        cells.push(`<rect x="${x}" y="${y}" width="1" height="1"/>`);
      }
    }
  }
  return `<svg aria-hidden="true" viewBox="0 0 ${n} ${n}" width="${size}" height="${size}" fill="currentColor">${cells.join("")}</svg>`;
}

function renderLinearBarcodeSvg(seedText, pdf417 = false) {
  const seed = String(seedText || "ALPHA-001");
  const bars = [];
  let x = 2;
  for (let i = 0; i < 42; i++) {
    const code = seed.charCodeAt(i % seed.length) + i * 7;
    const w = (code % 3) + 1;
    if (i % 2 === 0) {
      if (pdf417) {
        for (let row = 0; row < 4; row++) {
          bars.push(`<rect x="${x}" y="${2 + row * 11}" width="${w}" height="9"/>`);
        }
      } else {
        bars.push(`<rect x="${x}" y="2" width="${w}" height="44"/>`);
      }
    }
    x += w + 1;
  }
  return `<svg aria-hidden="true" viewBox="0 0 ${Math.max(140, x + 2)} 48" width="220" height="54" fill="currentColor">${bars.join("")}</svg>`;
}

function renderBarcodeForPass(pass) {
  if (!pass.barcodeFormat || pass.barcodeFormat === "None") return "";
  const val = pass.barcodeValue || pass.id;
  const svg = pass.barcodeFormat === "QR" || pass.barcodeFormat === "Aztec"
    ? renderQrSvg(val, 136)
    : renderLinearBarcodeSvg(val, pass.barcodeFormat === "PDF417");
  return `${svg}<span class="mono" style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(pass.barcodeFormat)} · ${esc(val)}</span>`;
}

function newPassDraft() {
  return {
    passType: P.nativeSuite ? "Loyalty" : "Boarding",
    title: "",
    issuer: "",
    subtitle: "",
    barcodeFormat: "QR",
    barcodeValue: "",
    detailLabel: P.nativeSuite ? "" : "Seat",
    detailValue: "",
    nfcPayload: "",
    bankName: "",
    bankUrl: "",
  };
}

function createWalletState() {
  return {
    tab: "crypto",
    custody: "Ready", // Ready | SignInRequired | NoWallet | Unsupported | Off | Unavailable | Unreachable
    holdingsState: "ready", // ready | unavailable | noNetwork | partial
    outcome: null, // { variant, text }
    desk: [
      {
        id: "wreq-1",
        origin: "agent",
        title: "Pay forma.eth",
        to: "0x4F2a91c8B03D7120e4A82C9f89E1",
        toShort: "0x4F2a…89E1 (forma.eth)",
        network: "Base",
        amount: "0.025 ETH",
        maxFee: "0.00018 ETH",
        expiresSec: 255,
        expired: false,
        status: "waiting",
      },
      {
        id: "wreq-2",
        origin: "owner",
        title: "Send USDC to Maya",
        to: "0x81C0447F20B9a519d3E27C113A77",
        toShort: "0x81C0…3A77",
        network: "Base",
        amount: "45.00 USDC",
        maxFee: "0.00012 ETH",
        expiresSec: 520,
        expired: false,
        status: "waiting",
      },
    ],
    holdings: [
      { id: "h-eth", network: "Base", symbol: "ETH", decimals: 18, amount: "0.4200", status: "ok", address: "0x71C9482a9E104bF38D72A19F8801C3E94A2" },
      { id: "h-usdc", network: "Base", symbol: "USDC", decimals: 6, amount: "312.50", status: "ok", address: "0x71C9482a9E104bF38D72A19F8801C3E94A2" },
      { id: "h-sol", network: "Solana", symbol: "SOL", decimals: 9, amount: "4.850", status: "ok", address: "7xKp9Qm2vR8nT4wL6yB1zN3cF5jH8dG2mX9s" },
    ],
    transfers: [
      { id: "tx-1", to: "0x91B4…2C10", amount: "0.05 ETH", network: "Base", date: "Dec 1 · 3:14 PM", fate: "Confirmed" },
      { id: "tx-2", to: "0x38D1…7F44", amount: "20.00 USDC", network: "Base", date: "Nov 29 · 11:02 AM", fate: "Pending" },
      { id: "tx-3", to: "0x11A0…9E02", amount: "0.10 ETH", network: "Base", date: "Nov 25 · 6:45 PM", fate: "Failed" },
      { id: "tx-4", to: "0x62C8…1B90", amount: "12.00 USDC", network: "Base", date: "Nov 20 · 9:10 AM", fate: "Not sent" },
    ],
    receiveOpen: false,
    receiveNetwork: "Base",
    copyStatus: null, // null | "Copied" | "Copy failed"
    sendOpen: false,
    sendDraft: { holdingId: "h-eth", to: "", amount: "", error: null },
    reviewId: null,
    reviewOpening: false,

    passesFilter: "All",
    showArchived: false,
    passesNotice: null,
    passDetailId: null,
    brightnessBoost: false,
    nfcState: "idle", // idle | ready | tapped | unavailable
    addPassOpen: false,
    addPassMode: "card", // pkpass | card | bank
    addPassDraft: newPassDraft(),
    passes: [
      {
        id: "p-ua524",
        kind: "Boarding",
        title: "SFO → JFK · UA 524",
        issuer: "United Airlines",
        subtitle: "Dec 3 · Boarding 6:40 AM",
        barcodeFormat: "QR",
        barcodeValue: "M1MERCER/ALEX EH8K2LM SFOJFKUA 0524 337F004A0012",
        nfcPayload: "",
        pinned: true,
        archived: false,
        details: [
          { label: "Seat", value: "4A" },
          { label: "Gate", value: "F12" },
          { label: "Group", value: "1" },
          { label: "Confirmation", value: "H8K2LM" },
        ],
        backFields: [
          { label: "Terminal", value: "San Francisco Int'l · Terminal 3" },
          { label: "Ticket", value: "016-2481904412" },
        ],
      },
      {
        id: "p-clipper",
        kind: "Transit",
        title: "Clipper Card",
        issuer: "Bay Area Transit",
        subtitle: "Tap to ride · NFC enabled",
        barcodeFormat: "None",
        barcodeValue: "",
        nfcPayload: "CLIPPER-8829104",
        pinned: true,
        archived: false,
        details: [
          { label: "Card ID", value: "8829-1041" },
          { label: "Status", value: "Active" },
        ],
        backFields: [{ label: "Network", value: "BART, Muni, Caltrain" }],
      },
      {
        id: "p-sfmoma",
        kind: "Tickets",
        title: "SFMOMA General Admission",
        issuer: "SFMOMA",
        subtitle: "Sat Dec 6 · 11:00 AM",
        barcodeFormat: "PDF417",
        barcodeValue: "SFMOMA-20261206-94821",
        nfcPayload: "",
        pinned: false,
        archived: false,
        details: [
          { label: "Admit", value: "1 Adult" },
          { label: "Entry", value: "Third St Lobby" },
        ],
        backFields: [],
      },
      {
        id: "p-coffee",
        kind: "Loyalty",
        title: "Blue Bottle Rewards",
        issuer: "Blue Bottle Coffee",
        subtitle: "Member #44019",
        barcodeFormat: "Code 128",
        barcodeValue: "BB-44019-882",
        nfcPayload: "",
        pinned: false,
        archived: false,
        details: [{ label: "Tier", value: "Regular" }],
        backFields: [],
      },
      {
        id: "p-forma",
        kind: "Memberships",
        title: "Forma Studio Access",
        issuer: "Forma Design",
        subtitle: "Studio B · Guest pass",
        barcodeFormat: "Aztec",
        barcodeValue: "FORMA-STUDIOB-2026",
        nfcPayload: "FORMA-NFC-B",
        pinned: false,
        archived: false,
        details: [{ label: "Access", value: "Mon–Fri · 8 AM–8 PM" }],
        backFields: [],
      },
      {
        id: "p-mercury",
        kind: "Banks",
        title: "Mercury",
        issuer: "Bank quick-link",
        subtitle: "app.mercury.com",
        url: "https://app.mercury.com",
        barcodeFormat: "None",
        barcodeValue: "",
        nfcPayload: "",
        pinned: false,
        archived: false,
        details: [{ label: "Opens in", value: "Alpha Browser" }],
        backFields: [],
      },
      {
        id: "p-amtrak",
        kind: "Boarding",
        title: "BOS → NYP · Acela 2155",
        issuer: "Amtrak",
        subtitle: "Nov 14 · Completed",
        barcodeFormat: "QR",
        barcodeValue: "AMTRAK-2155-7741",
        nfcPayload: "",
        pinned: false,
        archived: true,
        details: [{ label: "Car / Seat", value: "Car 3 · 12F" }],
        backFields: [],
      },
    ],
  };
}

function fateStatus(fate) {
  if (fate === "Confirmed") return "ok";
  if (fate === "Pending") return "busy";
  if (fate === "Failed") return "error";
  return "idle";
}

function passIcon(kind) {
  if (kind === "Boarding") return "plane";
  if (kind === "Tickets") return "ticket";
  if (kind === "Transit") return "bus";
  if (kind === "Banks") return "external";
  return "creditCard";
}

function renderCryptoTab(S, screen) {
  const W = S.wallet;
  const custody = S.scenario === "signed-out" ? "SignInRequired"
    : S.scenario === "offline" ? "Unreachable"
    : W.custody;

  if (S.scenario === "loading") {
    return ui.loadingSkeleton({ rows: 4, id: "wallet-loading" });
  }

  if (custody === "SignInRequired") {
    return ui.emptyState({
      id: "wallet-signin-required",
      icon: "wallet",
      title: "Sign in required",
      detail: "Sign in to your Alpha account to use your resident crypto wallet.",
      action: ui.button({ label: "Open Account", act: "nav-account", id: "wallet-open-account-btn" }),
    });
  }

  if (custody === "Unsupported") {
    return ui.emptyState({
      id: "wallet-unsupported",
      icon: "wallet",
      title: "Wallet unsupported",
      detail: "This device does not support hardware-backed wallet keys.",
    });
  }

  if (custody === "NoWallet") {
    return ui.emptyState({
      id: "wallet-no-wallet",
      icon: "wallet",
      title: "No wallet",
      detail: "Create a wallet whose keys stay sealed on this device.",
      action: ui.button({ label: "Make wallet", act: "wallet-make", id: "wallet-make-btn" }),
    });
  }

  if (custody === "Off") {
    return ui.emptyState({
      id: "wallet-off",
      icon: "wallet",
      title: "Wallet off",
      detail: "Turn Wallet back on to view balances or review transfers.",
      action: ui.button({ label: "Turn on", act: "wallet-turn-on", id: "wallet-turn-on-btn" }),
    });
  }

  if (custody === "Unreachable") {
    return ui.alert({
      id: "wallet-unreachable-alert",
      variant: "warn",
      text: `<strong>Wallet unreachable</strong><div style="margin-top:0.25rem;color:var(--muted-foreground)">Could not reach the resident wallet service.</div><div style="margin-top:0.5rem">${ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "wallet-retry", id: "wallet-retry-btn" })}</div>`,
    });
  }

  const keysUnavailable = custody === "Unavailable";
  const waitingDesk = S.scenario === "empty" ? [] : [
    ...W.desk.filter((d) => d.origin === "agent"),
    ...W.desk.filter((d) => d.origin !== "agent"),
  ];
  const holdings = S.scenario === "empty" ? [] : W.holdings;
  const transfers = S.scenario === "empty" ? [] : W.transfers;

  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="wallet-crypto-tab">
    ${keysUnavailable ? ui.banner({ id: "wallet-keys-unavailable", variant: "warn", text: "Keys unavailable — signing is paused until biometric unlock." }) : ""}
    ${W.outcome ? ui.banner({
      id: "wallet-outcome-alert",
      variant: W.outcome.variant,
      text: esc(W.outcome.text),
      action: ui.iconBtn({ icon: "x", ariaLabel: "Dismiss outcome", act: "wallet-dismiss-outcome", id: "wallet-outcome-dismiss" }),
    }) : ""}

    <div class="wallet-actions-row" data-proto-id="wallet-primary-actions">
      ${ui.button({ label: "Send", icon: "arrowUp", variant: "primary", act: "wallet-open-send", disabled: keysUnavailable || !holdings.length, id: "wallet-send-btn" })}
      ${ui.button({ label: "Receive", icon: "qrCode", variant: "secondary", act: "wallet-open-receive", disabled: P.nativeSuite && screen.sections && !screen.account, attrs: ui.native(screen.account && "Receive"), id: "wallet-receive-btn" })}
    </div>

    ${waitingDesk.length > 0 ? ui.listGroup({
      id: "wallet-desk",
      heading: "Waiting for your decision",
      rows: waitingDesk.map((req) => `<div class="list-row" data-proto-id="wallet-desk-${esc(req.id)}">
        <span class="list-row-leading">${ui.icon(req.origin === "agent" ? "bot" : "wallet")}</span>
        <span class="list-row-body">
          <span class="list-row-title">${esc(req.title)} · ${esc(req.amount)}</span>
          <span class="list-row-sub">${esc(req.network)} · ${esc(req.toShort)} · ${req.expired ? "Expired" : `Expires in ${ui.fmtTime(req.expiresSec)}`}</span>
        </span>
        <span class="list-row-end">
          ${ui.button({ label: "Review", size: "sm", variant: "primary", act: "wallet-open-review", attrs: { "data-id": req.id }, id: `wallet-review-${req.id}` })}
          ${ui.iconBtn({ icon: "x", ariaLabel: `Decline ${req.title}`, act: "wallet-decline-desk", attrs: { "data-id": req.id }, id: `wallet-decline-${req.id}` })}
        </span>
      </div>`),
    }) : ""}

    ${W.holdingsState === "unavailable"
      ? ui.banner({ id: "wallet-balances-unavailable", variant: "warn", text: "Balances unavailable", action: ui.button({ label: "Retry", size: "sm", variant: "secondary", act: "wallet-refresh-holdings", id: "wallet-holdings-retry" }) })
      : holdings.length === 0
        ? ui.emptyState({ id: "wallet-holdings-empty", icon: "wallet", title: "No holdings yet", detail: "Use Receive to view your deposit addresses." })
        : ui.listGroup({
            id: "wallet-holdings",
            heading: "Holdings",
            rows: holdings.map((h) => ui.listRow({
              id: `wallet-holding-${h.id}`,
              title: `${esc(h.amount)} ${esc(h.symbol)}`,
              detail: h.status === "unreadable" ? `${esc(h.network)} · Could not be read`
                : h.status === "noNetwork" ? `${esc(h.network)} · No network`
                : esc(h.network),
              leading: `<span class="list-row-icon">${ui.icon("wallet", "ico-sm")}</span>`,
              trailing: h.status === "ok" ? `<span class="mono" style="font-size:var(--text-xs)">${esc(h.symbol)}</span>` : ui.statusDot({ status: "warn", label: "Check" }),
            })),
          })}

    ${transfers.length > 0 ? ui.listGroup({
      id: "wallet-transfers",
      heading: "Past transfers",
      rows: transfers.map((tx) => ui.listRow({
        id: `wallet-tx-${tx.id}`,
        title: `${esc(tx.amount)} → ${esc(tx.to)}`,
        detail: `${esc(tx.network)} · ${esc(tx.date)}`,
        trailing: ui.statusDot({ status: fateStatus(tx.fate), label: tx.fate }),
      })),
    }) : ""}

    <div style="padding-top:0.25rem">
      ${ui.button({ label: "Turn wallet off", variant: "outline", full: true, act: "wallet-ask-turn-off", id: "wallet-turn-off-btn" })}
    </div>
  </div>`;
}

function renderPassesTab(S, screen) {
  const W = S.wallet;
  const all = S.scenario === "empty" ? [] : W.passes;
  const matchesFilter = (p) => W.passesFilter === "All" || p.kind === W.passesFilter;
  const active = all.filter((p) => !p.archived && matchesFilter(p));
  const pinned = active.filter((p) => p.pinned && p.kind !== "Banks");
  const regular = active.filter((p) => !p.pinned && p.kind !== "Banks");
  const banks = active.filter((p) => p.kind === "Banks");
  const archived = all.filter((p) => p.archived && matchesFilter(p));

  const passRow = (p) => ui.listRow({
    id: `wallet-pass-row-${p.id}`,
    title: esc(p.title),
    detail: `${esc(p.issuer)} · ${esc(p.subtitle)}`,
    leading: `<span class="list-row-icon">${ui.icon(passIcon(p.kind), "ico-sm")}</span>`,
    trailing: p.nfcPayload ? `<span class="sys-badge primary">${ui.icon("nfc", "ico-xs")} NFC</span>${ui.icon("chevronRight", "ico-sm")}` : ui.icon("chevronRight", "ico-sm"),
    act: "wallet-open-pass",
    attrs: { "data-id": p.id },
  });

  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="wallet-passes-tab">
    ${W.passesNotice ? ui.banner({
      id: "wallet-passes-notice",
      variant: W.passesNotice.variant,
      text: esc(W.passesNotice.text),
      action: ui.iconBtn({ icon: "x", ariaLabel: "Dismiss notice", act: "wallet-dismiss-pass-notice", id: "wallet-pass-notice-dismiss" }),
    }) : ""}

    <div class="wallet-pass-actions" data-proto-id="wallet-pass-actions">
      ${ui.button({ label: "Import .pkpass", size: "sm", variant: "secondary", icon: "upload", act: "wallet-open-add-pass", attrs: { "data-mode": "pkpass" }, id: "wallet-import-pkpass-btn" })}
      ${ui.button({ label: "Add pass", size: "sm", variant: "primary", icon: "plus", act: "wallet-open-add-pass", attrs: { "data-mode": "card", ...ui.native(screen.sections && "Add pass") }, id: "wallet-add-pass-btn" })}
      ${ui.button({ label: "Add bank", size: "sm", variant: "secondary", icon: "external", act: "wallet-open-add-pass", attrs: { "data-mode": "bank" }, id: "wallet-add-bank-btn" })}
    </div>

    <div class="chip-row" style="padding:0" data-proto-id="wallet-pass-filters">
      ${PASS_FILTERS.map((f) => ui.chip({
        label: f,
        active: W.passesFilter === f,
        act: "wallet-pass-filter",
        attrs: { "data-filter": f },
        id: `wallet-filter-${f.toLowerCase()}`,
      })).join("")}
    </div>

    ${active.length === 0 && archived.length === 0
      ? ui.emptyState({ id: "wallet-passes-empty", icon: "creditCard", title: "No passes yet", detail: "Import a .pkpass file, add a pass, or save a bank quick-link." })
      : `
        ${pinned.length > 0 ? ui.listGroup({ id: "wallet-passes-pinned", heading: "Pinned", rows: pinned.map(passRow) }) : ""}
        ${regular.length > 0 ? ui.listGroup({ id: "wallet-passes-list", heading: "Passes", rows: regular.map(passRow) }) : ""}
        ${banks.length > 0 ? ui.listGroup({
          id: "wallet-bank-links",
          heading: "Bank quick-links",
          rows: banks.map((b) => `<div class="list-row" data-proto-id="wallet-bank-${esc(b.id)}">
            <span class="list-row-icon">${ui.icon("external", "ico-sm")}</span>
            <span class="list-row-body">
              <span class="list-row-title">${esc(b.title)}</span>
              <span class="list-row-sub">${esc(b.subtitle)}</span>
            </span>
            <span class="list-row-end">
              ${ui.button({ label: "Details", size: "sm", variant: "ghost", act: "wallet-open-pass", attrs: { "data-id": b.id }, id: `wallet-bank-details-${b.id}` })}
              ${ui.button({ label: "Open", size: "sm", variant: "secondary", act: "wallet-open-bank", attrs: { "data-url": b.url || "", "data-title": b.title }, id: `wallet-bank-open-${b.id}` })}
            </span>
          </div>`),
        }) : ""}
        ${archived.length > 0 ? `
          <button type="button" class="btn btn-ghost btn-sm" style="align-self:flex-start" data-act="wallet-toggle-archived" data-proto-id="wallet-toggle-archived">
            ${W.showArchived ? `Hide archived (${archived.length})` : `Show archived (${archived.length})`}
          </button>
          ${W.showArchived ? ui.listGroup({ id: "wallet-passes-archived", heading: "Archived", rows: archived.map(passRow) }) : ""}
        ` : ""}
      `}
  </div>`;
}

function renderWalletSheets(S, screen) {
  const W = S.wallet;
  const parts = [];

  if (W.receiveOpen && (!P.nativeSuite || screen.receive)) {
    const networks = [...new Set(W.holdings.map((h) => h.network))];
    const chosen = W.holdings.find((h) => h.network === W.receiveNetwork) || W.holdings[0];
    parts.push(ui.sheet({
      id: "wallet-receive-sheet",
      title: "Receive",
      closeAct: "wallet-close-receive",
      closeAttrs: ui.native(screen.receive && "Close receive"),
      scrimAct: "wallet-close-receive",
      body: `<div${screen.receive ? ' data-native-title="Receive"' : ""} style="display:flex;flex-direction:column;gap:0.75rem">
        ${networks.length > 1 ? ui.tabs({
          id: "wallet-receive-net-tabs",
          ariaLabel: "Network",
          active: chosen.network,
          act: "wallet-receive-net",
          attrKey: "net",
          items: networks.map((n) => [n, n]),
        }) : ""}
        <div class="wallet-barcode-box" data-proto-id="wallet-receive-qr">
          ${renderQrSvg(chosen.address, 152)}
          <span style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(chosen.network)} deposit address</span>
        </div>
        <div class="sys-code-box" data-proto-id="wallet-receive-address">
          <span class="truncate">${esc(chosen.address)}</span>
          ${ui.button({ label: W.copyStatus || "Copy", size: "sm", variant: "secondary", icon: "copy", act: "wallet-copy-address", attrs: { "data-addr": chosen.address }, id: "wallet-copy-addr-btn" })}
        </div>
      </div>`,
    }));
  }

  if (W.sendOpen) {
    const d = W.sendDraft;
    parts.push(ui.sheet({
      id: "wallet-send-sheet",
      title: "Send",
      closeAct: "wallet-close-send",
      closeAttrs: ui.native(screen.send && "Close transfer draft"),
      scrimAct: "wallet-close-send",
      body: `<div${screen.send ? ' data-native-title="Send"' : ""} style="display:flex;flex-direction:column;gap:0.75rem">
        ${d.error ? ui.alert({ id: "wallet-send-error", variant: "destructive", text: esc(d.error) }) : ""}
        ${ui.listGroup({
          id: "wallet-send-from-list",
          heading: "Send from",
          plain: true,
          rows: W.holdings.map((h) => ui.listRow({
            id: `wallet-send-pick-${h.id}`,
            title: `${esc(h.amount)} ${esc(h.symbol)}`,
            detail: esc(h.network),
            selected: d.holdingId === h.id,
            trailing: d.holdingId === h.id ? ui.icon("check", "ico-sm") : "",
            act: "wallet-send-holding",
            attrs: { "data-id": h.id },
          })),
        })}
        <label class="sr-only" for="wallet-send-to">Recipient</label>
        <input id="wallet-send-to" class="field mono" placeholder="To (0x… or ENS)" value="${esc(d.to)}" data-input="wallet-send-to" data-proto-id="wallet-send-to-input" />
        <label class="sr-only" for="wallet-send-amount">Amount</label>
        <input id="wallet-send-amount" class="field tabular" inputmode="decimal" placeholder="Amount (e.g. 0.05)" value="${esc(d.amount)}" data-input="wallet-send-amount" data-proto-id="wallet-send-amount-input" />
      </div>`,
      actions: [
        ui.button({ label: "Cancel", variant: "secondary", act: "wallet-close-send", id: "wallet-send-cancel-btn" }),
        ui.button({ label: "Review", variant: "primary", act: "wallet-submit-send", id: "wallet-send-review-btn" }),
      ].join(""),
    }));
  }

  if (W.reviewId) {
    const req = W.desk.find((r) => r.id === W.reviewId);
    if (req) {
      parts.push(ui.sheet({
        id: "wallet-review-sheet",
        title: "Review transfer",
        closeAct: "wallet-close-review",
        scrimAct: "wallet-close-review",
        body: W.reviewOpening
          ? `<div style="display:flex;align-items:center;gap:0.75rem;padding:1rem 0"><span class="spinner"></span><span>Opening transfer terms…</span></div>`
          : `<div style="display:flex;flex-direction:column;gap:0.75rem">
              <div class="wallet-amount-lg" data-proto-id="wallet-review-amount">${esc(req.amount)}</div>
              ${req.expired ? ui.alert({ id: "wallet-review-expired", variant: "warn", text: "Review expired — request fresh terms before approving." }) : ""}
              <div class="sys-kv-list" data-proto-id="wallet-review-terms">
                <div class="sys-kv-row"><span class="sys-kv-key">To</span><span class="sys-kv-val mono">${esc(req.toShort)}</span></div>
                <div class="sys-kv-row"><span class="sys-kv-key">Network</span><span class="sys-kv-val">${esc(req.network)}</span></div>
                <div class="sys-kv-row"><span class="sys-kv-key">Max fee</span><span class="sys-kv-val tabular">${esc(req.maxFee)}</span></div>
                <div class="sys-kv-row"><span class="sys-kv-key">Expires</span><span class="sys-kv-val tabular">${req.expired ? "Expired" : ui.fmtTime(req.expiresSec)}</span></div>
              </div>
            </div>`,
        actions: req.expired
          ? [
              ui.button({ label: "Decline", variant: "secondary", act: "wallet-decline-desk", attrs: { "data-id": req.id }, id: "wallet-review-decline-btn" }),
              ui.button({ label: "Review again", variant: "primary", act: "wallet-review-again", attrs: { "data-id": req.id }, id: "wallet-review-again-btn" }),
            ].join("")
          : [
              ui.button({ label: "Decline", variant: "secondary", act: "wallet-decline-desk", attrs: { "data-id": req.id }, id: "wallet-review-decline-btn" }),
              ui.button({ label: "Approve", variant: "primary", act: "wallet-approve-review", attrs: { "data-id": req.id }, id: "wallet-review-approve-btn" }),
            ].join(""),
      }));
    }
  }

  if (W.addPassOpen) {
    const d = W.addPassDraft;
    const mode = W.addPassMode;
    parts.push(ui.sheet({
      id: "wallet-add-pass-sheet",
      title: mode === "pkpass" ? "Import .pkpass" : mode === "bank" ? "Add bank quick-link" : P.nativeSuite ? "Add to Passes" : "Add pass",
      closeAct: "wallet-close-add-pass",
      closeAttrs: ui.native(screen.empty && d.passType === "Loyalty" && "Close add pass"),
      scrimAct: "wallet-close-add-pass",
      body: `<div${screen.manual ? ' data-native-title="Add to Passes"' : ""} style="display:flex;flex-direction:column;gap:0.75rem">
        ${ui.tabs({
          id: "wallet-add-pass-mode",
          ariaLabel: "Add pass mode",
          active: mode,
          act: "wallet-add-pass-mode",
          attrKey: "mode",
          items: [["pkpass", "Import .pkpass"], ["card", "Add card"], ["bank", "Bank link"]],
        })}
        ${W.passesNotice ? ui.alert({ id: "wallet-add-pass-alert", variant: W.passesNotice.variant, text: esc(W.passesNotice.text) }) : ""}
        ${mode === "pkpass" ? `
          ${ui.card({
            quiet: true,
            id: "wallet-pkpass-drop",
            body: `<div style="display:flex;flex-direction:column;align-items:center;gap:0.5rem;padding:0.75rem;text-align:center">
              ${ui.icon("upload", "ico-lg")}
              <strong>Select a .pkpass file from Files</strong>
              <span style="font-size:var(--text-caption);color:var(--muted-foreground)">Boarding passes, event tickets, and transit cards.</span>
              ${ui.button({ label: "Import sample boarding-pass.pkpass", size: "sm", variant: "primary", act: "wallet-import-sample-pkpass", id: "wallet-import-sample-btn" })}
            </div>`,
          })}
        ` : mode === "bank" ? `
          ${ui.alert({ id: "wallet-bank-disclaimer", variant: "info", text: "Alpha Wallet never stores card numbers or CVVs. Bank quick-links open your bank in Alpha Browser." })}
          <input class="field" placeholder="Bank name" value="${esc(d.bankName)}" data-input="wallet-pass-field" data-field="bankName" data-proto-id="wallet-bank-name-input" />
          <input class="field" placeholder="https://bank.example.com" value="${esc(d.bankUrl)}" data-input="wallet-pass-field" data-field="bankUrl" data-proto-id="wallet-bank-url-input" />
          <div>
            <div class="list-heading" style="padding:0 0 0.375rem">Popular banks</div>
            <div style="display:flex;flex-wrap:wrap;gap:0.375rem">
              ${POPULAR_BANKS.map((b) => ui.chip({ label: b.name, act: "wallet-pick-bank-preset", attrs: { "data-name": b.name, "data-url": b.url }, id: `wallet-bank-preset-${b.name.toLowerCase().replace(/\s+/g, "-")}` })).join("")}
            </div>
          </div>
        ` : `
          <div class="chip-row" style="padding:0" data-proto-id="wallet-card-type-chips">
            ${(P.nativeSuite ? Object.keys(MANUAL_KINDS) : PASS_TYPES).map((pt) => ui.chip({
              label: P.nativeSuite ? MANUAL_KINDS[pt] : pt,
              active: d.passType === pt,
              act: "wallet-pass-type",
              attrs: { "data-type": pt, ...ui.native(screen.empty && d.passType !== pt && MANUAL_KINDS[pt]) },
              id: `wallet-type-${pt.toLowerCase()}`,
            })).join("")}
          </div>
          <input class="field" placeholder="Title (e.g. Library Card)" value="${esc(d.title)}" data-input="wallet-pass-field" data-field="title" data-proto-id="wallet-pass-title-input"${nativeField("Pass title", screen.manual && !d.title)} />
          <input class="field" placeholder="Issuer" value="${esc(d.issuer)}" data-input="wallet-pass-field" data-field="issuer" data-proto-id="wallet-pass-issuer-input"${nativeField("Issuer", screen.manual && !d.issuer)} />
          <input class="field" placeholder="Subtitle (optional)" value="${esc(d.subtitle)}" data-input="wallet-pass-field" data-field="subtitle" data-proto-id="wallet-pass-subtitle-input"${nativeField("Subtitle", screen.manual && !d.subtitle)} />
          <div>
            <div class="list-heading" style="padding:0 0 0.375rem">Barcode format</div>
            <div class="chip-row" style="padding:0" data-proto-id="wallet-barcode-format-chips">
              ${BARCODE_FORMATS.map((fmt) => ui.chip({ label: fmt, active: d.barcodeFormat === fmt, act: "wallet-pass-barcode", attrs: { "data-fmt": fmt }, id: `wallet-fmt-${fmt.toLowerCase().replace(/\s+/g, "-")}` })).join("")}
            </div>
          </div>
          ${d.barcodeFormat !== "None" ? `<input class="field mono" placeholder="Barcode value" value="${esc(d.barcodeValue)}" data-input="wallet-pass-field" data-field="barcodeValue" data-proto-id="wallet-pass-barcode-input" />` : ""}
          <input class="field" placeholder="NFC payload (optional)" value="${esc(d.nfcPayload)}" data-input="wallet-pass-field" data-field="nfcPayload" data-proto-id="wallet-pass-nfc-input" />
        `}
      </div>`,
      actions: mode === "pkpass"
        ? ui.button({ label: "Close", variant: "secondary", act: "wallet-close-add-pass", id: "wallet-add-pass-close" })
        : [
            ui.button({ label: "Cancel", variant: "secondary", act: "wallet-close-add-pass", id: "wallet-add-pass-cancel" }),
            ui.button({ label: "Save", variant: "primary", act: "wallet-save-pass", id: "wallet-add-pass-save" }),
          ].join(""),
    }));
  }

  if (W.passDetailId) {
    const p = W.passes.find((x) => x.id === W.passDetailId);
    if (p) {
      const isBank = p.kind === "Banks";
      parts.push(ui.sheet({
        id: "wallet-pass-detail-sheet",
        title: p.title,
        closeAct: "wallet-close-pass",
        closeAttrs: ui.native(screen.detail && "Close pass"),
        scrimAct: "wallet-close-pass",
        body: `<div${screen.detail ? ' data-native-title="Pass details"' : ""} style="display:flex;flex-direction:column;gap:0.75rem">
          <div class="wallet-pass-card${isBank ? " secondary" : ""}" data-proto-id="wallet-pass-card-view">
            <div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
              <span style="font-size:var(--text-xs);font-weight:600;opacity:0.85">${esc(p.issuer)}</span>
              <span class="sys-badge">${esc(p.kind)}</span>
            </div>
            <div class="display-font" style="font-size:var(--text-2xl)">${esc(p.title)}</div>
            <div style="font-size:var(--text-sm);opacity:0.88">${esc(p.subtitle)}</div>
          </div>

          ${!isBank && p.barcodeFormat !== "None" ? `
            <div class="wallet-barcode-box${W.brightnessBoost ? " boosted" : ""}" data-proto-id="wallet-pass-barcode">
              ${renderBarcodeForPass(p)}
            </div>
            ${ui.button({
              label: W.brightnessBoost ? "Max brightness on" : "Boost brightness",
              variant: W.brightnessBoost ? "solid" : "secondary",
              size: "sm",
              icon: "sun",
              act: "wallet-toggle-brightness",
              id: "wallet-brightness-btn",
            })}
          ` : ""}

          ${!isBank && p.nfcPayload ? `
            ${ui.button({
              label: W.nfcState === "ready" ? "Cancel NFC tap" : "Tap with NFC",
              variant: W.nfcState === "ready" ? "solid" : "primary",
              size: "sm",
              icon: "nfc",
              act: "wallet-toggle-nfc",
              id: "wallet-nfc-btn",
            })}
            ${W.nfcState === "ready" ? ui.alert({ id: "wallet-nfc-ready", variant: "info", text: "Hold phone near reader…" }) : ""}
            ${W.nfcState === "tapped" ? ui.alert({ id: "wallet-nfc-tapped", variant: "ok", text: "NFC pass presented to reader." }) : ""}
            ${W.nfcState === "unavailable" ? ui.alert({ id: "wallet-nfc-unavail", variant: "warn", text: "NFC is off in Android settings." }) : ""}
          ` : ""}

          ${p.details && p.details.length ? `<div class="wallet-detail-grid" data-proto-id="wallet-pass-details">
            ${p.details.map((cell) => `<div class="wallet-detail-cell"><span class="wallet-detail-label">${esc(cell.label)}</span><span class="wallet-detail-value">${esc(cell.value)}</span></div>`).join("")}
          </div>` : ""}

          ${p.backFields && p.backFields.length ? ui.listGroup({
            id: "wallet-pass-more-info",
            heading: "More info",
            plain: true,
            rows: p.backFields.map((bf) => ui.listRow({ title: esc(bf.value), detail: esc(bf.label) })),
          }) : ""}

          ${isBank ? ui.button({ label: "Open in Alpha Browser", icon: "external", full: true, act: "wallet-open-bank", attrs: { "data-url": p.url || "", "data-title": p.title }, id: "wallet-open-in-browser-btn" }) : ""}

          <div class="sys-inline-actions" data-proto-id="wallet-pass-detail-actions">
            ${!isBank ? ui.button({ label: p.pinned ? "Unpin" : "Pin", size: "sm", variant: "secondary", icon: "pin", act: "wallet-toggle-pin-pass", attrs: { "data-id": p.id }, id: "wallet-pass-pin-btn" }) : ""}
            ${ui.button({ label: p.archived ? "Unarchive" : "Archive", size: "sm", variant: "secondary", icon: "archive", act: "wallet-toggle-archive-pass", attrs: { "data-id": p.id }, id: "wallet-pass-archive-btn" })}
            ${ui.button({ label: "Delete", size: "sm", variant: "destructive", icon: "trash", act: "wallet-ask-delete-pass", attrs: { "data-id": p.id }, id: "wallet-pass-delete-btn" })}
          </div>
        </div>`,
      }));
    }
  }

  return parts.join("");
}

function renderWalletView(S) {
  const W = S.wallet;
  const screen = nativeWalletScreen(S);
  return `<div class="view-layer" data-proto-id="view-wallet"${screen.sections ? ' data-native-title="Wallet sections"' : ""}>
    ${ui.header({ title: "Wallet", view: "Wallet", id: "wallet-header" })}
    <div style="padding:0 1rem 0.625rem">
      ${ui.tabs({
        id: "wallet-tabs",
        ariaLabel: "Wallet sections",
        active: W.tab,
        act: "wallet-tab",
        items: [
          { value: "crypto", label: "Crypto", attrs: ui.native(screen.sections && W.tab === "passes" && "Crypto") },
          { value: "passes", label: "Passes & Cards", attrs: ui.native(screen.sections && W.tab === "crypto" && "Passes & Cards") },
        ],
      })}
    </div>
    <div class="screen-scroll">
      <div class="sys-stack">
        ${W.tab === "crypto" ? renderCryptoTab(S, screen) : renderPassesTab(S, screen)}
      </div>
    </div>
    ${renderWalletSheets(S, screen)}
  </div>`;
}

P.registerDomain("wallet", {
  state: () => ({ wallet: createWalletState() }),

  views: {
    Wallet: renderWalletView,
  },

  scenarios: {
    "*": (S) => {
      S.wallet.custody = "Ready";
      S.wallet.holdingsState = "ready";
      S.wallet.receiveOpen = false;
      S.wallet.sendOpen = false;
      S.wallet.reviewId = null;
      S.wallet.addPassOpen = false;
      S.wallet.passDetailId = null;
      S.wallet.outcome = null;
      S.wallet.passesNotice = null;
    },
    "signed-out": (S) => {
      S.wallet.custody = "SignInRequired";
    },
    empty: (S) => {
      S.wallet.custody = "NoWallet";
    },
    offline: (S) => {
      S.wallet.custody = "Unreachable";
    },
    "wallet-off": (S, ctx) => {
      S.wallet.tab = "crypto";
      S.wallet.custody = "Off";
      ctx.navTo("Wallet");
    },
    "wallet-unavailable": (S, ctx) => {
      S.wallet.tab = "crypto";
      S.wallet.custody = "Unavailable";
      ctx.navTo("Wallet");
    },
  },

  onBack: (S) => {
    if (S.view !== "Wallet" || S.assistantDetent !== "Bar") return false;
    const W = S.wallet;
    if (W.reviewId) { W.reviewId = null; return true; }
    if (W.sendOpen) { W.sendOpen = false; return true; }
    if (W.receiveOpen) { W.receiveOpen = false; return true; }
    if (W.addPassOpen) { W.addPassOpen = false; return true; }
    if (W.passDetailId) { W.passDetailId = null; W.brightnessBoost = false; W.nfcState = "idle"; return true; }
    return false;
  },

  tick: (S) => {
    if (S.view !== "Wallet") return false;
    let dirty = false;
    for (const req of S.wallet.desk) {
      if (!req.expired && req.expiresSec > 0) {
        req.expiresSec -= 1;
        if (req.expiresSec === 0) req.expired = true;
        dirty = true;
      }
    }
    return dirty;
  },

  inputs: {
    "wallet-send-to": (S, el) => { S.wallet.sendDraft.to = el.value; S.wallet.sendDraft.error = null; return P.nativeSuite; },
    "wallet-send-amount": (S, el) => { S.wallet.sendDraft.amount = el.value; S.wallet.sendDraft.error = null; return P.nativeSuite; },
    "wallet-pass-field": (S, el) => {
      const f = el.dataset.field;
      if (f && Object.hasOwn(S.wallet.addPassDraft, f)) {
        S.wallet.addPassDraft[f] = el.value;
        return P.nativeSuite;
      }
      return false;
    },
  },

  actions: {
    "wallet-tab": (S, el) => { S.wallet.tab = el.dataset.tab || "crypto"; },
    "wallet-set-custody": (S, el) => {
      S.wallet.custody = el.dataset.custody || "Ready";
      if (S.scenario === "signed-out" || S.scenario === "offline") S.scenario = "happy";
    },
    "wallet-make": (S, _el, ctx) => {
      S.wallet.custody = "Ready";
      S.wallet.outcome = { variant: "ok", text: "Wallet created · keys sealed on this device." };
      ctx.showToast("Wallet ready");
    },
    "wallet-turn-on": (S) => {
      S.wallet.custody = "Ready";
      S.wallet.outcome = { variant: "ok", text: "Wallet turned on." };
    },
    "wallet-ask-turn-off": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "wallet-turn-off-dialog",
        title: "Turn wallet off?",
        description: "Pauses balance checks and transfer reviews until you turn Wallet back on.",
        confirmLabel: "Turn off",
        cancelLabel: "Keep on",
        danger: true,
        onConfirm: () => { S.wallet.custody = "Off"; },
      });
    },
    "wallet-retry": (S) => {
      S.wallet.custody = "Ready";
      if (S.scenario === "offline") S.scenario = "happy";
    },
    "wallet-refresh-holdings": (S) => { S.wallet.holdingsState = "ready"; },
    "wallet-dismiss-outcome": (S) => { S.wallet.outcome = null; },

    "wallet-open-receive": (S) => { S.wallet.receiveOpen = true; S.wallet.copyStatus = null; },
    "wallet-close-receive": (S) => { S.wallet.receiveOpen = false; },
    "wallet-receive-net": (S, el) => { S.wallet.receiveNetwork = el.dataset.net || "Base"; S.wallet.copyStatus = null; },
    "wallet-copy-address": (S, _el, ctx) => {
      S.wallet.copyStatus = "Copied";
      ctx.showToast("Address copied");
    },

    "wallet-open-send": (S) => {
      if (P.nativeSuite) S.wallet.sendDraft = { holdingId: S.wallet.holdings[0]?.id, to: "", amount: "", error: null };
      S.wallet.sendOpen = true;
      S.wallet.sendDraft.error = null;
    },
    "wallet-close-send": (S) => { S.wallet.sendOpen = false; },
    "wallet-send-holding": (S, el) => { S.wallet.sendDraft.holdingId = el.dataset.id; },
    "wallet-submit-send": (S) => {
      const d = S.wallet.sendDraft;
      const to = d.to.trim();
      const amt = d.amount.trim();
      const h = S.wallet.holdings.find((x) => x.id === d.holdingId) || S.wallet.holdings[0];
      if (!to) { d.error = "Enter a recipient address."; return; }
      if (!/^\d+(\.\d+)?$/.test(amt) || !/[1-9]/.test(amt) || (amt.split(".")[1] || "").length > h.decimals) { d.error = "Enter a valid decimal amount."; return; }
      const reqId = `wreq-${Date.now()}`;
      S.wallet.desk.push({
        id: reqId,
        origin: "owner",
        title: `Send ${h.symbol}`,
        to,
        toShort: to.length > 14 ? `${to.slice(0, 6)}…${to.slice(-4)}` : to,
        network: h.network,
        amount: `${amt} ${h.symbol}`,
        maxFee: h.network === "Solana" ? "0.00001 SOL" : "0.00015 ETH",
        expiresSec: 300,
        expired: false,
        status: "waiting",
      });
      S.wallet.sendOpen = false;
      S.wallet.sendDraft = { holdingId: h.id, to: "", amount: "", error: null };
      S.wallet.reviewId = reqId;
    },

    "wallet-open-review": (S, el) => { S.wallet.reviewId = el.dataset.id; S.wallet.reviewOpening = false; },
    "wallet-close-review": (S) => { S.wallet.reviewId = null; },
    "wallet-simulate-expire": (S, el) => {
      const req = S.wallet.desk.find((r) => r.id === el.dataset.id);
      if (req) { req.expired = true; req.expiresSec = 0; }
    },
    "wallet-review-again": (S, el) => {
      const req = S.wallet.desk.find((r) => r.id === el.dataset.id);
      if (req) { req.expired = false; req.expiresSec = 300; }
    },
    "wallet-approve-review": (S, el, ctx) => {
      const idx = S.wallet.desk.findIndex((r) => r.id === el.dataset.id);
      if (idx >= 0) {
        const [req] = S.wallet.desk.splice(idx, 1);
        S.wallet.transfers.unshift({
          id: `tx-${Date.now()}`,
          to: req.toShort,
          amount: req.amount,
          network: req.network,
          date: "Just now",
          fate: "Pending",
        });
        S.wallet.outcome = { variant: "ok", text: `Signed · pending (${req.amount} to ${req.toShort})` };
        ctx.showToast("Transfer signed");
      }
      S.wallet.reviewId = null;
    },
    "wallet-decline-desk": (S, el) => {
      const idx = S.wallet.desk.findIndex((r) => r.id === el.dataset.id);
      if (idx >= 0) {
        const [req] = S.wallet.desk.splice(idx, 1);
        S.wallet.outcome = { variant: "info", text: req.origin === "agent" ? "Request declined" : "Declined" };
      }
      if (S.wallet.reviewId === el.dataset.id) S.wallet.reviewId = null;
    },

    /* Passes & Cards actions */
    "wallet-pass-filter": (S, el) => { S.wallet.passesFilter = el.dataset.filter || "All"; },
    "wallet-toggle-archived": (S) => { S.wallet.showArchived = !S.wallet.showArchived; },
    "wallet-dismiss-pass-notice": (S) => { S.wallet.passesNotice = null; },
    "wallet-open-pass": (S, el) => {
      S.wallet.passDetailId = el.dataset.id;
      S.wallet.brightnessBoost = false;
      S.wallet.nfcState = "idle";
    },
    "wallet-close-pass": (S) => {
      S.wallet.passDetailId = null;
      S.wallet.brightnessBoost = false;
      S.wallet.nfcState = "idle";
    },
    "wallet-toggle-brightness": (S) => { S.wallet.brightnessBoost = !S.wallet.brightnessBoost; },
    "wallet-toggle-nfc": (S) => { S.wallet.nfcState = S.wallet.nfcState === "ready" ? "idle" : "ready"; },
    "wallet-nfc-tap": (S, _el, ctx) => {
      S.wallet.nfcState = "tapped";
      ctx.showToast("NFC pass tapped");
    },
    "wallet-toggle-pin-pass": (S, el) => {
      const p = S.wallet.passes.find((x) => x.id === el.dataset.id);
      if (p) p.pinned = !p.pinned;
    },
    "wallet-toggle-archive-pass": (S, el, ctx) => {
      const p = S.wallet.passes.find((x) => x.id === el.dataset.id);
      if (p) {
        p.archived = !p.archived;
        if (p.archived) p.pinned = false;
        ctx.showToast(p.archived ? "Pass archived" : "Pass restored");
      }
      S.wallet.passDetailId = null;
    },
    "wallet-ask-delete-pass": (S, el, ctx) => {
      const pid = el.dataset.id;
      ctx.openConfirm({
        id: "wallet-delete-pass-dialog",
        title: "Delete pass?",
        description: "Removes this pass from Alpha Wallet on this phone.",
        confirmLabel: "Delete",
        cancelLabel: "Keep pass",
        danger: true,
        onConfirm: () => {
          S.wallet.passes = S.wallet.passes.filter((x) => x.id !== pid);
          S.wallet.passDetailId = null;
          ctx.showToast("Pass deleted");
        },
      });
    },
    "wallet-open-bank": (_S, el, ctx) => {
      ctx.navTo("Browser", { url: el.dataset.url, title: el.dataset.title });
      ctx.showToast(`Opening ${el.dataset.title || "bank"} in Alpha Browser`);
    },

    "wallet-open-add-pass": (S, el) => {
      if (P.nativeSuite) S.wallet.addPassDraft = newPassDraft();
      S.wallet.addPassOpen = true;
      S.wallet.addPassMode = el.dataset.mode || "card";
      S.wallet.passesNotice = null;
    },
    "wallet-close-add-pass": (S) => { S.wallet.addPassOpen = false; },
    "wallet-add-pass-mode": (S, el) => { S.wallet.addPassMode = el.dataset.mode || "card"; S.wallet.passesNotice = null; },
    "wallet-pass-type": (S, el) => { S.wallet.addPassDraft.passType = el.dataset.type || "Boarding"; },
    "wallet-pass-barcode": (S, el) => { S.wallet.addPassDraft.barcodeFormat = el.dataset.fmt || "QR"; },
    "wallet-pick-bank-preset": (S, el) => {
      S.wallet.addPassDraft.bankName = el.dataset.name || "";
      S.wallet.addPassDraft.bankUrl = el.dataset.url || "";
    },
    "wallet-import-sample-pkpass": (S, _el, ctx) => {
      S.wallet.passes.unshift({
        id: `p-${Date.now()}`,
        kind: "Boarding",
        title: "JFK → SFO · UA 812",
        issuer: "United Airlines",
        subtitle: "Dec 8 · Imported .pkpass",
        barcodeFormat: "QR",
        barcodeValue: "UA812-JFK-SFO-20261208",
        nfcPayload: "",
        pinned: false,
        archived: false,
        details: [{ label: "Seat", value: "6F" }, { label: "Gate", value: "B22" }],
        backFields: [],
      });
      S.wallet.addPassOpen = false;
      ctx.showToast("Imported boarding-pass.pkpass");
    },
    "wallet-save-pass": (S, _el, ctx) => {
      const d = S.wallet.addPassDraft;
      S.wallet.passesNotice = null;
      if (S.wallet.addPassMode === "bank") {
        const combined = `${d.bankName} ${d.bankUrl}`;
        if (looksLikePaymentCard(combined)) {
          S.wallet.passesNotice = { variant: "destructive", text: PAN_REJECT_MSG };
          return;
        }
        const name = d.bankName.trim();
        const url = d.bankUrl.trim();
        if (!name || !url.startsWith("https://")) {
          S.wallet.passesNotice = { variant: "warn", text: "Enter a bank name and an https:// URL." };
          return;
        }
        S.wallet.passes.unshift({
          id: `p-${Date.now()}`,
          kind: "Banks",
          title: name,
          issuer: "Bank quick-link",
          subtitle: url.replace(/^https:\/\//, ""),
          url,
          barcodeFormat: "None",
          barcodeValue: "",
          nfcPayload: "",
          pinned: false,
          archived: false,
          details: [{ label: "Opens in", value: "Alpha Browser" }],
          backFields: [],
        });
        S.wallet.addPassOpen = false;
        S.wallet.addPassDraft.bankName = "";
        S.wallet.addPassDraft.bankUrl = "";
        ctx.showToast("Bank quick-link saved");
        return;
      }

      const combined = `${d.title} ${d.issuer} ${d.subtitle} ${d.barcodeValue} ${d.nfcPayload}`;
      if (looksLikePaymentCard(combined)) {
        S.wallet.passesNotice = { variant: "destructive", text: PAN_REJECT_MSG };
        return;
      }
      const title = d.title.trim();
      if (!title) {
        S.wallet.passesNotice = { variant: "warn", text: "Enter a pass title." };
        return;
      }
      S.wallet.passes.unshift({
        id: `p-${Date.now()}`,
        kind: d.passType,
        title,
        issuer: d.issuer.trim() || "Personal pass",
        subtitle: d.subtitle.trim() || d.passType,
        barcodeFormat: d.barcodeFormat,
        barcodeValue: d.barcodeValue.trim() || `PASS-${Date.now()}`,
        nfcPayload: d.nfcPayload.trim(),
        pinned: false,
        archived: false,
        details: d.detailValue.trim() ? [{ label: d.detailLabel || "Detail", value: d.detailValue.trim() }] : [],
        backFields: [],
      });
      S.wallet.addPassOpen = false;
      S.wallet.addPassDraft.title = "";
      S.wallet.addPassDraft.issuer = "";
      S.wallet.addPassDraft.subtitle = "";
      S.wallet.addPassDraft.barcodeValue = "";
      S.wallet.addPassDraft.nfcPayload = "";
      ctx.showToast("Pass saved");
    },
  },
});
})();
