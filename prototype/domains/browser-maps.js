(() => {
const P = window.AlphaProto;
const { ui, icon } = P;
const esc = ui.esc;
let _seq = 1;
const uid = (prefix) => `${prefix}-${_seq++}`;

/* ============================================================================
   Browser Seed Pages, Library & Helpers
   ============================================================================ */
const WEB_CATALOG = {
  "https://alpha.local/guide": {
    url: "https://alpha.local/guide",
    host: "alpha.local",
    title: "Alpha Phone — On-Device Privacy & Specs",
    https: true,
    sensitive: false,
    isLogin: false,
    paragraphs: [
      "Alpha runs your personal assistant on the phone so messages, calendar schedules, and documents stay under your control.",
      "Every external action—such as sending a message, opening a link from the agent, or reading a page aloud—shows a clear review sheet first.",
      "Private tabs never write to history, never offer history suggestions in the address bar, and stay isolated from regular tabs.",
    ],
  },
  "https://news.ycombinator.com/item?id=42091": {
    url: "https://news.ycombinator.com/item?id=42091",
    host: "news.ycombinator.com",
    title: "Show HN: Local-first formal specs for mobile shells",
    https: true,
    sensitive: false,
    isLogin: false,
    paragraphs: [
      "Alpha is a mobile launcher and built-in app suite built around Quint state machines compiled to TypeScript and Effect.",
      "Each screen renders directly from machine state and only enables controls when the spec allows the transition.",
      "Reviewers can inspect every empty, loading, error, and permission state without stubbing business logic.",
    ],
  },
  "https://bank.example.com/signin": {
    url: "https://bank.example.com/signin",
    host: "bank.example.com",
    title: "First National — Sign In",
    https: true,
    sensitive: true,
    isLogin: true,
    paragraphs: [
      "Sign in to view account balances and recent wire transfers. This page is marked sensitive.",
      "Alpha automatically withholds sensitive banking and authentication screens from agent reading and voice read-aloud.",
    ],
  },
  "http://intranet.local/status": {
    url: "http://intranet.local/status",
    host: "intranet.local",
    title: "Local Weather Station (HTTP)",
    https: false,
    sensitive: false,
    isLogin: false,
    paragraphs: [
      "Unencrypted HTTP sensor feed on your local network: 64°F, clear skies, wind NW 8 mph.",
      "Notice the address bar omits the lock icon because this page is served over plain HTTP.",
    ],
  },
  "https://docs.elizaos.ai/vibestack": {
    url: "https://docs.elizaos.ai/vibestack",
    host: "docs.elizaos.ai",
    title: "Vibestack Documentation — Effect & Quint",
    https: true,
    sensitive: false,
    isLogin: false,
    paragraphs: [
      "Vibestack combines human-readable specifications, formal Quint models, Dafny proofs, and VibeLang Effect shells.",
      "Run pnpm check to keep stories, rules, generated cores, and React UIs in strict step.",
    ],
  },
};

function urlVerdict(raw) {
  const s = String(raw || "").trim();
  if (!s) return { ok: false, error: "Enter a valid URL" };
  if (s.length > 2048) return { ok: false, error: "Address too long" };
  if (/^[a-z]+:\/\/[^/\s]*:[^/\s]*@/i.test(s) || /^[^/\s]+:[^/\s]+@/.test(s)) {
    return { ok: false, error: "Remove the username or password from this address." };
  }
  if (/^(javascript|data|file|vbscript):/i.test(s)) {
    return { ok: false, error: "Enter a valid URL" };
  }
  if (/^https?:\/\//i.test(s)) {
    if (/\s/.test(s)) return { ok: false, error: "Enter a valid URL" };
    return { ok: true, url: s };
  }
  if (/^[a-z0-9-]+(\.[a-z0-9-]+)+(\/.*)?$/i.test(s)) {
    return { ok: true, url: `https://${s}` };
  }
  return { ok: true, url: `https://search.alpha.local/?q=${encodeURIComponent(s)}`, isSearch: true, query: s };
}

function pageForUrl(url) {
  if (WEB_CATALOG[url]) return WEB_CATALOG[url];
  const isHttps = url.startsWith("https://");
  let host = url.replace(/^https?:\/\//i, "").split("/")[0] || "web";
  const isSearch = host === "search.alpha.local";
  const qMatch = url.match(/[?&]q=([^&]+)/);
  let query = "";
  if (qMatch) {
    try {
      query = decodeURIComponent(qMatch[1]);
    } catch {
      query = "";
    }
  }
  const isSensitive = /bank|signin|login|auth|wallet|password/i.test(url);
  return {
    url,
    host,
    title: isSearch ? `Search: ${query}` : `${host} — Page`,
    https: isHttps,
    sensitive: isSensitive,
    isLogin: /signin|login/i.test(url),
    paragraphs: isSearch
      ? [
          `Showing private web results for "${query}".`,
          `1. Alpha Guide — How ${query} works on Alpha Phone.`,
          `2. Vibestack Spec — Formal requirements covering ${query}.`,
        ]
      : [
          `Loaded ${url} inside Alpha Browser.`,
          `Use the menu to bookmark, find in page, read aloud with review, or ask Alpha about this page.`,
        ],
  };
}

function highlightFind(text, query, matchCounter) {
  if (!query) return esc(text);
  const q = query.trim();
  if (!q) return esc(text);
  const lower = text.toLowerCase();
  const qLower = q.toLowerCase();
  let out = "";
  let idx = 0;
  let pos = lower.indexOf(qLower, idx);
  while (pos !== -1) {
    out += esc(text.slice(idx, pos));
    const cur = matchCounter.seen === matchCounter.active;
    matchCounter.seen += 1;
    out += `<mark class="mw-find-mark${cur ? " current" : ""}">${esc(text.slice(pos, pos + q.length))}</mark>`;
    idx = pos + q.length;
    pos = lower.indexOf(qLower, idx);
  }
  out += esc(text.slice(idx));
  return out;
}

function countFindMatches(paragraphs, query) {
  const q = (query || "").trim().toLowerCase();
  if (!q) return 0;
  let total = 0;
  for (const p of paragraphs || []) {
    const low = p.toLowerCase();
    let idx = 0;
    while ((idx = low.indexOf(q, idx)) !== -1) {
      total += 1;
      idx += q.length;
    }
  }
  return total;
}

/* ============================================================================
   Maps Seed Data, SVG Canvas & Manoeuvre Icons
   ============================================================================ */
const MANOEUVRE_PATHS = {
  depart: "M12 20V4M6 10l6-6 6 6",
  continue: "M12 20V4M6 10l6-6 6 6",
  "slight-left": "M15 21v-7L8 7M8 13V7h6",
  left: "M18 21v-8a3 3 0 0 0-3-3H5M9 6l-4 4 4 4",
  "sharp-left": "M17 21V8L7 18M7 12v6h6",
  "slight-right": "M9 21v-7l7-7M16 13V7h-6",
  right: "M6 21v-8a3 3 0 0 1 3-3h10M15 6l4 4-4 4",
  "sharp-right": "M7 21V8l10 10M17 12v6h-6",
  "u-turn": "M8 21V9a4 4 0 0 1 8 0v5M13 11l3 3 3-3",
  arrive: "M20 10c0 6-8 11-8 11S4 16 4 10a8 8 0 1 1 16 0zM15 10a3 3 0 1 1-6 0a3 3 0 1 1 6 0z",
};

function manoeuvreSvg(kind, cls = "ico-md") {
  const d = MANOEUVRE_PATHS[kind] || MANOEUVRE_PATHS.continue;
  return `<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" class="${cls}"><path d="${d}"/></svg>`;
}

function bikeIcon(cls = "ico-sm") {
  return `<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" class="${cls}"><circle cx="5.5" cy="17.5" r="3.5"/><circle cx="18.5" cy="17.5" r="3.5"/><path d="M15 6a1 1 0 1 0 0-2 1 1 0 0 0 0 2Zm-3 11.5V14l-3-3 4-3 2 3h2"/></svg>`;
}

const MAPS_PLACES = [
  {
    id: "pl-home",
    name: "Home",
    mapLabel: "Home",
    category: "Residence",
    address: "742 Valencia St, San Francisco, CA",
    phone: "+1 (415) 555-0102",
    website: "https://alpha.local/guide",
    hours: "Open 24 hours",
    distance: "0.4 mi",
    x: 112,
    y: 288,
    lat: 37.7611,
    lng: -122.4216,
    saved: true,
    outsideCoverage: false,
  },
  {
    id: "pl-coffee",
    name: "Blue Bottle Coffee",
    mapLabel: "Blue Bottle",
    category: "Coffee shop",
    address: "66 Mint St, San Francisco, CA",
    phone: "+1 (415) 555-0194",
    website: "https://docs.elizaos.ai/vibestack",
    hours: "Open · Closes 6:00 PM",
    distance: "1.2 mi",
    x: 296,
    y: 224,
    lat: 37.7824,
    lng: -122.4077,
    saved: true,
    outsideCoverage: false,
  },
  {
    id: "pl-park",
    name: "Mission Dolores Park",
    mapLabel: "Dolores Park",
    category: "Park",
    address: "Dolores St & 19th St, San Francisco, CA",
    phone: "+1 (415) 555-0148",
    website: "https://alpha.local/guide",
    hours: "Open · Closes 10:00 PM",
    distance: "0.6 mi",
    x: 118,
    y: 562,
    lat: 37.7596,
    lng: -122.4269,
    saved: false,
    outsideCoverage: false,
  },
  {
    id: "pl-pharmacy",
    name: "Mission Community Pharmacy",
    mapLabel: "Mission Pharmacy",
    category: "Pharmacy",
    address: "2190 Mission St, San Francisco, CA",
    phone: "+1 (415) 555-0177",
    website: "https://alpha.local/guide",
    hours: "Open · Closes 8:00 PM",
    distance: "0.8 mi",
    x: 292,
    y: 416,
    lat: 37.7621,
    lng: -122.4193,
    saved: false,
    outsideCoverage: false,
  },
  {
    id: "pl-groceries",
    name: "Bi-Rite Market",
    mapLabel: "Bi-Rite Market",
    category: "Groceries",
    address: "3639 18th St, San Francisco, CA",
    phone: "+1 (415) 555-0133",
    website: "https://alpha.local/guide",
    hours: "Open · Closes 9:00 PM",
    distance: "0.5 mi",
    x: 108,
    y: 438,
    lat: 37.7616,
    lng: -122.4257,
    saved: false,
    outsideCoverage: false,
  },
  {
    id: "pl-gym",
    name: "Mission Cliffs Climbing",
    mapLabel: "Mission Cliffs",
    category: "Gym",
    address: "2295 Harrison St, San Francisco, CA",
    phone: "+1 (415) 555-0188",
    website: "https://alpha.local/guide",
    hours: "Open · Closes 10:00 PM",
    distance: "1.1 mi",
    x: 296,
    y: 576,
    lat: 37.7612,
    lng: -122.4126,
    saved: false,
    outsideCoverage: false,
  },
  {
    id: "pl-tokyo",
    name: "Shibuya Crossing (Outside coverage)",
    mapLabel: "Shibuya",
    category: "Landmark",
    address: "2 Chome-2-1 Dogenzaka, Shibuya, Tokyo",
    phone: "",
    website: "",
    hours: "Open 24 hours",
    distance: "5,140 mi",
    x: 332,
    y: 165,
    lat: 35.6595,
    lng: 139.7004,
    saved: false,
    outsideCoverage: true,
  },
];

const MAPS_KINDS = [
  { label: "Coffee", query: "coffee", icon: "sun" },
  { label: "Food", query: "food", icon: "star" },
  { label: "Gas", query: "gas station", icon: "zap" },
  { label: "Pharmacy", query: "pharmacy", icon: "plus" },
  { label: "Groceries", query: "groceries", icon: "list" },
  { label: "Gym", query: "gym", icon: "gauge" },
];

const TRAVEL_MODES = [
  { id: "Drive", label: "Drive", icon: "car" },
  { id: "Transit", label: "Transit", icon: "bus" },
  { id: "Walk", label: "Walk", icon: "footprints" },
  { id: "Bicycle", label: "Bike", icon: "bike" },
];

function buildRoutes(travel, dest) {
  const mult = travel === "Drive" ? 1 : travel === "Bicycle" ? 1.4 : travel === "Transit" ? 1.7 : 2.9;
  const min1 = Math.max(4, Math.round(9 * mult));
  const min2 = Math.max(6, Math.round(12 * mult));
  const dx = dest ? dest.x : 296;
  const dy = dest ? dest.y : 224;
  return [
    {
      id: "r-rec",
      label: "Recommended",
      summary: travel === "Drive" ? "via Valencia St & Market St" : travel === "Transit" ? "J Church · 2 stops" : "via Valencia Greenway",
      etaMin: min1,
      distance: "1.6 mi",
      noTraffic: travel === "Drive",
      path: `M 196 360 L 196 296 L 242 296 L 242 ${dy} L ${dx} ${dy}`,
      steps: [
        { maneuver: "depart", dist: "0.3 mi", instruction: "Head north on Valencia St", then: "Right onto 16th St" },
        { maneuver: "right", dist: "0.5 mi", instruction: "Turn right onto 16th St", then: "Left onto Mission St" },
        { maneuver: "left", dist: "0.6 mi", instruction: "Turn left onto Mission St", then: "Slight right onto Mint St" },
        { maneuver: "arrive", dist: "0.2 mi", instruction: `Arrive at ${dest ? dest.name : "destination"}`, then: "" },
      ],
    },
    {
      id: "r-alt",
      label: "Alternative 1",
      summary: "via Guerrero St & Duboce Ave",
      etaMin: min2,
      distance: "1.9 mi",
      noTraffic: false,
      path: `M 196 360 L 148 360 L 148 224 L ${dx} ${dy}`,
      steps: [
        { maneuver: "left", dist: "0.2 mi", instruction: "Turn left onto 18th St", then: "Right onto Guerrero St" },
        { maneuver: "right", dist: "1.1 mi", instruction: "Continue on Guerrero St", then: "Right onto Market St" },
        { maneuver: "arrive", dist: "0.6 mi", instruction: `Arrive at ${dest ? dest.name : "destination"}`, then: "" },
      ],
    },
  ];
}

/* ============================================================================
   Initial State Factories
   ============================================================================ */
function makeInitialBrowserState() {
  return {
    tabs: [
      {
        id: "tab-1",
        private: false,
        status: "shown",
        history: ["https://alpha.local/guide"],
        historyIdx: 0,
        url: "https://alpha.local/guide",
      },
      {
        id: "tab-2",
        private: false,
        status: "shown",
        history: ["https://bank.example.com/signin"],
        historyIdx: 0,
        url: "https://bank.example.com/signin",
      },
      {
        id: "tab-3",
        private: true,
        status: "blank",
        history: [],
        historyIdx: -1,
        url: "",
      },
    ],
    activeTabId: "tab-1",
    nextTabSeq: 4,
    addressOpen: false,
    addressDraft: "",
    addressError: "",
    tabsOpen: false,
    menuOpen: false,
    libraryOpen: false,
    libraryTab: "bookmarks", // "bookmarks" | "history"
    libraryState: "ready", // "ready" | "loading" | "failed"
    libraryNotice: "",
    clearRange: "Last hour",
    findOpen: false,
    findQuery: "",
    findMatchIdx: 0,
    readingOverlay: null, // null | { kind: "review", question: bool, source, text, truncated? } | { kind: "speaking", onDevice: bool, source }
    agentPageCard: null, // null | { url, host, reason }
    agentTakeover: false,
    privateExtConfirm: null, // null | { url }
    bookmarks: [
      { id: "bm-1", title: "Alpha Phone — On-Device Privacy & Specs", url: "https://alpha.local/guide" },
      { id: "bm-2", title: "Show HN: Local-first formal specs", url: "https://news.ycombinator.com/item?id=42091" },
      { id: "bm-3", title: "Vibestack Documentation", url: "https://docs.elizaos.ai/vibestack" },
    ],
    history: [
      { id: "hi-1", title: "Alpha Phone — On-Device Privacy & Specs", url: "https://alpha.local/guide", at: "Just now", bucket: "Last 15 minutes" },
      { id: "hi-2", title: "Vibestack Documentation", url: "https://docs.elizaos.ai/vibestack", at: "24m ago", bucket: "Last hour" },
      { id: "hi-3", title: "Show HN: Local-first formal specs", url: "https://news.ycombinator.com/item?id=42091", at: "Yesterday", bucket: "Last week" },
    ],
    copilot: {
      passiveCapture: true,
      activeTab: {
        title: "Flight Checkout — SFO to NYC",
        url: "https://airlines.example.com/checkout",
        host: "airlines.example.com",
        protectedDomain: false,
        feeFinding: "Found $38 seat-selection upsell pre-checked in checkout summary.",
      },
      search: "",
      selectedPageId: null,
      capturedPages: [
        { id: "cap-1", title: "Flight Checkout — SFO to NYC", host: "airlines.example.com", when: "2m ago", summary: "Base fare $312 + optional $38 seat fee + $19 priority boarding." },
        { id: "cap-2", title: "Blue Bottle Subscription", host: "bluebottlecoffee.com", when: "1h ago", summary: "Auto-renew every 14 days at $22.00; cancel link in account footer." },
      ],
    },
  };
}

function makeInitialMapsState() {
  return {
    mode: "Browse", // "Browse" | "Search" | "Place" | "Directions" | "Navigating"
    sheetHeight: "Half", // "Peek" | "Half" | "Full"
    zoom: 13,
    darkMap: null,
    disclosureShown: false,
    disclosureAccepted: true,
    status: "ok", // "ok" | "signed-out" | "permission-needed" | "unavailable" | "render-failed" | "unreachable" | "rate-limited" | "allowance-spent"
    searchQuery: "",
    searching: false,
    searchFailed: false,
    recentSearches: ["Blue Bottle Coffee", "Mission Dolores Park", "Pharmacy"],
    places: MAPS_PLACES.map((p) => ({ ...p })),
    selectedPlaceId: null,
    droppedPin: null, // { id: "pin-1", name, lat, lng, x, y, saved: false }
    renameDraft: null,
    pinNotice: null,
    originText: "My location",
    originEditing: false,
    originError: "",
    destPlaceId: "pl-coffee",
    travel: "Drive",
    routeIndex: 0,
    planning: false,
    stepsExpanded: false,
    navStepIdx: 0,
    navStatus: "active", // "active" | "rerouting" | "imprecise" | "locating" | "arrived"
    creditsOpen: false,
    fromEvent: null, // e.g. { title: "Design Sync" }
    recenteredCount: 0,
  };
}

/* ============================================================================
   Browser Renderer
   ============================================================================ */
function activeTabOf(B) {
  return B.tabs.find((t) => t.id === B.activeTabId) || B.tabs[0];
}

function loginOffer(S, tab) {
  const B = S.browser;
  if (P.nativeSuite || S.view !== "Browser" || S.assistantDetent !== "Bar" || S.drawerOpen || S.shadeOpen ||
      S.confirmDialog || S.sharePanel || S.passwords?.open || B.menuOpen || B.addressOpen || B.tabsOpen ||
      B.libraryOpen || B.findOpen || B.agentTakeover || B.agentPageCard || B.readingOverlay || B.privateExtConfirm ||
      B.copilot.selectedPageId || tab.id !== B.activeTabId || tab.private || tab.status !== "shown" ||
      tab.history[tab.historyIdx] !== tab.url) return undefined;
  let url;
  try { url = new URL(tab.url); } catch { return undefined; }
  if (url.protocol !== "https:" || url.username || url.password) return undefined;
  if (!P.matchingLogin(S, url.origin)) return undefined;
  const offer = B.login;
  if (offer && offer.tab === tab.id && offer.visit === B.editorVisit && offer.url === tab.url) return offer;
  return { tab: tab.id, visit: B.editorVisit, url: tab.url, host: url.hostname, ticket: ++nextBrowserVisit };
}

function liveLogin(S, el) {
  const offer = S.browser.login;
  return offer && !offer.dismissed && String(offer.ticket) === el.dataset.ticket &&
    loginOffer(S, activeTabOf(S.browser)) === offer;
}

const HOME_SEARCH = "Search Google or type a URL";
let nextBrowserVisit = 0;

function resetBrowserEditor(B) {
  B.editorVisit = ++nextBrowserVisit;
  B.editorTab = B.activeTabId;
  B.addressOpen = B.findOpen = B.menuOpen = B.libraryOpen = false;
  B.addressDraft = B.addressError = B.findQuery = "";
  B.findMatchIdx = 0;
}

function sensitiveBrowserDraft(value) {
  const text = value.normalize("NFKC").replace(/\p{Cf}/gu, "");
  return /(?:api[_ -]*key|token|bearer|secret|private[_ -]*key|seed[_ -]*phrase|recovery[_ -]*(?:code|key|phrase)|backup[_ -]*code|one[ -]*time[ -]*(?:password|code)|verification[ -]*code|security[ -]*code|password|passcode)\s*(?:is\s*)?[:=]\s*\S/i.test(text) ||
    /-----BEGIN [A-Z ]*PRIVATE KEY-----|\b(?:sk|rk|pk)_(?:live|test)_|\b(?:ghp|gho|ghs|ghu|github_pat)_|\bxox[abprs]-|\bAKIA[0-9A-Z]{16}\b|\beyJ[\w-]{10,}\.|\bBearer\s+\S|(?:^|\/\/)[^\s/]+@/i.test(text) ||
    /(?:^|[^\p{Nd}:/-])\p{Nd}{6,8}(?![\p{Nd}:/-])/u.test(text) ||
    /\p{Nd}{13,}/u.test(text.replace(/[\s\p{Pd}.]/gu, ""));
}

const browserFields = [HOME_SEARCH, "Address", "Find in page"];
const browserField = "(?:(?:the|my|this) )?(" + browserFields.join("|") + ")";
const destination = browserField + "(?: field)?";
const browserFill = new RegExp("^fill " + destination + " with (\\S.*)$", "iu");
const browserType = new RegExp("^(?:type|enter) (\\S(?:.*?\\S)?) in(?:to)? " + browserField + "(?: field[.!?]*)?$", "iu");
const draftTarget = new RegExp("^(?:fill " + destination + " with(?!\\p{L})|(?:type|enter).*? in(?:to)? " + destination + "(?!\\p{L}))", "iu");
P.acceptBrowserFill = (label, value) => browserFields.includes(label) &&
  typeof value === "string" && value.length <= 4000 && !!value.trim() && !/[\p{Cc}\p{Zl}\p{Zp}]/u.test(value) && !sensitiveBrowserDraft(value);

P.browserDraft = text => {
  const command = words => P.screenCommandWords(words.trimStart());
  if (!draftTarget.test(command(text.replace(/["'“”‘’]/gu, "").replace(/[\p{Z}\p{Cc}]+/gu, " ")))) return;
  const fill = browserFill.exec(command(text));
  const typed = fill ? undefined : browserType.exec(command(text));
  if (typed && /["“”]| in(?:to)? |\b(?:then|instead|unless|without|and (?:press|tap|click|fill|open|type|enter|search|submit|send))\b/iu.test(typed[1])) return null;
  const label = browserFields.find(field => field.toLowerCase() === (fill?.[1] ?? typed?.[2])?.toLowerCase());
  const value = fill?.[2] ?? typed?.[1];
  return P.acceptBrowserFill(label, value) ? { label, value } : null;
};

function nativePageAllowed(tab, page) {
  if (tab.status !== "shown" || tab.history[tab.historyIdx] !== tab.url || !page?.https || page.sensitive || page.isLogin) return false;
  try {
    const url = new URL(tab.url);
    const address = decodeURIComponent(tab.url);
    return url.protocol === "https:" && !url.username && !url.password &&
      !/bank|chase|wellsfargo|bofa|citi\.com|capitalone|amex|paypal|venmo|stripe|coinbase|schwab|fidelity|vanguard|1password|bitwarden|lastpass|dashlane|keepass|protonpass|okta|auth0|duosecurity|authy|appleid\.apple/i.test(url.hostname) &&
      !/(^|[^a-z0-9])(accounts?|identity|auth|sign-?in|log-?in|log-?out|sign-?out|oauth2?|sso|authorize|passwords?|passcode|passkey|2fa|mfa|totp|otp|recovery|checkout|pay|payments?|billing|vault|credentials)([^a-z0-9]|$)/i.test(address) &&
      !sensitiveBrowserDraft(address) && !sensitiveBrowserDraft(page.title);
  } catch {
    return false;
  }
}

function retainedTab(tab, page) {
  if (tab.private) return false;
  return tab.status === "blank"
    ? !tab.url && tab.historyIdx === -1 && !tab.history.length && !sensitiveBrowserDraft(tab.homeQuery || "")
    : nativePageAllowed(tab, page);
}

function backInTab(B) {
  const tab = B.tabs.find(t => t.id === B.activeTabId);
  if (!tab || tab.historyIdx <= 0) return false;
  resetBrowserEditor(B);
  tab.url = tab.history[--tab.historyIdx];
  tab.status = "shown";
  return true;
}

function offerTabs(B) {
  return !P.nativeSuite || !B.tabs.some(tab => tab.private);
}

function offerTabPick(current, target) {
  return current !== target && (!P.nativeSuite || current.status === "shown" && target.status === "shown");
}

function browserLayer(S, tab, page) {
  const B = S.browser;
  if (B.activeTabId !== tab.id || B.agentTakeover || B.agentPageCard ||
      B.readingOverlay || B.privateExtConfirm || B.copilot.selectedPageId || S.passwords?.open) return "";
  if (!retainedTab(tab, page) || (P.nativeSuite && tab.status === "shown" && !S.sys.privacy.browserForAlpha)) return "";
  const home = tab.status === "blank";
  if ((B.addressOpen || B.findOpen) && (B.editorTab !== tab.id ||
      sensitiveBrowserDraft(B.addressOpen ? B.addressDraft : B.findQuery))) return "";
  if (B.menuOpen) return "Browser menu";
  if (B.tabsOpen) return !B.findOpen && offerTabs(B) ? "Browser tabs" : "";
  if (B.libraryOpen) return B.libraryState === "failed" ? "Browser library" :
    B.libraryTab === "history" ? "History" : "Bookmarks";
  if (B.addressOpen) return "Edit address";
  if (B.findOpen) return home ? "" : "Find in page";
  return home ? "Browser home" : "Browser page";
}

const browserPicks = new WeakMap();
P.captureBrowserTab = (S, el, visible) => {
  const B = S.browser;
  const origin = el.closest('[data-proto-id="browser-tabs-overlay"]');
  const grid = el.closest('[data-proto-id="browser-tabs-grid"]');
  if (!origin || !grid) return;
  const order = B.tabs.slice();
  const current = activeTabOf(B);
  const index = order.findIndex(tab => tab.id === el.dataset.id);
  const target = order[index];
  if (!target || !offerTabPick(current, target) || el.dataset.nativeControl !== `Open tab in position ${index + 1}`) return;
  const visit = tab => {
    const { url, status, history, historyIdx, homeQuery } = tab;
    return () => tab.url === url && tab.status === status && tab.history === history &&
      tab.historyIdx === historyIdx && tab.homeQuery === homeQuery && retainedTab(tab, url && pageForUrl(url));
  };
  const from = visit(current);
  const to = visit(target);
  const sameTabs = () => S.view === "Browser" && S.browser === B && order.length === B.tabs.length &&
    order.every((tab, at) => B.tabs[at] === tab) && from() && to();
  const ready = () => {
    const cards = grid.querySelectorAll('[data-act="br-switch-tab"]');
    return sameTabs() && !S.confirmDialog && !S.sharePanel && !S.shadeOpen && !S.drawerOpen &&
      origin.isConnected && origin.contains(grid) && origin.dataset.nativeVisit === String(B.switcherVisit) &&
      browserLayer(S, current, current.url && pageForUrl(current.url)) === "Browser tabs" &&
      cards.length === order.length && cards[index] === el && order.every((tab, at) => cards[at].dataset.id === tab.id) &&
      visible();
  };
  if (!ready()) return;
  return {
    press() {
      browserPicks.set(el, ready);
      try { el.click(); } finally { browserPicks.delete(el); }
    },
    arrived(after) {
      if (!sameTabs() || origin.isConnected || B.tabsOpen || B.activeTabId !== target.id ||
          after?.page.dataset.browserTab !== target.id) return false;
      if (target.status === "blank") return after.title === "Browser home" &&
        after.controls.some(c => c.field && !c.disabled && c.label === HOME_SEARCH && c.el.value === (target.homeQuery || ""));
      const bounds = after.page.querySelector('[data-proto-id="browser-page-content"]')?.getBoundingClientRect();
      return after.title === "Browser page" && bounds?.width > 0 && bounds.height > 0;
    },
  };
};

function currentBrowserInput(B, el) {
  const visit = el.dataset?.nativeVisit;
  return (!visit || visit === String(B.editorVisit || 0)) && B.activeTabId === activeTabOf(B).id;
}

function renderBrowser(S, ctx) {
  const B = S.browser;
  const tab = activeTabOf(B);
  const page = tab.url ? pageForUrl(tab.url) : null;
  const isCommittedHttps = tab.status === "shown" && page && page.https;
  const isPrivate = tab.private;
  const isBookmarked = Boolean(tab.url && B.bookmarks.some((b) => b.url === tab.url));
  const matchCount = B.findOpen && page ? countFindMatches(page.paragraphs, B.findQuery) : 0;
  const layer = browserLayer(S, tab, page);
  const chrome = layer === "Browser home" || layer === "Browser page";
  const menu = layer === "Browser menu";
  const library = layer === "Bookmarks" || layer === "History" || layer === "Browser library";
  const find = layer === "Find in page";
  const control = label => label ? { "data-native-control": label } : {};
  const mark = (visible, label) => visible ? ' data-native-control="' + label + '"' : "";
  const field = (visible, label) => visible ? mark(true, label) + ' data-native-visit="' + (B.editorVisit || 0) + '"' : "";
  const title = layer ? ' data-native-title="' + layer + '"' : "";

  const offer = loginOffer(S, tab);
  B.login = offer;
  const ticket = offer && { "data-ticket": offer.ticket };

  const canBack = tab.historyIdx > 0;
  const canForward = tab.historyIdx >= 0 && tab.historyIdx < tab.history.length - 1;

  // Address bar text
  const urlDisplay = tab.status === "blank"
    ? (isPrivate ? "Private · Search or address" : "Search or address")
    : (page ? page.host : tab.url);

  // Main body content
  let bodyHtml = "";
  if (tab.status === "loading") {
    bodyHtml = `<div class="mw-browser-page" data-proto-id="browser-loading">
      ${ui.loadingSkeleton({ rows: 4, id: "browser-loading-skel" })}
      <div class="mw-inline-row" style="justify-content:center">
        ${ui.button({ label: "Stop loading", variant: "secondary", size: "sm", act: "br-stop", id: "browser-stop-inline" })}
      </div>
    </div>`;
  } else if (tab.status === "failed") {
    bodyHtml = `<div class="mw-browser-page" data-proto-id="browser-failed">
      ${ui.emptyState({
        icon: "wifiOff",
        title: "Page couldn't load",
        detail: `${tab.url || "The page"} could not be reached right now.`,
        id: "browser-failed-empty",
        action: `<div class="mw-inline-wrap" style="justify-content:center;margin-top:0.5rem">
          ${ui.button({ label: "Retry", variant: "primary", size: "sm", icon: "refresh", act: "br-reload", id: "browser-failed-retry" })}
          ${tab.url && tab.url.startsWith("https://")
            ? ui.button({ label: "Open in browser", variant: "secondary", size: "sm", icon: "external", act: "br-open-external", id: "browser-failed-external" })
            : ""}
        </div>`,
      })}
    </div>`;
  } else if (tab.status === "stopped") {
    bodyHtml = `<div class="mw-browser-page" data-proto-id="browser-stopped">
      ${ui.emptyState({
        icon: "alertCircle",
        title: "Loading stopped",
        detail: tab.url || "Stopped before the page finished loading.",
        id: "browser-stopped-empty",
        action: ui.button({ label: "Reload", variant: "primary", size: "sm", icon: "refresh", act: "br-reload", id: "browser-stopped-reload" }),
      })}
    </div>`;
  } else if (tab.status === "blank" || !page) {
    // BrowserNewTab + SafariCopilotPanel
    const filteredCaptured = B.copilot.capturedPages.filter((p) =>
      !B.copilot.search.trim()
      || p.title.toLowerCase().includes(B.copilot.search.trim().toLowerCase())
      || p.host.toLowerCase().includes(B.copilot.search.trim().toLowerCase())
    );
    bodyHtml = `<div class="mw-browser-page" data-proto-id="browser-new-tab">
      ${isPrivate ? ui.banner({
        variant: "info",
        text: "<strong>Private tab</strong> · Not saved in history. History suggestions are off.",
        id: "browser-private-notice",
      }) : ""}

      <div class="card" data-proto-id="browser-newtab-start">
        <div class="mw-inline-row" style="justify-content:space-between">
          <strong style="font-size:var(--text-lg)">${isPrivate ? "Private browsing" : "Start page"}</strong>
          <span class="mw-badge">${B.tabs.length}/8 tabs</span>
        </div>
        <div class="mw-inline-row">
          <input type="search" class="field" style="flex:1;min-width:0" placeholder="${HOME_SEARCH}" aria-label="${HOME_SEARCH}" value="${esc(tab.homeQuery || "")}" data-input="br-home-query" data-enter="br-address-submit" data-proto-id="browser-newtab-search"${field(layer === "Browser home", HOME_SEARCH)} />
          ${tab.homeQuery ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "br-home-clear", attrs: control(layer === "Browser home" && "Clear search"), id: "br-home-clear" }) : ""}
          ${ui.button({ label: "Go", size: "sm", act: "br-address-submit", disabled: !tab.homeQuery?.trim(), id: "br-home-go" })}
        </div>
        ${B.addressError && !B.addressOpen ? ui.alert({ variant: "destructive", text: esc(B.addressError), id: "br-home-error" }) : ""}
        <div class="mw-inline-wrap" data-proto-id="browser-quick-links">
          ${Object.values(WEB_CATALOG).map((item, idx) => ui.chip({
            label: item.host,
            icon: item.sensitive ? "shield" : item.https ? "lock" : "browser",
            act: "br-go-url",
            attrs: { "data-url": item.url },
            id: `browser-quick-${idx}`,
          })).join("")}
        </div>
      </div>

      ${!isPrivate ? `<section class="mw-copilot-card" data-proto-id="browser-safari-copilot">
        <div class="mw-inline-row" style="justify-content:space-between">
          <div>
            <strong style="font-size:var(--text-base)">Safari Co-Pilot</strong>
            <div style="font-size:var(--text-xs);color:var(--muted-foreground)">Passive capture &amp; checkout fee review</div>
          </div>
          ${ui.switchEl({
            checked: B.copilot.passiveCapture,
            ariaLabel: "Passive capture",
            act: "br-copilot-toggle",
            id: "browser-copilot-switch",
          })}
        </div>

        ${B.copilot.activeTab.protectedDomain
          ? ui.alert({ variant: "warn", text: "Protected domain — Safari Co-Pilot capture paused.", id: "browser-copilot-protected" })
          : `<div class="card" data-proto-id="browser-copilot-active">
              <div style="font-size:var(--text-xs);color:var(--muted-foreground)">Active Safari tab · ${esc(B.copilot.activeTab.host)}</div>
              <div style="font-weight:var(--weight-semibold)">${esc(B.copilot.activeTab.title)}</div>
              <div style="font-size:var(--text-sm);color:var(--muted-foreground)">${esc(B.copilot.activeTab.feeFinding)}</div>
              <div class="mw-inline-wrap">
                ${ui.button({ label: "BS & Fee Check", variant: "secondary", size: "sm", icon: "shieldCheck", act: "br-copilot-fee-check", id: "browser-copilot-fee-btn" })}
                ${ui.button({ label: "Propose Safari action", variant: "primary", size: "sm", icon: "sparkles", act: "br-copilot-propose", id: "browser-copilot-propose-btn" })}
              </div>
            </div>`}

        <input type="search" class="field" placeholder="Search captured pages…" value="${esc(B.copilot.search)}" data-input="br-copilot-search" data-proto-id="browser-copilot-search" aria-label="Search captured pages" />

        ${filteredCaptured.length > 0 ? ui.listGroup({
          id: "browser-copilot-captured",
          rows: filteredCaptured.map((cp) => ui.listRow({
            title: esc(cp.title),
            detail: `${esc(cp.host)} · ${esc(cp.when)}`,
            trailing: icon("chevronRight", "ico-sm"),
            act: "br-copilot-open-page",
            attrs: { "data-id": cp.id },
            id: `browser-copilot-item-${cp.id}`,
          })),
        }) : `<div style="font-size:var(--text-sm);color:var(--muted-foreground);text-align:center;padding:0.5rem">No captured pages</div>`}
      </section>` : ""}
    </div>`;
  } else {
    // Committed Page View
    const matchCounter = { seen: 0, active: B.findMatchIdx };
    bodyHtml = `<div class="mw-browser-page"${page.sensitive ? ' data-alpha-sensitive="true"' : ""} data-proto-id="browser-page-content">
      ${isPrivate ? ui.banner({
        variant: "info",
        text: "Private tab · Not saved in history",
        id: "browser-page-private-banner",
      }) : ""}

      ${page.sensitive ? ui.alert({
        variant: "warn",
        text: "<strong>Sensitive page</strong> · Withheld from Alpha screen reading, Ask about page, and voice read-aloud.",
        id: "browser-sensitive-guard",
      }) : ""}

      ${!page.https ? ui.alert({
        variant: "info",
        text: "Not encrypted (HTTP). Alpha only shows the lock icon on committed HTTPS pages.",
        id: "browser-http-notice",
      }) : ""}

      <article class="mw-article-card" data-proto-id="browser-article">
        <div class="mw-inline-row" style="justify-content:space-between">
          <span class="mw-badge">${esc(page.host)}</span>
          ${page.sensitive ? `<span class="mw-badge warn">${icon("shield", "ico-xs")} Sensitive</span>` : ""}
        </div>
        <h2>${esc(page.title)}</h2>
        ${page.paragraphs.map((p) => `<p>${B.findOpen ? highlightFind(p, B.findQuery, matchCounter) : esc(p)}</p>`).join("")}

        ${page.isLogin ? `<div class="card-quiet" style="display:flex;flex-direction:column;gap:0.5rem" data-proto-id="browser-login-form">
          <div style="font-size:var(--text-xs);font-weight:var(--weight-semibold);color:var(--muted-foreground)">Sign-in fields</div>
          <input type="text" class="field" readonly value="" placeholder="Username or email" aria-label="Site username" data-proto-id="browser-login-user" />
          <input type="password" class="field" readonly value="" placeholder="Password" aria-label="Site password" data-proto-id="browser-login-pass" />
          ${ui.button({ label: "Sign in", variant: "primary", size: "sm", act: "br-login-submit", id: "browser-login-submit" })}
        </div>` : ""}
      </article>

      <div class="mw-inline-wrap" data-proto-id="browser-page-actions">
        ${ui.button({
          label: "Ask about page",
          variant: "secondary",
          size: "sm",
          icon: "sparkles",
          act: "br-ask-page",
          id: "browser-page-ask-btn",
        })}
        ${ui.button({
          label: "Read aloud",
          variant: "secondary",
          size: "sm",
          icon: "volume",
          act: "br-read-aloud",
          id: "browser-page-read-btn",
        })}
        ${ui.button({
          label: "Open in browser",
          variant: "ghost",
          size: "sm",
          icon: "external",
          act: "br-open-external",
          id: "browser-page-external-btn",
        })}
      </div>
    </div>`;
  }

  // Overlays inside Browser
  let subOverlay = "";

  // 1. BrowserMenu popover
  if (B.menuOpen) {
    subOverlay += `<div class="mw-popover-backdrop" data-act="br-close-menu" data-proto-id="browser-menu-backdrop">
      <div class="mw-menu-panel" role="menu" aria-label="Browser menu" data-stop="1" data-proto-id="browser-menu"${menu ? title : ""}>
        <button type="button" class="mw-menu-item" data-act="br-close-menu" data-proto-id="br-menu-close"${mark(menu, "Close menu")}>${icon("x", "ico-sm")} Close menu</button>
        <button type="button" class="mw-menu-item" data-act="br-reload" data-proto-id="br-menu-reload">${icon("refresh", "ico-sm")} Reload</button>
        <button type="button" class="mw-menu-item" data-act="br-new-tab"${B.tabs.length >= 8 ? " disabled" : ""} data-proto-id="br-menu-new-tab"${mark(menu && B.tabs.length < 8, "New tab")}>${icon("plus", "ico-sm")} New tab</button>
        <button type="button" class="mw-menu-item" data-act="br-new-private-tab" data-proto-id="br-menu-private-tab">${icon("eyeOff", "ico-sm")} Private tab</button>
        <div class="mw-menu-sep"></div>
        <button type="button" class="mw-menu-item" data-act="br-toggle-bookmark"${!tab.url ? " disabled" : ""} data-proto-id="br-menu-bookmark">${icon("bookmark", "ico-sm")} ${isBookmarked ? "Bookmarked" : "Bookmark"}</button>
        <button type="button" class="mw-menu-item" data-act="br-open-library" data-proto-id="br-menu-library"${mark(menu, "Library")}>${icon("history", "ico-sm")} Library</button>
        <button type="button" class="mw-menu-item" data-act="br-open-find"${tab.status !== "shown" ? " disabled" : ""} data-proto-id="br-menu-find"${mark(menu && tab.status === "shown", "Find in page")}>${icon("search", "ico-sm")} Find in page</button>
        <button type="button" class="mw-menu-item" data-act="br-share-page"${!tab.url ? " disabled" : ""} data-proto-id="br-menu-share">${icon("share", "ico-sm")} Share</button>
        <button type="button" class="mw-menu-item" data-act="br-copy-link"${!tab.url ? " disabled" : ""} data-proto-id="br-menu-copy">${icon("copy", "ico-sm")} Copy link</button>
        <div class="mw-menu-sep"></div>
        <button type="button" class="mw-menu-item" data-act="br-open-passwords" data-proto-id="br-menu-passwords">${icon("key", "ico-sm")} Passwords</button>
        <button type="button" class="mw-menu-item" data-act="br-read-aloud"${tab.status !== "shown" ? " disabled" : ""} data-proto-id="br-menu-read-aloud">${icon("volume", "ico-sm")} Read aloud</button>
        <button type="button" class="mw-menu-item" data-act="br-ask-page"${tab.status !== "shown" ? " disabled" : ""} data-proto-id="br-menu-ask">${icon("sparkles", "ico-sm")} Ask</button>
        <div class="mw-menu-sep"></div>
        <button type="button" class="mw-menu-item destructive" data-act="br-clear-data-confirm" data-proto-id="br-menu-clear-data">${icon("trash", "ico-sm")} Clear browsing data</button>
      </div>
    </div>`;
  }

  // 2. BrowserAddressBar editing overlay
  if (B.addressOpen) {
    const q = B.addressDraft.trim().toLowerCase();
    const bmMatches = B.bookmarks.filter((b) => !q || b.title.toLowerCase().includes(q) || b.url.toLowerCase().includes(q));
    const histMatches = isPrivate
      ? []
      : B.history.filter((h) => !q || h.title.toLowerCase().includes(q) || h.url.toLowerCase().includes(q));

    subOverlay += `<div class="mw-full-overlay" role="dialog" aria-label="Edit address" data-proto-id="browser-address-overlay"${title}>
      <div class="mw-browser-top">
        <div class="mw-browser-bar">
          ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Cancel address editing", act: "br-close-address", attrs: control(layer === "Edit address" && "Cancel editing"), id: "br-addr-cancel" })}
          <input type="text" class="field" style="min-height:2.75rem" value="${esc(B.addressDraft)}" placeholder="${P.nativeSuite ? "Address" : "Search or enter address"}" data-input="br-address-input" data-enter="br-address-submit" data-proto-id="browser-address-input" aria-label="${P.nativeSuite ? "Address" : "Address bar"}"${field(layer === "Edit address", "Address")} />
          ${B.addressDraft ? ui.iconBtn({ icon: "x", ariaLabel: "Clear address", act: "br-clear-address", attrs: control(layer === "Edit address" && "Clear address"), id: "br-addr-clear" }) : ""}
          ${ui.button({ label: "Go", variant: "primary", size: "sm", act: "br-address-submit", id: "br-addr-go" })}
        </div>
        ${B.addressError ? ui.alert({ variant: "destructive", text: esc(B.addressError), id: "br-addr-error" }) : ""}
      </div>
      <div class="screen-scroll screen-pad" style="padding-top:0.75rem" data-proto-id="browser-address-choices">
        ${isPrivate ? ui.banner({ variant: "info", text: "Private tab — history suggestions hidden.", id: "br-addr-private-note" }) : ""}
        ${bmMatches.length > 0 ? ui.listGroup({
          heading: "Bookmarks",
          id: "br-addr-bookmarks",
          rows: bmMatches.map((b) => ui.listRow({
            title: esc(b.title),
            detail: esc(b.url),
            leading: icon("bookmark", "ico-sm"),
            act: "br-go-url",
            attrs: { "data-url": b.url },
            id: `br-addr-bm-${b.id}`,
          })),
        }) : ""}
        ${histMatches.length > 0 ? ui.listGroup({
          heading: "History",
          id: "br-addr-history",
          rows: histMatches.map((h) => ui.listRow({
            title: esc(h.title),
            detail: `${esc(h.url)} · ${esc(h.at)}`,
            leading: icon("history", "ico-sm"),
            act: "br-go-url",
            attrs: { "data-url": h.url },
            id: `br-addr-hi-${h.id}`,
          })),
        }) : ""}
      </div>
    </div>`;
  }

  // 3. BrowserTabs overlay
  if (B.tabsOpen) {
    subOverlay += `<div class="mw-full-overlay" role="dialog" aria-label="Browser tabs" data-proto-id="browser-tabs-overlay" data-native-visit="${B.switcherVisit}"${title}>
      ${ui.header({
        title: `Tabs (${B.tabs.length})`,
        detail: true,
        back: true,
        backAct: "br-close-tabs",
        backAttrs: control(layer === "Browser tabs" && "Back to page"),
        backLabel: "Close tabs",
        id: "browser-tabs-header",
        actions: `${ui.button({ label: "New tab", variant: "primary", size: "sm", icon: "plus", act: "br-new-tab", attrs: control(layer === "Browser tabs" && B.tabs.length < 8 && "New tab"), disabled: B.tabs.length >= 8, id: "br-tabs-new" })}
                  ${ui.button({ label: "Private", variant: "secondary", size: "sm", icon: "eyeOff", act: "br-new-private-tab", disabled: B.tabs.length >= 8, id: "br-tabs-new-private" })}`,
      })}
      <div class="screen-scroll" data-proto-id="browser-tabs-scroll">
        ${B.tabs.length >= 8 ? `<div class="screen-pad" style="margin-bottom:0.5rem">${ui.alert({ variant: "info", text: "Maximum 8 open tabs reached.", id: "br-tabs-limit" })}</div>` : ""}
        <div class="mw-tabs-grid" data-proto-id="browser-tabs-grid">
          ${B.tabs.map((t, index) => {
            const tp = t.url ? pageForUrl(t.url) : null;
            const active = t.id === B.activeTabId;
            return `<div class="mw-tab-card${active ? " active" : ""}${t.private ? " private" : ""}" data-proto-id="br-tab-card-${esc(t.id)}">
              <div class="mw-inline-row" style="justify-content:space-between">
                <span class="mw-badge">${t.private ? `${icon("eyeOff", "ico-xs")} Private` : "Tab"}</span>
                <button type="button" class="icon-btn" style="width:2rem;height:2rem;min-width:2rem" data-act="br-close-tab" data-id="${esc(t.id)}" aria-label="Close tab" data-proto-id="br-tab-close-${esc(t.id)}">${icon("x", "ico-xs")}</button>
              </div>
              <button type="button" style="text-align:left;display:flex;flex-direction:column;gap:0.25rem" data-act="br-switch-tab" data-id="${esc(t.id)}" data-proto-id="br-tab-select-${esc(t.id)}"${mark(layer === "Browser tabs" && offerTabPick(tab, t) && retainedTab(t, tp), `Open tab in position ${index + 1}`)}>
                <strong style="font-size:var(--text-sm);line-height:var(--leading-snug)">${esc(tp ? tp.title : (t.private ? "New private tab" : "New tab"))}</strong>
                <span style="font-size:var(--text-xs);opacity:0.75" class="truncate">${esc(tp ? tp.host : "Blank tab")}</span>
              </button>
            </div>`;
          }).join("")}
        </div>
      </div>
    </div>`;
  }

  // 4. BrowserLibrary overlay
  if (B.libraryOpen) {
    const ranges = ["Last 15 minutes", "Last hour", "Last day", "Last week", "Last year", "All time"];
    subOverlay += `<div class="mw-full-overlay" role="dialog" aria-label="Browser library" data-proto-id="browser-library-overlay"${title}>
      ${ui.header({
        title: "Library",
        detail: true,
        back: true,
        backAct: "br-close-library",
        backAttrs: control(library && "Back to page"),
        backLabel: "Close library",
        id: "browser-library-header",
        actions: ui.button({ label: "Downloads", variant: "secondary", size: "sm", icon: "download", act: "br-open-downloads", id: "br-lib-downloads" }),
      })}
      <div class="screen-pad" style="padding-bottom:0.5rem">
        ${ui.tabs({
          items: [
            ["bookmarks", "Bookmarks", "bookmark", control(library && "Bookmarks")],
            ["history", "History", "history", control(library && "History")],
          ],
          active: B.libraryTab,
          act: "br-lib-tab",
          ariaLabel: "Library sections",
          id: "browser-library-tabs",
        })}
        ${B.libraryNotice ? ui.alert({ variant: "info", text: esc(B.libraryNotice), id: "br-lib-notice" }) : ""}
      </div>
      <div class="screen-scroll screen-pad" data-proto-id="browser-library-scroll">
        ${B.libraryState === "loading"
          ? ui.loadingSkeleton({ rows: 4, id: "br-lib-loading" })
          : B.libraryState === "failed"
            ? ui.emptyState({
                icon: "alertCircle",
                title: "Couldn't load library",
                detail: "Try again to read bookmarks and history.",
                id: "br-lib-failed",
                action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "br-lib-retry", attrs: control(layer === "Browser library" && "Retry"), id: "br-lib-retry-btn" }),
              })
            : B.libraryTab === "bookmarks"
              ? (B.bookmarks.length === 0
                  ? ui.emptyState({ icon: "bookmark", title: "No bookmarks", detail: "Bookmark a page from the browser menu.", id: "br-lib-bm-empty" })
                  : ui.listGroup({
                      heading: `Bookmarks (${B.bookmarks.length})`,
                      id: "br-lib-bm-list",
                      rows: B.bookmarks.map((b) => ui.listRow({
                        title: esc(b.title),
                        detail: esc(b.url),
                        leading: icon("bookmark", "ico-sm"),
                        act: "br-go-url",
                        attrs: { "data-url": b.url },
                        trailing: `<button type="button" class="icon-btn" style="width:2.25rem;height:2.25rem;min-width:2.25rem" data-act="br-del-bookmark" data-id="${esc(b.id)}" data-stop="1" aria-label="Delete bookmark" data-proto-id="br-del-bm-${esc(b.id)}">${icon("trash", "ico-xs")}</button>`,
                        id: `br-lib-bm-${b.id}`,
                      })),
                    }))
              : `<div class="card" data-proto-id="br-lib-clear-card">
                  <div style="font-size:var(--text-sm);font-weight:var(--weight-semibold)">Clear history</div>
                  <div class="mw-inline-wrap" data-proto-id="br-lib-clear-ranges">
                    ${ranges.map((r, i) => ui.chip({
                      label: r,
                      active: B.clearRange === r,
                      act: "br-set-clear-range",
                      attrs: { "data-range": r },
                      id: `br-range-${i}`,
                    })).join("")}
                  </div>
                  <div class="mw-inline-wrap">
                    ${ui.button({ label: `Clear ${B.clearRange}`, variant: "secondary", size: "sm", act: "br-clear-history-confirm", id: "br-clear-hist-btn" })}
                    ${ui.button({ label: "Clear browsing data", variant: "destructive", size: "sm", act: "br-clear-data-confirm", id: "br-clear-all-btn" })}
                  </div>
                </div>
                ${B.history.length === 0
                  ? ui.emptyState({ icon: "history", title: "No history", detail: "Visited pages appear here (never private tabs).", id: "br-lib-hi-empty" })
                  : ui.listGroup({
                      heading: "Visited pages",
                      id: "br-lib-hi-list",
                      rows: B.history.map((h) => ui.listRow({
                        title: esc(h.title),
                        detail: `${esc(h.url)} · ${esc(h.at)}`,
                        leading: icon("history", "ico-sm"),
                        act: "br-go-url",
                        attrs: { "data-url": h.url },
                        trailing: `<button type="button" class="icon-btn" style="width:2.25rem;height:2.25rem;min-width:2.25rem" data-act="br-del-history" data-id="${esc(h.id)}" data-stop="1" aria-label="Remove from history" data-proto-id="br-del-hi-${esc(h.id)}">${icon("trash", "ico-xs")}</button>`,
                        id: `br-lib-hi-${h.id}`,
                      })),
                    })}`}
      </div>
    </div>`;
  }

  // 5. SafariPageDetailSheet
  if (B.copilot.selectedPageId) {
    const cp = B.copilot.capturedPages.find((p) => p.id === B.copilot.selectedPageId);
    if (cp) {
      subOverlay += ui.sheet({
        id: "browser-copilot-detail",
        title: cp.title,
        description: `${cp.host} · Captured ${cp.when}`,
        closeAct: "br-copilot-close-page",
        scrimAct: "br-copilot-close-page",
        body: `<div class="card-quiet" style="font-size:var(--text-sm);line-height:var(--leading-relaxed)">${esc(cp.summary)}</div>`,
        actions: `${ui.button({ label: "Open in Browser", variant: "secondary", act: "br-go-url", attrs: { "data-url": `https://${cp.host}` }, id: "br-cp-open" })}
                  ${ui.button({ label: "Ask Alpha", variant: "primary", act: "br-copilot-ask", id: "br-cp-ask" })}`,
      });
    }
  }

  // 6. AgentPageCard ("Open this page?")
  if (B.agentPageCard) {
    subOverlay += ui.dialog({
      id: "browser-agent-page-card",
      title: "Open this page?",
      description: `Alpha asked to open ${B.agentPageCard.url}. ${B.agentPageCard.reason}`,
      scrimAct: "br-agent-page-cancel",
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "br-agent-page-cancel", id: "br-agent-cancel" })}
                ${ui.button({ label: "Open", variant: "primary", act: "br-agent-page-approve", id: "br-agent-open" })}`,
    });
  }

  // 7. Private External Handoff confirmation
  if (B.privateExtConfirm) {
    subOverlay += ui.dialog({
      id: "browser-private-ext-dialog",
      title: "Open private page?",
      description: `Leave private browsing to open ${B.privateExtConfirm.url} in another browser?`,
      scrimAct: "br-priv-ext-cancel",
      actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "br-priv-ext-cancel", id: "br-priv-ext-cancel" })}
                ${ui.button({ label: "Leave private browsing", variant: "primary", act: "br-priv-ext-ok", id: "br-priv-ext-ok" })}`,
    });
  }

  // 8. BrowserReadingSheet (Review sheet or Speaking pill)
  if (B.readingOverlay) {
    if (B.readingOverlay.kind === "speaking") {
      subOverlay += `<div class="mw-browser-reading-pill" role="status" aria-live="polite" data-proto-id="browser-reading-speaking">
        <div class="mw-inline-row" style="min-width:0;flex:1">
          ${icon("volume", "ico-sm")}
          <span class="truncate" style="font-size:var(--text-sm);font-weight:var(--weight-medium)">
            ${B.readingOverlay.onDevice ? "Reading aloud on this phone" : "Reading aloud with your voice service"}
          </span>
        </div>
        ${ui.button({ label: "Stop reading", variant: "secondary", size: "sm", act: "br-reading-cancel", id: "br-reading-stop" })}
      </div>`;
    } else {
      const ov = B.readingOverlay;
      const title = ov.question ? "Ask about this page?" : "Read this page aloud?";
      const confirmLabel = ov.question ? "Review question" : "Read aloud";
      const detail = ov.question
        ? `From ${ov.source}. Review question puts this excerpt in your question. Nothing is sent until you tap Send.`
        : `From ${ov.source}. Read aloud sends exactly the text below (${ov.text.length} characters).`;
      subOverlay += ui.sheet({
        id: "browser-reading-review",
        title,
        description: detail,
        closeAct: "br-reading-cancel",
        scrimAct: "br-reading-cancel",
        aboveDock: false,
        body: `<div class="card-quiet" style="max-height:11rem;overflow-y:auto;font-size:var(--text-sm);line-height:var(--leading-relaxed);white-space:pre-wrap" data-proto-id="browser-reading-excerpt">${esc(ov.text)}</div>`,
        actions: `${ui.button({ label: "Cancel", variant: "secondary", act: "br-reading-cancel", id: "br-reading-cancel" })}
                  ${ui.button({ label: confirmLabel, variant: "primary", act: "br-reading-approve", id: "br-reading-approve" })}`,
      });
    }
  }

  return `<div class="view-layer" data-alpha-view="Browser" data-proto-id="view-browser" data-browser-tab="${esc(tab.id)}"${menu ? "" : title}>
    <div class="mw-browser-shell${isPrivate ? " is-private" : ""}" data-proto-id="browser-shell">
      <div class="mw-browser-top" data-proto-id="browser-bar">
        <div class="mw-browser-bar">
          ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Back", act: "br-hist-back", disabled: !canBack, id: "br-nav-back" })}
          ${ui.iconBtn({ icon: "chevronRight", ariaLabel: "Forward", act: "br-hist-forward", disabled: !canForward, id: "br-nav-forward" })}
          <button type="button" class="mw-browser-url-pill" data-act="br-open-address" aria-label="Address bar" data-proto-id="br-url-pill"${mark(chrome, "Edit address")}>
            ${isCommittedHttps ? icon("lock", "ico-xs") : isPrivate ? icon("eyeOff", "ico-xs") : icon("search", "ico-xs")}
            <span class="truncate" style="flex:1">${esc(urlDisplay)}</span>
          </button>
          ${tab.status === "loading"
            ? ui.iconBtn({ icon: "x", ariaLabel: "Stop loading", act: "br-stop", id: "br-nav-stop" })
            : ""}
          <button type="button" class="mw-browser-tab-btn" data-act="br-open-tabs" aria-label="Tabs (${B.tabs.length})" data-proto-id="br-tabs-btn"${mark(chrome && offerTabs(B), "Tabs")}>
            <span class="mw-tab-count-box">${B.tabs.length}</span>
          </button>
          ${ui.iconBtn({ icon: "ellipsis", ariaLabel: "Browser menu", act: "br-toggle-menu", attrs: control(chrome && "Menu"), id: "br-menu-btn" })}
        </div>
      </div>

      ${tab.status === "loading" ? `<div class="mw-browser-progress" role="progressbar" aria-label="Loading page" data-proto-id="browser-progress"><div class="mw-browser-progress-bar"></div></div>` : ""}

      ${B.agentTakeover ? `<div class="mw-browser-agent-bar" data-proto-id="browser-agent-banner">
        <span class="mw-inline-row">${icon("bot", "ico-sm")} <strong>Alpha browsing</strong></span>
        ${ui.button({ label: "Take over", variant: "secondary", size: "sm", act: "br-agent-takeover-stop", id: "br-agent-takeover-btn" })}
      </div>` : ""}

      ${B.findOpen ? `<div class="mw-browser-findbar" data-proto-id="browser-find-bar">
        <input type="search" value="${esc(B.findQuery)}" placeholder="Find in page" data-input="br-find-input" data-proto-id="br-find-input" aria-label="Find in page"${field(find, "Find in page")} />
        <span class="mw-browser-find-count" data-proto-id="br-find-count">${!B.findQuery.trim() ? "" : matchCount === 0 ? "No matches" : `${B.findMatchIdx + 1} of ${matchCount}`}</span>
        ${ui.iconBtn({ icon: "chevronUp", ariaLabel: "Previous match", act: "br-find-prev", attrs: control(find && matchCount > 0 && "Previous match"), disabled: matchCount === 0, id: "br-find-prev" })}
        ${ui.iconBtn({ icon: "chevronDown", ariaLabel: "Next match", act: "br-find-next", attrs: control(find && matchCount > 0 && "Next match"), disabled: matchCount === 0, id: "br-find-next" })}
        ${ui.iconBtn({ icon: "x", ariaLabel: "Close find", act: "br-find-close", attrs: control(find && "Close find in page"), id: "br-find-close" })}
      </div>` : ""}

      <div class="screen-scroll" data-proto-id="browser-scroll">
        ${bodyHtml}
      </div>

      ${offer && !offer.dismissed ? `<div class="mw-browser-autofill-bar" data-screen-withheld data-proto-id="browser-autofill-bar">
        ${ui.button({ label: `Fill ${offer.host} login`, icon: "lock", variant: "secondary", size: "sm", act: "br-login-open", attrs: ticket })}
        ${ui.iconBtn({ icon: "x", ariaLabel: "Dismiss login autofill", act: "br-login-dismiss", attrs: ticket })}
      </div>` : ""}

      ${subOverlay}
    </div>
  </div>`;
}

/* ============================================================================
   Maps Renderer
   ============================================================================ */
function getActivePlace(M) {
  if (M.selectedPlaceId === "pin-1" && M.droppedPin) return M.droppedPin;
  return M.places.find((p) => p.id === M.selectedPlaceId) || null;
}

P.validPlaceName = value => value.length <= 300 && value.trim().length > 0 && !/[\p{Cc}\u2028\u2029]/u.test(value);

function mapsPlaceNumber(phone) {
  if (typeof phone !== "string" || phone.length > 96 || /\p{Cc}/u.test(phone)) return null;
  const value = phone.trim();
  const base = value.replace(/(?:ext\.?|x|;ext=)\s*[0-9]{1,10}$/i, "");
  const digits = base.replace(/[().\s-]/g, "");
  if (!/^\+?[0-9]{3,15}$/.test(digits) || (base.includes("+") && !base.startsWith("+"))) return null;
  return { digits, mainOnly: value !== base };
}

function renderMapSvg(M, darkMap) {
  const activePlace = getActivePlace(M);
  const destPlace = M.places.find((p) => p.id === M.destPlaceId) || activePlace;
  const routes = (M.mode === "Directions" || M.mode === "Navigating") ? buildRoutes(M.travel, destPlace) : [];
  const activeRoute = routes[M.routeIndex] || routes[0];
  const altRoute = routes.find((_, i) => i !== M.routeIndex);

  const scale = P.nativeSuite ? 1.18 ** (M.zoom - 13) : 1;
  const viewBox = scale === 1 ? "0 0 412 915" :
    [206 - 206 / scale, 457.5 - 457.5 / scale, 412 / scale, 915 / scale].join(" ");
  const palette = !P.nativeSuite ? "" : darkMap ? ' data-theme="dark" style="--foreground:var(--mw-dark-fg);background:var(--mw-map-land)"' :
    ' style="--mw-map-land:var(--mw-paper-bg);--mw-map-road:white;--mw-map-label:var(--mw-paper-fg);--foreground:var(--mw-paper-fg);background:var(--mw-map-land)"';
  return `<div class="mw-map-canvas"${palette} data-act="maps-drop-pin" data-proto-id="maps-svg-canvas" role="button" tabindex="0" aria-label="Interactive map canvas — tap to drop a pin">
    <svg viewBox="${viewBox}" preserveAspectRatio="xMidYMid slice" aria-hidden="true">
      <rect width="412" height="915" fill="var(--mw-map-land)"/>
      <!-- San Francisco Bay water -->
      <path d="M 332 0 L 412 0 L 412 315 Q 354 282 342 204 Q 326 112 332 0 Z" fill="var(--mw-map-water)"/>
      <text x="372" y="164" class="mw-map-svg-label on-water" fill="var(--mw-map-label)" font-size="10" font-weight="600" text-anchor="middle">SF Bay</text>

      <!-- Parks -->
      <rect x="44" y="514" width="144" height="98" rx="18" fill="var(--mw-map-park)"/>
      <rect x="44" y="156" width="114" height="72" rx="18" fill="var(--mw-map-park)"/>
      <text x="101" y="196" class="mw-map-svg-label on-park" fill="var(--mw-map-label)" font-size="10" font-weight="600" text-anchor="middle">Alamo Sq</text>

      <!-- Buildings -->
      <rect x="196" y="182" width="46" height="30" rx="5" fill="var(--mw-map-building)"/>
      <rect x="256" y="294" width="52" height="38" rx="5" fill="var(--mw-map-building)"/>
      <rect x="210" y="458" width="42" height="34" rx="5" fill="var(--mw-map-building)"/>
      <rect x="274" y="206" width="42" height="36" rx="5" fill="var(--mw-map-building)"/>

      <!-- Local grid roads -->
      <g stroke="var(--mw-map-road)" stroke-width="6" stroke-linecap="round">
        <line x1="0" y1="224" x2="346" y2="224"/>
        <line x1="0" y1="296" x2="366" y2="296"/>
        <line x1="0" y1="360" x2="412" y2="360"/>
        <line x1="0" y1="438" x2="412" y2="438"/>
        <line x1="0" y1="514" x2="412" y2="514"/>
        <line x1="0" y1="646" x2="412" y2="646"/>
        <line x1="0" y1="744" x2="412" y2="744"/>
        <line x1="78" y1="90" x2="78" y2="880"/>
        <line x1="148" y1="90" x2="148" y2="880"/>
        <line x1="242" y1="90" x2="242" y2="880"/>
        <line x1="316" y1="90" x2="316" y2="880"/>
      </g>

      <!-- Arterial roads -->
      <g stroke="var(--mw-map-arterial)" stroke-width="9" stroke-linecap="round" fill="none">
        <path d="M 0 368 L 196 296 L 348 202"/>
        <path d="M 196 90 L 196 880"/>
      </g>

      <!-- Street labels -->
      <text x="196" y="276" class="mw-map-svg-label" fill="var(--mw-map-label)" font-size="10" font-weight="600" text-anchor="middle">Valencia St</text>
      <text x="272" y="204" class="mw-map-svg-label" fill="var(--mw-map-label)" font-size="10" font-weight="600" text-anchor="middle">Market St</text>
      <text x="228" y="496" class="mw-map-svg-label" fill="var(--mw-map-label)" font-size="10" font-weight="600" text-anchor="middle">Mission St</text>

      <!-- Alternative route polyline -->
      ${altRoute ? `<path d="${altRoute.path}" fill="none" stroke="var(--muted-foreground)" stroke-width="5" stroke-dasharray="6 6" stroke-linecap="round" stroke-linejoin="round" opacity="0.65"/>` : ""}

      <!-- Active route polyline -->
      ${activeRoute ? `<path d="${activeRoute.path}" fill="none" stroke="var(--alpha)" stroke-width="7" stroke-linecap="round" stroke-linejoin="round"${M.travel === "Walk" ? ' stroke-dasharray="3 9"' : ""}/>` : ""}

      <!-- Place pins -->
      ${M.places.filter((p) => !p.outsideCoverage).map((p) => {
        const isSel = activePlace && activePlace.id === p.id;
        const onPark = p.id === "pl-park";
        return `<g>
          <circle cx="${p.x}" cy="${p.y}" r="${isSel ? 11 : 7.5}" fill="${isSel ? "var(--destructive)" : p.saved ? "var(--alpha)" : "var(--foreground)"}" stroke="var(--background)" stroke-width="2.5"/>
          <text x="${p.x}" y="${p.y + (isSel ? 24 : 20)}" class="mw-map-svg-label${onPark ? " on-park" : ""}" fill="var(--foreground)" font-size="10.5" font-weight="${isSel ? "700" : "600"}" text-anchor="middle">${esc(p.mapLabel || p.name)}</text>
        </g>`;
      }).join("")}

      <!-- Dropped pin -->
      ${M.droppedPin ? `<g>
        <circle cx="${M.droppedPin.x}" cy="${M.droppedPin.y}" r="11" fill="var(--destructive)" stroke="var(--background)" stroke-width="2.5"/>
        <text x="${M.droppedPin.x}" y="${M.droppedPin.y + 24}" class="mw-map-svg-label" fill="var(--destructive)" font-size="10.5" font-weight="700" text-anchor="middle">${esc(M.droppedPin.name || "Dropped pin")}</text>
      </g>` : ""}

      <!-- User location dot -->
      ${M.status !== "permission-needed" ? `<g>
        <circle cx="196" cy="360" r="${M.navStatus === "imprecise" ? 32 : 19}" fill="var(--alpha)" opacity="0.22"/>
        <circle cx="196" cy="360" r="7.5" fill="var(--alpha)" stroke="var(--background)" stroke-width="2.5"/>
      </g>` : ""}
    </svg>
  </div>`;
}

function renderMapsStatusCard(M) {
  if (M.status === "ok") return "";
  const configs = {
    "signed-out": {
      title: "Sign in required",
      detail: "Sign in to Alpha Account to search places and get directions.",
      action: ui.button({ label: "Sign in", variant: "primary", size: "sm", act: "maps-status-clear", id: "maps-status-signin" }),
    },
    "permission-needed": {
      title: "Location permission needed",
      detail: "Allow location access to center the map and navigate turn by turn.",
      action: `<div class="mw-inline-wrap">
        ${ui.button({ label: "Allow", variant: "primary", size: "sm", act: "maps-status-clear", id: "maps-perm-allow" })}
        ${ui.button({ label: "Open Settings", variant: "secondary", size: "sm", act: "nav", attrs: { "data-view": "Settings" }, id: "maps-perm-settings" })}
      </div>`,
    },
    unavailable: {
      title: "Maps unavailable",
      detail: "Map tiles are temporarily unavailable.",
      action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "maps-status-clear", id: "maps-unavail-retry" }),
    },
    "render-failed": {
      title: "Map render failed",
      detail: "The map view could not be drawn.",
      action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "maps-status-clear", id: "maps-render-retry" }),
    },
    unreachable: {
      title: "Maps unreachable",
      detail: "Check your connection and try again.",
      action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "maps-status-clear", id: "maps-unreach-retry" }),
    },
    "rate-limited": {
      title: "Limit reached · retry in 2m",
      detail: "Cloud Maps rate limit is active. Requests pause until the wait ends.",
      action: ui.button({ label: "Retry now", variant: "secondary", size: "sm", act: "maps-status-clear", id: "maps-rate-retry" }),
    },
    "allowance-spent": {
      title: "Maps limit reached · resets in 3d",
      detail: "Your Maps monthly allowance has been spent.",
      action: ui.button({ label: "Dismiss", variant: "secondary", size: "sm", act: "maps-status-clear", id: "maps-allow-dismiss" }),
    },
  };
  const c = configs[M.status];
  if (!c) return "";
  return `<div class="mw-maps-status-card" role="status" data-proto-id="maps-status-card">
    <div style="font-weight:var(--weight-semibold);font-size:var(--text-base)">${esc(c.title)}</div>
    <div style="font-size:var(--text-sm);color:var(--muted-foreground)">${esc(c.detail)}</div>
    <div>${c.action}</div>
  </div>`;
}

const MAP_SHEETS = {
  Browse: ["Maps"],
  Search: ["Map search results", "Close results"],
  Place: ["Place details", "Close place detail"],
  Directions: ["Directions", "Close directions"],
  Saved: ["Saved places", "Close saved places"],
};

const SAVED_LISTS = { Browse: "maps-browse-chips", Search: "maps-search-saved", Saved: "maps-saved-places" };
const SAVED_STORY = 'spec/app/maps/index.md, "Story: Look at a place"';
const MAX_SAVED = 200;
const savedPicks = new WeakMap();
const savedLabel = position => `Open saved place in position ${position}`;

function nativeMapReady(M) {
  return P.nativeSuite && !M.disclosureShown && !M.creditsOpen &&
    !M.searching && !M.planning && M.status === "ok";
}

function mountedSavedPlace(S, el) {
  const M = S.maps;
  const list = SAVED_LISTS[M.mode];
  const position = Number(el.dataset.savedPosition);
  if (!list || S.view !== "Maps" || !nativeMapReady(M) || M.renameDraft || !el.isConnected || el.disabled ||
      !Number.isInteger(position) || position < 1 || position > MAX_SAVED || el.dataset.nativeControl !== savedLabel(position) ||
      (M.mode === "Search" && (M.searchQuery.trim() || M.searchFailed))) return;
  const entry = M.places.filter(place => place.saved)[position - 1];
  const viewport = el.closest(`[data-proto-id="${list}"]`);
  if (!entry || entry.id !== el.dataset.id || viewport?.querySelectorAll('[data-act="maps-select-place"]')[position - 1] !== el) return;
  const bounds = el.getBoundingClientRect();
  const clip = viewport.getBoundingClientRect();
  if (bounds.width < 1 || bounds.height < 1 || bounds.left < clip.left || bounds.right > clip.right ||
      bounds.top < clip.top || bounds.bottom > clip.bottom) return;
  if (M.mode !== "Browse") {
    const sheet = viewport.closest(".mw-maps-sheet-body");
    if (!sheet || bounds.bottom > sheet.getBoundingClientRect().bottom - parseFloat(getComputedStyle(sheet).paddingBottom) + 1) return;
  }
  return entry;
}

P.captureSavedPlace = (S, el) => {
  const M = S.maps;
  const entry = mountedSavedPlace(S, el);
  if (!entry) return;
  savedPicks.set(el, entry);
  return after => S.view === "Maps" && S.maps === M && M.mode === "Place" && getActivePlace(M) === entry &&
    entry.saved && after?.title === "Place details" && after.page.querySelector('[data-proto-id="maps-place-header"]') &&
    after.controls.some(control => !control.disabled && control.label === "Close place detail");
};

function darkMapActive(S) {
  return S.maps.darkMap ?? !!P.THEME_PACKS.find(pack => pack.id === S.themePack)?.dark;
}

function renderMaps(S, ctx) {
  const M = S.maps;
  const savedPlaces = M.places.filter((p) => p.saved);
  const activePlace = getActivePlace(M);
  const placeNumber = mapsPlaceNumber(activePlace?.phone);
  const destPlace = M.places.find((p) => p.id === M.destPlaceId) || activePlace || M.places[1];
  const routes = (M.mode === "Directions" || M.mode === "Navigating") ? buildRoutes(M.travel, destPlace) : [];
  const activeRoute = routes[M.routeIndex] || routes[0];
  const currentStep = activeRoute ? activeRoute.steps[Math.min(M.navStepIdx, activeRoute.steps.length - 1)] : null;
  const hasSheet = M.mode === "Search" || M.mode === "Place" || M.mode === "Directions" || M.mode === "Saved";
  const darkMap = darkMapActive(S);
  const available = nativeMapReady(M) && (M.mode !== "Place" || activePlace);
  const surface = available && !M.renameDraft;
  const searchPane = surface && M.mode === "Search" && !M.searchQuery.trim() && !M.searchFailed;
  const [title, close] = searchPane ? ["Search Maps"] : (surface && MAP_SHEETS[M.mode]) || [];
  const openSearch = title === "Maps" && !M.searchQuery;
  const resizeSearch = searchPane && { Peek: "Show half the search", Half: "Raise the search", Full: "Lower the search" }[M.sheetHeight];
  const savedAttrs = (place, index) => ({
    "data-id": place.id, "data-story": SAVED_STORY, "data-quint": "pickSaved",
    "data-screen-withheld": !P.nativeSuite,
    "data-saved-position": title && index < MAX_SAVED && index + 1,
    ...ui.native(title && index < MAX_SAVED && savedLabel(index + 1)),
  });
  const canRename = activePlace && (activePlace.saved || (activePlace === M.droppedPin && savedPlaces.length < MAX_SAVED));
  let renameDialog = "";

  // Top floating area varies by mode
  let topHtml = "";
  if (M.mode === "Browse" || M.mode === "Search" || M.mode === "Place" || M.mode === "Saved") {
    topHtml = `<div class="mw-maps-top" data-proto-id="maps-top-bar">
      <div class="mw-maps-searchbar" data-proto-id="maps-search-bar">
        ${M.mode !== "Browse"
          ? ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Back in Maps", act: "maps-mode-back", attrs: ui.native(close), id: "maps-search-back" })
          : `<span style="padding-left:0.5rem;color:var(--muted-foreground)">${icon("search", "ico-sm")}</span>`}
        <input type="search" value="${esc(M.searchQuery)}" placeholder="Search places or coordinates" data-input="maps-search-input" data-enter="maps-search-submit" ${P.nativeSuite ? (title ? 'data-native-control="Search" maxlength="4000"' : "") : 'data-act="maps-focus-search"'} data-proto-id="maps-search-input" aria-label="Search Maps" />
        ${M.searchQuery
          ? ui.iconBtn({ icon: "x", ariaLabel: "Clear search", act: "maps-search-clear", attrs: ui.native(title && "Clear search"), id: "maps-search-clear" })
          : ""}
        ${openSearch ? ui.iconBtn({ icon: "search", ariaLabel: "Search Maps", act: "maps-open-search", attrs: ui.native("Search Maps"), id: "maps-open-search" })
          : P.nativeSuite ? ui.iconBtn({ icon: "search", ariaLabel: "Submit search", act: "maps-search-submit", id: "maps-submit", disabled: !M.searchQuery.trim() }) : ""}
      </div>
      ${M.mode === "Browse" && (P.nativeSuite || M.fromEvent || savedPlaces.length > 0) ? `<div class="mw-maps-chips" data-keep-scroll data-proto-id="maps-browse-chips">
        ${P.nativeSuite ? ui.chip({ label: "Saved places", icon: "bookmark", act: "maps-saved", id: "maps-saved" }) : ""}
        ${M.fromEvent ? `<button type="button" class="mw-maps-chip active" data-act="maps-back-event" data-proto-id="maps-back-event">${icon("calendar", "ico-xs")} Back to event</button>` : ""}
        ${savedPlaces.map((p, index) => `<button type="button" class="mw-maps-chip" data-act="maps-select-place" data-proto-id="maps-saved-chip-${esc(p.id)}"${ui.attrStr(savedAttrs(p, index))}>${icon("pin", "ico-xs")} ${esc(p.name)}</button>`).join("")}
      </div>` : ""}
    </div>`;
  } else if (M.mode === "Directions") {
    topHtml = `<div class="mw-maps-top" data-proto-id="maps-directions-top">
      <div class="mw-maps-directions-card" data-proto-id="maps-directions-card">
        <div class="mw-maps-route-input-row">
          ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Back from directions", act: "maps-mode-back", attrs: ui.native(close), id: "maps-dir-back" })}
          <div class="mw-maps-route-fields">
            <div class="mw-maps-route-field" data-proto-id="maps-origin-wrap">
              ${icon("locate", "ico-xs")}
              <input type="text" value="${esc(M.originText)}" placeholder="Starting point" data-input="maps-origin-input" data-proto-id="maps-origin-input" aria-label="Starting point" />
              <button type="button" style="color:var(--alpha);font-size:var(--text-xs);font-weight:var(--weight-semibold)" data-act="maps-use-my-loc" data-proto-id="maps-origin-myloc">My loc</button>
            </div>
            <div class="mw-maps-route-field" data-proto-id="maps-dest-wrap">
              ${icon("maps", "ico-xs")}
              <span class="truncate" style="flex:1;font-weight:var(--weight-medium)">${esc(destPlace ? destPlace.name : "Destination")}</span>
            </div>
          </div>
          ${ui.iconBtn({ icon: "arrowUp", ariaLabel: "Swap starting point and destination", act: "maps-swap-route", id: "maps-dir-swap" })}
        </div>
        ${M.originError ? ui.alert({ variant: "warn", text: esc(M.originError), id: "maps-origin-error" }) : ""}
        <div class="mw-maps-travel-row" role="radiogroup" aria-label="Travel mode" data-proto-id="maps-travel-modes">
          ${TRAVEL_MODES.map((tm) => `<button type="button" role="radio" aria-checked="${M.travel === tm.id}" class="mw-maps-travel-btn${M.travel === tm.id ? " active" : ""}" data-act="maps-set-travel" data-travel="${esc(tm.id)}" data-proto-id="maps-travel-${esc(tm.id.toLowerCase())}">
            ${tm.icon === "bike" ? bikeIcon("ico-xs") : icon(tm.icon, "ico-xs")} ${esc(tm.label)}
          </button>`).join("")}
        </div>
      </div>
    </div>`;
  } else if (M.mode === "Navigating") {
    const isArrived = M.navStatus === "arrived" || (currentStep && currentStep.maneuver === "arrive");
    const headline = isArrived
      ? "Arrived"
      : M.navStatus === "rerouting"
        ? "Rerouting…"
        : M.navStatus === "locating"
          ? "Locating…"
          : (currentStep ? currentStep.dist : "0.2 mi");
    const instr = M.navStatus === "imprecise"
      ? "Precise location needed"
      : isArrived
        ? `Destination reached · ${destPlace ? destPlace.name : ""}`
        : (currentStep ? currentStep.instruction : "Continue straight");
    topHtml = `<div class="mw-maps-top" data-proto-id="maps-nav-top">
      <div class="mw-maps-guidance-head" data-proto-id="maps-guidance-header">
        <button type="button" class="mw-maps-guidance-primary" style="width:100%;text-align:left" data-act="maps-nav-next-step" data-proto-id="maps-guidance-advance" aria-label="Advance turn instruction">
          ${manoeuvreSvg(isArrived ? "arrive" : (currentStep ? currentStep.maneuver : "continue"), "ico-lg")}
          <div style="flex:1;min-width:0">
            <div class="mw-maps-guidance-dist">${esc(headline)}</div>
            <div class="mw-maps-guidance-instr">${esc(instr)}</div>
          </div>
        </button>
        ${!isArrived && currentStep && currentStep.then ? `<div class="mw-maps-guidance-then" data-proto-id="maps-guidance-then">
          <span>Then</span> ${manoeuvreSvg("right", "ico-xs")} <span>${esc(currentStep.then)}</span>
        </div>` : ""}
      </div>
    </div>`;
  }

  // Bottom Sheet (Search / Place / Directions)
  let sheetHtml = "";
  if (hasSheet) {
    const heightCls = M.sheetHeight === "Full" ? "height-full" : M.sheetHeight === "Peek" ? "height-peek" : "height-half";
    let sheetContent = "";

    if (M.mode === "Search") {
      const q = M.searchQuery.trim().toLowerCase();
      const matches = q
        ? M.places.filter((p) =>
            p.name.toLowerCase().includes(q)
            || p.category.toLowerCase().includes(q)
            || p.address.toLowerCase().includes(q)
          )
        : [];
      const isCoord = /^\s*-?\d+(\.\d+)?\s*,\s*-?\d+(\.\d+)?\s*$/.test(M.searchQuery);

      if (M.searching) {
        sheetContent = `<div class="mw-inline-row" style="justify-content:center;padding:2rem 0" data-proto-id="maps-searching">
          <span class="spinner"></span> <span>Searching…</span>
        </div>`;
      } else if (M.searchFailed) {
        sheetContent = ui.emptyState({
          icon: "alertCircle",
          title: "Search failed",
          detail: "Couldn't reach Maps search.",
          id: "maps-search-failed",
          action: ui.button({ label: "Retry", variant: "primary", size: "sm", act: "maps-search-retry", id: "maps-search-retry-btn" }),
        });
      } else if (q) {
        if (isCoord) {
          sheetContent = ui.listGroup({
            heading: "Coordinates",
            id: "maps-coord-result",
            rows: [ui.listRow({
              title: "Drop pin at coordinates",
              detail: esc(M.searchQuery.trim()),
              leading: icon("maps", "ico-sm"),
              act: "maps-drop-coord",
              id: "maps-coord-row",
            })],
          });
        } else if (matches.length === 0) {
          sheetContent = ui.emptyState({
            icon: "maps",
            title: "No places",
            detail: `No matches for "${M.searchQuery.trim()}".`,
            id: "maps-no-results",
          });
        } else {
          sheetContent = ui.listGroup({
            heading: matches.length === 1 ? "1 place" : `${matches.length} places`,
            plain: true,
            cls: "mw-place-list",
            id: "maps-search-results",
            rows: matches.map((p, index) => ui.listRow({
              title: esc(p.name),
              detail: esc(p.address.split(",")[0].trim()),
              leading: icon(p.saved ? "star" : "maps", "ico-sm"),
              trailing: p.outsideCoverage ? `<span class="mw-badge warn">Outside</span>` : "",
              act: "maps-select-place",
              attrs: { "data-id": p.id, "data-screen-label": `Open result in position ${index + 1}`, ...ui.native(title && `Open result in position ${index + 1}`) },
              id: `maps-res-${p.id}`,
            })),
          });
        }
      } else {
        sheetContent = `
          <div data-proto-id="maps-kinds-section">
            <div class="list-heading" style="margin-bottom:0.375rem">Kinds of place</div>
            <div class="mw-inline-wrap">
              ${MAPS_KINDS.map((k, idx) => ui.chip({
                label: k.label,
                icon: k.icon,
                act: "maps-kind-search",
                attrs: { "data-query": k.query, ...ui.native(searchPane && M.sheetHeight !== "Peek" && k.label) },
                id: `maps-kind-${idx}`,
              })).join("")}
            </div>
          </div>
          ${M.recentSearches.length > 0 ? `<div data-proto-id="maps-recent-section">
            <div class="mw-inline-row" style="justify-content:space-between;padding:0 0.5rem 0.25rem">
              <span class="list-heading" style="padding:0">Recent</span>
              <button type="button" style="font-size:var(--text-xs);font-weight:var(--weight-semibold);color:var(--alpha)" data-act="maps-clear-recent" data-proto-id="maps-clear-recent">Clear</button>
            </div>
            ${ui.listGroup({
              id: "maps-recent-list",
              rows: M.recentSearches.map((r, i) => ui.listRow({
                title: esc(r),
                leading: icon("history", "ico-sm"),
                act: "maps-kind-search",
                attrs: { "data-query": r, "data-screen-withheld": true },
                id: `maps-recent-${i}`,
              })),
            })}
          </div>` : ""}
          ${ui.listGroup({
            heading: "Saved places",
            id: "maps-search-saved",
            rows: savedPlaces.map((p, index) => ui.listRow({
              title: esc(p.name),
              detail: esc(p.address),
              leading: icon("pin", "ico-sm"),
              act: "maps-select-place",
              attrs: savedAttrs(p, index),
              id: `maps-search-saved-${p.id}`,
            })),
          })}
        `;
      }
    } else if (M.mode === "Saved") {
      sheetContent = savedPlaces.length ? ui.listGroup({
        heading: "Saved places",
        plain: true,
        cls: "mw-place-list",
        id: "maps-saved-places",
        rows: savedPlaces.map((p, index) => ui.listRow({
          title: esc(p.name), detail: esc(p.address.split(",")[0].trim()), leading: icon("star", "ico-sm"),
          act: "maps-select-place", attrs: savedAttrs(p, index), id: `maps-saved-row-${esc(p.id)}`,
        })),
      }) : ui.emptyState({ icon: "bookmark", title: "No saved places yet" });
    } else if (M.mode === "Place" && activePlace) {
      const subtitle = activePlace.saved ? "Saved" : (activePlace.category || "Selected location");
      let inlineEditor = "";
      if (M.renameDraft?.place === activePlace) {
        const native = available && canRename;
        const field = `<input type="text" class="field" value="${esc(M.renameDraft.value)}" placeholder="Place name" data-input="maps-rename-input" data-enter="maps-rename-save" data-proto-id="maps-rename-input" aria-label="Place name"${native ? ' maxlength="300" data-native-title="Rename place" data-native-control="Place name" data-native-review="true"' : ""}>`;
        const actions = [
          ui.button({ label: "Cancel", variant: "secondary", size: "sm", act: "maps-toggle-rename", attrs: ui.native(native && "Cancel", true), id: "maps-rename-cancel" }),
          ui.button({ label: "Done", variant: "primary", size: "sm", act: "maps-rename-save", id: "maps-rename-done", disabled: P.nativeSuite && !P.validPlaceName(M.renameDraft.value) }),
        ].join("");
        if (P.nativeSuite) renameDialog = ui.dialog({ id: "maps-rename-form", title: "Rename place", body: field, actions, scrimAct: "maps-toggle-rename" });
        else inlineEditor = `<div class="card-quiet" style="display:flex;flex-direction:column;gap:0.5rem" data-proto-id="maps-rename-form">
          ${field}<div class="mw-inline-row" style="justify-content:flex-end">${actions}</div>
        </div>`;
      }
      sheetContent = `
        <div class="mw-inline-row" style="justify-content:space-between;align-items:flex-start" data-proto-id="maps-place-header">
          <div style="flex:1;min-width:0" data-screen-withheld>
            <h2 style="margin:0;font-family:var(--font-display);font-weight:var(--weight-light);font-size:var(--text-2xl)">${esc(activePlace.name || "Dropped pin")}</h2>
            <div style="font-size:var(--text-sm);color:var(--muted-foreground);margin-top:0.125rem">${esc(subtitle)}${activePlace.hours ? ` · ${esc(activePlace.hours)}` : ""}</div>
          </div>
          ${!P.nativeSuite || canRename ? ui.iconBtn({ icon: "pencil", ariaLabel: P.nativeSuite ? "Rename" : "Rename place",
            act: "maps-toggle-rename", attrs: ui.native(title && "Rename"), id: "maps-place-rename-btn" }) : ""}
        </div>

        ${inlineEditor}
        ${M.pinNotice === activePlace && activePlace === M.droppedPin ? ui.banner({
          id: "maps-pin-notice",
          text: "Name updated. Tap Save to keep this place.",
          action: ui.button({ label: "Dismiss", variant: "secondary", size: "sm", act: "maps-dismiss-pin", attrs: ui.native(title && "Dismiss"), id: "maps-pin-dismiss" }),
        }) : ""}

        ${activePlace.outsideCoverage ? ui.alert({
          variant: "warn",
          text: "Outside coverage — routing and rich map details aren't available here.",
          id: "maps-outside-coverage-alert",
        }) : ""}

        <div class="mw-inline-wrap" data-proto-id="maps-place-actions">
          ${!activePlace.outsideCoverage ? ui.button({ label: "Directions", variant: "primary", size: "sm", icon: "navigation", act: "maps-open-directions", id: "maps-place-dir-btn" }) : ""}
          ${ui.button({
            label: activePlace.saved ? "Remove from saved" : "Save",
            variant: "secondary",
            size: "sm",
            icon: "pin",
            act: "maps-toggle-save",
            id: "maps-place-save-btn",
          })}
          ${ui.button({ label: "Share", variant: "secondary", size: "sm", icon: "share", act: "maps-share-place", id: "maps-place-share-btn" })}
          ${activePlace.website ? ui.button({ label: "Website", variant: "secondary", size: "sm", icon: "browser", act: "maps-open-website", attrs: { "data-url": activePlace.website }, id: "maps-place-web-btn" }) : ""}
          ${activePlace.outsideCoverage ? ui.button({ label: "Open in another app", variant: "primary", size: "sm", icon: "external", act: "toast-msg", attrs: { "data-text": "Opened in external maps app" }, id: "maps-outside-open-btn" }) : ""}
        </div>

        ${ui.listGroup({
          id: "maps-place-details",
          rows: [
            ui.listRow({ title: esc(activePlace.address || `${activePlace.lat.toFixed(4)}, ${activePlace.lng.toFixed(4)}`), detail: "Address", leading: icon("maps", "ico-sm"), id: "maps-place-addr-row", attrs: { "data-screen-withheld": true } }),
            ...(activePlace.phone ? [ui.listRow({
              title: esc(activePlace.phone),
              detail: "Phone",
              leading: icon("phone", "ico-sm"),
              trailing: `<div class="mw-inline-row">
                ${placeNumber ? ui.button({ label: placeNumber.mainOnly ? "Call main number" : "Call", variant: "secondary", size: "sm", act: "maps-call-place", id: "maps-place-call-btn" }) : ""}
                ${ui.button({ label: "Copy", variant: "ghost", size: "sm", act: "maps-copy-phone", id: "maps-place-copy-btn" })}
              </div>`,
              id: "maps-place-phone-row",
            })] : []),
          ],
        })}
      `;
    } else if (M.mode === "Directions") {
      if (M.planning) {
        sheetContent = `<div class="mw-inline-row" style="justify-content:center;padding:2rem 0" data-proto-id="maps-planning"><span class="spinner"></span> <span>Planning…</span></div>`;
      } else if (!activeRoute) {
        sheetContent = ui.emptyState({ icon: "navigation", title: "No route", detail: "Try another travel mode or starting point.", id: "maps-no-route" });
      } else {
        sheetContent = `
          <div class="mw-inline-row" style="justify-content:space-between;align-items:baseline" data-proto-id="maps-route-summary">
            <div>
              <strong style="font-size:var(--text-2xl)">${activeRoute.etaMin} min</strong>
              <span style="font-size:var(--text-sm);color:var(--muted-foreground)"> · ${esc(activeRoute.distance)}${activeRoute.noTraffic ? " · no live traffic" : ""}</span>
              <div style="font-size:var(--text-xs);color:var(--muted-foreground)">${esc(activeRoute.summary)}</div>
            </div>
            <div class="mw-inline-row">
              ${ui.button({ label: "Share route", variant: "secondary", size: "sm", icon: "share", act: "maps-share-route", id: "maps-dir-share" })}
              ${ui.button({ label: "Start", variant: "primary", size: "sm", icon: "navigation", act: "maps-start-nav", id: "maps-dir-start" })}
            </div>
          </div>

          <div class="mw-inline-wrap" data-proto-id="maps-route-alts">
            ${routes.map((rt, idx) => ui.chip({
              label: `${rt.label} (${rt.etaMin} min)`,
              active: idx === M.routeIndex,
              act: "maps-choose-route",
              attrs: { "data-idx": idx },
              id: `maps-route-alt-${idx}`,
            })).join("")}
          </div>

          <button type="button" class="list-row" style="border-radius:var(--radius-lg);background:var(--secondary)" data-act="maps-toggle-steps" data-proto-id="maps-toggle-steps">
            <span class="list-row-body"><span class="list-row-title">Steps (${activeRoute.steps.length})</span></span>
            <span class="list-row-end">${icon(M.stepsExpanded ? "chevronUp" : "chevronDown", "ico-sm")}</span>
          </button>

          ${M.stepsExpanded ? ui.listGroup({
            id: "maps-steps-list",
            rows: activeRoute.steps.map((st, idx) => ui.listRow({
              title: esc(st.instruction),
              detail: esc(st.dist),
              leading: manoeuvreSvg(st.maneuver, "ico-sm"),
              id: `maps-step-${idx}`,
            })),
          }) : ""}
        `;
      }
    }

    sheetHtml = `<section class="mw-maps-sheet ${heightCls}" aria-label="${esc(M.mode)} sheet" data-proto-id="maps-bottom-sheet">
      <div class="mw-maps-sheet-handle-row" data-proto-id="maps-sheet-controls">
        <button type="button" class="mw-maps-sheet-handle" data-act="maps-cycle-sheet" aria-label="${resizeSearch || `Resize sheet (${esc(M.sheetHeight)})`}" data-proto-id="maps-sheet-handle"${ui.attrStr(ui.native(resizeSearch))}></button>
        <div style="position:absolute;right:0.75rem;top:0.35rem;display:flex;gap:0.25rem">
          ${["Peek", "Half", "Full"].map((h) => `<button type="button" style="font-size:var(--text-2xs);padding:0.15rem 0.4rem;border-radius:999px;background:${M.sheetHeight === h ? "var(--foreground)" : "var(--secondary)"};color:${M.sheetHeight === h ? "var(--background)" : "var(--muted-foreground)"};font-weight:600" data-act="maps-set-sheet" data-height="${h}" data-proto-id="maps-sheet-h-${h.toLowerCase()}">${h}</button>`).join("")}
        </div>
      </div>
      <div class="mw-maps-sheet-body" ${title && M.mode === "Saved" ? 'data-keep-scroll="1" data-proto-id="maps-saved-body"' :
        title && M.mode === "Search" ? 'data-keep-scroll="1" data-proto-id="maps-results-body"' : 'data-proto-id="maps-sheet-body"'}>
        ${sheetContent}
      </div>
    </section>`;
  }

  // Navigating Footer
  let navFooterHtml = "";
  if (M.mode === "Navigating" && activeRoute) {
    const isArrived = M.navStatus === "arrived" || (currentStep && currentStep.maneuver === "arrive");
    const remMin = isArrived ? 0 : Math.max(1, activeRoute.etaMin - M.navStepIdx * 3);
    navFooterHtml = `<div class="mw-maps-guidance-footer" data-proto-id="maps-guidance-footer">
      <button type="button" class="mw-maps-end-btn" data-act="maps-end-nav" aria-label="End navigation" data-proto-id="maps-end-nav-btn">${icon("x")}</button>
      <div style="flex:1;min-width:0">
        <div style="font-size:var(--text-xl);font-weight:var(--weight-bold)">${isArrived ? "Arrived" : `${remMin} min`}</div>
        <div style="font-size:var(--text-xs);opacity:0.78">${isArrived ? "Destination reached" : `${esc(activeRoute.distance)} · arrive 3:24 PM`}</div>
      </div>
      ${ui.button({ label: "Share arrival", variant: "secondary", size: "sm", icon: "share", act: "maps-share-arrival", id: "maps-share-arrival-btn" })}
    </div>`;
  }

  // Floating Recenter & Credits
  const showFloating = !(hasSheet && M.sheetHeight !== "Peek");
  const floatCls = M.mode === "Navigating" ? "above-nav" : (hasSheet && M.sheetHeight === "Peek" ? "above-peek" : "");

  // Dialogs: Location Disclosure & Map Credits
  let dialogsHtml = renameDialog;
  if (M.disclosureShown) {
    dialogsHtml += ui.dialog({
      id: "maps-location-disclosure",
      title: "Location in Maps",
      description: "Maps uses your location for positioning and routing. Your agent isn't told your location.",
      scrimAct: "maps-disclosure-continue",
      actions: ui.button({ label: "Continue", variant: "primary", act: "maps-disclosure-continue", id: "maps-disclosure-ok" }),
    });
  }
  if (M.creditsOpen) {
    dialogsHtml += ui.dialog({
      id: "maps-credits-dialog",
      title: "Map credits",
      description: "Map data © OpenFreeMap / OpenStreetMap contributors and Alpha Cloud Maps provider when signed in.",
      scrimAct: "maps-credits-close",
      actions: ui.button({ label: "Close", variant: "secondary", act: "maps-credits-close", id: "maps-credits-close-btn",
        attrs: P.nativeSuite ? { ...ui.native("Close map credits"), "data-native-title": "Map credits", "aria-label": "Close map credits" } : {} }),
    });
  }

  const mapButton = (action, label, glyph, enabled = true) => `<button type="button" class="mw-maps-round-btn"
    data-act="${action}" data-proto-id="${action}" aria-label="${label}"${enabled ? "" : " disabled"}${title && enabled ? ` data-native-control="${label}"` : ""}>${icon(glyph)}</button>`;
  return `<div class="view-layer" data-alpha-view="Maps" data-proto-id="view-maps"${title ? ` data-native-title="${title}"` : ""}>
    <div class="mw-maps-root" data-proto-id="maps-root">
      ${renderMapSvg(M, darkMap)}
      ${topHtml}
      ${renderMapsStatusCard(M)}

      ${showFloating ? `
        <button type="button" class="mw-maps-credits-pill ${floatCls}" data-act="maps-credits-open" data-proto-id="maps-credits-btn"${title && M.mode === "Browse" ? ' data-native-control="Map credits"' : ""}>
          ${icon("info", "ico-xs")} Map credits
        </button>
        <div class="mw-maps-float-controls ${floatCls}" data-proto-id="maps-float-controls">
          ${P.nativeSuite && M.mode === "Browse" ? [
            mapButton("maps-style", darkMap ? "Light map" : "Dark map", darkMap ? "sun" : "moon"),
            mapButton("maps-zoom-in", "Zoom in", "plus", M.zoom < 19),
            mapButton("maps-zoom-out", "Zoom out", "minus", M.zoom > 2),
          ].join("") : ""}
          <button type="button" class="mw-maps-round-btn${M.mode === "Navigating" ? " dark-pill" : ""}" data-act="maps-recenter" aria-label="Recenter map" data-proto-id="maps-recenter-btn">
            ${icon("locate")}
          </button>
        </div>
      ` : ""}

      ${sheetHtml}
      ${navFooterHtml}
      ${dialogsHtml}
    </div>
  </div>`;
}

/* ============================================================================
   Domain Registration
   ============================================================================ */
P.registerDomain("browser-maps", {
  state: () => ({
    browser: makeInitialBrowserState(),
    maps: makeInitialMapsState(),
  }),

  views: {
    Browser: renderBrowser,
    Maps: renderMaps,
  },

  scenarios: {
    happy: (S) => {
      S.browser = makeInitialBrowserState();
      S.maps = makeInitialMapsState();
    },
    empty: (S) => {
      S.browser = makeInitialBrowserState();
      S.browser.tabs = [{ id: "tab-1", private: false, status: "blank", history: [], historyIdx: -1, url: "" }];
      S.browser.activeTabId = "tab-1";
      S.browser.bookmarks = [];
      S.browser.history = [];
      S.browser.copilot.capturedPages = [];
      S.maps = makeInitialMapsState();
      S.maps.recentSearches = [];
      S.maps.places.forEach((p) => { p.saved = false; });
    },
    loading: (S) => {
      S.browser = makeInitialBrowserState();
      S.browser.tabs[0].status = "loading";
      S.browser.libraryState = "loading";
      S.maps = makeInitialMapsState();
      S.maps.mode = "Search";
      S.maps.searching = true;
    },
    offline: (S) => {
      S.browser = makeInitialBrowserState();
      S.browser.tabs[0].status = "failed";
      S.browser.libraryState = "failed";
      S.maps = makeInitialMapsState();
      S.maps.status = "unreachable";
    },
    "signed-out": (S) => {
      S.browser = makeInitialBrowserState();
      S.maps = makeInitialMapsState();
      S.maps.status = "signed-out";
    },
    "control-lease": (S) => {
      S.browser = makeInitialBrowserState();
      S.browser.agentTakeover = true;
    },
    passwords: (S) => {
      S.browser = makeInitialBrowserState();
      S.browser.activeTabId = "tab-2"; // bank.example.com/signin
    },
    "*": (S) => {
      S.browser.agentTakeover = false;
      if (S.browser.tabs[0] && S.browser.tabs[0].status !== "shown" && S.browser.tabs[0].url) {
        S.browser.tabs[0].status = "shown";
      }
      S.browser.libraryState = "ready";
      S.maps.status = "ok";
      S.maps.searching = false;
    },
  },

  onNavigate: (S, nextView, opts) => {
    if (nextView !== "Browser") S.browser.login = undefined;
    if (nextView !== "Maps" || opts?.query) {
      S.maps.pinNotice = null;
      S.maps.renameDraft = null;
    }
    if (nextView === "Browser" && opts && opts.url) {
      const tab = activeTabOf(S.browser);
      resetBrowserEditor(S.browser);
      tab.homeQuery = "";
      tab.url = opts.url;
      tab.status = "shown";
      tab.history = [...tab.history.slice(0, tab.historyIdx + 1), opts.url];
      tab.historyIdx = tab.history.length - 1;
      S.browser.addressOpen = false;
      S.browser.tabsOpen = false;
      S.browser.libraryOpen = false;
    }
    if (nextView === "Maps" && opts && opts.query) {
      S.maps.mode = "Search";
      S.maps.searchQuery = opts.query;
      S.maps.sheetHeight = "Half";
      if (opts.fromEvent) S.maps.fromEvent = { title: opts.fromEvent };
    }
  },

  onBack: (S) => {
    if (S.view === "Browser" && S.assistantDetent === "Bar" && !S.drawerOpen) {
      const B = S.browser;
      if (B.privateExtConfirm) { B.privateExtConfirm = null; return true; }
      if (B.agentPageCard) { B.agentPageCard = null; return true; }
      if (B.readingOverlay) { B.readingOverlay = null; return true; }
      if (B.copilot.selectedPageId) { B.copilot.selectedPageId = null; return true; }
      if (B.menuOpen) { B.menuOpen = false; return true; }
      if (B.addressOpen) { B.addressOpen = false; return true; }
      if (B.tabsOpen) { B.tabsOpen = false; return true; }
      if (B.libraryOpen) { B.libraryOpen = false; return true; }
      if (B.findOpen) { B.findOpen = false; return true; }
      return backInTab(B);
    }
    if (S.view === "Maps") {
      const M = S.maps;
      if (M.disclosureShown) { M.disclosureShown = false; return true; }
      if (M.creditsOpen) { M.creditsOpen = false; return true; }
      if (M.renameDraft) { M.renameDraft = null; return true; }
      if (M.mode === "Navigating") { M.mode = "Directions"; M.navStatus = "active"; return true; }
      if (M.mode === "Directions") { M.mode = "Place"; M.sheetHeight = "Half"; return true; }
      if (M.mode === "Place") { M.mode = "Browse"; M.selectedPlaceId = null; M.pinNotice = null; return true; }
      if (M.mode === "Search" || M.mode === "Saved") { M.mode = "Browse"; return true; }
    }
    return false;
  },

  inputs: {
    "br-home-query": (S, el) => {
      const tab = activeTabOf(S.browser);
      if (tab.status !== "blank" || !currentBrowserInput(S.browser, el)) return;
      tab.homeQuery = el.value;
      S.browser.addressError = "";
    },
    "br-address-input": (S, el) => {
      if (!S.browser.addressOpen || !currentBrowserInput(S.browser, el)) return;
      S.browser.addressDraft = el.value;
      S.browser.addressError = "";
    },
    "br-find-input": (S, el) => {
      if (!S.browser.findOpen || !currentBrowserInput(S.browser, el)) return;
      S.browser.findQuery = el.value;
      S.browser.findMatchIdx = 0;
    },
    "br-copilot-search": (S, el) => {
      S.browser.copilot.search = el.value;
    },
    "maps-search-input": (S, el) => {
      S.maps.pinNotice = null;
      if (!P.nativeSuite) S.maps.mode = "Search";
      else if (S.maps.mode === "Search" && S.maps.searchQuery !== el.value) S.maps.mode = "Browse";
      S.maps.searchQuery = el.value;
      S.maps.searching = false;
      S.maps.searchFailed = false;
    },
    "maps-rename-input": (S, el) => {
      const draft = S.maps.renameDraft;
      if (draft) S.maps.renameDraft = { ...draft, value: el.value };
    },
    "maps-origin-input": (S, el) => {
      S.maps.originText = el.value;
      S.maps.originError = el.value.trim().toLowerCase() === "unknown" ? "No origin found" : "";
    },
  },

  actions: {
    /* ---------- Browser actions ---------- */
    "br-home-clear": (S) => {
      const tab = activeTabOf(S.browser);
      if (tab.status === "blank") tab.homeQuery = "";
    },
    "br-clear-address": (S) => {
      if (!S.browser.addressOpen) return;
      S.browser.addressDraft = S.browser.addressError = "";
    },
    "br-open-address": (S) => {
      const tab = activeTabOf(S.browser);
      resetBrowserEditor(S.browser);
      S.browser.addressDraft = tab.url || "";
      S.browser.addressError = "";
      S.browser.addressOpen = true;
      S.browser.menuOpen = false;
    },
    "br-close-address": (S) => { S.browser.addressOpen = false; S.browser.addressError = ""; },
    "br-address-submit": (S) => {
      const active = activeTabOf(S.browser);
      const home = !S.browser.addressOpen;
      if (home && active.status !== "blank") return;
      const v = urlVerdict(home ? active.homeQuery : S.browser.addressDraft);
      if (!v.ok) {
        S.browser.addressError = v.error;
        return;
      }
      const tab = active;
      resetBrowserEditor(S.browser);
      tab.homeQuery = "";
      tab.url = v.url;
      tab.status = "shown";
      tab.history = [...tab.history.slice(0, tab.historyIdx + 1), v.url];
      tab.historyIdx = tab.history.length - 1;
      if (!tab.private) {
        const p = pageForUrl(v.url);
        S.browser.history = [{ id: uid("hi"), title: p.title, url: v.url, at: "Just now", bucket: "Last 15 minutes" }, ...S.browser.history];
      }
      S.browser.addressOpen = false;
      S.browser.addressError = "";
    },
    "br-go-url": (S, el) => {
      const url = el.dataset.url;
      if (!url) return;
      const tab = activeTabOf(S.browser);
      resetBrowserEditor(S.browser);
      tab.homeQuery = "";
      tab.url = url;
      tab.status = "shown";
      tab.history = [...tab.history.slice(0, tab.historyIdx + 1), url];
      tab.historyIdx = tab.history.length - 1;
      if (!tab.private) {
        const p = pageForUrl(url);
        S.browser.history = [{ id: uid("hi"), title: p.title, url, at: "Just now", bucket: "Last 15 minutes" }, ...S.browser.history.filter((h) => h.url !== url)];
      }
      S.browser.addressOpen = false;
      S.browser.libraryOpen = false;
      S.browser.copilot.selectedPageId = null;
    },
    "br-hist-back": (S) => { backInTab(S.browser); },
    "br-hist-forward": (S) => {
      const tab = activeTabOf(S.browser);
      if (tab.historyIdx < tab.history.length - 1) {
        tab.historyIdx += 1;
        resetBrowserEditor(S.browser);
        tab.url = tab.history[tab.historyIdx];
        tab.status = "shown";
      }
    },
    "br-stop": (S) => {
      const tab = activeTabOf(S.browser);
      tab.status = "stopped";
    },
    "br-reload": (S) => {
      const tab = activeTabOf(S.browser);
      S.browser.menuOpen = false;
      resetBrowserEditor(S.browser);
      if (tab.url) tab.status = "shown";
    },
    "br-toggle-menu": (S) => { S.browser.menuOpen = !S.browser.menuOpen; },
    "br-close-menu": (S) => { S.browser.menuOpen = false; },
    "br-open-tabs": (S) => {
      S.browser.switcherVisit = ++nextBrowserVisit;
      S.browser.tabsOpen = true;
      S.browser.menuOpen = false;
    },
    "br-close-tabs": (S) => { S.browser.tabsOpen = false; },
    "br-new-tab": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      if (S.browser.tabs.length >= 8) { ctx.showToast("Tab limit reached (8)"); return; }
      const id = `tab-${S.browser.nextTabSeq++}`;
      S.browser.tabs.push({ id, private: false, status: "blank", history: [], historyIdx: -1, url: "" });
      S.browser.activeTabId = id;
      S.browser.tabsOpen = false;
      resetBrowserEditor(S.browser);
      S.browser.addressOpen = true;
    },
    "br-new-private-tab": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      if (S.browser.tabs.length >= 8) { ctx.showToast("Tab limit reached (8)"); return; }
      const id = `tab-${S.browser.nextTabSeq++}`;
      S.browser.tabs.push({ id, private: true, status: "blank", history: [], historyIdx: -1, url: "" });
      S.browser.activeTabId = id;
      S.browser.tabsOpen = false;
      resetBrowserEditor(S.browser);
    },
    "br-switch-tab": (S, el) => {
      const ready = browserPicks.get(el);
      if (S.view !== "Browser" || !S.browser.tabsOpen || !S.browser.tabs.some(tab => tab.id === el.dataset.id) ||
          (ready && !ready())) return;
      S.browser.activeTabId = el.dataset.id;
      resetBrowserEditor(S.browser);
      S.browser.tabsOpen = false;
      S.browser.findOpen = false;
    },
    "br-close-tab": (S, el) => {
      const id = el.dataset.id;
      S.browser.tabs = S.browser.tabs.filter((t) => t.id !== id);
      if (S.browser.tabs.length === 0) {
        const fresh = `tab-${S.browser.nextTabSeq++}`;
        S.browser.tabs.push({ id: fresh, private: false, status: "blank", history: [], historyIdx: -1, url: "" });
        S.browser.activeTabId = fresh;
      } else if (S.browser.activeTabId === id) {
        S.browser.activeTabId = S.browser.tabs[S.browser.tabs.length - 1].id;
      }
      resetBrowserEditor(S.browser);
    },
    "br-toggle-bookmark": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      const tab = activeTabOf(S.browser);
      if (!tab.url) return;
      if (!tab.url.startsWith("https://")) {
        S.browser.libraryNotice = "HTTPS only — bookmarks require an HTTPS address.";
        ctx.showToast("HTTPS only");
        return;
      }
      const exists = S.browser.bookmarks.some((b) => b.url === tab.url);
      if (exists) {
        S.browser.bookmarks = S.browser.bookmarks.filter((b) => b.url !== tab.url);
        ctx.showToast("Bookmark removed");
      } else {
        const p = pageForUrl(tab.url);
        S.browser.bookmarks.unshift({ id: uid("bm"), title: p.title, url: tab.url });
        ctx.showToast("Bookmarked");
      }
    },
    "br-open-library": (S) => { S.browser.libraryOpen = true; S.browser.menuOpen = false; },
    "br-close-library": (S) => { S.browser.libraryOpen = false; S.browser.libraryNotice = ""; },
    "br-lib-tab": (S, el) => { S.browser.libraryTab = el.dataset.tab || "bookmarks"; },
    "br-lib-retry": (S) => { S.browser.libraryState = "ready"; },
    "br-del-bookmark": (S, el) => {
      S.browser.bookmarks = S.browser.bookmarks.filter((b) => b.id !== el.dataset.id);
    },
    "br-del-history": (S, el) => {
      S.browser.history = S.browser.history.filter((h) => h.id !== el.dataset.id);
    },
    "br-set-clear-range": (S, el) => { S.browser.clearRange = el.dataset.range || "Last hour"; },
    "br-clear-history-confirm": (S, _el, ctx) => {
      const range = S.browser.clearRange;
      ctx.openConfirm({
        id: "br-confirm-clear-history",
        title: "Clear history?",
        description: `Remove visited pages from ${range}.`,
        confirmLabel: "Clear",
        danger: true,
        onConfirm: () => {
          S.browser.history = [];
          ctx.showToast(`Cleared history (${range})`);
        },
      });
    },
    "br-clear-data-confirm": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      ctx.openConfirm({
        id: "br-confirm-clear-data",
        title: "Clear browsing data?",
        description: "History, cookies, and tabs will be cleared.",
        confirmLabel: "Clear",
        danger: true,
        onConfirm: () => {
          S.browser.history = [];
          const fresh = `tab-${S.browser.nextTabSeq++}`;
          S.browser.tabs = [{ id: fresh, private: false, status: "blank", history: [], historyIdx: -1, url: "" }];
          S.browser.activeTabId = fresh;
          resetBrowserEditor(S.browser);
          S.browser.libraryOpen = false;
          ctx.showToast("Browsing data cleared");
        },
      });
    },
    "br-open-downloads": (S, _el, ctx) => {
      S.browser.libraryOpen = false;
      ctx.navTo("Files", { openCategory: "Download" });
    },
    "br-open-find": (S) => {
      if (!S.browser.findOpen) resetBrowserEditor(S.browser);
      S.browser.findOpen = true;
      S.browser.menuOpen = false;
      S.browser.findMatchIdx = 0;
    },
    "br-find-close": (S) => { S.browser.findOpen = false; S.browser.findQuery = ""; },
    "br-find-next": (S) => {
      const tab = activeTabOf(S.browser);
      const page = tab.url ? pageForUrl(tab.url) : null;
      const total = page ? countFindMatches(page.paragraphs, S.browser.findQuery) : 0;
      if (total > 0) S.browser.findMatchIdx = (S.browser.findMatchIdx + 1) % total;
    },
    "br-find-prev": (S) => {
      const tab = activeTabOf(S.browser);
      const page = tab.url ? pageForUrl(tab.url) : null;
      const total = page ? countFindMatches(page.paragraphs, S.browser.findQuery) : 0;
      if (total > 0) S.browser.findMatchIdx = (S.browser.findMatchIdx - 1 + total) % total;
    },
    "br-share-page": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      const tab = activeTabOf(S.browser);
      const p = tab.url ? pageForUrl(tab.url) : null;
      ctx.openShare({ title: "Share page", summary: p ? `${p.title} — ${p.url}` : tab.url });
    },
    "br-copy-link": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      ctx.showToast("Link copied");
    },
    "br-ask-page": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      const tab = activeTabOf(S.browser);
      const p = tab.url ? pageForUrl(tab.url) : null;
      if (!p) return;
      if (p.sensitive) {
        ctx.showToast("Sensitive page withheld from Alpha");
        return;
      }
      S.browser.readingOverlay = {
        kind: "review",
        question: true,
        source: p.host,
        text: p.paragraphs.join("\n\n"),
      };
    },
    "br-read-aloud": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      const tab = activeTabOf(S.browser);
      const p = tab.url ? pageForUrl(tab.url) : null;
      if (!p) return;
      if (p.sensitive) {
        ctx.showToast("Sensitive page withheld from read-aloud");
        return;
      }
      S.browser.readingOverlay = {
        kind: "review",
        question: false,
        source: p.host,
        text: p.paragraphs.join("\n\n"),
      };
    },
    "br-reading-cancel": (S) => { S.browser.readingOverlay = null; },
    "br-reading-approve": (S, _el, ctx) => {
      const ov = S.browser.readingOverlay;
      if (!ov) return;
      if (ov.question) {
        S.browser.readingOverlay = null;
        S.assistantDetent = "Sheet";
        if (S.assistant && typeof S.assistant === "object") {
          S.assistant.draft = `Summarize ${ov.source}: "${ov.text.slice(0, 90)}…"`;
        }
        ctx.showToast("Added excerpt to Ask Alpha draft");
      } else {
        S.browser.readingOverlay = { kind: "speaking", onDevice: true, source: ov.source };
      }
    },
    "br-open-external": (S, _el, ctx) => {
      const tab = activeTabOf(S.browser);
      if (!tab.url) return;
      if (tab.private) {
        S.browser.privateExtConfirm = { url: tab.url };
      } else {
        ctx.showToast(`Opened ${tab.url} in system browser`);
      }
    },
    "br-priv-ext-cancel": (S) => { S.browser.privateExtConfirm = null; },
    "br-priv-ext-ok": (S, _el, ctx) => {
      const u = S.browser.privateExtConfirm && S.browser.privateExtConfirm.url;
      S.browser.privateExtConfirm = null;
      ctx.showToast(`Opened ${u || "page"} outside private browsing`);
    },
    "br-sim-agent-card": (S) => {
      S.browser.menuOpen = false;
      S.browser.agentPageCard = {
        url: "https://docs.elizaos.ai/vibestack",
        host: "docs.elizaos.ai",
        reason: "To verify the Vibestack documentation reference you asked about.",
      };
    },
    "br-agent-page-cancel": (S) => { S.browser.agentPageCard = null; },
    "br-agent-page-approve": (S) => {
      const url = S.browser.agentPageCard && S.browser.agentPageCard.url;
      S.browser.agentPageCard = null;
      if (!url) return;
      const tab = activeTabOf(S.browser);
      resetBrowserEditor(S.browser);
      tab.homeQuery = "";
      tab.url = url;
      tab.status = "shown";
      tab.history = [...tab.history.slice(0, tab.historyIdx + 1), url];
      tab.historyIdx = tab.history.length - 1;
      S.browser.agentTakeover = true;
    },
    "br-agent-takeover-stop": (S, _el, ctx) => {
      S.browser.agentTakeover = false;
      ctx.showToast("You have control of Browser");
    },
    "br-open-passwords": (S, _el, ctx) => {
      S.browser.menuOpen = false;
      if (S.passwords) S.passwords.open = true;
      else ctx.showToast("Passwords unavailable");
    },
    "br-login-open": (S, el) => {
      if (liveLogin(S, el)) S.passwords.open = true;
    },
    "br-login-dismiss": (S, el) => {
      if (liveLogin(S, el)) S.browser.login.dismissed = true;
    },
    "br-login-submit": (_S, _el, ctx) => { ctx.showToast("Demo sign-in (no credentials sent)"); },
    "br-copilot-toggle": (S) => { S.browser.copilot.passiveCapture = !S.browser.copilot.passiveCapture; },
    "br-copilot-fee-check": (_S, _el, ctx) => { ctx.showToast("Fee check: $38 optional seat fee flagged"); },
    "br-copilot-propose": (S, _el, ctx) => {
      S.assistantDetent = "Sheet";
      ctx.showToast("Proposed Safari checkout action in Ask Alpha");
    },
    "br-copilot-open-page": (S, el) => { S.browser.copilot.selectedPageId = el.dataset.id; },
    "br-copilot-close-page": (S) => { S.browser.copilot.selectedPageId = null; },
    "br-copilot-ask": (S, _el, ctx) => {
      S.browser.copilot.selectedPageId = null;
      S.assistantDetent = "Sheet";
      ctx.showToast("Sent captured page summary to Ask Alpha");
    },

    /* ---------- Maps actions ---------- */
    "maps-zoom-in": (S) => { S.maps.zoom = Math.min(19, S.maps.zoom + 1); },
    "maps-zoom-out": (S) => { S.maps.zoom = Math.max(2, S.maps.zoom - 1); },
    "maps-style": (S) => { S.maps.darkMap = !darkMapActive(S); },
    "maps-saved": (S) => { S.maps.mode = "Saved"; S.maps.sheetHeight = "Half"; },
    "maps-focus-search": (S) => {
      if (S.maps.mode === "Browse") {
        S.maps.mode = "Search";
        S.maps.sheetHeight = "Half";
      }
    },
    "maps-open-search": (S) => {
      S.maps.mode = "Search";
      S.maps.sheetHeight = "Half";
    },
    "maps-search-clear": (S) => {
      if (P.nativeSuite && S.maps.mode === "Search") S.maps.mode = "Browse";
      S.maps.searchQuery = "";
      S.maps.searching = false;
      S.maps.searchFailed = false;
    },
    "maps-search-submit": (S) => {
      const q = S.maps.searchQuery.trim();
      if (!q) return;
      S.maps.mode = "Search";
      S.maps.searching = false;
      S.maps.recentSearches = [q, ...S.maps.recentSearches.filter((r) => r.toLowerCase() !== q.toLowerCase())].slice(0, 5);
    },
    "maps-search-retry": (S) => { S.maps.searchFailed = false; S.maps.searching = false; },
    "maps-kind-search": (S, el) => {
      const q = el.dataset.query || "";
      S.maps.searchQuery = q;
      S.maps.mode = "Search";
      S.maps.sheetHeight = "Half";
      if (q) S.maps.recentSearches = [q, ...S.maps.recentSearches.filter((r) => r.toLowerCase() !== q.toLowerCase())].slice(0, 5);
    },
    "maps-clear-recent": (S) => { S.maps.recentSearches = []; },
    "maps-select-place": (S, el) => {
      const picked = savedPicks.get(el);
      if (picked && mountedSavedPlace(S, el) !== picked) return;
      const id = el.dataset.id;
      S.maps.selectedPlaceId = id;
      S.maps.destPlaceId = id;
      S.maps.mode = "Place";
      S.maps.sheetHeight = "Half";
      S.maps.renameDraft = null;
      S.maps.pinNotice = null;
    },
    "maps-drop-pin": (S, _el, ctx) => {
      if (S.maps.mode === "Navigating") return;
      S.maps.pinNotice = null;
      S.maps.renameDraft = null;
      S.maps.droppedPin = {
        id: "pin-1",
        name: "Dropped pin",
        category: "",
        address: "37.7682, -122.4184",
        phone: "",
        website: "",
        hours: "",
        distance: "0.4 mi",
        x: 204,
        y: 332,
        lat: 37.7682,
        lng: -122.4184,
        saved: false,
        outsideCoverage: false,
      };
      S.maps.selectedPlaceId = "pin-1";
      S.maps.destPlaceId = "pin-1";
      S.maps.mode = "Place";
      S.maps.sheetHeight = P.nativeSuite ? "Half" : "Peek";
      ctx.showToast("Dropped pin");
    },
    "maps-drop-coord": (S) => {
      S.maps.pinNotice = null;
      S.maps.renameDraft = null;
      S.maps.droppedPin = {
        id: "pin-1",
        name: "Dropped pin",
        category: "",
        address: S.maps.searchQuery.trim(),
        phone: "",
        website: "",
        hours: "",
        distance: "0.9 mi",
        x: 215,
        y: 195,
        lat: 37.7749,
        lng: -122.4194,
        saved: false,
        outsideCoverage: false,
      };
      S.maps.selectedPlaceId = "pin-1";
      S.maps.mode = "Place";
      S.maps.sheetHeight = "Half";
    },
    "maps-toggle-rename": (S) => {
      const place = getActivePlace(S.maps);
      S.maps.renameDraft = !S.maps.renameDraft && place ? { place, value: place.name, visit: uid("rename") } : null;
    },
    "maps-rename-save": (S, _el, ctx) => {
      const p = getActivePlace(S.maps);
      const draft = S.maps.renameDraft;
      if (!p || draft?.place !== p || !draft.value.trim() || (P.nativeSuite && !P.validPlaceName(draft.value))) return;
      p.name = draft.value.trim();
      S.maps.renameDraft = null;
      if (P.nativeSuite && p === S.maps.droppedPin) S.maps.pinNotice = p;
      else ctx.showToast(p.saved ? "Renamed" : "Name updated");
    },
    "maps-dismiss-pin": (S) => {
      S.maps.pinNotice = null;
    },
    "maps-toggle-save": (S, _el, ctx) => {
      const p = getActivePlace(S.maps);
      if (!p) return;
      if (p.id === "pin-1") {
        const savedCopy = { ...p, id: uid("pl-saved"), saved: true, name: p.name === "Dropped pin" ? "Saved spot" : p.name };
        S.maps.places.unshift(savedCopy);
        S.maps.selectedPlaceId = savedCopy.id;
        S.maps.droppedPin = null;
        S.maps.pinNotice = null;
        ctx.showToast("Saved");
        return;
      }
      p.saved = !p.saved;
      ctx.showToast(p.saved ? "Saved" : "Removed");
    },
    "maps-share-place": (S, _el, ctx) => {
      const p = getActivePlace(S.maps);
      ctx.openShare({
        title: "Share place",
        summary: p ? `${p.name} — ${p.address}` : "Selected location",
        destinations: [
          { id: "inbox", label: "Email", icon: "inbox" },
          { id: "share", label: "Share", icon: "share" },
          { id: "copy", label: "Copy link", icon: "copy" },
        ],
      });
    },
    "maps-open-website": (_S, el, ctx) => {
      ctx.navTo("Browser", { url: el.dataset.url || "https://alpha.local/guide" });
    },
    "maps-call-place": (S, _el, ctx) => {
      const number = mapsPlaceNumber(getActivePlace(S.maps)?.phone);
      if (!number) return;
      S.comms.phoneNumber = number.digits;
      S.comms.phoneTab = "Keypad";
      ctx.navTo("Phone");
    },
    "maps-copy-phone": (_S, _el, ctx) => { ctx.showToast("Number copied"); },
    "maps-open-directions": (S) => {
      S.maps.pinNotice = null;
      S.maps.mode = "Directions";
      S.maps.sheetHeight = "Half";
      S.maps.routeIndex = 0;
      S.maps.stepsExpanded = false;
    },
    "maps-use-my-loc": (S) => { S.maps.originText = "My location"; S.maps.originError = ""; },
    "maps-swap-route": (S) => {
      const dest = S.maps.places.find((p) => p.id === S.maps.destPlaceId);
      const prevOrig = S.maps.originText;
      S.maps.originText = dest ? dest.name : "Destination";
      const alt = S.maps.places.find((p) => p.name === prevOrig) || S.maps.places[0];
      S.maps.destPlaceId = alt.id;
    },
    "maps-set-travel": (S, el) => {
      S.maps.travel = el.dataset.travel || "Drive";
      S.maps.routeIndex = 0;
    },
    "maps-choose-route": (S, el) => { S.maps.routeIndex = Number(el.dataset.idx) || 0; },
    "maps-toggle-steps": (S) => { S.maps.stepsExpanded = !S.maps.stepsExpanded; },
    "maps-share-route": (S, _el, ctx) => {
      const dest = S.maps.places.find((p) => p.id === S.maps.destPlaceId);
      ctx.openShare({ title: "Share route", summary: `Directions to ${dest ? dest.name : "destination"} (${S.maps.travel})` });
    },
    "maps-start-nav": (S) => {
      S.maps.mode = "Navigating";
      S.maps.navStepIdx = 0;
      S.maps.navStatus = "active";
    },
    "maps-end-nav": (S, _el, ctx) => {
      S.maps.mode = "Directions";
      S.maps.navStatus = "active";
      ctx.showToast("Navigation stopped");
    },
    "maps-nav-next-step": (S) => {
      const dest = S.maps.places.find((p) => p.id === S.maps.destPlaceId);
      const rts = buildRoutes(S.maps.travel, dest);
      const rt = rts[S.maps.routeIndex] || rts[0];
      if (S.maps.navStepIdx < rt.steps.length - 1) {
        S.maps.navStepIdx += 1;
        S.maps.navStatus = S.maps.navStepIdx === rt.steps.length - 1 ? "arrived" : "active";
      } else {
        S.maps.navStatus = "arrived";
      }
    },
    "maps-nav-set-state": (S, el) => { S.maps.navStatus = el.dataset.state || "active"; },
    "maps-share-arrival": (S, _el, ctx) => {
      const dest = S.maps.places.find((p) => p.id === S.maps.destPlaceId);
      ctx.openShare({ title: "Share arrival", summary: `Arriving at ${dest ? dest.name : "destination"} around 3:24 PM` });
    },
    "maps-mode-back": (S) => {
      if (S.maps.mode === "Directions") {
        S.maps.mode = P.nativeSuite && !getActivePlace(S.maps) ? "Browse" : "Place";
        S.maps.sheetHeight = "Half";
      }
      else if (S.maps.mode === "Place") { S.maps.mode = "Browse"; S.maps.selectedPlaceId = null; S.maps.pinNotice = null; }
      else if (S.maps.mode === "Search" || S.maps.mode === "Saved") { S.maps.mode = "Browse"; }
    },
    "maps-cycle-sheet": (S) => {
      const order = ["Peek", "Half", "Full"];
      S.maps.sheetHeight = order[(order.indexOf(S.maps.sheetHeight) + 1) % order.length];
    },
    "maps-set-sheet": (S, el) => { S.maps.sheetHeight = el.dataset.height || "Half"; },
    "maps-recenter": (S, _el, ctx) => {
      S.maps.recenteredCount += 1;
      ctx.showToast("Map recentered on your location");
    },
    "maps-open-disclosure": (S) => { S.maps.disclosureShown = true; },
    "maps-disclosure-continue": (S) => { S.maps.disclosureShown = false; S.maps.disclosureAccepted = true; },
    "maps-credits-open": (S) => { S.maps.creditsOpen = true; },
    "maps-credits-close": (S) => { S.maps.creditsOpen = false; },
    "maps-status-clear": (S) => { S.maps.status = "ok"; },
    "maps-back-event": (S, _el, ctx) => { S.maps.fromEvent = null; ctx.navTo("Calendar"); },
  },
});
})();
