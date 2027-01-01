(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
P.nativeSuite = new URLSearchParams(window.location.search).get("build") === "native";
P.screenCommandWords = text => text.replace(/^(?:please[ ,]+|(?:can|could|would) you (?:please[ ,]+)?)(?=(?:press|tap|click|fill|type|enter) )/iu, "");

/** Alpha's 20 built-in views */
const VIEW_ORDER = [
  "Phone", "Messages", "Inbox", "Telegram", "Slack", "Signal",
  "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos",
  "Maps", "Notes", "Contacts", "Files", "Drive", "Workflows", "Wallet", "Settings",
];

/** Default Home tiles (no Contacts, no Wallet by default) */
const DEFAULT_HOME_TILES = [
  "view:Phone", "view:Messages", "view:Inbox", "view:Telegram", "view:Slack", "view:Signal",
  "view:Calendar", "view:Clock", "view:Reminders", "view:Browser", "view:Camera", "view:Photos",
  "view:Maps", "view:Notes", "view:Files", "view:Drive", "view:Workflows", "view:Settings",
];

/** All views Home can hold (Contacts is never a Home tile) */
const HOME_ORDER = [
  "Phone", "Messages", "Inbox", "Telegram", "Slack", "Signal",
  "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos",
  "Maps", "Notes", "Files", "Drive", "Workflows", "Wallet", "Settings",
];

/** Only these 6 views carry a Home wait-dot badge, never while editing (spec/app/home/tiles.md) */
const BADGE_VIEWS = new Set(["Phone", "Messages", "Inbox", "Telegram", "Slack", "Signal"]);

/** Comms views sharing the phone/stage bar substitution (apps/app/src/shell/views.tsx) */
const COMMS_VIEWS = new Set(["Phone", "Messages", "Contacts"]);

/** Views whose first page on the launcher draws no Back button (spec/app/shell/index.md) */
const NO_LAUNCHER_BACK = new Set([
  "Settings", "Workflows", "Inbox", "Calendar", "Notes",
  "Files", "Drive", "Photos", "Phone", "Messages", "Contacts",
]);

const VIEWS = {
  Phone: { id: "Phone", label: "Phone", icon: "phone", comms: true },
  Messages: { id: "Messages", label: "Messages", icon: "messages", comms: true },
  Inbox: { id: "Inbox", label: "Inbox", icon: "inbox" },
  Telegram: { id: "Telegram", label: "Telegram", icon: "telegram" },
  Slack: { id: "Slack", label: "Slack", icon: "slack" },
  Signal: { id: "Signal", label: "Signal", icon: "signal" },
  Calendar: { id: "Calendar", label: "Calendar", icon: "calendar" },
  Clock: { id: "Clock", label: "Clock", icon: "clock" },
  Reminders: { id: "Reminders", label: "Reminders", icon: "reminders" },
  Browser: { id: "Browser", label: "Browser", icon: "browser" },
  Camera: { id: "Camera", label: "Camera", icon: "camera" },
  Photos: { id: "Photos", label: "Photos", icon: "photos" },
  Maps: { id: "Maps", label: "Maps", icon: "maps" },
  Notes: { id: "Notes", label: "Notes", icon: "notes" },
  Contacts: { id: "Contacts", label: "Contacts", icon: "contacts", comms: true },
  Files: { id: "Files", label: "Files", icon: "files" },
  Drive: { id: "Drive", label: "Drive", icon: "drive" },
  Workflows: { id: "Workflows", label: "Workflows", icon: "workflows" },
  Wallet: { id: "Wallet", label: "Wallet", icon: "wallet" },
  Settings: { id: "Settings", label: "Settings", icon: "settings" },
};

const INSTALLED_APPS = [
  { id: "app:firefox", label: "Firefox", packageName: "org.mozilla.firefox", icon: "browser" },
  { id: "app:spotify", label: "Spotify", packageName: "com.spotify.music", icon: "volume" },
  { id: "app:protonpass", label: "Proton Pass", packageName: "proton.android.pass", icon: "key" },
  { id: "app:obsidian", label: "Obsidian", packageName: "md.obsidian", icon: "notes", profile: "Work" },
  { id: "app:authenticator", label: "Authenticator", packageName: "com.auth.totp", icon: "shieldCheck" },
];

const THEME_PACKS = [
  { id: "crisp-light", label: "Crisp Light", dark: false },
  { id: "ink-dark", label: "Ink Dark", dark: true },
  { id: "tokyo-night", label: "Tokyo Night", dark: true },
  { id: "gruvbox", label: "Gruvbox", dark: true },
  { id: "catppuccin", label: "Catppuccin", dark: true },
  { id: "everforest", label: "Everforest", dark: true },
];

const TEXT_SIZES = [
  { label: "75%", scale: 0.75 },
  { label: "100%", scale: 1 },
  { label: "115%", scale: 1.15 },
  { label: "130%", scale: 1.3 },
  { label: "150%", scale: 1.5 },
];

const PAGES = [
  ["index.html", "Home"],
  ["signal.html", "Signal"],
  ["assistant.html", "Ask Alpha"],
  ["inbox.html", "Inbox"],
  ["drive.html", "Drive"],
  ["approvals.html", "Approvals"],
  ["workflows.html", "Workflows"],
  ["account.html", "Account"],
  ["apps.html", "Apps"],
];

const SCENARIOS = [
  ["happy", "Happy"],
  ["empty", "Empty"],
  ["loading", "Loading"],
  ["offline", "Offline / Error"],
  ["signed-out", "Signed Out"],
  ["signed-out-local", "Signed out with a local agent"],
  ["no-plan", "Account / No plan"],
  ["agent-stopped", "Account / Agent stopped by owner"],
  ["agent-kept", "Account / Storage failure with kept records"],
  ["agent-lost-archive", "Account / Archive reply lost"],
  ...(P.nativeSuite ? [
    ["agent-local", "Account / Signed out, local agent retries exhausted"],
  ] : [
    ["list-recovery", "Ask Alpha / Retry Slack, Telegram and Notes"],
    ["stop-change", "Account / Reopen during a sign-in change"],
    ["stop-held", "Account / Reopen with a separate owner Stop"],
    ["stop-cancelled", "Account / Reopen during a cancelled start"],
    ["stop-erased", "Account / Reopen during erase"],
  ]),
  ["carrier-error", "Carrier / Read unavailable"],
  ["model-memory", "Local AI / Insufficient memory"],
  ["pii-retry", "Privacy / Model did not load"],
  ...(P.nativeSuite ? [
    ["split-sheet", "Ask Alpha / Split fallback sheet"],
    ["spoken-fill", "Ask Alpha / Spoken draft command"],
    ["voice-handoff", "Talk / First clip unclear"],
    ["display-60", "Device / 60 Hz panel"],
    ["display-access", "Device / Modify settings access"],
    ["calendar-reminder-lost", "Calendar / Lost reminder receipt"],
    ["calendar-reminder-missing", "Calendar / Unverified reminder"],
    ["calendar-reminder-unreadable", "Calendar / Unreadable draft"],
    ["device-unconfirmed", "Device / Unconfirmed changes"],
  ] : []),
  ["photos-ask", "Photos / Before the first request"],
  ["photos-error", "Photos / Read failed"],
  ["photos-trash-error", "Photos / Recently deleted read failed"],
  ["photos-denied", "Photos / Access denied"],
  ["photos-limited", "Photos / No selected items"],
  ["photos-locked", "Photos / Locked"],
  ["approval", "Pending Approval"],
  ["emergency", "Emergency Refusal"],
  ["control-lease", "Control Lease"],
  ["incoming-call", "Incoming Call"],
  ["phone-log", "Phone / Before the first request"],
  ["phone-denied", "Phone / Call log denied"],
  ["phone-error", "Phone / Read failed"],
  ["phone-no-voicemail", "Phone / No visual voicemail"],
  ["phone-roles", "Other phone and SMS apps"],
  ["ringing", "Ringing Alarm"],
  ["reminder-alert", "Due Reminder"],
  ["edit-home", "Edit Home"],
  ["voice", "Voice Session"],
  ["voice-open", "Talk / Open Messages"],
  ["dictation", "Voice Dictation"],
  ["startup", "Startup Access"],
  ["assistant-only", "Assistant entry"],
  ["text-ask", "Ask Alpha from Android"],
  ["startup-failure", "Startup Failure"],
  ["update", "System Update"],
  ["field-updater", "Enable system updates"],
  ["passwords", "Passwords Vault"],
  ["wallet-off", "Wallet Off"],
  ["wallet-unavailable", "Wallet Keys Locked"],
  ["availability", "Availability Check"],
  ["contact-request", "Contact Request"],
  ["deletions-undo", "Undo Notice"],
  ["shade", "Notification Shade"],
];

const ROUTE_MAP = {
  home: { view: "Home" },
  assistant: { view: "Home", detent: "Sheet" },
  inbox: { view: "Inbox" },
  approvals: { view: "Home", scenario: "approval" },
  account: { view: "Settings", settingsPage: "Account" },
  apps: { view: "Home", drawerOpen: true },
  startup: { view: "Home", scenario: "startup" },
  passwords: { view: "Home", scenario: "passwords" },
  phone: { view: "Phone" },
  messages: { view: "Messages" },
  telegram: { view: "Telegram" },
  slack: { view: "Slack" },
  signal: { view: "Signal" },
  "signal-onboarding": { view: "Signal", signalStage: "onboarding" },
  "signal-register": { view: "Signal", signalStage: "register" },
  "signal-link": { view: "Signal", signalStage: "link-secondary" },
  "signal-migrate": { view: "Signal", signalStage: "migrate" },
  "signal-chats": { view: "Signal", signalStage: "authenticated", signalChat: null },
  "signal-thread": { view: "Signal", signalStage: "authenticated", signalChat: "sig-maya" },
  "signal-devices": { view: "Signal", signalStage: "authenticated", signalSheet: "linked-devices" },
  "signal-settings": { view: "Signal", signalStage: "authenticated", signalSheet: "settings" },
  "signal-alpha": { view: "Signal", signalStage: "authenticated", signalAlpha: true },
  calendar: { view: "Calendar" },
  clock: { view: "Clock" },
  reminders: { view: "Reminders" },
  browser: { view: "Browser" },
  camera: { view: "Camera" },
  photos: { view: "Photos" },
  maps: { view: "Maps" },
  notes: { view: "Notes" },
  contacts: { view: "Contacts" },
  files: { view: "Files" },
  drive: { view: "Drive" },
  workflows: { view: "Workflows" },
  wallet: { view: "Wallet" },
  settings: { view: "Settings", settingsPage: "Top" },
};

const MAX_TRAIL = 6;

/* ============================================================================
   Domain Registry
   ============================================================================ */
const domains = [];

/**
 * Register a prototype domain module on window.AlphaProto.
 * @param {string} id Unique domain identifier
 * @param {object} spec Domain definition: { state?, views?, actions?, inputs?, changes?, scenarios?, overlays?, slots?, reply?, tick?, onBack?, onNavigate? }
 */
function registerDomain(id, spec) {
  const existing = domains.findIndex((d) => d.id === id);
  const entry = { id, ...spec };
  if (existing >= 0) domains[existing] = entry;
  else domains.push(entry);
}

/* ============================================================================
   Shared Formatting & @repo/ui HTML Helpers (P.ui)
   ============================================================================ */
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({
  "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
}[c]));

function fmtTime(sec) {
  const n = Math.max(0, Math.floor(Number(sec) || 0));
  const h = Math.floor(n / 3600);
  const m = Math.floor((n % 3600) / 60);
  const s = n % 60;
  return h > 0
    ? `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`
    : `${m}:${String(s).padStart(2, "0")}`;
}

function fmtStopwatch(ms) {
  const totalSec = Math.max(0, Math.floor((Number(ms) || 0) / 1000));
  const m = Math.floor(totalSec / 60);
  const s = totalSec % 60;
  const cs = Math.floor(((Number(ms) || 0) % 1000) / 10);
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}.${String(cs).padStart(2, "0")}`;
}

function attrStr(attrs) {
  if (!attrs) return "";
  return Object.entries(attrs)
    .filter(([, v]) => v !== undefined && v !== null && v !== false)
    .map(([k, v]) => (v === true ? ` ${k}` : ` ${k}="${esc(v)}"`))
    .join("");
}

function drawsAppBack(view, isDetail = false) {
  if (isDetail) return true;
  if (!view || view === "Home") return false;
  return !NO_LAUNCHER_BACK.has(view);
}

function askAlphaDrawn(S) {
  if (!S) return true;
  if (S.startupFailure || S.startupSignInOpen || S.startupAccessOpen || S.updateHolding) return false;
  if (!P.nativeSuite && S.assistantDetent === "Bar" && S.view === "Signal") return false;
  return true;
}

const ui = {
  esc,
  attrStr,
  fmtTime,
  fmtStopwatch,
  icon: (name, cls = "ico") => (P.icon ? P.icon(name, cls) : ""),
  alphaMark: (cls = "") => (P.alphaMark ? P.alphaMark(cls) : ""),

  native(label, review = false) {
    return P.nativeSuite && label ? { "data-native-control": label, "data-native-review": review ? "true" : undefined } : {};
  },

  header({ title, detail = false, back, backAct = "back", backLabel = "Back", backAttrs, leading = "", titleControl = "", actions = "", view, id }) {
    const showBack = back !== undefined ? back : drawsAppBack(view, detail);
    const leadHtml = leading || (showBack
      ? `<button type="button" class="icon-btn" data-act="${esc(backAct)}" aria-label="${esc(backLabel)}"${attrStr(backAttrs)}${id ? ` data-proto-id="${esc(id)}-back"` : ""}>${ui.icon("chevronLeft")}</button>`
      : "");
    const firstNoBack = !detail && !leadHtml && !titleControl;
    return `<header class="app-header${detail ? " detail" : ""}${firstNoBack ? " first-no-back" : ""}${titleControl ? " has-title-control" : ""}"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      ${leadHtml}
      ${titleControl
        ? `<h1 class="sr-only">${esc(title)}</h1><div class="app-header-title-control">${titleControl}</div>`
        : `<h1>${esc(title)}</h1>`}
      ${actions}
    </header>`;
  },

  button({ label, variant = "primary", size = "md", icon = "", act, attrs, disabled = false, full = false, id, ariaLabel, cls = "" }) {
    const sizeCls = size === "sm" ? " btn-sm" : size === "lg" ? " btn-lg" : "";
    return `<button type="button" class="btn btn-${esc(variant)}${sizeCls}${full ? " btn-full" : ""}${cls ? ` ${esc(cls)}` : ""}"${act ? ` data-act="${esc(act)}"` : ""}${ariaLabel ? ` aria-label="${esc(ariaLabel)}"` : ""}${id ? ` data-proto-id="${esc(id)}"` : ""}${disabled ? " disabled" : ""}${attrStr(attrs)}>${icon ? ui.icon(icon, size === "sm" ? "ico-sm" : "ico") : ""}${esc(label)}</button>`;
  },

  iconBtn({ icon, ariaLabel, act, variant = "", iconCls = "ico", attrs, disabled = false, id, cls = "" }) {
    return `<button type="button" class="icon-btn${variant ? ` ${esc(variant)}` : ""}${cls ? ` ${esc(cls)}` : ""}"${act ? ` data-act="${esc(act)}"` : ""} aria-label="${esc(ariaLabel)}"${id ? ` data-proto-id="${esc(id)}"` : ""}${disabled ? " disabled" : ""}${attrStr(attrs)}>${ui.icon(icon, iconCls)}</button>`;
  },

  card({ title = "", body = "", footer = "", quiet = false, id, cls = "" }) {
    return `<div class="${quiet ? "card-quiet" : "card"}${cls ? ` ${esc(cls)}` : ""}"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      ${title ? `<h3 class="card-title">${esc(title)}</h3>` : ""}
      ${body}
      ${footer ? `<div style="display:flex;justify-content:flex-end;gap:0.5rem">${footer}</div>` : ""}
    </div>`;
  },

  /** @repo/ui HomeCard primitive (packages/ui/src/components/home/HomeCard.tsx) */
  homeCard({ variant = "row", iconLabel, iconHtml, count = 0, countMore = false, body = "", act = "", attrs, id, cls = "" }) {
    const badge = count > 0 ? (count > 99 ? "99+" : `${count}${countMore ? "+" : ""}`) : "";
    const variantCls = variant === "agenda" ? " agenda" : "";
    return `<button type="button" class="home-card${variantCls}${cls ? ` ${esc(cls)}` : ""}" data-home-card="${esc(variant)}"${act ? ` data-act="${esc(act)}"` : ""}${id ? ` data-proto-id="${esc(id)}"` : ""}${attrStr(attrs)}>
      <span role="img" aria-label="${esc(iconLabel)}" class="home-card-icon">
        ${iconHtml}
        ${badge ? `<span class="home-card-count">${esc(badge)}</span>` : ""}
      </span>
      ${body}
    </button>`;
  },

  homeCardLines({ lines = [], meta = null }) {
    return lines.map((line, index) => {
      const m = index === 0 && meta && meta.text
        ? `<span class="home-card-meta ${esc(meta.tone || "quiet")}">${esc(meta.text)}</span>`
        : "";
      return `<span class="home-card-text home-card-line-row">
        <span class="home-card-line-top">
          <span class="home-card-line-title">${esc(line.title)}</span>
          ${m}
        </span>
        ${line.detail ? `<span class="home-card-line-detail">${esc(line.detail)}</span>` : ""}
      </span>`;
    }).join("");
  },

  homeCardFoot(text) {
    if (!text) return "";
    return `<span class="home-card-text"><span class="home-card-foot">${esc(text)}</span></span>`;
  },

  /** Progress shape="ring" inside HomeClockCard icon (packages/ui/src/components/Progress.tsx) */
  homeClockRing(progress, iconHtml) {
    const p = Math.max(0, Math.min(1, Number(progress) || 0));
    return `<span class="home-clock-ring" role="progressbar" aria-label="Time used" aria-valuenow="${Math.round(p * 100)}" aria-valuemin="0" aria-valuemax="100">
      <svg aria-hidden="true" viewBox="0 0 36 36" class="home-clock-ring-svg">
        <circle cx="18" cy="18" r="16.5" stroke-width="3" class="home-clock-ring-track" />
        <circle cx="18" cy="18" r="16.5" stroke-width="3" pathLength="1" stroke-dasharray="${p.toFixed(4)} 1" stroke-linecap="round" class="home-clock-ring-fill" />
      </svg>
      ${iconHtml}
    </span>`;
  },

  listGroup({ heading = "", rows = "", plain = false, id, cls = "" }) {
    const content = Array.isArray(rows) ? rows.join("") : rows;
    return `<section class="list-section${cls ? ` ${esc(cls)}` : ""}"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      ${heading ? `<h2 class="list-heading">${esc(heading)}</h2>` : ""}
      <div class="list-group${plain ? " plain" : ""}">${content}</div>
    </section>`;
  },

  listRow({ title, detail = "", leading = "", trailing = "", act, attrs, selected = false, disabled = false, id, cls = "" }) {
    const tag = act ? "button" : "div";
    const typeAttr = act ? ' type="button"' : "";
    return `<${tag}${typeAttr} class="list-row${selected ? " selected" : ""}${cls ? ` ${esc(cls)}` : ""}"${act ? ` data-act="${esc(act)}"` : ""}${id ? ` data-proto-id="${esc(id)}"` : ""}${disabled ? " disabled" : ""}${attrStr(attrs)}>
      ${leading ? `<span class="list-row-leading" aria-hidden="true">${leading}</span>` : ""}
      <span class="list-row-body">
        <span class="list-row-title">${title}</span>
        ${detail ? `<span class="list-row-sub">${detail}</span>` : ""}
      </span>
      ${trailing ? `<span class="list-row-end">${trailing}</span>` : ""}
    </${tag}>`;
  },

  tabs({ items, active, act, attrKey = "tab", ariaLabel = "Sections", id }) {
    return `<div class="tabs-list" role="tablist" aria-label="${esc(ariaLabel)}"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      ${items.map((item) => {
        const val = Array.isArray(item) ? item[0] : item.value;
        const label = Array.isArray(item) ? item[1] : item.label;
        const ico = Array.isArray(item) ? item[2] : item.icon;
        const isActive = val === active;
        return `<button type="button" class="tab-trigger${isActive ? " active" : ""}" role="tab" aria-selected="${isActive}" data-act="${esc(act)}" data-${esc(attrKey)}="${esc(val)}"${attrStr(Array.isArray(item) ? item[3] : item.attrs)}${id ? ` data-proto-id="${esc(id)}-${esc(String(val).toLowerCase().replace(/[^a-z0-9]+/g, "-"))}"` : ""}>${ico ? ui.icon(ico, "ico-sm") : ""}${esc(label)}</button>`;
      }).join("")}
    </div>`;
  },

  chip({ label, active = false, icon = "", act, attrs, clearAct = "", clearAttrs, id }) {
    if (clearAct) {
      return `<span class="chip clearable${active ? " active" : ""}"${id ? ` data-proto-id="${esc(id)}"` : ""}>
        <span>${icon ? ui.icon(icon, "ico-xs") : ""}${esc(label)}</span>
        <button type="button" class="chip-clear" data-act="${esc(clearAct)}" aria-label="Clear ${esc(label)}"${attrStr(clearAttrs)}>${ui.icon("x", "ico-xs")}</button>
      </span>`;
    }
    const state = attrs?.role === "tab" ? "aria-selected" : "aria-pressed";
    return `<button type="button" class="chip${active ? " active" : ""}" ${state}="${active}"${act ? ` data-act="${esc(act)}"` : ""}${id ? ` data-proto-id="${esc(id)}"` : ""}${attrStr(attrs)}>${icon ? ui.icon(icon, "ico-sm") : ""}${esc(label)}</button>`;
  },

  switchEl({ checked = false, ariaLabel, act, attrs, disabled = false, id }) {
    return `<button type="button" class="switch" role="switch" aria-checked="${Boolean(checked)}" aria-label="${esc(ariaLabel)}"${act ? ` data-act="${esc(act)}"` : ""}${id ? ` data-proto-id="${esc(id)}"` : ""}${disabled ? " disabled" : ""}${attrStr(attrs)}><span class="switch-track"><span class="switch-thumb"></span></span></button>`;
  },

  statusDot({ status = "idle", label = "" }) {
    return `<span class="status-dot-wrap"><span class="status-dot ${esc(status)}" aria-hidden="true"></span>${esc(label)}</span>`;
  },

  alert({ variant = "info", text, id }) {
    const ico = variant === "ok" ? "checkCircle" : variant === "warn" ? "alertTriangle" : variant === "destructive" ? "alertCircle" : "info";
    const role = variant === "warn" || variant === "destructive" ? "alert" : "status";
    return `<div class="alert" role="${role}"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      <span class="alert-ico ${esc(variant)}" aria-hidden="true">${ui.icon(ico)}</span>
      <div class="alert-body">${text}</div>
    </div>`;
  },

  banner({ variant = "info", text, action = "", id }) {
    const ico = variant === "warn" ? "alertTriangle" : variant === "destructive" ? "alertCircle" : "info";
    return `<div class="banner" role="note"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      <span class="banner-ico ${esc(variant)}" aria-hidden="true">${ui.icon(ico)}</span>
      <div class="banner-body">${text}</div>
      ${action}
    </div>`;
  },

  progress({ value = 0, max = 100, label = "", id }) {
    const pct = Math.max(0, Math.min(100, Math.round((value / (max || 100)) * 100)));
    return `<div class="progress-track" role="progressbar" aria-valuenow="${pct}" aria-valuemin="0" aria-valuemax="100"${label ? ` aria-label="${esc(label)}"` : ""}${id ? ` data-proto-id="${esc(id)}"` : ""}><div class="progress-fill" style="width:${pct}%"></div></div>`;
  },

  sheet({ title, description = "", body = "", actions = "", closeAct = "", closeAttrs, scrimAct = "", aboveDock = true, id }) {
    const grip = /(?:^|-)(?:cancel|close|back|dismiss|decline)(?:-|$)/.test(closeAct || scrimAct)
      ? ` data-story='spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"' data-quint="sheetRelease"` : "";
    return `<div class="modal-scrim${aboveDock ? " above-dock" : ""}"${scrimAct ? ` data-act="${esc(scrimAct)}"` : ""}${id ? ` data-proto-id="${esc(id)}-scrim"` : ""}>
      <div class="modal-sheet"${grip} role="dialog" aria-modal="true" aria-label="${esc(title)}" data-stop="1"${id ? ` data-proto-id="${esc(id)}"` : ""}>
        <div class="modal-sheet-head">
          <h2 class="modal-sheet-title">${esc(title)}</h2>
          ${closeAct ? ui.iconBtn({ icon: "x", ariaLabel: `Close ${title}`, act: closeAct, attrs: closeAttrs, id: id ? `${id}-close` : undefined }) : ""}
        </div>
        ${description ? `<p class="modal-sheet-desc">${esc(description)}</p>` : ""}
        ${body}
        ${actions ? `<div class="modal-sheet-actions">${actions}</div>` : ""}
      </div>
    </div>`;
  },

  dialog({ title, description = "", body = "", actions = "", scrimAct = "", id }) {
    return `<div class="dialog-scrim"${scrimAct ? ` data-act="${esc(scrimAct)}"` : ""}${id ? ` data-proto-id="${esc(id)}-scrim"` : ""}>
      <div class="dialog-box" role="dialog" aria-modal="true" aria-label="${esc(title)}" data-stop="1"${id ? ` data-proto-id="${esc(id)}"` : ""}>
        <h2 class="dialog-title">${esc(title)}</h2>
        ${description ? `<p class="dialog-desc">${esc(description)}</p>` : ""}
        ${body}
        ${actions ? `<div class="dialog-actions">${actions}</div>` : ""}
      </div>
    </div>`;
  },

  emptyState({ icon = "", title, detail = "", action = "", id }) {
    return `<div class="empty-state"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      ${icon ? ui.icon(icon, "ico-xl") : ""}
      <strong>${esc(title)}</strong>
      ${detail ? `<span>${esc(detail)}</span>` : ""}
      ${action}
    </div>`;
  },

  loadingSkeleton({ rows = 4, id }) {
    return `<div style="padding:0.75rem 1rem;display:flex;flex-direction:column;gap:0.875rem"${id ? ` data-proto-id="${esc(id)}"` : ""}>
      ${Array.from({ length: rows }, () => `<div><div class="skeleton" style="width:45%;margin-bottom:0.375rem"></div><div class="skeleton" style="width:78%;height:0.875rem;margin-bottom:0.375rem"></div><div class="skeleton" style="width:58%;height:0.75rem"></div></div>`).join("")}
    </div>`;
  },
};

/* ============================================================================
   Core Shell State & Boot Runtime
   ============================================================================ */
function createCoreState() {
  const base = {
    themePack: "crisp-light",
    textSize: "100%",
    scenario: "happy",
    view: "Home",
    trail: [],
    drawerOpen: false,
    shadeOpen: false,
    assistantDetent: "Bar", // "Bar" | "Typing" | "Sheet" | "Full"
    dockPill: false,
    stow: "Resting", // "Resting" | "Stowed" | "Shown"
    toast: null,
    keptNotices: [], // [{ id, text, actionLabel?, onAction? }]
    confirmDialog: null, // { title, description, confirmLabel, cancelLabel, danger, onConfirm, onCancel }
    sharePanel: null, // { title, summary, destinations? }
    startupFailure: false,
    startupSignInOpen: false,
    startupAccessOpen: false,
    updateHolding: false,
  };
  for (const d of domains) {
    if (typeof d.state === "function") {
      Object.assign(base, d.state());
    }
  }
  return base;
}

function renderSlot(slotName, S, ctx, arg) {
  const out = [];
  for (const d of domains) {
    const fn = d.slots && d.slots[slotName];
    if (typeof fn === "function") {
      const html = fn(S, ctx, arg);
      if (html) out.push(html);
    }
  }
  return out.join("");
}

function collectOverlays(S, ctx) {
  const top = [];
  const modal = [];
  const notice = [];
  for (const d of domains) {
    if (typeof d.overlays !== "function") continue;
    const res = d.overlays(S, ctx);
    if (!res) continue;
    if (typeof res === "string") {
      modal.push(res);
    } else {
      if (res.top) top.push(res.top);
      if (res.modal) modal.push(res.modal);
      if (res.notice) notice.push(res.notice);
    }
  }
  return { top: top.join(""), modal: modal.join(""), notice: notice.join("") };
}

function renderSharePanel(S) {
  if (!S.sharePanel) return "";
  const dests = S.sharePanel.destinations || [
    { id: "messages", label: "Messages", icon: "messages" },
    { id: "inbox", label: "Inbox", icon: "inbox" },
    { id: "notes", label: "Notes", icon: "notes" },
    { id: "copy", label: "Copy link", icon: "copy" },
  ];
  return ui.dialog({
    id: "shell-share-panel",
    title: S.sharePanel.title || "Share",
    description: S.sharePanel.summary || "",
    scrimAct: "shell-share-close",
    body: ui.listGroup({
      plain: true,
      rows: dests.map((d) => ui.listRow({
        title: esc(d.label),
        leading: ui.icon(d.icon || "share"),
        act: "shell-share-pick",
        attrs: { "data-dest": d.id, "data-label": d.label },
        id: `share-dest-${d.id}`,
      })),
    }),
    actions: ui.button({ label: "Close", variant: "secondary", act: "shell-share-close", id: "share-close-btn" }),
  });
}

function renderConfirmDialog(S) {
  const c = S.confirmDialog;
  if (!c) return "";
  return ui.dialog({
    id: c.id || "shell-confirm-dialog",
    title: c.title || "Confirm",
    description: c.description || "",
    scrimAct: "shell-confirm-cancel",
    body: c.alternative ? ui.button(c.alternative) : "",
    actions: [
      ui.button({ label: c.cancelLabel || "Cancel", variant: "secondary", act: "shell-confirm-cancel", id: c.cancelId || "confirm-cancel-btn" }),
      ui.button({ label: c.confirmLabel || "Confirm", variant: c.danger ? "destructive" : "primary", act: "shell-confirm-ok", id: c.confirmId || "confirm-ok-btn", attrs: c.confirmAttrs }),
    ].join(""),
  });
}

function renderToastsAndKept(S) {
  const toastHtml = S.toast ? `<div class="toast-region" role="status" aria-live="polite" data-proto-id="toast-region">
    <div class="toast${S.toast.undoLabel ? " with-undo" : ""}" data-proto-id="toast-active">
      <span>${esc(S.toast.text)}</span>
      ${S.toast.undoLabel ? `<button type="button" class="toast-undo" data-act="toast-undo" data-proto-id="toast-undo-btn">${esc(S.toast.undoLabel)}</button>` : ""}
    </div>
  </div>` : `<div class="toast-region" role="status" aria-live="polite" data-proto-id="toast-region"></div>`;

  const keptHtml = S.keptNotices.length > 0 ? `<div class="kept-notices-region" data-proto-id="kept-notices">
    ${S.keptNotices.map((n) => `<div class="kept-notice" data-proto-id="kept-notice-${esc(n.id)}">
      <span style="flex:1;min-width:0">${esc(n.text)}</span>
      ${n.actionLabel ? `<button type="button" class="btn btn-sm btn-secondary" data-act="kept-notice-action" data-id="${esc(n.id)}">${esc(n.actionLabel)}</button>` : ""}
      <button type="button" class="icon-btn" style="width:2rem;height:2rem;min-width:2rem" data-act="kept-notice-dismiss" data-id="${esc(n.id)}" aria-label="Dismiss notice">${ui.icon("x", "ico-xs")}</button>
    </div>`).join("")}
  </div>` : "";

  return toastHtml + keptHtml;
}

function bootPrototype(config = {}) {
  const S = createCoreState();
  const root = document.getElementById("app");
  const storyControls = [...root.querySelectorAll("[data-story]:is([data-proto-id], [data-act])")];
  const currentFile = config.pageFile || "index.html";
  let toastTimer = null;

  function showToast(text, undoLabel = null, onUndo = null) {
    if (toastTimer) clearTimeout(toastTimer);
    S.toast = { text, undoLabel, onUndo };
    render();
    toastTimer = setTimeout(() => {
      S.toast = null;
      render();
    }, 5000);
  }

  function addKeptNotice(id, text, actionLabel = null, onAction = null) {
    S.keptNotices = [...S.keptNotices.filter((n) => n.id !== id), { id, text, actionLabel, onAction }];
    render();
  }

  function dismissKeptNotice(id) {
    S.keptNotices = S.keptNotices.filter((n) => n.id !== id);
    render();
  }

  function openConfirm(opts) {
    S.confirmDialog = opts;
    render();
  }

  function openShare(opts) {
    S.sharePanel = opts;
    render();
  }

  function navTo(view, opts = {}) {
    if (view === "Home") {
      goHome();
      return;
    }
    if (!VIEWS[view]) return;
    if (S.confirmDialog?.id === "screen-review") S.confirmDialog = null;
    if (S.view !== view) {
      const nextTrail = [...S.trail.filter((v) => v !== view), view];
      S.trail = nextTrail.slice(-MAX_TRAIL);
    }
    S.view = view;
    if (S.home) S.home.options = false;
    S.drawerOpen = false;
    S.shadeOpen = false;
    S.dockPill = view !== "Home" && view !== "Browser";
    if (S.assistantDetent === "Full") S.assistantDetent = "Bar";
    for (const d of domains) {
      if (typeof d.onNavigate === "function") d.onNavigate(S, view, opts, ctx);
    }
    render();
  }

  function goHome() {
    S.sharePanel = null;
    S.confirmDialog = null;
    S.drawerOpen = false;
    S.shadeOpen = false;
    S.trail = [];
    S.view = "Home";
    S.dockPill = false;
    // spec/app/shell/index.md: Full lowers to Bar; Sheet/Typing stay open over Home
    if (S.assistantDetent === "Full") S.assistantDetent = "Bar";
    for (const d of domains) {
      if (typeof d.onNavigate === "function") d.onNavigate(S, "Home", {}, ctx);
    }
    render();
  }

  function goBack() {
    if (S.updateHolding) return;
    if (S.sharePanel) { S.sharePanel = null; render(); return; }
    if (S.confirmDialog) { S.confirmDialog = null; render(); return; }
    if (S.shadeOpen) { S.shadeOpen = false; render(); return; }
    // Give registered domains a chance to unwind top modal/detail/search first
    for (const d of domains) {
      if (typeof d.onBack === "function" && d.onBack(S, ctx) === true) {
        render();
        return;
      }
    }
    // Ask Alpha step: Full -> Sheet -> Bar, Typing -> Bar
    if (S.assistantDetent === "Full") { S.assistantDetent = "Sheet"; render(); return; }
    if (S.assistantDetent === "Sheet" || S.assistantDetent === "Typing") { S.assistantDetent = "Bar"; render(); return; }
    if (S.drawerOpen) { S.drawerOpen = false; render(); return; }
    if (S.trail.length > 0) {
      S.trail = S.trail.slice(0, -1);
      S.view = S.trail[S.trail.length - 1] || "Home";
      S.dockPill = S.view !== "Home" && S.view !== "Browser";
      render();
      return;
    }
    S.view = "Home";
    S.dockPill = false;
    render();
  }

  function applyScenario(name) {
    if (toastTimer) {
      clearTimeout(toastTimer);
      toastTimer = null;
    }
    S.scenario = name;
    S.view = "Home";
    S.trail = [];
    S.dockPill = false;
    S.stow = "Resting";
    S.assistantDetent = "Bar";
    S.drawerOpen = false;
    S.shadeOpen = name === "shade";
    S.confirmDialog = null;
    S.sharePanel = null;
    S.toast = null;
    S.keptNotices = [];
    S.startupFailure = name === "startup-failure";
    S.startupSignInOpen = false;
    S.startupAccessOpen = name === "startup";
    S.updateHolding = false;
    for (const d of domains) {
      if (d.scenarios && typeof d.scenarios["*"] === "function") {
        d.scenarios["*"](S, name, ctx);
      }
      if (d.scenarios && typeof d.scenarios[name] === "function") {
        d.scenarios[name](S, ctx);
      }
    }
    S.retryOwner = name === "list-recovery" ? P.reviewOwner(S) : null;
    if (name === "deletions-undo") {
      showToast("Moved item to Trash", "Undo", () => { showToast("Restored item"); });
    }
  }

  function applyHashOrInitial(hashStr) {
    const key = (hashStr || "").replace(/^#/, "").toLowerCase();
    const match = ROUTE_MAP[key];
    if (!match) return;
    if (match.view === "Home") {
      S.trail = [];
      S.view = "Home";
      S.dockPill = false;
    } else {
      S.trail = [match.view];
      S.view = match.view;
      S.dockPill = match.view !== "Browser";
    }
    S.drawerOpen = Boolean(match.drawerOpen);
    if (match.detent) S.assistantDetent = match.detent;
    if (match.settingsPage || match.signalStage) {
      for (const d of domains) {
        if (typeof d.onNavigate === "function") d.onNavigate(S, match.view, match, ctx);
      }
    }
    if (match.scenario) applyScenario(match.scenario);
  }

  function fullyPlaced(el, viewport, bounds) {
    if (bounds.width < 1 || bounds.height < 1) return false;
    const fits = (clip, x, y) =>
      (!x || (bounds.left >= clip.left && bounds.right <= clip.right)) &&
      (!y || (bounds.top >= clip.top && bounds.bottom <= clip.bottom));
    if (!fits(viewport, true, true)) return false;
    for (let parent = el; parent && !parent.classList.contains("phone-main"); parent = parent.parentElement) {
      const css = getComputedStyle(parent);
      if (css.visibility !== "visible" || css.opacity === "0" || (css.pointerEvents === "none" &&
          !(parent === el && el.matches(":disabled,[aria-disabled=true]")))) return false;
      if (parent !== el && (css.overflowX !== "visible" || css.overflowY !== "visible") &&
          !fits(parent.getBoundingClientRect(), css.overflowX !== "visible", css.overflowY !== "visible")) return false;
    }
    return true;
  }

  const signedViews = new Set(["Calendar", "Clock", "Contacts", "Reminders", "Wallet", "Browser", "Camera", "Photos", "Files", "Notes", "Maps", "Workflows", "Signal", "Phone", "Messages", "Slack", "Telegram", "Inbox", "Home", "Settings"]);
  let resting;
  function restingScreen() {
    if (!P.nativeSuite || !["Clock", "Calendar", "Workflows"].includes(S.view)) return;
    const dock = root.querySelector(".asst-dock-pill-wrap,.asst-stowed-wrap,.asst-dock-shell");
    if (!dock) return;
    const dockInset = dock.parentElement.getBoundingClientRect().bottom - dock.getBoundingClientRect().top;
    if (S.view !== "Clock") return { view: S.view, dockInset };
    const { cityPicker, cities } = S.clk;
    const list = root.querySelector(cityPicker ? '[data-proto-id="clk-add-city-sheet"]' : '[data-proto-id="clk-scroll"]');
    if (list) return { view: S.view, dockInset, rows: P.clockRows(S.clk), cityPicker, cities, offset: list.scrollTop };
  }

  function screenControls() {
    if (S.view === "Settings" && S.sys.page === "Carrier") return;
    const drive = S.view === "Drive";
    if ((drive && P.nativeSuite) || ((drive || P.nativeSuite) && !S.sys.privacy.seeScreen)) return;
    const native = P.nativeSuite && signedViews.has(S.view);
    const response = !native && S.view === "Inbox" && P.captureInboxResponse(S);
    const fixed = native || drive || S.view === "Browser" || response;
    const phone = root.querySelector(".phone-main");
    if (!phone || S.shadeOpen || S.sharePanel || S.confirmDialog || S.assistant.composerMode === "sensitive" ||
        (S.view === "Signal" && !native) || !askAlphaDrawn(S)) return;
    const front = [...phone.querySelectorAll('[role="dialog"],[role="alertdialog"],[role="menu"],[role="listbox"]:not([data-choice-options])')]
      .filter(el => !el.closest('.asst-sheet-scrim,.asst-typing-scrim,[data-proto-id="screen-review"],[hidden],[inert],[aria-hidden="true"]') && el.getClientRects().length).at(-1);
    if (response && (front || !response.current())) return;
    const page = response ? phone.querySelector('[data-proto-id="inbox-composer"]')
      : front || phone.querySelector(native ? ".view-layer, .full-overlay-pane[data-native-title]" : ".view-layer");
    if (!page || page.checkVisibility?.({ checkOpacity: true, checkVisibilityCSS: true }) === false ||
        page.closest('[data-proto-id^="asst-"],[data-proto-id^="pw-"],[data-proto-id^="approval"]') ||
        page.querySelector('.auth-step-frame[data-alpha-sensitive="true"],[type="password"],[autocomplete="one-time-code"],[data-input^="pw-"],[data-input*="signin"],[data-input*="stepup"],[data-proto-id="approvals-body"]') ||
        (S.view === "Wallet" && front && !native)) return;
    if (drive && (!page.dataset.nativeTitle || page.closest('[data-screen-withheld-view],[data-alpha-sensitive="true"]'))) return;
    if (native && page.hasAttribute("data-screen-withheld")) return;
    const clock = native && S.view === "Clock" && S.clk;
    const alarmMenu = clock && clock.alarmMenu;
    if (alarmMenu && (S.scenario === "loading" || front?.dataset.protoId !== "clk-al-actions-" + alarmMenu.item.id)) return;
    const picker = clock && clock.cityPicker;
    if (picker && (clock.tab !== "World" || S.scenario === "loading" || front?.dataset.protoId !== "clk-add-city-sheet")) return;
    if (clock && clock.cityMenuId && (clock.tab !== "World" || front?.dataset.protoId !== "clk-city-actions-" + clock.cityMenuId ||
        !clock.cities.some(city => city.id === clock.cityMenuId) ||
        front.previousElementSibling?.dataset.protoId !== "clk-city-" + clock.cityMenuId)) return;
    const alarm = S.view === "Clock" && S.clk.alarmEditor;
    if (alarm?.id && (S.scenario === "loading" || S.clk.tab !== "Alarms" || alarm.original?.status !== "Idle" ||
        alarm.original.id !== alarm.id || !S.clk.alarms.includes(alarm.original))) return;
    const controls = [];
    const presets = [];
    let drivePage;
    let driveSection;
    let placedRows = 0;
    const candidates = page.querySelectorAll(drive
      ? 'button[data-act][data-native-control]:not([aria-pressed="true"])'
      : 'button[data-act],[role="button"][data-act],[role="tab"][data-act],[role="switch"][data-act],input[data-input],textarea[data-input],select[data-change]');
    const viewport = phone.getBoundingClientRect();
    if (clock && clock.cityMenuId && !fullyPlaced(page, viewport, page.getBoundingClientRect())) return;
    const fixedTitle = response?.title || page.dataset.nativeTitle || page.querySelector("[data-native-title]")?.dataset.nativeTitle;
    const photoGrid = !native && !front && S.view === "Photos" ? P.capturePhotoGrid(S, page) : undefined;
    const rows = clock && (!front || alarmMenu || picker) ? P.clockRows(clock) : [];
    const list = resting ?? restingScreen();
    const current = clock && list?.rows && rows.length === list.rows.length && rows.every(({ item, action, endpoint, menu }, index) => {
      const previous = list.rows[index];
      return item === previous.item && action === previous.action && endpoint === previous.endpoint && menu === previous.menu;
    });
    if (picker && (!current || list.cityPicker !== picker || list.cities !== clock.cities ||
        page.querySelector('[data-input="clk-city-search"]')?.value !== picker.query)) return;
    const rowsOffered = native && ({
      Photos: ["Photo library", "Videos", "Albums", "Album"],
      Phone: ["Recent calls", "Phone contacts"],
      Messages: ["Messages"],
      Maps: ["Maps", "Saved places", "Search Maps"],
      Calendar: ["Calendar day", "Calendar schedule", "Search events"],
      Clock: ["World Clock", "Add city"],
      Workflows: ["Workflows"],
    })[S.view]?.includes(fixedTitle);
    const limit = rowsOffered ? 80 : { Notes: 60, Photos: 16, Messages: 16, Phone: fixedTitle === "Keypad" ? 18 : 17, Contacts: 16, Maps: 16, Files: 16,
      Clock: fixedTitle === "Alarms" ? 80 : fixedTitle === "Timers" ? 16 : undefined }[S.view];
    const rowLimit = S.view === "Contacts" ? 11 : S.view === "Maps" && fixedTitle === "Map search results" ? 12 : limit;
    const last = rowsOffered ? el => / in (?:result )?position \d+$/.test(el.dataset.nativeControl)
      : native && S.view === "Clock" && fixedTitle === "Alarms" ? el => el.dataset.act === "clk-alarm-menu" : undefined;
    const ordered = last ? [...candidates].sort((a, b) => Number(last(a)) - Number(last(b))) : candidates;
    for (const el of ordered) {
      const chooser = !native && el.matches('button[role="combobox"][data-screen-choice][data-change][aria-expanded="false"]');
      const field = chooser || el.matches("input,textarea,select");
      const action = el.dataset.act || el.dataset.input || el.dataset.change || "";
      if (!action || action === "noop" || /^(?:asst|voice|dictation|pw|startup|approval|proto|signal-alpha)-/.test(action)) continue;
      const declared = response ? field && response.label(el) : el.dataset.nativeControl;
      if (fixed && !declared) continue;
      if (alarm?.id && action === "clk-alarm-ed-save" && alarm.label !== alarm.original.label) continue;
      if (!native && S.view === "Wallet" && !["wallet-tab", "wallet-open-receive"].includes(action)) continue;
      if (el.closest('[inert],[hidden],[aria-hidden="true"],[data-secret],[data-screen-withheld]') ||
          el.matches('[type="hidden"],[type="file"],[type="password"],[type="checkbox"],[type="radio"]') ||
          !el.getClientRects().length || getComputedStyle(el).visibility !== "visible") continue;
      const bounds = el.getBoundingClientRect();
      if (!fullyPlaced(el, viewport, bounds)) continue;
      if (native && el.dataset.protoId === "rem-reverse-sort" &&
          !controls.some(c => c.el.dataset.act === action && c.el.dataset.sort === el.dataset.sort && c.detail === "selected")) continue;
      if (el.hasAttribute("data-list-search") && el.value !== el.defaultValue) continue;
      if (el.dataset.clearInput && !controls.some(c => !c.disabled && c.el.dataset.input === el.dataset.clearInput && c.el.value)) continue;
      const tile = !native && el.matches(".mw-photo-tile");
      const media = tile && photoGrid?.(el, bounds);
      if (tile && !media) continue;
      if ((action === "cal-open-invitation" || action === "rem-open-editor" || action === "ct-directory-tab") &&
          !fullyPlaced(el.parentElement, viewport, el.parentElement.getBoundingClientRect())) continue;
      if (!native && action === "inbox-folder" && el.dataset.folder === S.inbox.folder) continue;
      let browserTab;
      if (action === "br-switch-tab") {
        browserTab = P.captureBrowserTab(S, el, () => {
          const card = el.closest(".mw-tab-card");
          return card && !el.disabled && !el.closest('[inert],[hidden],[aria-hidden="true"],[data-screen-withheld]') &&
            fullyPlaced(card, viewport, card.getBoundingClientRect()) && fullyPlaced(el, viewport, el.getBoundingClientRect());
        });
        if (!browserTab) continue;
      }
      let clockRow;
      const city = action === "clk-city-menu" || action === "clk-city-add";
      if (native && (el.dataset.clockRow !== undefined || city)) {
        const item = alarmMenu ? page.parentElement : el.closest(".list-row,.clk-timer-card");
        const scroller = item?.closest(picker ? ".modal-sheet" : ".screen-scroll");
        if (!current || !scroller || list.offset !== scroller.scrollTop) continue;
        if (picker && !controls.some(c => !c.disabled && c.el.dataset.input === "clk-city-search")) continue;
        const frame = item.getBoundingClientRect();
        if (!fullyPlaced(item, viewport, frame) || frame.bottom > viewport.bottom - list.dockInset) continue;
        clockRow = rows[el.dataset.clockRow];
        if (action === "clk-alarm-menu") {
          if (!controls.some(c => c.clockRow === clockRow && !c.disabled)) continue;
          clockRow = clockRow?.options;
        }
        if (clockRow?.action !== action || clockRow.item.id !== el.dataset.id || clockRow.label !== el.dataset.nativeControl) continue;
        if (city) {
          const card = picker ? item : item.parentElement;
          if (card.parentElement.children[clockRow.index] !== card) continue;
        }
      }
      const row = native && / in position (.*)$/s.exec(el.dataset.nativeControl);
      const capture = native && (action === "cal-open-event" ? P.captureEvent : action === "wf-open-detail" ? P.captureRoutine : undefined);
      if (capture) {
        const item = action === "wf-open-detail" ? el.closest(".list-row") : el;
        if (!item || list?.view !== S.view) continue;
        const frame = item.getBoundingClientRect();
        if (!fullyPlaced(item, viewport, frame) || frame.bottom > viewport.bottom - list.dockInset) continue;
      }
      const pick = capture && capture(S, el);
      if (capture && !pick) continue;
      let openedPlace;
      if (native && S.view === "Maps" && el.hasAttribute("data-saved-position")) {
        const anchor = fixedTitle === "Saved places" ? "Close saved places" : "Search";
        if (!controls.some(c => !c.disabled && c.name === anchor)) continue;
        openedPlace = P.captureSavedPlace(S, el);
        if (!openedPlace) continue;
      }
      if (row && (field || !/^[1-9][0-9]{0,8}$/.test(row[1]) || ++placedRows > rowLimit)) continue;
      const labelled = (el.getAttribute("aria-labelledby") || "").split(/\s+/).map(id => document.getElementById(id)?.textContent).join(" ").trim();
      const name = fixed ? declared : (media?.label || el.dataset.screenLabel || el.getAttribute("aria-label") || labelled || el.labels?.[0]?.innerText ||
        el.querySelector(".home-tile-label,.list-row-title")?.innerText || el.placeholder || el.innerText || el.title || "").replace(/\s+/g, " ").trim();
      if (!name || name.length > 120 || (field && /password|passcode|recovery|verification code|one.time code|secret|private key|card number|security code|\bpin\b|token|api key/i.test(name + " " + action))) continue;
      const disabled = el.matches(":disabled") || el.closest('[aria-disabled="true"],[data-screen-observe-only]') !== null
        || field && el.closest('[readonly],[aria-readonly="true"]') !== null;
      if (S.view === "Clock" && action === "clk-timer-preset") {
        presets.push({ label: name, disabled });
        if (native) continue;
      }
      if (native && controls.length >= limit) break;
      const choice = action === "rem-set-sort" || action === "rem-set-prio" ||
        native && !field && (S.view === "Settings" || S.view === "Workflows" || action === "phone-filter" ||
        action === "rem-ld-color" || action === "rem-ld-icon" || action === "rem-toggle-show-done" ||
        action === "cam-set-zoom" || action === "note-tint" ||
        action === "clk-ed-day" || action === "clk-ed-vibrate" || action === "clk-ed-choice-pick");
      const checked = action === "rem-quick-day" ? el.getAttribute("aria-pressed") : choice && el.getAttribute("aria-checked");
      const selected = choice && el.getAttribute("aria-pressed") === "true" ||
        (el.dataset.choiceReturn || el.matches('[role="tab"]')) && el.getAttribute("aria-selected") === "true";
      if (drive && (selected || el.matches('[aria-current="page"]'))) {
        if (selected) driveSection = name;
        else drivePage = name;
        continue;
      }
      const detail = chooser ? el.value : checked === "true" ? "on" : checked === "false" ? "off" : selected ? "selected" : "";
      controls.push({ el, name, field, chooser, disabled, detail, clockRow, browserTab, media, openedPlace, pick });
    }
    const names = new Set(controls.map(control => control.name.toLowerCase()));
    const assigned = new Set();
    for (const control of controls) {
      let label = control.name;
      if (assigned.has(label.toLowerCase())) {
        if (fixed) return;
        let i = 2;
        do label = control.name + " (" + i++ + ")";
        while (names.has(label.toLowerCase()) || assigned.has(label.toLowerCase()));
      }
      assigned.add(label.toLowerCase());
      control.label = label;
    }
    const title = drive ? [fixedTitle, drivePage, driveSection].filter(Boolean).join(" · ")
      : fixed ? fixedTitle || (S.view === "Wallet" && !front ? "Wallet sections" : S.view)
      : S.view === "Wallet" ? "Wallet sections" : front?.getAttribute("aria-label") || page.dataset.nativeTitle || page.querySelector("h1")?.innerText || S.view;
    if (fixed && !controls.length && !fixedTitle) return;
    if (alarmMenu && !controls.some(c => c.clockRow?.menu === alarmMenu && !c.disabled)) return;
    if (native && S.view === "Clock" && title === "Snooze duration" && !assigned.has("close snooze duration")) return;
    return { page, title, controls, native, presets, response, driveTab: driveSection || drivePage };
  }

  function screenReply(text) {
    const list = /^(?:please )?(?:list|name) (?:the )?(?:visible|available|enabled) (controls|buttons|fields|tabs)(?: here)?[?.!]?$/iu.exec(text)
      ?? /^(?:what|which) (controls|buttons|fields|tabs) (?:(?:are (?:visible|available|enabled|shown)|can you see|can I (?:tap|press|use))(?: here)?|(?:are (?:(?:visible|available|enabled|shown) )?on|can you see on|can I (?:tap|press|use) on) (?:(?:the current|the|this|my) )?screen)(?: right now)?[?.!]?$/iu.exec(text)
      ?? /^(?:please )?(?:list|name) (?:the )?(tabs)(?: here)?[?.!]?$/iu.exec(text);
    const editableFields = /^(?:please )?(?:(?:list|name|show) (?:the )?editable fields|(?:what|which) fields (?:are editable|can (?:I|you) (?:fill(?: in)?|edit|type in)))(?: here| on (?:(?:the current|the|this|my) )?screen)?(?: right now)?[?.!]?$/iu.test(text);
    const panelFields = /^(?:which|what) (?:panel|screen|view) is (?:open|visible)(?: right now)?,? and (?:which fields are on it|what is the (?:exact )?label of its (?:text )?field|what are the (?:exact )?labels of its (?:text )?fields)[?.!]?$/iu.test(text);
    const topic = panelFields || editableFields ? "fields" : list?.[1].toLowerCase();
    const presets = S.view === "Clock" && /^(?:please )?(?:(?:which|what) (?:(?:timer )?preset durations|timer presets) (?:can I choose|are available)|(?:list|name) (?:the )?(?:available )?(?:(?:timer )?preset durations|timer presets))(?: here)?[?.!]?$/i.test(text);
    const tabQuestion = /^(?:which|what) tab is (?:currently )?(?:selected|active)(?: (?:here|right now))?[?.!]?$/iu.test(text);
    const menuQuestion = /^(?:which|what) menu is (?:open|visible|in front)(?: right now)?[?.!]?$/iu.test(text);
    const read = presets || tabQuestion || menuQuestion || topic || /^(?:describe (?:the |this |my )?screen|what do you see(?: on (?:the )?screen)?)[.?!]?$/i.test(text)
      || /^(?:which|what) (?:panel|screen|view) is (?:open|visible)(?: right now)?[?.!]?$/i.test(text);
    const command = P.screenCommandWords(text);
    const press = /^(?:press|tap|click) (.+)$/i.exec(command);
    const clear = S.view === "Clock" && S.clk.alarmEditor?.id && /^clear alarm label[.?!]?$/i.test(text);
    const typing = S.view !== "Browser" && /^(?:type|enter) .+? in(?:to)? /iu.test(command) && /\bfield\b/iu.test(command);
    const fill = clear || typing || /^fill .+? with [\s\S]+$/iu.test(command);
    if (!read && !press && !fill) return;
    const seen = screenControls();
    if (!seen && (P.nativeSuite || S.view === "Drive") && !S.sys.privacy.seeScreen) {
      return read ? "Turn on See screen to describe the active app screen." : "Turn on See screen to use the app’s controls.";
    }
    if (!seen) return "I can’t use this screen.";
    if (read) {
      if (menuQuestion) {
        const menu = seen.page.matches('[role="menu"]:not([data-proto-id^="drawer-menu-"])')
          && (seen.page.getAttribute("aria-label") || seen.page.dataset.nativeTitle);
        return menu ? menu + " is open." : "I can’t tell which menu is open here.";
      }
      if (tabQuestion) {
        if (seen.driveTab) return S.view + " has the “" + seen.driveTab + "” tab selected.";
        const [active, other] = seen.controls.filter(({ el, detail }) => el.matches('[role="tab"]') && detail === "selected");
        return active && !other && !active.disabled ? S.view + " has the “" + active.label + "” tab selected."
          : "I can’t tell which tab is selected here.";
      }
      if (presets) {
        const available = seen.presets.filter(({ disabled }) => !disabled).map(({ label }) => label);
        return seen.title + "\n\n" + (available.join(", ") || "I don’t see any available preset durations here.");
      }
      const scoped = topic === "fields" || topic === "buttons" || topic === "tabs";
      const enabledOnly = editableFields || topic && /\b(?:available|enabled|can I)\b/i.test(text);
      const offered = scoped ? seen.controls.filter(({ el, field, detail, disabled }) => {
        if (topic === "fields") return field;
        if (topic === "tabs") return el.matches('[role="tab"]') && (!enabledOnly || detail !== "selected");
        if (field || detail === "selected") return false;
        if (el.matches('[aria-pressed],[role="switch"],[role="checkbox"],[role="menuitemcheckbox"]')) return !disabled;
        if (el.matches('[role="tab"],[role="option"],[role="radio"],[role="menuitemradio"]')) {
          return !disabled && !el.matches('[aria-selected="true"],[aria-checked="true"],[aria-current]:not([aria-current="false"]),[data-state="active"]');
        }
        return seen.native || el.matches('button:not([role]),[role="button"],[role="menuitem"]');
      }) : seen.controls;
      const all = !scoped && seen.native ? offered.concat(seen.presets) : offered;
      const visible = enabledOnly ? all.filter(({ disabled }) => !disabled) : all;
      const labels = visible.map(({ label, field, disabled, detail }) =>
        label + (field ? " (field)" : "") + (detail && topic !== "fields" ? " (" + detail + ")" : "") + (disabled ? " (disabled)" : ""));
      if ((scoped || enabledOnly) && !labels.length) return seen.title + "\n\nI don’t see any " + (enabledOnly ? "available " : "") + topic + " here.";
      return seen.title + (labels.length ? "\n\n" + labels.join(", ") : "\n\nNo controls are available.");
    }
    const unavailable = "I couldn’t find that available control on this screen.";
    const names = name => seen.controls.some(c => c.label.toLowerCase() === name);
    let requested;
    let supplied;
    let kind;
    if (press) {
      const literal = press[1].trim().toLowerCase();
      const name = names(literal) ? literal : literal.replace(/[.!?]+$/u, "");
      const named = S.view !== "Home" && !names(name) && /^(?:the )?(.+?) (button|tab)$/u.exec(name);
      kind = named && named[2];
      requested = named ? named[1] : name;
      if (kind === "tab" && !names(requested)) {
        const matches = seen.controls.filter(c => !c.field && c.label.toLowerCase().startsWith(requested));
        if (matches.length !== 1 || matches[0].label.toLowerCase() !== requested + "s") return unavailable;
        requested += "s";
      }
    } else if (clear) {
      requested = "alarm label";
      supplied = "";
    } else if (typing) {
      const typed = /^(?:type|enter) (.{1,4000}?) in(?:to)? (?:the )?(.{1,120}) field[.!?]*$/iu.exec(command);
      if (!typed || S.view === "Home" || typed[1].length > 4_000 || typed[1] !== typed[1].trim()
        || /[\p{Cc}\p{Zl}\p{Zp}"“”]|__ELIZA_(?:SECRET|CONTACT)_|\b(?:then|instead|unless|without|and (?:press|tap|click|fill|open|type|enter|search|submit|send))\b/iu.test(command)
        || /[.!?]$| in(?:to)? /iu.test(typed[1]) || /(?:^| )in(?:to)? /iu.test(typed[2])) return unavailable;
      requested = typed[2].toLowerCase();
      supplied = typed[1];
    } else {
      const fields = (lead, alias = false) => seen.controls.flatMap(c => {
        const label = alias ? c.el.dataset.screenLabel && c.el.getAttribute("aria-label") : c.label;
        if (!label) return [];
        const end = lead.length + label.length;
        if (command.slice(lead.length, end).toLowerCase() !== label.toLowerCase()) return [];
        const connector = /^( field)? with /iu.exec(command.slice(end));
        return connector ? [{ control: c, start: end + connector[0].length, suffix: !!connector[1], lead }] : [];
      });
      const matchingFields = lead => {
        const exact = fields(lead);
        return !exact.length && !seen.native && S.view === "Notes" ? fields(lead, true) : exact;
      };
      const qualified = /^fill (?:the|my|this) /iu.exec(command)?.[0];
      const matches = [...matchingFields("fill "), ...(S.view !== "Home" && qualified ? matchingFields(qualified) : [])];
      const match = matches.find(({ suffix }) => !suffix) ?? matches[0];
      if (!match?.control.field || matches.some(other => other.start !== match.start
        || (other !== match && other.lead === match.lead && other.suffix === match.suffix))) return unavailable;
      requested = match.control.label.toLowerCase();
      supplied = command.slice(match.start);
      if (!supplied.trim()) return unavailable;
    }
    const find = view => {
      const control = view?.controls.find(c => c.label.toLowerCase() === requested);
      if (!control || control.disabled || control.field !== Boolean(fill) && !control.chooser) return;
      if ((kind || control.chooser || typing) && view.controls.some(c => c !== control && c.name.toLowerCase() === requested)) return;
      if (kind === "tab" && !control.el.matches('[role="tab"]')) return;
      if (kind === "button" && !control.chooser && !control.el.matches('button:not([role]),[role="button"],[role="switch"],[role="checkbox"],[role="menuitem"],[role="menuitemcheckbox"]')) return;
      if (control.detail === "selected" && (view.native || control.el.matches('[role="tab"],[data-act="rem-set-sort"],[data-act="rem-set-prio"]'))) return;
      return control;
    };
    const target = find(seen);
    if (!target) return unavailable;
    const videoPosition = seen.native && S.view === "Photos" && seen.title === "Video viewer" &&
      target.field && target.el.dataset.input === "ph-video-seek" && target.label === "Video position";
    if (videoPosition && !/^[0-9]+(?:\.[0-9])?$/.test(supplied)) return "Use seconds to the nearest tenth.";
    const value = videoPosition ? String(Number(supplied)) : supplied;
    if (seen.native && target.el.dataset.input === "maps-rename-input" && !P.validPlaceName(value)) {
      return "That value doesn’t fit this field.";
    }
    if (seen.response && !seen.response.accepts(target.label, value)) return "That value doesn’t fit this field.";
    const alarm = S.view === "Clock" && target.el.id === "clk-ed-label" && S.clk.alarmEditor;
    const listSearch = target.el.hasAttribute("data-list-search");
    if ((alarm || listSearch) && (value.length > target.el.maxLength || /[\p{Cc}\p{Cs}\u2028\u2029]/u.test(value))) {
      return "That value doesn’t fit this field.";
    }
    if (alarm?.id && target.el.value !== alarm.label) return "The screen changed. Ask again.";
    if (seen.native && S.view === "Wallet" && fill && !P.acceptWalletFill?.(target.label, value)) {
      return "That value isn’t available for this pass field.";
    }
    if (S.view === "Browser" && fill && !P.acceptBrowserFill?.(target.label, value)) {
      return "That value isn’t available for this Browser field.";
    }
    if (seen.native && S.view === "Workflows" && fill && !P.acceptWorkflowFill?.(target.label, value)) {
      return "That value isn’t available for this workflow field.";
    }
    if (seen.native && S.view === "Files" && fill && ["Name", "Folder name"].includes(target.label) &&
        (value.length > 255 || ["", ".", ".."].includes(value.trim()) || /[\\/\p{Cc}]/u.test(value))) {
      return "That value doesn’t fit this field.";
    }
    const activeDraft = () => S.view === "Reminders" ? S.rem.listDialog : S.view === "Maps" ? S.maps.renameDraft : null;
    const reviewedDraft = activeDraft();
    const apply = ({ el, label, chooser, clockRow, browserTab, media, openedPlace, pick }) => {
      S.assistantDetent = "Bar";
      if (press) {
        const before = seen.page.innerHTML;
        const view = S.view;
        const reminder = el.dataset.act === "rem-open-editor" && S.rem.items.find(item => item.id === el.dataset.id);
        const preset = el.dataset.act === "rem-ed-preset" && S.rem.editor;
        const filtering = seen.native && seen.title === "Sort and filter" && S.view === "Reminders";
        const sorting = filtering && S.rem.sortBy === el.dataset.sort;
        const descending = sorting && S.rem.sortDescending;
        const place = seen.native && S.view === "Maps" && S.maps.selectedPlaceId;
        const resume = el.dataset.act === "cal-draft-resume";
        const resumed = resume && P.captureCalendarResume(S, el);
        if ((resume && !resumed) || (pick && !pick.current())) return "The screen changed. Ask again.";
        if (browserTab) browserTab.press();
        else el.click();
        const after = screenControls();
        if ((openedPlace && !openedPlace(after)) || (pick && !pick.arrived(after))) return "I couldn’t confirm that action.";
        if (media && !media.arrived(after?.page)) return "I couldn’t confirm that action.";
        if (browserTab && !browserTab.arrived(after)) return "I couldn’t confirm that action.";
        if (seen.native && ["cam-set-zoom", "note-tint", "rem-ld-color", "rem-ld-icon"].includes(el.dataset.act) &&
            (activeDraft()?.visit !== reviewedDraft?.visit || !after?.controls.some(c => c.label === label && c.detail === "selected" &&
              c.el.dataset.act === el.dataset.act && c.el.dataset.id === el.dataset.id))) return "I couldn’t confirm that action.";
        if (filtering && (!after?.controls.some(c => c.el.dataset.act === "rem-sort-toggle") ||
            (el.dataset.sort && (S.rem.sortBy !== el.dataset.sort || (sorting && S.rem.sortDescending === descending))) ||
            (el.dataset.prio && S.rem.filterPriority !== el.dataset.prio) ||
            (el.dataset.act === "rem-toggle-show-done" && String(S.rem.showCompleted) === el.getAttribute("aria-checked")))) {
          return "I couldn’t confirm that action.";
        }
        if (seen.native && el.dataset.act === "rem-list-dialog-close" &&
            (S.rem.listDialog || !after?.controls.some(c => c.el.dataset.act === "rem-list-new"))) return "I couldn’t confirm that action.";
        if (place && el.dataset.act === "maps-toggle-rename" && (S.maps.selectedPlaceId !== place ||
            (reviewedDraft ? S.maps.renameDraft || after?.title !== "Place details" : after?.title !== "Rename place"))) return "I couldn’t confirm that action.";
        if (place && el.dataset.act === "maps-dismiss-pin" &&
            (S.maps.selectedPlaceId !== place || S.maps.pinNotice || after?.title !== seen.title)) return "I couldn’t confirm that action.";
        if (resumed && !resumed(after?.page)) return "I couldn’t confirm that action.";
        if (el.dataset.clearInput) {
          const cleared = after?.controls.some(c => c.el.dataset.input === el.dataset.clearInput && c.el.value === "");
          if (!cleared || el.isConnected || after.page.dataset.protoId !== seen.page.dataset.protoId ||
              after.page.querySelector("[data-clear-input]")) return "I couldn’t confirm that action.";
        }
        if (reminder && (after?.page.dataset.protoId !== "view-rem-editor" || S.rem.editor?.id !== reminder.id ||
            !["title", "notes"].every(key => after.controls.some(c => c.el.dataset.field === key && c.el.value === reminder[key])))) {
          return "I couldn’t confirm that action.";
        }
        if (preset) {
          const { field, val } = el.dataset;
          const input = after?.page.querySelector(`input[data-field="${field}"]`);
          return S.rem.editor === preset && after?.page.dataset.protoId === "view-rem-editor" && input?.value === val && preset[field] === val
            ? "Pressed “" + label + "”." : "I couldn’t confirm that action.";
        }
        if (el.dataset.act === "cal-search-reset") {
          return !el.isConnected && after?.page.querySelector('[data-input="cal-search"]')?.value === ""
            ? "Pressed “" + label + "”." : "I couldn’t confirm that action.";
        }
        if (clockRow) {
          const confirmed = clockRow.arrived ? clockRow.arrived(after)
            : clockRow.action === "clk-alarm-menu"
            ? after?.title === "Alarm options" && after.controls.some(({ clockRow: row }) =>
              row?.item === clockRow.item && row.index === clockRow.index && row.menu === S.clk.alarmMenu)
            : clockRow.action === "clk-alarm-edit"
            ? after?.title === "Edit alarm" && S.clk.alarmEditor?.original === clockRow.item &&
              after.page.querySelector("#clk-ed-label")?.value === clockRow.item.label &&
              after.controls.some(c => c.el.dataset.act === "clk-alarm-ed-cancel" && !c.disabled)
            : after?.title === "Timers" && after.controls.some(({ clockRow: row, disabled }) =>
              !disabled && row?.item === clockRow.item && row.index === clockRow.index &&
              row.action === (clockRow.action === "clk-timer-pause" ? "clk-timer-start" : "clk-timer-pause"));
          if (!confirmed) return "I couldn’t confirm that action.";
        }
        if (chooser && (after?.page.dataset.protoId !== el.dataset.screenChoice || after?.title !== label)) return "I couldn’t confirm that action.";
        if (el.dataset.choiceReturn && !after?.controls.some(c => c.chooser && c.el.dataset.protoId === el.dataset.choiceReturn &&
          c.el.dataset.screenChoice === seen.page.dataset.protoId && c.detail === el.value)) return "I couldn’t confirm that action.";
        const handoff = seen.native && view === "Files" && S.view === view && !after &&
          P.confirmFilesHandoff?.(label, root.querySelector(".phone-main"));
        if (view === S.view && !handoff && (!after || before === after.page.innerHTML)) return "I couldn’t confirm that action.";
        return "Pressed “" + label + "”.";
      }
      const select = el.tagName === "SELECT";
      const next = select ? [...el.options].find(option => option.textContent.trim() === value && !option.disabled)?.value : value;
      if (next === undefined || (el.maxLength >= 0 && next.length > el.maxLength)) return "That value doesn’t fit this field.";
      const check = el.cloneNode(true);
      check.value = next;
      if (check.value !== next || !check.validity.valid) return "That value doesn’t fit this field.";
      const expected = alarm?.id && JSON.stringify({ ...alarm, label: next });
      const revision = alarm?.id && S.clk.alarmRevision;
      el.value = next;
      el.dispatchEvent(new Event(select || chooser ? "change" : "input", { bubbles: true }));
      render();
      const after = screenControls();
      const id = el.dataset.protoId;
      const pageId = seen.page.dataset.protoId;
      const currentPage = after?.page || (seen.native && pageId
        ? root.querySelector('[role="dialog"][data-proto-id="' + CSS.escape(pageId) + '"]') : null);
      const fieldNow = currentPage && id ? currentPage.querySelector('[data-proto-id="' + CSS.escape(id) + '"]') : find(after)?.el;
      const reminderSearch = seen.native && S.view === "Reminders" && label === "Search reminders"
        && after?.title === "Search reminders";
      const mapSearch = seen.native && S.view === "Maps" && label === "Search" && after?.title === "Maps";
      const sameLayer = currentPage && currentPage.dataset.protoId === pageId && (!after || after.title === seen.title || reminderSearch || mapSearch);
      const matches = chooser ? fieldNow?.dataset.screenChoice === el.dataset.screenChoice && fieldNow.value.toLowerCase() === next.trim().toLowerCase()
        : fieldNow?.value === next;
      if (listSearch && find(after)?.el !== fieldNow) return "I couldn’t confirm that edit.";
      if (seen.native && (el.dataset.input === "maps-rename-input" || el.dataset.input === "rem-list-name") &&
          (activeDraft()?.visit !== reviewedDraft?.visit || find(after)?.el !== fieldNow)) return "I couldn’t confirm that edit.";
      if (seen.response && (!seen.response.current(1) || find(after)?.el !== fieldNow)) return "I couldn’t confirm that edit.";
      if (alarm?.id && (find(after)?.el !== fieldNow || S.clk.alarmEditor !== alarm ||
          S.clk.alarmRevision !== revision + 1 || JSON.stringify(alarm) !== expected)) return "I couldn’t confirm that edit.";
      return sameLayer && matches ? (clear ? "Cleared" : "Filled") + " “" + label + "”." : "I couldn’t confirm that edit.";
    };
    const { el, label } = target;
    const unreviewedField = videoPosition || (S.view === "Notes" && seen.title === "Note editor") ||
      ["Phone", "Messages", "Telegram", "Slack", "Browser"].includes(S.view);
    const opensMail = el.dataset.act === "inbox-open-msg";
    const timer = S.view === "Clock" && seen.page.dataset.protoId === "view-clock-new-timer" && S.clk.newTimerPage;
    const review = seen.native ? el.dataset.nativeReview === "true" || (fill && !unreviewedField && !/^(search|filter)\b/i.test(label))
      : el.dataset.consequence === "outward" ? true
      : fill ? !target.chooser && !timer && (seen.response || alarm?.id || el.value !== "") && !/search|filter/i.test(label) :
      opensMail || el.dataset.act === "note-ci-toggle" || el.dataset.act !== "inbox-folder" && /\b(?:delete|remove|save|send|share|post|publish|call|pay|buy|transfer|schedule|sign out|discard|record|capture|start recording|take photo|run now|stop run|unsubscribe|block|archive)\b/i.test(label + " " + el.dataset.act);
    if (!review) return apply(target);
    const owner = opensMail && P.reviewOwner(S);
    const message = opensMail && S.inbox.mails.find(row => row.id === el.dataset.id);
    const account = opensMail && S.inbox.accounts.find(row => row.id === S.inbox.selectedAccount);
    const currentMail = () => !opensMail || (owner && owner() && account?.grant.read && S.inbox.accounts.includes(account)
      && message?.account === account.id && S.inbox.mails.includes(message));
    const identity = (view, control) => JSON.stringify([S.view, S.scenario, view.page.dataset.protoId,
      S.account?.signedIn, S.account?.email,
      S.view === "Messages" ? [S.comms.smsOpenThreadId, S.comms.smsDrafts?.[S.comms.smsOpenThreadId], S.comms.smsNewQuery,
        S.comms.smsNewNumber, S.comms.smsNewBody, S.comms.smsAttachments, S.comms.smsVisit] : null,
      S.view === "Reminders" ? [S.rem.view, S.rem.quickTitle, S.rem.quickDay, S.rem.editor, S.rem.lists.map(list => list.id)] : null,
      S.view === "Clock" ? [S.clk.alarmRevision, S.clk.alarmEditor] : null,
      S.view === "Calendar" && S.cal.form ? [S.cal.form.draftId, S.cal.form.edits] : null,
      S.view === "Files" ? [S.files.location, S.files.renameDialog, S.files.newFolderDialog] : null,
      S.view === "Inbox" ? [S.inbox.selectedAccount, S.inbox.openId, S.inbox.folder, S.inbox.searchOpen, S.inbox.query, S.inbox.submittedQuery, S.inbox.composeOpen && S.inbox.draft] : null,
      view.title, control.label, control.el.dataset, control.el.value, view.controls.map(c => c.label)]);
    const original = identity(seen, target);
    const workflowReview = seen.native && S.view === "Workflows" && seen.page.dataset.protoId === "wf-native-editor"
      ? P.workflowDraftReview(label, value) : undefined;
    S.assistantDetent = "Bar";
    openConfirm({
      id: "screen-review",
      title: (clear ? "Clear" : fill ? "Fill" : "Press") + " “" + label + "”?",
      description: opensMail ? "Opening this email may mark it as read in Gmail and load remote images."
        : seen.native && el.dataset.act === "rem-list-dialog-close" ? "Closing the editor discards this unsaved list."
        : seen.native && el.dataset.act === "maps-toggle-rename" ? "Canceling discards the unsaved place name."
        : seen.native && el.dataset.act === "fl-open-document" ? "You choose the file to open. Files can keep read access to the file you select."
        : timer && el.dataset.act === "clk-timer-new-start" ? [seen.title, el.dataset.duration, timer.label.trim()].filter(Boolean).join(" · ")
        : seen.native && el.dataset.act === "note-pin" ? (label === "Pin note"
          ? "This pins the open note and saves the change. An empty note gets a default title."
          : "This unpins the open note and saves the change.")
        : seen.response ? seen.response.review(label, value)
        : alarm?.id ? (clear ? "Leave the label blank." : "Set the label to “" + value + "”.") + " The alarm won’t be saved."
        : workflowReview ?? (fill ? seen.title + " · " + value : seen.native && label === "Back to chats"
        ? seen.title + " · Going back can discard your unsent draft." : seen.title),
      confirmLabel: "Approve",
      onConfirm: () => {
        const current = screenControls();
        const control = find(current);
        const sameDraft = seen.response ? seen.response.current() : activeDraft() === reviewedDraft && (!alarm || S.clk.alarmEditor === alarm) && (!timer || S.clk.newTimerPage === timer);
        showToast(sameDraft && currentMail() && control && identity(current, control) === original ? apply(control) : "The screen changed. Ask again.");
      },
    });
    return "Review the action on your phone.";
  }

  function findReply(text) {
    const screen = screenReply(text);
    if (screen !== undefined) return { text: screen, screen: true };
    for (const d of domains) {
      if (typeof d.reply === "function") {
        const res = d.reply(S, text, ctx);
        if (res !== undefined) return res;
      }
    }
    return undefined;
  }

  const ctx = {
    S,
    render,
    navTo,
    goHome,
    goBack,
    applyScenario,
    showToast,
    addKeptNotice,
    dismissKeptNotice,
    openConfirm,
    openShare,
    slot: (name, arg) => renderSlot(name, S, ctx, arg),
    findReply,
  };

  const scrollSelector = ".screen-scroll, .assistant-transcript, .home-cards-row, [data-keep-scroll], .modal-sheet" +
    (P.nativeSuite ? ", .dialog-box, .chip-row, .tab-list" : "");

  function captureFocusAndScroll() {
    const snap = { focus: null, scrolls: [] };
    const active = document.activeElement;
    if (active && root && root.contains(active) && active !== document.body) {
      const sel = active.dataset && active.dataset.protoId
        ? `[data-proto-id="${CSS.escape(active.dataset.protoId)}"]`
        : active.id
          ? `#${CSS.escape(active.id)}`
          : active.dataset && active.dataset.input
            ? `[data-input="${CSS.escape(active.dataset.input)}"]${active.dataset.field ? `[data-field="${CSS.escape(active.dataset.field)}"]` : ""}${active.dataset.slot ? `[data-slot="${CSS.escape(active.dataset.slot)}"]` : ""}`
            : null;
      if (sel) {
        snap.focus = {
          sel,
          start: typeof active.selectionStart === "number" ? active.selectionStart : null,
          end: typeof active.selectionEnd === "number" ? active.selectionEnd : null,
        };
      }
    }
    if (root) {
      const scrollers = root.querySelectorAll(scrollSelector);
      scrollers.forEach((el, idx) => {
        if (el.scrollTop > 0 || el.scrollLeft > 0) {
          const key = el.dataset && el.dataset.protoId
            ? `[data-proto-id="${CSS.escape(el.dataset.protoId)}"]`
            : `idx:${idx}`;
          snap.scrolls.push({ key, top: el.scrollTop, left: el.scrollLeft });
        }
      });
    }
    return snap;
  }

  function restoreFocusAndScroll(snap) {
    if (!root || !snap) return;
    if (snap.scrolls.length) {
      const scrollers = root.querySelectorAll(scrollSelector);
      for (const item of snap.scrolls) {
        const el = item.key.startsWith("idx:")
          ? scrollers[Number(item.key.slice(4))]
          : root.querySelector(item.key);
        if (el) {
          el.scrollTop = item.top;
          el.scrollLeft = item.left;
        }
      }
    }
    if (snap.focus) {
      const next = root.querySelector(snap.focus.sel);
      if (next && typeof next.focus === "function") {
        next.focus({ preventScroll: true });
        if (snap.focus.start !== null && typeof next.setSelectionRange === "function") {
          try { next.setSelectionRange(snap.focus.start, snap.focus.end ?? snap.focus.start); } catch (_) { /* ignore non-selectable input types */ }
        }
      }
    }
  }

  function renderCurrentView() {
    for (const d of domains) {
      const fn = d.views && d.views[S.view];
      if (typeof fn === "function") return fn(S, ctx);
    }
    const meta = VIEWS[S.view];
    return `<div class="view-layer" data-proto-id="view-${esc(S.view.toLowerCase())}">
      ${ui.header({ title: meta ? meta.label : S.view, view: S.view, id: `header-${S.view.toLowerCase()}` })}
      <div class="screen-scroll">${ui.emptyState({ icon: meta ? meta.icon : "grid", title: meta ? meta.label : S.view, detail: "Domain view pending." })}</div>
    </div>`;
  }

  function render() {
    grip = null;
    if (!P.nativeSuite || S.assistantDetent === "Bar" || resting?.view !== S.view) resting = undefined;
    if (S.assistantDetent !== "Bar") resting ??= restingScreen();
    const snap = captureFocusAndScroll();
    const previousAnswers = root.querySelectorAll("[data-screen-reply]").length;
    const previousSpeech = root.querySelector(".asst-voice-interim-group")?.textContent;
    const pack = THEME_PACKS.find((t) => t.id === S.themePack) || THEME_PACKS[0];
    document.documentElement.classList.toggle("dark", pack.dark);
    document.documentElement.dataset.theme = pack.dark ? "dark" : "light";
    document.documentElement.dataset.alphaTheme = pack.id;

    const sizeObj = TEXT_SIZES.find((t) => t.label === S.textSize) || TEXT_SIZES[1];
    document.documentElement.style.setProperty("--alpha-text-scale", String(sizeObj.scale));
    document.documentElement.style.setProperty("--alpha-own-text-scale", String(sizeObj.scale));

    const isComms = COMMS_VIEWS.has(S.view);
    const overlays = collectOverlays(S, ctx);
    const assistantHtml = askAlphaDrawn(S) ? renderSlot("assistant", S, ctx) : "";
    const drawerHtml = S.drawerOpen ? renderSlot("apps-drawer", S, ctx) : "";
    const commsStageHtml = isComms ? renderSlot("phone/stage", S, ctx) : "";

    root.innerHTML = `<div class="proto-stage">
      <nav class="proto-bar" aria-label="Prototype controls" data-proto-id="proto-toolbar">
        <span class="proto-bar-brand"><span class="proto-bar-mark">${ui.alphaMark()}</span>Alpha</span>
        <span class="proto-bar-sep"></span>
        <span class="proto-bar-group" data-proto-id="proto-page-links">
          ${PAGES.map(([href, label]) => `<a class="proto-pill${currentFile === href ? " active" : ""}" href="${href}${P.nativeSuite ? "?build=native" : ""}" data-proto-id="proto-link-${esc(href.replace(".html", ""))}">${esc(label)}</a>`).join("")}
        </span>
        <span class="proto-bar-sep"></span>
        <a class="proto-pill" data-proto-id="proto-build" href="${P.nativeSuite ? currentFile : "?build=native"}" aria-label="${P.nativeSuite ? "Switch to launcher prototype" : "Switch to native prototype"}">${P.nativeSuite ? "Native apps" : "Launcher"}</a>
        <label class="sr-only" for="proto-view-select">Jump to app</label>
        <select id="proto-view-select" class="proto-select" data-change="jump-view" data-proto-id="proto-view-select" aria-label="Jump to app">
          <option value="Home"${S.view === "Home" ? " selected" : ""}>App: Home</option>
          ${VIEW_ORDER.map((v) => `<option value="${esc(v)}"${S.view === v ? " selected" : ""}>App: ${esc(v)}</option>`).join("")}
        </select>
        <label class="sr-only" for="proto-scenario-select">State scenario</label>
        <select id="proto-scenario-select" class="proto-select" data-change="jump-scenario" data-proto-id="proto-scenario-select" aria-label="State scenario">
          ${SCENARIOS.map(([k, label]) => `<option value="${esc(k)}"${S.scenario === k ? " selected" : ""}>State: ${esc(label)}</option>`).join("")}
        </select>
        <label class="sr-only" for="proto-theme-select">Theme pack</label>
        <select id="proto-theme-select" class="proto-select" data-change="jump-theme" data-proto-id="proto-theme-select" aria-label="Theme pack">
          ${THEME_PACKS.map((t) => `<option value="${esc(t.id)}"${S.themePack === t.id ? " selected" : ""}>Theme: ${esc(t.label)}</option>`).join("")}
        </select>
        <label class="sr-only" for="proto-text-select">Text size</label>
        <select id="proto-text-select" class="proto-select" data-change="jump-text-size" data-proto-id="proto-text-select" aria-label="Text size">
          ${TEXT_SIZES.map((t) => `<option value="${esc(t.label)}"${S.textSize === t.label ? " selected" : ""}>Text: ${esc(t.label)}</option>`).join("")}
        </select>
        ${renderSlot("toolbar/extra", S, ctx)}
        <span class="proto-bar-spacer"></span>
        ${askAlphaDrawn(S) && (P.nativeSuite || S.view !== "Signal") && !S.confirmDialog && !S.sharePanel && !S.shadeOpen ? '<button type="button" class="proto-pill" data-act="asst-open-typing" data-proto-id="proto-ask-alpha">Ask Alpha</button>' : ""}
        <button type="button" class="proto-pill${S.shadeOpen ? " active" : ""}" data-act="shade-toggle" data-proto-id="proto-shade-toggle" aria-label="Toggle notification shade">
          ${ui.icon("bell", "ico-sm")} Shade
        </button>
      </nav>

      <div class="phone-frame" data-alpha-launcher="" data-alpha-view="${esc(S.view)}"${sizeObj.scale >= 1.5 ? ' data-alpha-title-row=""' : ""} style="font-size:${(sizeObj.scale * 100).toFixed(0)}%" data-proto-id="phone-frame">
        <main class="phone-main" data-proto-id="phone-main"${P.nativeSuite ? " data-native-suite" : ""}>
          ${commsStageHtml}
          ${renderCurrentView()}
          ${drawerHtml}
          ${assistantHtml}
          ${overlays.top ? `<div class="top-alerts-slot" data-proto-id="top-alerts-slot">${overlays.top}</div>` : ""}
          ${overlays.modal}
          ${overlays.notice}
          ${renderSharePanel(S)}
          ${renderConfirmDialog(S)}
          ${renderToastsAndKept(S)}
        </main>
      </div>
    </div>`;

    for (const control of storyControls) {
      const selector = control.dataset.protoId
        ? `[data-proto-id="${control.dataset.protoId}"]`
        : `[data-act="${control.dataset.act}"]`;
      for (const slot of root.querySelectorAll(selector)) {
        const live = control.cloneNode();
        for (const { name, value } of slot.attributes) {
          if ((name === "data-story" || name === "data-quint") && control.getAttribute(name) !== value) {
            throw new Error(`${selector} has a different ${name} from its prototype entrypoint`);
          }
          live.setAttribute(name, value);
        }
        live.append(...slot.childNodes);
        slot.replaceWith(live);
      }
    }
    restoreFocusAndScroll(snap);
    const transcript = root.querySelector(".assistant-transcript");
    const answers = transcript?.querySelectorAll("[data-screen-reply]");
    const speech = transcript?.querySelector(".asst-voice-interim-group");
    if (speech && speech.textContent !== previousSpeech) {
      transcript.scrollTop = transcript.scrollHeight;
    } else if (answers?.length > previousAnswers) {
      const answer = answers[answers.length - 1];
      transcript.scrollTop += answer.getBoundingClientRect().top - transcript.getBoundingClientRect().top;
    }
  }

  function runDomainAction(act, target, e) {
    for (const d of domains) {
      const fn = d.actions && d.actions[act];
      if (typeof fn === "function") {
        const res = fn(S, target, ctx, e);
        if (res !== false) render();
        return true;
      }
    }
    return false;
  }

  /* ============================================================================
     Event Delegation (click, hold/contextmenu, drag reorder, input, change, keydown)
     ============================================================================ */
  let holdState = null;
  let suppressNextClick = false;
  let dragState = null;
  let swipeState = null;

  function clearHold() {
    if (holdState && holdState.timer) clearTimeout(holdState.timer);
    holdState = null;
  }

  function clearDrag() {
    if (!dragState) return;
    const d = dragState;
    dragState = null;
    if (d.cell) {
      d.cell.style.removeProperty("transform");
      d.cell.removeAttribute("data-home-dragging");
    }
  }

  let grip = null;
  function releaseGrip() {
    const active = grip;
    grip = null;
    if (!active) return;
    const { panel } = active;
    const translate = panel.style.translate;
    panel.style.removeProperty("translate");
    if (translate && panel.isConnected && !matchMedia("(prefers-reduced-motion: reduce)").matches) {
      panel.animate([{ translate }, { translate: "none" }], { duration: 180, easing: "ease-out" });
    }
  }

  root.addEventListener("touchstart", (event) => {
    releaseGrip();
    const panel = event.target.closest('.modal-sheet[data-quint="sheetRelease"]');
    if (event.touches.length !== 1 || event.defaultPrevented || S.updateHolding || !panel || panel.scrollTop > 0 ||
        event.target.closest("a, button, input, select, textarea, label, [role=button], [role=switch], [contenteditable]")) return;
    const close = panel.querySelector(":scope > .modal-sheet-head > button[data-act]") || panel.parentElement;
    if (!close?.dataset.act || close.disabled) return;
    const finger = event.touches[0];
    const box = panel.getBoundingClientRect();
    const scale = panel.offsetHeight / box.height;
    const y = Math.round((finger.clientY - box.top) * scale);
    if (y < 0 || y >= 80) return;
    grip = { panel, close, scale, id: finger.identifier, startX: finger.clientX, startY: finger.clientY };
  }, { passive: true });

  function sheetPull(finger) {
    if (!finger || !grip || grip.id !== finger.identifier || S.updateHolding || !grip.panel.isConnected) return;
    const down = Math.round((finger.clientY - grip.startY) * grip.scale);
    if (down >= Math.abs(Math.round((finger.clientX - grip.startX) * grip.scale))) return down;
  }
  root.addEventListener("touchmove", (event) => {
    if (!grip) return;
    const down = sheetPull(event.touches.length === 1 && event.touches[0]);
    if (down === undefined || !event.cancelable || event.defaultPrevented) return releaseGrip();
    event.preventDefault();
    grip.panel.style.translate = `0 ${down}px`;
  }, { passive: false });
  root.addEventListener("touchcancel", releaseGrip);
  root.addEventListener("touchend", (event) => {
    if (!grip) return;
    const { close, panel } = grip;
    const down = sheetPull(event.touches.length === 0 && event.changedTouches[0]);
    const dismiss = !event.defaultPrevented && down >= 72 && panel.style.translate && close.isConnected;
    releaseGrip();
    if (dismiss) close.click();
  });

  root.addEventListener("pointerdown", (e) => {
    if (!e.isPrimary || e.button !== 0) return;
    clearHold();
    clearDrag();

    const dragTile = e.target.closest("[data-home-editing-tile]");
    if (dragTile) {
      const cell = dragTile.closest("[data-home-cell]");
      if (cell) {
        dragState = {
          id: dragTile.dataset.homeEditingTile,
          pointerId: e.pointerId,
          cell,
          x: e.clientX,
          y: e.clientY,
          moved: false,
        };
      }
      return;
    }

    const swipeEl = e.target.closest("[data-swipe-down-act], [data-swipe-up-act]");
    if (swipeEl) swipeState = { pointerId: e.pointerId, y: e.clientY, el: swipeEl };

    const holdEl = e.target.closest("[data-hold-act]");
    if (!holdEl || holdEl.disabled) return;
    const startX = e.clientX;
    const startY = e.clientY;
    const holdAct = holdEl.dataset.holdAct;
    const timer = setTimeout(() => {
      holdState = null;
      suppressNextClick = true;
      runDomainAction(holdAct, holdEl, e);
    }, 500);
    holdState = { pointerId: e.pointerId, x: startX, y: startY, timer };
  });

  root.addEventListener("pointermove", (e) => {
    if (holdState && holdState.pointerId === e.pointerId) {
      if (Math.hypot(e.clientX - holdState.x, e.clientY - holdState.y) > 10) clearHold();
    }
    if (dragState && dragState.pointerId === e.pointerId) {
      const dx = e.clientX - dragState.x;
      const dy = e.clientY - dragState.y;
      if (!dragState.moved) {
        if (Math.hypot(dx, dy) <= 10) return;
        dragState.moved = true;
        dragState.cell.setAttribute("data-home-dragging", "");
      }
      dragState.cell.style.transform = `translate3d(${dx}px, ${dy}px, 0)`;
    }
  });

  root.addEventListener("pointerup", (e) => {
    if (holdState && holdState.pointerId === e.pointerId) clearHold();
    if (swipeState && swipeState.pointerId === e.pointerId) {
      const { el, y } = swipeState;
      swipeState = null;
      const dy = e.clientY - y;
      const act = dy > 24 ? el.dataset.swipeDownAct : dy < -24 ? el.dataset.swipeUpAct : undefined;
      if (act) {
        suppressNextClick = true;
        runDomainAction(act, el, e);
      }
    }
    if (dragState && dragState.pointerId === e.pointerId) {
      const d = dragState;
      clearDrag();
      if (!d.moved) return;
      suppressNextClick = true;
      const grid = root.querySelector("[data-proto-id='home-tile-grid']");
      if (!grid) return;
      const targetCell = document.elementsFromPoint(e.clientX, e.clientY)
        .map((node) => node.closest("[data-home-cell]"))
        .find((cell) => cell && cell !== d.cell && grid.contains(cell));
      const onto = targetCell && targetCell.dataset.homeCell;
      if (onto && onto !== d.id) {
        const fakeEl = { dataset: { id: d.id, onto } };
        runDomainAction("home-tile-move", fakeEl, e);
      }
    }
  });

  root.addEventListener("pointercancel", () => { clearHold(); clearDrag(); swipeState = null; });

  root.addEventListener("contextmenu", (e) => {
    const holdEl = e.target.closest("[data-hold-act]");
    if (!holdEl || holdEl.disabled) return;
    e.preventDefault();
    clearHold();
    runDomainAction(holdEl.dataset.holdAct, holdEl, e);
  });

  root.addEventListener("click", (e) => {
    if (suppressNextClick) {
      suppressNextClick = false;
      e.preventDefault();
      e.stopPropagation();
      return;
    }
    const target = e.target.closest("[data-act]");
    if (!target) return;
    if (e.target.closest("[data-stop='1']") && !target.closest("[data-stop='1']")) return;

    const act = target.dataset.act;
    switch (act) {
      case "noop": return;
      case "nav": navTo(target.dataset.view); return;
      case "go-home": goHome(); return;
      case "back": goBack(); return;
      case "set-scenario": applyScenario(target.dataset.scenario); render(); return;
      case "set-theme": S.themePack = target.dataset.theme || "crisp-light"; render(); return;
      case "toggle-theme": S.themePack = S.themePack === "crisp-light" ? "ink-dark" : "crisp-light"; render(); return;
      case "set-text-size": S.textSize = target.dataset.size || "100%"; render(); return;
      case "shade-toggle": S.shadeOpen = !S.shadeOpen; render(); return;
      case "shade-open": S.shadeOpen = true; render(); return;
      case "shade-close": S.shadeOpen = false; render(); return;
      case "toast-msg": showToast(target.dataset.text || "Done"); return;
      case "toast-undo":
        if (S.toast && typeof S.toast.onUndo === "function") S.toast.onUndo();
        S.toast = null;
        render();
        return;
      case "kept-notice-dismiss":
        dismissKeptNotice(target.dataset.id);
        return;
      case "kept-notice-action": {
        const item = S.keptNotices.find((n) => n.id === target.dataset.id);
        if (item && typeof item.onAction === "function") item.onAction();
        dismissKeptNotice(target.dataset.id);
        return;
      }
      case "shell-confirm-cancel":
        if (S.confirmDialog && typeof S.confirmDialog.onCancel === "function") S.confirmDialog.onCancel();
        S.confirmDialog = null;
        render();
        return;
      case "shell-confirm-ok": {
        const review = S.confirmDialog;
        S.confirmDialog = null;
        if (review?.id === "screen-review") render();
        if (typeof review?.onConfirm === "function") review.onConfirm();
        render();
        return;
      }
      case "shell-share-close":
        S.sharePanel = null;
        render();
        return;
      case "shell-share-pick":
        S.sharePanel = null;
        showToast(target.dataset.dest === "copy" ? "Copied to clipboard" : `Shared to ${target.dataset.label || "app"}`);
        return;
      default:
        break;
    }

    runDomainAction(act, target, e);
  });

  root.addEventListener("input", (e) => {
    const t = e.target;
    const key = t.dataset && t.dataset.input;
    if (!key) return;
    for (const d of domains) {
      const fn = d.inputs && d.inputs[key];
      if (typeof fn === "function") {
        const res = fn(S, t, ctx, e);
        if (res !== false) render();
        return;
      }
    }
  });

  root.addEventListener("change", (e) => {
    const t = e.target;
    const key = t.dataset && t.dataset.change;
    if (!key) return;
    if (key === "jump-view") { navTo(t.value); return; }
    if (key === "jump-scenario") {
      applyScenario(t.value);
      render();
      root.querySelector(".asst-voice-interim-group")?.scrollIntoView({ block: "nearest" });
      return;
    }
    if (key === "jump-theme") { S.themePack = t.value; render(); return; }
    if (key === "jump-text-size") { S.textSize = t.value; render(); return; }
    for (const d of domains) {
      const fn = d.changes && d.changes[key];
      if (typeof fn === "function") {
        const res = fn(S, t, ctx, e);
        if (res !== false) render();
        return;
      }
    }
  });

  root.addEventListener("keydown", (e) => {
    const editTile = e.target.closest && e.target.closest("[data-home-editing-tile]");
    if (editTile) {
      const tileId = editTile.dataset.homeEditingTile;
      if (e.key === "ArrowLeft" || e.key === "ArrowUp") {
        e.preventDefault();
        runDomainAction("home-tile-step", { dataset: { id: tileId, delta: "-1" } }, e);
        return;
      }
      if (e.key === "ArrowRight" || e.key === "ArrowDown") {
        e.preventDefault();
        runDomainAction("home-tile-step", { dataset: { id: tileId, delta: "1" } }, e);
        return;
      }
      if (e.key === "Delete" || e.key === "Backspace") {
        e.preventDefault();
        runDomainAction("home-tile-remove", { dataset: { tile: tileId } }, e);
        return;
      }
    }
    if (e.key === "Enter" && !e.shiftKey && e.target.dataset && e.target.dataset.enter) {
      const act = e.target.dataset.enter;
      if (runDomainAction(act, e.target, e)) e.preventDefault();
    }
  });

  window.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      if (S.updateHolding) return;
      goBack();
    }
  });

  window.addEventListener("hashchange", () => {
    applyHashOrInitial(window.location.hash);
    render();
  });

  setInterval(() => {
    let dirty = false;
    for (const d of domains) {
      if (typeof d.tick === "function" && d.tick(S, ctx) === true) dirty = true;
    }
    if (dirty && !grip?.panel.isConnected) render();
  }, 1000);

  if (config.initialHash) applyHashOrInitial(config.initialHash);
  if (window.location.hash) applyHashOrInitial(window.location.hash);
  render();
}

Object.assign(P, {
  VIEW_ORDER,
  DEFAULT_HOME_TILES,
  HOME_ORDER,
  BADGE_VIEWS,
  COMMS_VIEWS,
  NO_LAUNCHER_BACK,
  VIEWS,
  INSTALLED_APPS,
  THEME_PACKS,
  TEXT_SIZES,
  PAGES,
  SCENARIOS,
  ROUTE_MAP,
  MAX_TRAIL,
  drawsAppBack,
  askAlphaDrawn,
  registerDomain,
  ui,
  bootPrototype,
});
})();
