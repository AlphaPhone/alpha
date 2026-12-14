(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc } = ui;

/** Exact 11-card canonical order from spec/app/home/cards.md */
const CARD_ORDER = [
  "TimerCard",
  "AgendaCard",
  "MessagesCard",
  "PhoneCard",
  "WorkflowsCard",
  "MailCard",
  "TelegramCard",
  "SlackCard",
  "SignalCard",
  "BriefOfToday",
  "AlarmCard",
];

/** Extra profile/locked metadata for installed Android apps shown in AppsDrawer */
const DRAWER_INSTALLED_APPS = [
  { id: "app:firefox", label: "Firefox", packageName: "org.mozilla.firefox", icon: "browser", version: "134.0" },
  { id: "app:spotify", label: "Spotify", packageName: "com.spotify.music", icon: "volume", version: "9.0.14" },
  { id: "app:protonpass", label: "Proton Pass", packageName: "proton.android.pass", icon: "key", version: "1.28.2" },
  { id: "app:obsidian", label: "Obsidian", packageName: "md.obsidian", icon: "notes", profile: "Work", version: "1.7.7" },
  { id: "app:authenticator", label: "Authenticator", packageName: "com.auth.totp", icon: "shieldCheck", profile: "Private", locked: true, version: "4.2.0" },
  { id: "app:signal-clone", label: "Signal (Second)", packageName: "org.thoughtcrime.securesms", icon: "signal", profile: "Clone", version: "7.28.1" },
];

function defaultBadges() {
  return {
    Phone: { dot: true, said: "Unheard voicemail" },
    Messages: { count: 2, said: "2 unread" },
    Inbox: { count: 3, said: "3 unread" },
    Telegram: { count: 2, said: "2 unread" },
    Slack: { count: 4, said: "4 unread" },
    Signal: { count: 1, said: "1 unread" },
  };
}

function tileMeta(tileId) {
  if (tileId.startsWith("view:")) {
    const viewId = tileId.slice(5);
    const v = P.VIEWS[viewId];
    if (!v) return null;
    return {
      tileId,
      kind: "view",
      viewId,
      label: v.label,
      icon: v.icon,
      profile: null,
      locked: false,
    };
  }
  const app = DRAWER_INSTALLED_APPS.find((a) => a.id === tileId)
    || P.INSTALLED_APPS.find((a) => a.id === tileId);
  if (!app) return null;
  return {
    tileId,
    kind: "app",
    appId: app.id,
    label: app.label,
    icon: app.icon || "grid",
    packageName: app.packageName,
    profile: app.profile || null,
    locked: Boolean(app.locked),
    version: app.version || "1.0",
  };
}

/** Alpha's own apps admitted on Home (spec/app/home/tiles.md homeOrder; never Contacts) that are not currently pinned */
function hiddenOwnApps(S) {
  const pinned = new Set(S.home.tiles || []);
  return P.HOME_ORDER
    .map((v) => `view:${v}`)
    .filter((id) => !pinned.has(id))
    .map((id) => tileMeta(id))
    .filter(Boolean);
}

// spec/app/home/cards.md, "Story: See my running timer first"
function clockWidget(S) {
  const clock = S.clk;
  const timer = S.account?.signedIn && clock?.timers.find(t => t.status === "Running" || t.status === "Ringing");
  const alarm = S.account?.signedIn && clock?.alarms.find(a => a.enabled);
  const pad = value => String(value).padStart(2, "0");
  let title = alarm ? `Next alarm ${alarm.hour}:${pad(alarm.minute)} ${alarm.ampm}` : S.account?.signedIn ? "No alarms" : "Open Clock";
  if (timer) {
    const seconds = timer.remainSec;
    title = timer.status === "Ringing" ? "Time's up"
      : seconds >= 3600 ? `${Math.floor(seconds / 3600)}h ${pad(Math.floor(seconds / 60) % 60)}m left`
      : seconds >= 60 ? `${Math.floor(seconds / 60)}m ${pad(seconds % 60)}s left` : `${seconds}s left`;
  }
  return ui.homeCard({
    id: "home-widget-clock", iconLabel: "Clock", iconHtml: ui.icon("clock", "home-card-ico"),
    act: "nav", attrs: { "data-view": "Clock", "data-state": timer ? timer.status : alarm ? "Alarm" : "Idle" },
    body: ui.homeCardLines({ lines: [{ title, detail: timer ? timer.label || "Timer" : "" }] }),
  });
}

// spec/app/home/cards.md, "Story: Open my day from a card"
function commsWidget(S) {
  const ready = S.account?.signedIn && !["empty", "loading", "offline", "signed-out"].includes(S.scenario);
  const { tg, sl } = S.messaging;
  const sources = ready ? [
    ["Telegram", tg.phase === "Ready" && tg.chats.filter(c => c.kind !== "saved")],
    ["Signal", S.signal?.stage === "authenticated" && S.signal.chats.filter(c => c.requestState === "accepted")],
    ["Slack", sl.phase === "Ready" && sl.workspaces.flatMap(w => w.channels)],
  ] : [];
  const sms = ready ? S.comms.smsThreads.filter(t => t.unread).length : 0;
  let count = sms;
  let headline = "";
  let named = "";
  let namedCount = 0;
  for (const [app, rows] of sources) {
    if (!rows) continue;
    const unread = rows.filter(r => r.unread > 0 && !r.muted && !r.archived);
    const total = unread.reduce((n, r) => n + r.unread, 0);
    count += total;
    const row = unread.find(r => r.title || r.name);
    if (row && !headline) {
      headline = `${app}: ${row.title || (row.kind === "channel" ? "#" : "") + row.name}`;
      named = app;
      namedCount = total;
    }
  }
  const view = named && namedCount === count ? named : "Messages";
  const complete = ready && sources.every(([, rows]) => rows);
  const title = headline || (count ? `${count} unread` : complete ? "All caught up" : "Open messages");
  return ui.homeCard({
    id: "home-widget-comms", iconLabel: `Open ${view}, ${count} unread`, count,
    act: "nav", attrs: { "data-view": view }, iconHtml: ui.icon("messages", "home-card-ico"),
    body: ui.homeCardLines({ lines: [{ title, detail: ready ? complete ? "Live" : "Partial" : "Unavailable" }] }),
  });
}

function nativeTileReply(S, text) {
  if (!P.nativeSuite || S.view !== "Home" || S.home.editing || S.shadeOpen || S.home.drawerMenuId || S.home.drawerAppInfoId) return;
  const match = /^(put|add|move|remove) (?:my |the )?([\p{L}\p{N} ]{1,80}?)(?: tile)?(?: to (?:the )?(first|last) (?:spot|place|position))? (?:on|to|from) (?:my |the )?home(?: screen)?[.!]?$/iu.exec(text);
  if (!match || /\b(and|then|instead|unless|without)\b/iu.test(match[2])) return;
  const app = P.VIEW_ORDER.find(id => P.VIEWS[id].label.toLowerCase() === match[2].toLowerCase());
  if (!app && !/\b(tile|home screen)\b/iu.test(text)) return;
  const name = app ? P.VIEWS[app].label : "the app icon";
  const verb = match[1].toLowerCase();
  const canSee = S.sys?.privacy?.seeScreen;
  const open = canSee && S.drawerOpen ? "" : canSee && S.home.options ? "Tap Apps list. " : "Swipe up from Home for the Apps list. ";
  const answer = verb === "move" ? `On Home, long press ${name} and drag it to the ${match[3] || "desired"} spot.`
    : verb === "remove" ? `On Home, long press ${name} and drag it to Remove. The app stays installed.`
    : `${open}Long press ${name} and drag it to an empty spot on Home.`;
  return { text: answer, screen: true };
}

function renderHomeCards(S, ctx) {
  if (S.scenario === "loading") {
    return `<section class="home-cards-row" aria-label="Your day" data-proto-id="home-cards-row-loading">
      ${[0, 1].map((i) => `<div class="home-card-skeleton" data-proto-id="home-card-skeleton-${i}">
        <span class="skeleton home-card-skel-icon"></span>
        <span class="home-card-skel-lines">
          <span class="skeleton" style="width:72%;height:0.9375rem"></span>
          <span class="skeleton" style="width:52%;height:0.75rem"></span>
        </span>
      </div>`).join("")}
    </section>`;
  }

  let timerActive = false;
  const rendered = [];

  for (const cardName of CARD_ORDER) {
    // spec/app/home/cards.md lawATimerIsTheFirstCard: when TimerCard is shown, AlarmCard is omitted
    if (cardName === "AlarmCard" && timerActive) continue;
    const html = ctx.slot(`home/card:${cardName}`);
    if (html && html.trim()) {
      if (cardName === "TimerCard") timerActive = true;
      rendered.push(html);
    }
  }

  if (rendered.length === 0) return "";

  return `<section class="home-cards-row" aria-label="Your day" data-proto-id="home-cards-row">
    ${rendered.join("")}
  </section>`;
}

/**
 * spec/app/home/tiles.md & packages/ui/src/components/AppTile.tsx:
 * Only Phone, Messages, Inbox, Telegram, Slack and Signal carry a badge dot when something waits,
 * never while Home is being edited.
 */
function tileBadgeText(S, meta) {
  if (S.home.editing) return "";
  if (meta.kind !== "view" || !P.BADGE_VIEWS.has(meta.viewId)) return "";
  const b = S.badges && S.badges[meta.viewId];
  if (!b) return "";
  if (typeof b.count === "number" && b.count > 0) return b.said || `${b.count} waiting`;
  if (b.dot) return b.said || "Waiting";
  return "";
}

function renderHomeTile(S, tileId) {
  const meta = tileMeta(tileId);
  if (!meta) return "";
  const slug = tileId.replace(/[^a-z0-9]+/gi, "-").toLowerCase();
  const badgeText = tileBadgeText(S, meta);
  const editing = Boolean(S.home.editing);

  const openAct = meta.kind === "view" ? "nav" : "home-open-installed";
  const openAttrs = meta.kind === "view"
    ? `data-view="${esc(meta.viewId)}"`
    : `data-app-id="${esc(meta.appId)}"`;

  const selected = P.nativeSuite && editing && S.home.selectedTile;
  const buttonAttrs = selected && selected !== tileId
    ? `data-act="home-tile-move" data-id="${esc(selected)}" data-onto="${esc(tileId)}" aria-label="Place ${esc(tileMeta(selected).label)} at ${esc(meta.label)}"`
    : editing
    ? `data-home-editing-tile="${esc(tileId)}" aria-keyshortcuts="ArrowLeft ArrowRight ArrowUp ArrowDown Delete"`
    : `data-act="${openAct}" ${openAttrs} data-hold-act="home-edit-start" data-home-tile="${esc(tileId)}"`;

  return `<div class="home-tile-cell" data-home-cell="${esc(tileId)}" data-proto-id="home-tile-${esc(slug)}">
    <div class="home-tile-inner">
      <button type="button" class="home-tile-btn${editing ? " editing" : ""}" ${buttonAttrs} data-proto-id="home-tile-btn-${esc(slug)}">
        <span class="home-tile-surface" aria-hidden="true">
          <span class="home-tile-glyph">${ui.icon(meta.icon, "home-tile-ico")}</span>
          ${badgeText ? `<span class="home-tile-dot" data-proto-id="home-badge-${esc(meta.viewId.toLowerCase())}"></span>` : ""}
        </span>
        <span class="home-tile-label">${esc(meta.label)}</span>
        ${badgeText ? `<span class="sr-only">${esc(badgeText)}</span>` : ""}
      </button>
      ${editing && !P.nativeSuite ? `<button type="button" class="home-tile-remove-btn" data-act="home-tile-remove" data-tile="${esc(tileId)}" aria-label="Remove ${esc(meta.label)}" data-proto-id="home-tile-remove-${esc(slug)}">
        <span class="home-tile-remove-circle" aria-hidden="true">${ui.icon("minus", "home-tile-remove-ico")}</span>
      </button>` : ""}
    </div>
  </div>`;
}

/** Matches packages/ui/src/components/home/AddToHomeSheet.tsx 1:1 */
function renderAddToHomeSheet(S) {
  if (!S.home.addSheetOpen) return "";
  const available = hiddenOwnApps(S);
  if (available.length === 0) return "";

  const rows = available.map((m) => {
    const slug = m.tileId.replace(/[^a-z0-9]+/gi, "-").toLowerCase();
    return `<button type="button" class="home-add-row" data-act="home-tile-add" data-tile="${esc(m.tileId)}" data-proto-id="home-add-${esc(slug)}">
      <span class="home-add-row-icon" aria-hidden="true">${ui.icon(m.icon, "home-add-ico")}</span>
      <span class="home-add-row-label">${esc(m.label)}</span>
    </button>`;
  }).join("");

  return `<div class="modal-scrim home-add-scrim" data-act="home-add-close" data-proto-id="home-add-sheet-scrim">
    <div class="modal-sheet home-add-sheet" role="dialog" aria-modal="true" aria-label="Add to Home" data-stop="1" data-proto-id="home-add-sheet">
      <div class="home-add-sheet-head">
        <h2>Add to Home</h2>
        ${ui.iconBtn({ icon: "x", ariaLabel: "Close Add to Home", act: "home-add-close", id: "home-add-sheet-close" })}
      </div>
      <div class="home-add-sheet-list" data-proto-id="home-add-own-list">
        ${rows}
      </div>
    </div>
  </div>`;
}

function planNoticeFor(S) {
  if (!S.account?.signedIn || S.scenario === "signed-out" || S.scenario === "loading") return null;
  const standing = S.scenario === "offline" ? "OfflineGrace" : S.account.billing?.standing;
  if (standing === "OfflineGrace") return "KeptOffline";
  return standing === "NoPlan" || standing === "BillingNeeded" ? "NeedsPlan" : null;
}

/** Matches packages/ui/src/components/home/HomeScreen.tsx & HomeEditBar.tsx 1:1 */
function renderHomeView(S, ctx) {
  const notice = planNoticeFor(S);
  const bareHome = !P.nativeSuite && S.view === "Home" && !S.home.editing && !S.drawerOpen
    && !S.home.addSheetOpen && S.assistantDetent === "Bar" && !S.confirmDialog && !S.shadeOpen
    && !S.sharePanel && !S.account.sheetOpen;
  const showPlan = bareHome && notice && S.account.billing?.dismissed !== notice;
  const cardsHtml = P.nativeSuite
    ? S.home.editing ? "" : `<section class="home-native-widgets" aria-label="Widgets" data-proto-id="home-native-widgets">
        ${clockWidget(S)}${commsWidget(S)}
      </section>`
    : renderHomeCards(S, ctx);
  const tiles = S.home.tiles || [];
  const editing = Boolean(S.home.editing);
  const canAdd = hiddenOwnApps(S).length > 0 && !S.home.addSheetOpen;
  const selected = P.nativeSuite && editing && S.home.selectedTile && tileMeta(S.home.selectedTile);
  const removing = selected && tiles.includes(selected.tileId);

  return `<div class="view-layer home-view" data-proto-id="view-home">
    <div class="screen-scroll home-scroll" data-proto-id="home-scroll">
      <div class="home-top-spacer">
        <h1 class="sr-only">Home</h1>
        ${P.nativeSuite && !editing ? ui.button({ label: "Home options", variant: "ghost", act: "home-options", attrs: { "aria-haspopup": "menu", "aria-expanded": String(Boolean(S.home.options)) }, id: "home-options" }) : ""}
        ${P.nativeSuite && S.home.options && !editing ? `<div role="menu" aria-label="Home options" data-native-title="Launcher" data-proto-id="home-options-menu">
          ${ui.button({ label: "Apps list", act: "home-drawer-open", attrs: { ...ui.native("Apps list"), role: "menuitem" }, id: "home-apps-list" })}
        </div>` : ""}
      </div>
      ${selected ? `<div class="home-edit-bar" role="toolbar" aria-label="Place ${esc(selected.label)}" data-proto-id="home-placement-bar">
        <div class="home-edit-bar-row">
          ${ui.button({ label: "Cancel", variant: "ghost", act: "home-edit-done", id: "home-placement-cancel" })}
          ${ui.button({ label: `${removing ? "Remove" : "Place"} ${selected.label}`, variant: "secondary",
            act: removing ? "home-tile-remove" : "home-tile-add", attrs: { "data-tile": selected.tileId }, id: "home-placement" })}
        </div>
      </div>` : editing ? `<div class="home-edit-bar" role="toolbar" aria-label="Edit Home" data-proto-id="home-edit-bar">
        <div class="home-edit-bar-row">
          <button type="button" class="icon-btn secondary home-edit-add" data-act="home-add-open" aria-label="Add to Home" aria-haspopup="dialog"${canAdd ? "" : " disabled"} data-proto-id="home-edit-add-btn">
            ${ui.icon("plus")}
          </button>
          <button type="button" class="home-edit-done-btn" data-act="home-edit-done" data-proto-id="home-edit-done-btn">Done</button>
        </div>
      </div>` : ""}
      ${showPlan ? `<div role="status" class="home-plan-notice">
        <span>${notice === "NeedsPlan" ? "Cloud AI is off. Choose a plan in Account." : "You’re offline. Alpha is using your last verified plan."}</span>
        ${ui.button({ label: "Dismiss", variant: "ghost", act: "home-dismiss-plan", attrs: {
          "aria-label": "Dismiss plan notice", "data-quint": "dismissHomeNotice",
          "data-story": 'spec/app/account/plan.md, "Story: Be told on Home when AI is off"',
        } })}
      </div>` : ""}
      ${!editing && S.sys?.update?.field === "eligible" ? ui.button({ label: "Enable system updates", variant: "secondary", act: "sys-field-update", id: "home-field-update" }) : ""}
      ${cardsHtml}
      <div aria-hidden="true" class="home-cards-gap"></div>
      <nav class="home-grid" aria-label="Apps on Home" data-proto-id="home-tile-grid">
        ${tiles.map((t) => renderHomeTile(S, t)).join("")}
      </nav>
      ${bareHome && tiles.length === 0 && S.scenario !== "loading" ? ui.button({
        label: "Edit Home", variant: "secondary", act: "home-edit-start", id: "home-edit-empty", cls: "home-edit-empty",
        attrs: { "data-hold-act": "home-edit-start", "data-quint": "beginEditing", "data-story": 'spec/app/home/index.md, "Story: Edit Home"' },
      }) : ""}
      <div aria-hidden="true" class="home-flex-spacer"></div>
    </div>
    ${renderAddToHomeSheet(S)}
  </div>`;
}

/** Matches packages/ui/src/components/home/AppsDrawer.tsx & HomeAppMenu.tsx 1:1 */
function renderAppsDrawer(S) {
  const q = (S.home.drawerQuery || "").trim().toLowerCase();
  const pinned = new Set(S.home.tiles || []);
  const status = S.home.drawerStatus || "ready";

  // spec/app/home/index.md: Apps lists Alpha's own apps that are not on Home (drawerViews) + installed Android apps
  const own = P.nativeSuite ? P.VIEW_ORDER.map(id => tileMeta(`view:${id}`)) : hiddenOwnApps(S);
  const ownApps = own.map((m) => ({
    id: m.tileId,
    kind: "view",
    viewId: m.viewId,
    label: m.label,
    icon: m.icon,
    onHome: pinned.has(m.tileId),
    profile: null,
    locked: false,
    packageName: "",
    version: "Built-in",
  }));

  const installedApps = DRAWER_INSTALLED_APPS.map((a) => ({
    id: a.id,
    kind: "app",
    appId: a.id,
    label: a.label,
    icon: a.icon,
    onHome: pinned.has(a.id),
    profile: a.profile || null,
    locked: Boolean(a.locked),
    packageName: a.packageName,
    version: a.version || "1.0",
  }));

  const allEntries = [...ownApps, ...installedApps];
  const entries = allEntries
    .map((app) => {
      const name = app.label.toLowerCase();
      const pkg = (app.packageName || "").toLowerCase();
      const rank = !q ? 0 : name.startsWith(q) ? 0 : name.includes(q) ? 1 : pkg.includes(q) ? 2 : -1;
      return { app, rank };
    })
    .filter((x) => x.rank >= 0)
    .sort((a, b) => a.rank - b.rank || a.app.label.localeCompare(b.app.label));

  const renderDrawerTile = (entry) => {
    const slug = entry.id.replace(/[^a-z0-9]+/gi, "-").toLowerCase();
    const detail = entry.profile ? (entry.locked ? `${entry.profile} · locked` : entry.profile) : "";
    const openAct = entry.kind === "view" ? "nav" : "home-open-installed";
    const openAttrs = entry.kind === "view"
      ? `data-view="${esc(entry.viewId)}"`
      : `data-app-id="${esc(entry.appId)}"`;
    const menuOpen = S.home.drawerMenuId === entry.id;
    const holdAttrs = P.nativeSuite && !entry.locked
      ? `data-hold-act="home-edit-start" data-home-tile="${esc(entry.id)}"`
      : entry.kind === "app" && !P.nativeSuite
      ? `data-hold-act="home-drawer-menu" data-entry-id="${esc(entry.id)}" aria-haspopup="menu" aria-expanded="${menuOpen}"`
      : "";

    return `<div class="drawer-tile-cell" data-launcher-app="${esc(entry.id)}" data-proto-id="drawer-app-${esc(slug)}">
      <button type="button" class="drawer-tile-btn" data-act="${openAct}" ${openAttrs} ${holdAttrs} data-proto-id="drawer-open-${esc(slug)}">
        <span class="drawer-tile-surface" aria-hidden="true">${ui.icon(entry.icon, "drawer-tile-ico")}</span>
        <span class="sr-only">Open </span>
        <span class="drawer-tile-label">${esc(entry.label)}</span>
        ${detail ? `<span class="drawer-tile-detail">${esc(detail)}</span>` : ""}
      </button>
      ${menuOpen ? `<div class="drawer-floating-menu" role="menu" aria-label="${esc(entry.label)}" data-stop="1" data-proto-id="drawer-menu-${esc(slug)}">
        <button type="button" class="drawer-menu-item" role="menuitem" data-act="home-drawer-add-tile" data-tile="${esc(entry.id)}"${entry.onHome ? " disabled" : ""} data-proto-id="drawer-menu-add-${esc(slug)}">
          ${ui.icon("plus", "ico-sm")}<span>${entry.onHome ? "On Home" : "Add to Home"}</span>
        </button>
        <button type="button" class="drawer-menu-item" role="menuitem" data-act="home-drawer-app-info" data-entry-id="${esc(entry.id)}" data-proto-id="drawer-menu-info-${esc(slug)}">
          ${ui.icon("info", "ico-sm")}<span>App info</span>
        </button>
      </div>` : ""}
    </div>`;
  };

  let bodyHtml = "";
  if (status === "reading") {
    bodyHtml = `<div class="apps-drawer-grid" aria-busy="true" data-proto-id="drawer-loading">
      ${Array.from({ length: 8 }, (_, i) => `<div class="drawer-tile-cell" data-proto-id="drawer-skel-${i}">
        <span class="skeleton" style="width:3.5rem;height:3.5rem;border-radius:var(--radius-drawer-icon)"></span>
        <span class="skeleton" style="width:2.75rem;height:0.6875rem;margin-top:0.5rem"></span>
      </div>`).join("")}
    </div>`;
  } else if (status === "failed") {
    bodyHtml = `<div class="apps-drawer-empty" data-proto-id="drawer-error">
      <p role="status">Apps could not be read.</p>
      <button type="button" class="btn btn-secondary apps-drawer-retry" data-act="home-drawer-retry" data-proto-id="drawer-retry-btn">Try again</button>
    </div>`;
  } else if (entries.length === 0) {
    bodyHtml = `<div class="apps-drawer-empty" data-proto-id="drawer-empty">
      <p role="status">No apps</p>
    </div>`;
  } else {
    bodyHtml = `<div class="apps-drawer-grid" data-alpha-apps-grid="" data-proto-id="drawer-apps-grid">
      ${entries.map(({ app }) => renderDrawerTile(app)).join("")}
    </div>`;
  }

  let infoDialogHtml = "";
  if (S.home.drawerAppInfoId) {
    const target = allEntries.find((e) => e.id === S.home.drawerAppInfoId);
    if (target) {
      infoDialogHtml = ui.dialog({
        id: "drawer-app-info-dialog",
        title: target.label,
        description: `${target.packageName || "Built-in"} · ${target.version}${target.profile ? ` · ${target.profile} profile` : ""}`,
        scrimAct: "home-drawer-info-close",
        body: ui.listGroup({
          rows: [
            ui.listRow({ title: "Status", trailing: target.locked ? "Locked" : "Available", id: "drawer-info-status" }),
            ui.listRow({ title: "Home screen", trailing: target.onHome ? "On Home" : "Not on Home", id: "drawer-info-home" }),
          ],
          id: "drawer-info-rows",
        }),
        actions: [
          ui.button({ label: "Privacy", variant: "secondary", act: "home-drawer-info-privacy", id: "drawer-info-privacy" }),
          ui.button({ label: "Done", variant: "primary", act: "home-drawer-info-close", id: "drawer-info-done" }),
        ].join(""),
      });
    }
  }

  return `<section class="apps-drawer-layer" role="dialog" aria-modal="true" aria-label="Apps" data-alpha-apps-drawer="" data-proto-id="apps-drawer">
    <header class="apps-drawer-header">
      <h1 class="display-font">Apps</h1>
      ${ui.iconBtn({ icon: "x", ariaLabel: "Close apps", act: "home-drawer-close", id: "drawer-close-btn" })}
    </header>
    <div class="apps-drawer-search-wrap">
      <span class="apps-drawer-search-ico" aria-hidden="true">${ui.icon("search", "ico-sm")}</span>
      <input type="search" class="apps-drawer-search-input" placeholder="Search apps" autocomplete="off" enterkeyhint="search" value="${esc(S.home.drawerQuery || "")}" data-input="home-drawer-search"${P.nativeSuite && !S.home.drawerMenuId && !S.home.drawerAppInfoId ? ' data-native-control="Search apps" data-native-title="Launcher"' : ""} data-proto-id="drawer-search-input" aria-label="Search apps" />
    </div>
    <div class="screen-scroll apps-drawer-scroll" data-proto-id="drawer-scroll">
      ${bodyHtml}
    </div>
    ${S.home.drawerMenuId ? `<div class="drawer-menu-dismiss" data-act="home-drawer-menu-close" aria-hidden="true"></div>` : ""}
    ${infoDialogHtml}
  </section>`;
}

function moveTile(tiles, id, onto, behind) {
  if (!id || !onto || id === onto) return tiles;
  const fromIdx = tiles.indexOf(id);
  const toIdx = tiles.indexOf(onto);
  if (fromIdx < 0 || toIdx < 0) return tiles;
  const after = behind !== undefined ? behind : toIdx > fromIdx;
  const result = [];
  for (const t of tiles) {
    if (t === id) continue;
    if (t === onto) {
      if (after) result.push(t, id);
      else result.push(id, t);
    } else {
      result.push(t);
    }
  }
  return result;
}

P.registerDomain("home", {
  state: () => ({
    badges: defaultBadges(),
    home: {
      tiles: [...P.DEFAULT_HOME_TILES],
      editing: false,
      addSheetOpen: false,
      drawerQuery: "",
      drawerStatus: "ready",
      drawerMenuId: null,
      drawerAppInfoId: null,
    },
  }),

  views: {
    Home: (S, ctx) => renderHomeView(S, ctx),
  },

  slots: {
    "apps-drawer": (S) => renderAppsDrawer(S),
  },

  actions: {
    "home-dismiss-plan": (S) => { if (S.account?.billing) S.account.billing.dismissed = planNoticeFor(S); },
    "home-options": (S) => { S.home.options = !S.home.options; },
    "home-drawer-open": (S) => {
      S.home.options = false;
      S.drawerOpen = true;
      S.home.drawerMenuId = null;
    },
    "home-drawer-close": (S) => {
      S.drawerOpen = false;
      S.home.drawerQuery = "";
      S.home.drawerMenuId = null;
      S.home.drawerAppInfoId = null;
    },
    "home-drawer-retry": (S) => {
      S.home.drawerStatus = "ready";
    },
    "home-drawer-menu": (S, el) => {
      const id = el.dataset.entryId;
      S.home.drawerMenuId = S.home.drawerMenuId === id ? null : id;
    },
    "home-drawer-menu-close": (S) => {
      S.home.drawerMenuId = null;
    },
    "home-drawer-add-tile": (S, el) => {
      const tile = el.dataset.tile;
      if (tile && !S.home.tiles.includes(tile)) {
        if (tile.startsWith("view:") && !P.HOME_ORDER.includes(tile.slice(5))) return;
        S.home.tiles = [...S.home.tiles, tile];
      }
      S.home.drawerMenuId = null;
    },
    "home-drawer-app-info": (S, el) => {
      S.home.drawerAppInfoId = el.dataset.entryId || null;
      S.home.drawerMenuId = null;
    },
    "home-drawer-info-close": (S) => {
      S.home.drawerAppInfoId = null;
    },
    "home-drawer-info-privacy": (S, _el, ctx) => {
      S.home.drawerAppInfoId = null;
      S.drawerOpen = false;
      ctx.navTo("Settings", { settingsPage: "Privacy" });
    },
    "home-open-installed": (S, el, ctx) => {
      const appId = el.dataset.appId;
      const app = DRAWER_INSTALLED_APPS.find((a) => a.id === appId);
      if (!app) return;
      if (app.locked) {
        ctx.showToast(`Couldn't open ${app.label}. Its profile is locked.`);
        return;
      }
      S.drawerOpen = false;
      ctx.showToast(`Opened ${app.label}`);
    },
    "home-edit-start": (S, el) => {
      if (P.nativeSuite) {
        const tile = el.dataset.homeTile;
        const target = tile && tileMeta(tile);
        if (!target || target.locked) return;
        S.home.selectedTile = tile;
        S.home.options = false;
        S.home.drawerQuery = "";
      }
      S.home.editing = true;
      S.home.addSheetOpen = false;
      S.drawerOpen = false;
    },
    "home-edit-done": (S) => {
      S.home.editing = false;
      S.home.addSheetOpen = false;
    },
    "home-add-open": (S) => {
      if (hiddenOwnApps(S).length === 0) return;
      S.home.addSheetOpen = true;
    },
    "home-add-close": (S) => {
      S.home.addSheetOpen = false;
    },
    "home-tile-add": (S, el) => {
      const tile = el.dataset.tile;
      if (!tile || S.home.tiles.includes(tile)) return;
      if (P.nativeSuite) {
        if (!S.home.editing || tile !== S.home.selectedTile) return;
        S.home.editing = false;
      } else if (tile.startsWith("view:") && !P.HOME_ORDER.includes(tile.slice(5))) return;
      S.home.tiles = [...S.home.tiles, tile];
      // spec/app/home/index.md lawAddToHomeClosesWhenNothingIsLeft
      if (hiddenOwnApps(S).length === 0) {
        S.home.addSheetOpen = false;
      }
    },
    "home-tile-remove": (S, el) => {
      const tile = el.dataset.tile;
      if (!tile) return;
      if (P.nativeSuite) {
        if (!S.home.editing || tile !== S.home.selectedTile) return;
        S.home.editing = false;
      }
      S.home.tiles = S.home.tiles.filter((t) => t !== tile);
    },
    "home-tile-move": (S, el) => {
      const { id, onto } = el.dataset || {};
      if (P.nativeSuite) {
        if (!S.home.editing || id !== S.home.selectedTile || !S.home.tiles.includes(onto)) return;
        if (!S.home.tiles.includes(id)) S.home.tiles = [...S.home.tiles, id];
        S.home.editing = false;
      }
      S.home.tiles = moveTile(S.home.tiles, id, onto);
    },
    "home-tile-step": (S, el) => {
      const id = el.dataset && el.dataset.id;
      const delta = Number(el.dataset && el.dataset.delta);
      const idx = S.home.tiles.indexOf(id);
      const onto = S.home.tiles[idx + delta];
      if (idx >= 0 && onto) {
        S.home.tiles = moveTile(S.home.tiles, id, onto, delta > 0);
      }
    },
  },

  reply: nativeTileReply,

  inputs: {
    "home-drawer-search": (S, el) => {
      S.home.drawerQuery = el.value;
      S.home.drawerMenuId = null;
    },
  },

  scenarios: {
    "edit-home": (S) => {
      S.view = "Home";
      S.trail = [];
      S.dockPill = false;
      S.drawerOpen = false;
      S.home.selectedTile = P.nativeSuite ? S.home.tiles[0] : null;
      S.home.editing = !P.nativeSuite || Boolean(S.home.selectedTile);
      S.home.addSheetOpen = false;
      S.home.drawerStatus = "ready";
      S.badges = defaultBadges();
    },
    empty: (S) => {
      S.home.editing = false;
      S.home.addSheetOpen = false;
      S.home.drawerStatus = "ready";
      S.badges = {};
    },
    loading: (S) => {
      S.home.editing = false;
      S.home.addSheetOpen = false;
      S.home.drawerStatus = "reading";
      S.badges = defaultBadges();
    },
    offline: (S) => {
      S.home.editing = false;
      S.home.addSheetOpen = false;
      S.home.drawerStatus = "failed";
      S.badges = defaultBadges();
    },
    "*": (S) => {
      S.home.editing = false;
      S.home.addSheetOpen = false;
      S.home.drawerQuery = "";
      S.home.drawerStatus = "ready";
      S.home.drawerMenuId = null;
      S.home.drawerAppInfoId = null;
      S.badges = defaultBadges();
    },
  },

  onNavigate: (S, view) => {
    if (view !== "Home") {
      S.home.editing = false;
      S.home.addSheetOpen = false;
    }
  },

  onBack: (S) => {
    // Only unwind Home/Drawer state if no higher modal overlay is active
    if (
      S.startupFailure || S.startupSignInOpen || S.startupAccessOpen ||
      (S.approvals && (S.approvals.open || S.approvals.emergencyOpen)) ||
      (S.passwords && S.passwords.open)
    ) {
      return false;
    }
    if (S.home.drawerAppInfoId) { S.home.drawerAppInfoId = null; return true; }
    if (S.home.options) { S.home.options = false; return true; }
    if (S.home.drawerMenuId) { S.home.drawerMenuId = null; return true; }
    if (S.home.addSheetOpen) { S.home.addSheetOpen = false; return true; }
    if (S.home.editing) { S.home.editing = false; return true; }
    return false;
  },
});
})();
