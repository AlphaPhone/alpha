(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const {
  createInitialState,
  alphaMark,
  icon,
  fmtStopwatch,
  renderAppsDrawer,
  renderAssistant,
  renderBrowser,
  renderCalendar,
  renderCamera,
  renderClock,
  renderContacts,
  renderFiles,
  renderHome,
  renderInbox,
  renderOtherApp,
  renderOverlays,
  renderSettings,
  renderSignal,
  handleSignalAction,
  handleSignalInput,
  handleSignalBack,
  handleSignalTick,
} = P;

const ROUTE_MAP = {
  home: { view: "Home" },
  assistant: { view: "Home", detent: "sheet" },
  inbox: { view: "Inbox" },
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
  approvals: { view: "Home", scenario: "approval" },
  account: { view: "Settings", settingsPage: "Account" },
  browser: { view: "Browser" },
  calendar: { view: "Calendar" },
  camera: { view: "Camera" },
  clock: { view: "Clock" },
  contacts: { view: "Contacts" },
  files: { view: "Files" },
  settings: { view: "Settings", settingsPage: "Top" },
  phone: { view: "Phone" },
  messages: { view: "Messages" },
  notes: { view: "Notes" },
  reminders: { view: "Reminders" },
  photos: { view: "Photos" },
  maps: { view: "Maps" },
  workflows: { view: "Workflows" },
  wallet: { view: "Wallet" },
  telegram: { view: "Telegram" },
  slack: { view: "Slack" },
  apps: { view: "Home", drawerOpen: true },
};

const SCENARIOS = [
  ["happy", "Happy"],
  ["empty", "Empty"],
  ["loading", "Loading"],
  ["offline", "Offline / Error"],
  ["signed-out", "Signed Out"],
  ["approval", "Pending Approval"],
  ["emergency", "Emergency Refusal"],
  ["control-lease", "Control Lease"],
  ["ringing", "Ringing Alarm"],
  ["edit-home", "Edit Home"],
  ["voice", "Voice Session"],
  ["startup", "Startup Access"],
  ["update", "System Update"],
];

const PAGES = [
  ["index.html", "Home"],
  ["signal.html", "Signal"],
  ["assistant.html", "Ask Alpha"],
  ["inbox.html", "Inbox"],
  ["approvals.html", "Approvals"],
  ["account.html", "Account"],
  ["apps.html", "Apps"],
];

function bootPrototype(config = {}) {
  const S = createInitialState();
  let toastTimer = null;
  let replyTimer = null;

  function showToast(text, undoLabel = null, onUndo = null) {
    if (toastTimer) clearTimeout(toastTimer);
    S.toast = { text, undoLabel, onUndo };
    render();
    toastTimer = setTimeout(() => {
      S.toast = null;
      render();
    }, 4500);
  }

  const textSizes = ["75%", "100%", "115%", "130%", "150%"];

  function applyScenario(name) {
    S.scenario = name;
    S.telegram = { chat: null, menu: false, signedOut: name === "signed-out" };
    if (S.signal) {
      S.signal.stage = name === "signed-out" ? "onboarding" : "authenticated";
      S.signal.sheet = null;
      S.signal.overflowOpen = false;
      S.signal.alphaPanelOpen = false;
      if (name === "signed-out") S.signal.activeChatId = null;
    }
    S.homeEditing = false;
    S.addHomeOpen = false;
    S.voice.open = false;
    S.startupStep = null;
    S.clockRinging = null;
    S.controlLease = null;
    S.forbiddenNotice = null;
    S.approvals.forEach((p) => { p.showing = false; });
    S.updateState.available = false;

    if (name === "approval") {
      S.approvals[0].showing = true;
    } else if (name === "emergency") {
      S.forbiddenNotice = {
        title: "Emergency call",
        detail: "Alpha cannot place emergency calls. Dial emergency services yourself from Phone.",
      };
    } else if (name === "control-lease") {
      S.controlLease = { app: "Firefox", scope: "Observe checkout & pause on payment screens", remaining: "4:12", protectedBlocked: false };
    } else if (name === "ringing") {
      S.clockRinging = { kind: "alarm", label: "Wake up", time: "6:45 AM" };
    } else if (name === "edit-home") {
      S.view = "Home";
      S.drawerOpen = false;
      S.assistantDetent = "bar";
      S.homeEditing = true;
    } else if (name === "voice") {
      S.voice.open = true;
      S.voice.status = "listening";
      S.voice.muted = false;
    } else if (name === "startup") {
      S.startupStep = 0;
    } else if (name === "update") {
      S.updateState.available = true;
      S.view = "Settings";
      S.settingsPage = "Updates";
    } else if (name === "signed-out") {
      S.accountSignedIn = false;
      S.accountNotice = "SignedOut";
    } else if (name === "happy") {
      S.accountSignedIn = true;
      S.accountNotice = null;
    }
  }

  function applyHashOrInitial(hashStr) {
    const key = (hashStr || "").replace(/^#/, "").toLowerCase();
    const match = ROUTE_MAP[key];
    if (!match) return;
    S.view = match.view;
    S.drawerOpen = Boolean(match.drawerOpen);
    if (match.settingsPage) S.settingsPage = match.settingsPage;
    if (match.detent) S.assistantDetent = match.detent;
    if (match.scenario) applyScenario(match.scenario);
    if (match.signalStage && S.signal) {
      S.signal.stage = match.signalStage;
      S.signal.sheet = match.signalSheet || null;
      S.signal.alphaPanelOpen = Boolean(match.signalAlpha);
      if ("signalChat" in match) S.signal.activeChatId = match.signalChat;
    }
  }

  if (config.initialHash) applyHashOrInitial(config.initialHash);
  if (window.location.hash) applyHashOrInitial(window.location.hash);

  function navTo(view, opts = {}) {
    if (S.view !== view) S.trail.push(S.view);
    S.view = view;
    S.drawerOpen = false;
    S.shadeOpen = false;
    if (opts.settingsPage) S.settingsPage = opts.settingsPage;
    if (S.assistantDetent === "full") S.assistantDetent = "bar";
    render();
  }

  function goBack() {
    if (S.drawerOpen) { S.drawerOpen = false; render(); return; }
    if (S.assistantDetent !== "bar") { S.assistantDetent = "bar"; render(); return; }
    if (S.view === "Signal" && handleSignalBack(S)) {
      render();
      return;
    }
    if (S.view === "Telegram" && (S.telegram.menu || S.telegram.chat)) {
      if (S.telegram.menu) S.telegram.menu = false;
      else S.telegram.chat = null;
      render();
      return;
    }
    const prev = S.trail.pop();
    S.view = prev || "Home";
    render();
  }

  function renderCurrentView() {
    switch (S.view) {
      case "Home": return renderHome(S);
      case "Inbox": return renderInbox(S);
      case "Browser": return renderBrowser(S);
      case "Calendar": return renderCalendar(S);
      case "Camera": return renderCamera(S);
      case "Clock": return renderClock(S);
      case "Contacts": return renderContacts(S);
      case "Files": return renderFiles(S);
      case "Settings": return renderSettings(S);
      case "Signal": return renderSignal(S);
      default: return renderOtherApp(S);
    }
  }

  const root = document.getElementById("app");
  const currentFile = config.pageFile || "index.html";

  function render() {
    const dark = S.theme === "dark" || (S.theme === "system" && window.matchMedia("(prefers-color-scheme: dark)").matches);
    document.documentElement.classList.toggle("dark", dark);
    document.documentElement.dataset.theme = S.theme;

    const appList = [
      "Home", "Signal", "Inbox", "Calendar", "Browser", "Camera", "Clock", "Contacts", "Files", "Settings",
      "Phone", "Messages", "Notes", "Reminders", "Photos", "Maps", "Workflows", "Wallet", "Telegram", "Slack",
    ];
    const sigFlowOptions = [
      ["chats", "Signal: Chats"],
      ["thread-maya", "Signal: Thread (Maya)"],
      ["thread-safety", "Signal: Safety Changed"],
      ["thread-request", "Signal: Request"],
      ["onboarding", "Signal: Onboarding"],
      ["register", "Signal: Register"],
      ["link-secondary", "Signal: Link QR"],
      ["migrate", "Signal: Migrate"],
      ["devices", "Signal: Linked Devices"],
      ["settings", "Signal: Settings"],
      ["alpha", "Signal: Ask Alpha"],
    ];
    const currentSigFlow = S.signal.alphaPanelOpen ? "alpha"
      : S.signal.sheet === "linked-devices" ? "devices"
      : S.signal.sheet === "settings" ? "settings"
      : S.signal.stage === "onboarding" ? "onboarding"
      : S.signal.stage === "register" ? "register"
      : S.signal.stage === "link-secondary" ? "link-secondary"
      : S.signal.stage === "migrate" ? "migrate"
      : S.signal.activeChatId === "sig-elena" ? "thread-safety"
      : S.signal.activeChatId === "sig-req-sam" ? "thread-request"
      : S.signal.activeChatId ? "thread-maya"
      : "chats";

    root.innerHTML = `<div class="proto-stage">
      <nav class="proto-bar" aria-label="Prototype controls" data-proto-id="proto-toolbar">
        <span class="proto-bar-brand"><span class="proto-bar-mark">${alphaMark()}</span>Alpha</span>
        <span class="proto-bar-sep"></span>
        <span class="proto-bar-group" data-proto-id="proto-page-links">
          ${PAGES.map(([href, label]) => `<a class="proto-pill ${currentFile === href ? "active" : ""}" href="${href}">${label}</a>`).join("")}
        </span>
        <span class="proto-bar-sep"></span>
        <label class="sr-only" for="proto-view-select">Jump to app</label>
        <select id="proto-view-select" class="proto-select" data-change="jump-view" data-proto-id="proto-view-select" aria-label="Jump to app">
          ${appList.map((v) => `<option value="${v}" ${S.view === v ? "selected" : ""}>App: ${v}</option>`).join("")}
        </select>
        <label class="sr-only" for="proto-scenario-select">State scenario</label>
        <select id="proto-scenario-select" class="proto-select" data-change="jump-scenario" data-proto-id="proto-scenario-select" aria-label="State scenario">
          ${SCENARIOS.map(([k, label]) => `<option value="${k}" ${S.scenario === k ? "selected" : ""}>State: ${label}</option>`).join("")}
        </select>
        ${S.view === "Signal" ? `<label class="sr-only" for="proto-signal-flow">Signal screen</label>
        <select id="proto-signal-flow" class="proto-select" data-change="jump-signal-flow" data-proto-id="signal-flow-select" aria-label="Signal screen">
          ${sigFlowOptions.map(([k, label]) => `<option value="${k}" ${currentSigFlow === k ? "selected" : ""}>${label}</option>`).join("")}
        </select>` : ""}
        <span class="proto-bar-spacer"></span>
        <button type="button" class="proto-pill" data-act="toggle-theme" data-proto-id="proto-theme-toggle" aria-label="Toggle theme">
          ${icon(dark ? "sun" : "moon", "ico-sm")} ${dark ? "Light" : "Dark"}
        </button>
      </nav>

      <div class="phone-frame" data-proto-id="phone-frame">
        <div class="status-bar" style="${S.view === "Camera" ? "background:oklch(0.05 0 0);color:oklch(1 0 0)" : ""}" data-proto-id="status-bar">
          <button type="button" class="status-bar-trigger" data-act="shade-open" aria-label="Open notifications" data-proto-id="status-time">9:48</button>
          <span class="status-indicators" style="${S.view === "Camera" ? "color:oklch(1 0 0)" : ""}">
            ${S.scenario === "offline" ? `<span style="font-size:11px;color:var(--warn)">Offline</span>` : icon("wifi", "ico-sm")}
            ${icon("battery", "ico-sm")}
            <span style="font-size:11px">84%</span>
          </span>
        </div>

        <main class="phone-main" data-proto-id="phone-main">
          ${renderCurrentView()}
          ${renderAppsDrawer(S)}
          ${renderAssistant(S)}
          ${renderOverlays(S)}
        </main>
      </div>
    </div>`;
  }

  root.addEventListener("click", (e) => {
    const target = e.target.closest("[data-act]");
    if (!target) return;
    if (e.target.closest("[data-stop='1']") && !target.closest("[data-stop='1']")) return;

    const act = target.dataset.act;
    const id = target.dataset.id;

    if (act && act.startsWith("sig-") && handleSignalAction(S, act, target, { render, showToast })) {
      return;
    }

    switch (act) {
      case "noop": return;
      case "toggle-theme":
        S.theme = S.theme === "dark" ? "light" : "dark";
        render();
        return;
      case "nav":
        navTo(target.dataset.view);
        return;
      case "nav-account":
        navTo("Settings", { settingsPage: "Account" });
        return;
      case "back":
        goBack();
        return;
      case "set-scenario":
        applyScenario(target.dataset.scenario);
        render();
        return;
      case "toast-msg":
        showToast(target.dataset.text || "Done");
        return;
      case "toast-undo":
        if (S.toast && typeof S.toast.onUndo === "function") S.toast.onUndo();
        S.toast = null;
        render();
        return;

      case "open-tile":
        if (id && id.startsWith("view:")) navTo(id.slice(5));
        else showToast(`Opened ${id || "app"}`);
        return;
      case "telegram-open-chat":
        S.telegram.chat = id;
        S.telegram.menu = false;
        render();
        return;
      case "telegram-options":
        S.telegram.menu = !S.telegram.menu;
        render();
        return;
      case "telegram-sign-out":
      case "telegram-sign-in":
        S.telegram.signedOut = act === "telegram-sign-out";
        S.telegram.menu = false;
        S.telegram.chat = null;
        render();
        return;
      case "home-begin-edit":
        S.homeEditing = true;
        render();
        return;
      case "home-done-edit":
        S.homeEditing = false;
        S.addHomeOpen = false;
        render();
        return;
      case "home-open-add":
        S.addHomeOpen = true;
        render();
        return;
      case "home-close-add":
        S.addHomeOpen = false;
        render();
        return;
      case "home-add-tile":
        if (id && !S.homeTiles.includes(id)) S.homeTiles.push(id);
        S.addHomeOpen = false;
        render();
        return;
      case "home-remove-tile":
        S.homeTiles = S.homeTiles.filter((t) => t !== id);
        render();
        return;
      case "home-move-tile": {
        const dir = Number(target.dataset.dir);
        const idx = S.homeTiles.indexOf(id);
        const next = idx + dir;
        if (idx >= 0 && next >= 0 && next < S.homeTiles.length) {
          const copy = [...S.homeTiles];
          [copy[idx], copy[next]] = [copy[next], copy[idx]];
          S.homeTiles = copy;
          render();
        }
        return;
      }

      case "open-drawer":
        S.drawerOpen = true;
        render();
        return;
      case "close-drawer":
        S.drawerOpen = false;
        render();
        return;
      case "drawer-open-app":
        S.drawerOpen = false;
        showToast("Launched external Android app");
        return;
      case "drawer-pin":
        if (!S.homeTiles.includes(id)) {
          S.homeTiles.push(id);
          showToast("Pinned to Home");
        } else {
          S.homeTiles = S.homeTiles.filter((t) => t !== id);
          showToast("Removed from Home");
        }
        render();
        return;
      case "drawer-retry":
        S.drawerCatalog = "ready";
        render();
        return;

      case "shade-open":
        S.shadeOpen = true;
        render();
        return;
      case "shade-close":
        S.shadeOpen = false;
        render();
        return;
      case "shade-open-view":
        S.shadeOpen = false;
        navTo(target.dataset.view);
        return;
      case "shade-open-approval":
        S.shadeOpen = false;
        S.approvals[0].showing = true;
        render();
        return;

      case "asst-open":
        S.assistantDetent = "sheet";
        render();
        return;
      case "asst-minimize":
        S.assistantDetent = "bar";
        render();
        return;
      case "asst-toggle-full":
        S.assistantDetent = S.assistantDetent === "full" ? "sheet" : "full";
        render();
        return;
      case "asst-home":
        S.assistantDetent = "bar";
        S.view = "Home";
        render();
        return;
      case "asst-tab":
        S.assistantTab = target.dataset.tab;
        render();
        return;
      case "asst-new-chat": {
        const cid = `c${S.chats.length + 1}`;
        S.chats.unshift({ id: cid, title: "New conversation", updated: "Now" });
        S.activeChatId = cid;
        S.messages = [{ id: `m${Date.now()}`, role: "assistant", text: "What would you like to do?" }];
        S.assistantTab = "chat";
        render();
        return;
      }
      case "asst-pick-chat":
        S.activeChatId = id;
        S.assistantTab = "chat";
        render();
        return;
      case "asst-open-attach":
        S.assistantDetent = "sheet";
        if (S.assistantAttachments.length < 4) S.assistantAttachments.push("thermal-bench-v4.pdf");
        render();
        return;
      case "asst-add-attach":
        if (S.assistantAttachments.length < 4) {
          const names = ["thermal-bench-v4.pdf", "studio-b-photo.jpg", "agenda-notes.md", "receipt.pdf"];
          S.assistantAttachments.push(names[S.assistantAttachments.length % names.length]);
        } else {
          showToast("Maximum 4 attachments per message");
        }
        render();
        return;
      case "asst-rm-attach":
        S.assistantAttachments.splice(Number(target.dataset.idx), 1);
        render();
        return;
      case "asst-send":
        sendAssistantMessage();
        return;
      case "asst-stop":
        if (replyTimer) clearTimeout(replyTimer);
        S.assistantStreaming = false;
        showToast("Stopped reply");
        render();
        return;
      case "asst-decline-card": {
        const msg = S.messages.find((m) => m.id === id);
        if (msg && msg.card) msg.card.settled = "Declined";
        showToast("Declined proposal");
        render();
        return;
      }

      case "voice-open":
        S.voice.open = true;
        S.voice.status = "listening";
        S.voice.muted = false;
        render();
        return;
      case "voice-close":
        S.voice.open = false;
        render();
        return;
      case "voice-mute":
        S.voice.muted = !S.voice.muted;
        render();
        return;
      case "voice-cycle-state": {
        const order = ["listening", "processing", "speaking"];
        const idx = order.indexOf(S.voice.status);
        S.voice.status = order[(idx + 1) % order.length];
        S.voice.transcript = S.voice.status === "speaking"
          ? "Got it — I've added a reminder for 6:00 PM to pack your charger."
          : S.voice.status === "processing"
            ? "Checking your Reminders…"
            : "Remind me to pack the charger at 6 PM";
        render();
        return;
      }

      case "open-approval":
        S.approvals[0].showing = true;
        render();
        return;
      case "approval-approve": {
        const p = S.approvals.find((x) => x.id === id);
        if (p) p.showing = false;
        const cardMsg = S.messages.find((m) => m.card && m.card.id === id);
        if (cardMsg) cardMsg.card.settled = "Approved";
        showToast(`Approved: ${p ? p.title : "Action"}`);
        render();
        return;
      }
      case "approval-decline": {
        const p = S.approvals.find((x) => x.id === id);
        if (p) p.showing = false;
        const cardMsg = S.messages.find((m) => m.card && m.card.id === id);
        if (cardMsg) cardMsg.card.settled = "Declined";
        showToast("Declined");
        render();
        return;
      }
      case "approval-close-forbidden":
        S.forbiddenNotice = null;
        render();
        return;
      case "lease-kill":
        S.controlLease = null;
        showToast("External app control stopped immediately");
        render();
        return;

      case "inbox-folder":
        S.inboxFolder = target.dataset.folder;
        render();
        return;
      case "inbox-toggle-search":
        S.inboxSearchOpen = !S.inboxSearchOpen;
        if (!S.inboxSearchOpen) S.inboxQuery = "";
        render();
        return;
      case "inbox-open-msg": {
        S.inboxOpenId = id;
        const m = S.mails.find((x) => x.id === id);
        if (m) m.unread = false;
        render();
        return;
      }
      case "inbox-close-msg":
        S.inboxOpenId = null;
        render();
        return;
      case "inbox-star": {
        const m = S.mails.find((x) => x.id === id);
        if (m) m.starred = !m.starred;
        render();
        return;
      }
      case "inbox-toggle-unread": {
        const m = S.mails.find((x) => x.id === id);
        if (m) m.unread = true;
        S.inboxOpenId = null;
        showToast("Marked unread");
        render();
        return;
      }
      case "inbox-archive": {
        const m = S.mails.find((x) => x.id === id);
        if (m) {
          const prevFolder = m.folder;
          m.folder = "Archived";
          S.inboxOpenId = null;
          showToast("Archived", "Undo", () => { m.folder = prevFolder; });
        }
        render();
        return;
      }
      case "inbox-trash": {
        const m = S.mails.find((x) => x.id === id);
        if (m) {
          const prevFolder = m.folder;
          m.folder = "Trashed";
          S.inboxOpenId = null;
          showToast("Moved to Trash", "Undo", () => { m.folder = prevFolder; });
        }
        render();
        return;
      }
      case "inbox-open-compose":
        S.inboxComposeOpen = true;
        render();
        return;
      case "inbox-ask-discard":
        S.inboxDiscardConfirm = true;
        render();
        return;
      case "inbox-cancel-discard":
        S.inboxDiscardConfirm = false;
        render();
        return;
      case "inbox-confirm-discard":
        S.inboxDiscardConfirm = false;
        S.inboxComposeOpen = false;
        showToast("Draft discarded");
        render();
        return;
      case "inbox-save-draft":
        S.inboxComposeOpen = false;
        showToast("Saved to Drafts");
        render();
        return;
      case "inbox-send-draft":
        S.inboxComposeOpen = false;
        S.mails.unshift({
          id: `e${Date.now()}`,
          folder: "Sent",
          from: "You <alex@alphacompute.ai>",
          subject: S.inboxDraft.subject || "(No subject)",
          snippet: S.inboxDraft.body.slice(0, 72),
          body: S.inboxDraft.body,
          time: "Just now",
          fullDate: "Tuesday, December 2, 2026 at 9:48:00 AM EST",
          unread: false,
          starred: false,
          hasAttachment: false,
        });
        showToast("Message sent");
        render();
        return;

      case "browser-toggle-tabs":
        S.browserTabsOpen = !S.browserTabsOpen;
        render();
        return;
      case "browser-toggle-private":
        S.browserPrivate = !S.browserPrivate;
        showToast(S.browserPrivate ? "Private browsing on" : "Private browsing off");
        render();
        return;
      case "browser-toggle-find":
        S.browserFindOpen = !S.browserFindOpen;
        render();
        return;
      case "browser-library":
        S.browserLibraryOpen = S.browserLibraryOpen === target.dataset.kind ? null : target.dataset.kind;
        render();
        return;
      case "browser-open-url": {
        const tab = S.browserTabs.find((t) => t.id === S.browserActiveTab);
        if (tab) {
          tab.url = target.dataset.url;
          tab.title = target.dataset.title;
          tab.sensitive = false;
        }
        S.browserLibraryOpen = null;
        render();
        return;
      }
      case "browser-new-tab": {
        addBrowserTab({ title: "New Tab", url: "", excerpt: "Search or enter an address to browse." });
        render();
        return;
      }
      case "browser-select-tab":
        S.browserActiveTab = id;
        S.browserTabsOpen = false;
        render();
        return;
      case "browser-close-tab":
        if (S.browserTabs.length > 1) {
          S.browserTabs = S.browserTabs.filter((t) => t.id !== id);
          if (S.browserActiveTab === id) S.browserActiveTab = S.browserTabs[0].id;
        }
        render();
        return;
      case "browser-ask-alpha": {
        const tab = S.browserTabs.find((t) => t.id === S.browserActiveTab);
        S.assistantDetent = "sheet";
        if (tab && tab.sensitive) {
          showToast("Sensitive page is never sent to Ask Alpha");
        } else {
          S.assistantDraft = `Summarize ${tab ? tab.title : "this page"}`;
        }
        render();
        return;
      }
      case "browser-ask-clear":
        S.browserClearConfirm = true;
        render();
        return;
      case "browser-cancel-clear":
        S.browserClearConfirm = false;
        render();
        return;
      case "browser-confirm-clear":
        S.browserClearConfirm = false;
        showToast("Browsing data cleared");
        render();
        return;

      case "cal-layout":
        S.calendarLayout = target.dataset.layout;
        render();
        return;
      case "cal-select-day":
        S.calendarDay = Number(target.dataset.day);
        render();
        return;
      case "cal-open-event":
        S.calendarOpenEventId = id;
        render();
        return;
      case "cal-close-event":
        S.calendarOpenEventId = null;
        render();
        return;
      case "cal-rsvp": {
        const ev = S.events.find((x) => x.id === id);
        if (ev) ev.rsvp = target.dataset.rsvp;
        showToast(`Updated response: ${target.dataset.rsvp}`);
        render();
        return;
      }
      case "cal-delete-event": {
        const idx = S.events.findIndex((x) => x.id === id);
        if (idx >= 0) {
          const [removed] = S.events.splice(idx, 1);
          S.calendarOpenEventId = null;
          showToast("Event deleted", "Undo", () => { S.events.splice(idx, 0, removed); });
        }
        render();
        return;
      }
      case "cal-open-editor":
        S.calendarEditorOpen = true;
        render();
        return;
      case "cal-close-editor":
        S.calendarEditorOpen = false;
        render();
        return;
      case "cal-save-event": {
        const titleEl = document.getElementById("cal-new-title");
        const timeEl = document.getElementById("cal-new-time");
        S.events.push({
          id: `ev${Date.now()}`,
          day: S.calendarDay,
          title: (titleEl && titleEl.value.trim()) || "Untitled event",
          time: (timeEl && timeEl.value.trim()) || "3:00 PM – 3:30 PM",
          origin: "Calendar",
          location: "",
          notes: "",
          rsvp: "Going",
        });
        S.calendarEditorOpen = false;
        showToast("Event saved");
        render();
        return;
      }
      case "cal-approve-agent":
        S.calendarAgentReview = false;
        showToast("Calendar change approved & saved");
        render();
        return;
      case "cal-decline-agent":
        S.calendarAgentReview = false;
        showToast("Calendar change declined");
        render();
        return;

      case "cam-zoom":
        S.cameraZoom = target.dataset.zoom;
        render();
        return;
      case "cam-mode":
        if (S.cameraRecording || S.cameraPermission === "denied") return;
        setCameraSetting("cameraMode", target.dataset.mode);
        render();
        return;
      case "cam-flash":
        if (S.cameraRecording || S.cameraPermission === "denied" || S.cameraLens === "Front") return;
        setCameraSetting("cameraFlash", target.dataset.setting);
        render();
        return;
      case "cam-timer": {
        const t = ["Off", "3s", "10s"];
        S.cameraTimer = t[(t.indexOf(S.cameraTimer) + 1) % t.length];
        render();
        return;
      }
      case "cam-lens":
        if (S.cameraRecording || S.cameraPermission === "denied") return;
        setCameraSetting("cameraLens", S.cameraLens === "Back" ? "Front" : "Back");
        render();
        return;
      case "photos-tab":
        S.photosTab = target.dataset.tab;
        render();
        return;
      case "cam-focus": {
        const rect = target.getBoundingClientRect();
        if (rect.width > 0 && rect.height > 0) {
          S.cameraFocus = {
            x: Math.max(12, Math.min(88, Math.round(((e.clientX - rect.left) / rect.width) * 100))),
            y: Math.max(12, Math.min(88, Math.round(((e.clientY - rect.top) / rect.height) * 100))),
          };
          render();
        }
        return;
      }
      case "cam-shutter":
        if (S.cameraPermission === "denied") return;
        if (S.cameraMode === "Video") {
          S.cameraRecording = !S.cameraRecording;
          if (!S.cameraRecording) {
            S.cameraCapturedCount += 1;
            showToast(`Video saved (${S.cameraRecordSec}s)`);
            S.cameraRecordSec = 0;
          }
        } else {
          S.cameraCapturedCount += 1;
          showToast("Photo saved to Photos");
        }
        render();
        return;
      case "cam-toggle-perm":
        S.cameraPermission = S.cameraPermission === "granted" ? "denied" : "granted";
        render();
        return;
      case "cam-grant":
        S.cameraPermission = "granted";
        render();
        return;

      case "clock-tab":
        S.clockTab = target.dataset.tab;
        render();
        return;
      case "clock-toggle-alarm": {
        const a = S.alarms.find((x) => x.id === id);
        if (a) a.enabled = !a.enabled;
        render();
        return;
      }
      case "clock-add-alarm":
        S.alarms.push({ id: `a${Date.now()}`, time: "7:30", meridiem: "AM", label: "New alarm", repeat: "Daily", enabled: true });
        showToast("Alarm set for 7:30 AM");
        render();
        return;
      case "clock-ring-demo":
        S.clockRinging = { kind: "alarm", label: "Wake up", time: "6:45 AM" };
        render();
        return;
      case "ring-snooze":
        S.clockRinging = null;
        showToast("Snoozed for 9 minutes");
        render();
        return;
      case "ring-dismiss":
        S.clockRinging = null;
        showToast("Alarm dismissed");
        render();
        return;
      case "clock-toggle-timer": {
        const t = S.timers.find((x) => x.id === id);
        if (t) t.running = !t.running;
        render();
        return;
      }
      case "clock-reset-timer": {
        const t = S.timers.find((x) => x.id === id);
        if (t) { t.remaining = t.total; t.running = false; }
        render();
        return;
      }
      case "sw-toggle":
        S.stopwatch.running = !S.stopwatch.running;
        render();
        return;
      case "sw-lap":
        if (S.stopwatch.running) {
          S.stopwatch.laps.unshift(fmtStopwatch(S.stopwatch.elapsedMs));
        } else {
          S.stopwatch.elapsedMs = 0;
          S.stopwatch.laps = [];
        }
        render();
        return;

      case "ct-open":
        S.contactsOpenId = id;
        render();
        return;
      case "ct-close":
        S.contactsOpenId = null;
        render();
        return;
      case "ct-call":
        S.liveCall = { name: target.dataset.name || "Contact", duration: "00:01", muted: false };
        render();
        return;
      case "call-hangup":
        S.liveCall = null;
        showToast("Call ended");
        render();
        return;
      case "ct-delete": {
        const idx = S.contacts.findIndex((c) => c.id === id);
        if (idx >= 0) {
          const [removed] = S.contacts.splice(idx, 1);
          S.contactsOpenId = null;
          showToast("Contact deleted", "Undo", () => { S.contacts.splice(idx, 0, removed); });
        }
        render();
        return;
      }
      case "ct-open-editor":
        S.contactsDraft = { givenName: "", familyName: "", phones: [""], emails: [""], notes: "" };
        render();
        return;
      case "ct-close-editor":
        S.contactsDraft = null;
        render();
        return;
      case "ct-add-field": {
        const { field } = target.dataset;
        if (!S.contactsDraft || (field !== "phones" && field !== "emails") || S.contactsDraft[field].length >= 32) return;
        S.contactsDraft[field].push("");
        render();
        return;
      }
      case "ct-save": {
        const draft = S.contactsDraft;
        if (!draft) return;
        const phones = draft.phones.map((one) => one.trim()).filter(Boolean);
        const emails = draft.emails.map((one) => one.trim()).filter(Boolean);
        const name = `${draft.givenName.trim()} ${draft.familyName.trim()}`.trim() || phones[0] || emails[0];
        if (!name) return;
        const initials = name.split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase() || "NC";
        S.contacts.push({ id: `ct${Date.now()}`, name, initials, role: "Saved on phone", phones, emails, notes: draft.notes.trim(), favorite: false });
        S.contactsDraft = null;
        showToast("Contact saved");
        render();
        return;
      }

      case "files-cat":
        S.filesCategory = target.dataset.cat || null;
        render();
        return;
      case "files-toggle-sort":
        S.filesSortOpen = !S.filesSortOpen;
        render();
        return;
      case "files-set-sort":
        S.filesSort = target.dataset.sort;
        S.filesSortOpen = false;
        render();
        return;
      case "files-preview":
        S.filesPreviewId = id;
        render();
        return;
      case "files-close-preview":
        S.filesPreviewId = null;
        render();
        return;
      case "files-toggle-trash":
        S.filesTrashOpen = !S.filesTrashOpen;
        render();
        return;
      case "files-trash-item": {
        const f = S.files.find((x) => x.id === id);
        if (f) {
          f.trashed = true;
          showToast(`Moved ${f.name} to Trash`, "Undo", () => { f.trashed = false; });
        }
        render();
        return;
      }
      case "files-restore": {
        const f = S.files.find((x) => x.id === id);
        if (f) f.trashed = false;
        showToast("Restored file");
        render();
        return;
      }
      case "files-scan":
        S.filesScanOpen = !S.filesScanOpen;
        render();
        return;
      case "files-save-scan":
        S.filesScanOpen = false;
        S.files.unshift({ id: `f${Date.now()}`, name: "scan-2026-12-02.pdf", kind: "Pdf", size: "620 KB", date: "Just now", parent: "Storage", trashed: false });
        showToast("Saved searchable PDF");
        render();
        return;

      case "settings-page":
        S.settingsPage = target.dataset.page;
        render();
        return;
      case "account-tab":
        S.accountTab = target.dataset.tab;
        render();
        return;
      case "account-ai-mode":
        S.accountAiMode = target.dataset.mode;
        render();
        return;
      case "account-use-local":
        S.accountAiMode = "local";
        showToast("Switched to on-device AI");
        render();
        return;
      case "account-ask-signout":
        S.accountSignOutDialog = true;
        render();
        return;
      case "account-cancel-signout":
        S.accountSignOutDialog = false;
        render();
        return;
      case "account-confirm-signout":
        S.accountSignOutDialog = false;
        S.accountSignedIn = false;
        S.accountNotice = "SignedOut";
        render();
        return;
      case "account-dismiss-notice":
        S.accountNotice = null;
        render();
        return;
      case "google-toggle": {
        const acc = S.googleAccounts[Number(target.dataset.idx)];
        if (acc) acc[target.dataset.key] = !acc[target.dataset.key];
        render();
        return;
      }
      case "signin-begin":
        S.signInFlow = { step: "Choose", method: "Email", address: "alex@alphacompute.ai", code: "", trouble: null };
        render();
        return;
      case "signin-cancel":
        S.signInFlow.step = "Closed";
        render();
        return;
      case "signin-method":
        S.signInFlow.method = target.dataset.method;
        render();
        return;
      case "signin-send-code":
        S.signInFlow.step = "Code";
        S.signInFlow.trouble = null;
        render();
        return;
      case "signin-wrong-code":
        S.signInFlow.trouble = "Wrong code";
        render();
        return;
      case "signin-verify":
        S.signInFlow.step = "TwoFactor";
        S.signInFlow.trouble = null;
        render();
        return;
      case "signin-google":
      case "signin-complete":
        S.signInFlow.step = "Closed";
        S.accountSignedIn = true;
        S.accountNotice = null;
        if (S.scenario === "signed-out") S.scenario = "happy";
        showToast("Signed in to Alpha Cloud");
        render();
        return;
      case "cycle-text-size": {
        S.prefs.textSize = textSizes[(textSizes.indexOf(S.prefs.textSize) + 1) % textSizes.length];
        render();
        return;
      }
      case "pref-toggle":
        S.prefs[target.dataset.key] = !S.prefs[target.dataset.key];
        render();
        return;
      case "update-install":
        if (!S.updateState.available) {
          S.updateState.available = true;
          showToast("Alpha OS 0.4.2 available");
        } else {
          S.updateState.installing = true;
          showToast("Saving open drafts before update…");
        }
        render();
        return;

      case "startup-next":
        if (S.startupStep < 3) S.startupStep += 1;
        else { S.startupStep = null; S.scenario = "happy"; S.view = "Home"; }
        render();
        return;
      case "startup-skip":
        S.startupStep = null;
        S.scenario = "happy";
        render();
        return;

      case "phone-tab":
        S.phoneTab = target.dataset.tab;
        render();
        return;
      case "phone-digit":
        S.phoneNumber += target.dataset.digit;
        render();
        return;
      case "phone-bksp":
        S.phoneNumber = S.phoneNumber.slice(0, -1);
        render();
        return;
      case "phone-call":
        if (S.phoneNumber === "911") {
          S.liveCall = { name: "Emergency 911", duration: "Dialing…", muted: false };
        } else {
          S.liveCall = { name: S.phoneNumber || "Maya Chen", duration: "00:01", muted: false };
        }
        render();
        return;
      case "rem-toggle": {
        const r = S.reminders.find((x) => x.id === id);
        if (r) r.done = !r.done;
        render();
        return;
      }
      case "wf-toggle": {
        const w = S.workflows.find((x) => x.id === id);
        if (w) w.enabled = !w.enabled;
        render();
        return;
      }
      default:
        break;
    }
  });

  function setCameraSetting(key, value) {
    if (S[key] === value) return;
    S[key] = value;
    if (key !== "cameraFlash") S.cameraFlash = "Off";
    if (key === "cameraLens") S.cameraZoom = "1×";
  }

  function addBrowserTab(page) {
    const id = `t${Date.now()}`;
    S.browserTabs.push({ id, secure: page.url.startsWith("https:"), sensitive: false, ...page });
    S.browserActiveTab = id;
    S.browserTabsOpen = false;
  }

  function previewApp(request) {
    const name = /^(?:(?:can|could|would) you )?(?:please )?(?:open(?: up)?|launch|bring up|switch to|go to|show) (?:the |my )?(.+?)(?: app)?(?:,? please)?[?.!]*$/iu.exec(request.trim())?.[1]?.toLowerCase();
    if (name === "home") return "Home";
    return P.BUILTIN_APPS.find(({ label }) => label.toLowerCase() === name)?.id;
  }

  function previewReply(text) {
    const request = text.toLowerCase().replace(/[?.!]+$/u, "");
    const app = previewApp(text);
    if (app) {
      navTo(app);
      return `Opened ${app}.`;
    }
    const section = /^show (?:the )?photo (albums|library)$/u.exec(request)?.[1];
    if (section) {
      S.photosTab = section === "albums" ? "Albums" : "Library";
      navTo("Photos");
      return `Showing ${S.photosTab}.`;
    }
    if (S.view === "Camera") {
      const commands = [
        [/^turn (on|off) the flash$/u, "cameraFlash", { on: "On", off: "Off" }],
        [/^swap the camera to (front|back) view$/u, "cameraLens", { front: "Front", back: "Back" }],
        [/^switch to (video|photo) mode$/u, "cameraMode", { video: "Video", photo: "Photo" }],
      ];
      for (const [pattern, key, values] of commands) {
        const option = pattern.exec(request)?.[1];
        if (!option) continue;
        if (S.cameraPermission === "denied") return "Camera access is needed first.";
        if (S.cameraRecording) return "Finish recording before changing this setting.";
        if (key === "cameraFlash" && S.cameraLens === "Front") return "The front lens has no flash.";
        setCameraSetting(key, values[option]);
        const name = key === "cameraFlash" ? "Flash" : key === "cameraLens" ? "Lens" : "Mode";
        return `${name} set to ${S[key].toLowerCase()}.`;
      }
    }
    if (S.view !== "Browser") return undefined;
    const active = S.browserTabs.find((tab) => tab.id === S.browserActiveTab);
    if (/^go to (?:https?:\/\/)?(?:www\.)?wikipedia\.com\/? and search for felines$/u.test(request)) {
      addBrowserTab({ title: "Feline – Wikipedia", url: "https://en.wikipedia.org/wiki/Felines", excerpt: "Felinae is a subfamily of cats that includes domestic cats and many smaller wild cats." });
      return "Searching Wikipedia for felines.";
    }
    if (/^make a new tab and go to (?:https?:\/\/)?(?:www\.)?google\.com\/?$/u.test(request)) {
      addBrowserTab({ title: "Google", url: "https://google.com/", excerpt: "Search the web" });
      return "Opening Google in a new tab.";
    }
    if (/^(?:can you )?switch back to the wikipedia tab$/u.test(request)) {
      const tab = S.browserTabs.find((candidate) => URL.parse(candidate.url)?.hostname.endsWith(".wikipedia.org"));
      if (!tab) return "There’s no Wikipedia tab open.";
      S.browserActiveTab = tab.id;
      S.browserTabsOpen = false;
      return "Back on Wikipedia.";
    }
    if (/^(?:can you )?summarize(?: the page| .+)$/u.test(request)) {
      return S.browserPrivate || active?.sensitive ? "This page is private." : active?.excerpt || "There’s no page text to summarize.";
    }
    if (/^what (?:on|do) you see on screen$/u.test(request)) {
      return active?.title === "Google" ? "Browser shows Google with a search field." : `Browser shows ${active?.title ?? "an empty tab"}.`;
    }
    return undefined;
  }

  function settingsReply(text) {
    const command = text.toLowerCase().replace(/[.!?]+$/, "");
    const section = /^go to my (account|billing|ai|google) settings$/.exec(command)?.[1];
    const tabs = { account: ["overview", "Account"], billing: ["billing", "Billing"], ai: ["provider", "AI"], google: ["google", "Google"] };
    if (section) {
      const [tab, label] = tabs[section];
      S.accountTab = tab;
      S.assistantDetent = "bar";
      navTo("Settings", { settingsPage: "Account" });
      return `Opened ${label} settings.`;
    }
    if (command === "what account am i signed in with to alpha") return S.accountSignedIn
      ? "You're signed in to Alpha as alex@alphacompute.ai." : "You're signed out of Alpha.";
    if (command === "how much battery do i have left") return "Battery is at 84%.";

    const voice = /^change the ai voice to use (local|cloud) voice$/.exec(command)?.[1];
    if (voice) {
      S.prefs.voice = voice;
      return voice === "cloud" && !S.accountSignedIn ? "Cloud voice is selected. Sign in to Alpha to use it."
        : `${voice === "local" ? "Local" : "Cloud"} voice is selected.`;
    }
    const theme = /^change the display to (light|dark|system) mode$/.exec(command)?.[1];
    if (theme) {
      S.theme = theme;
      return `Alpha is set to ${theme} mode.`;
    }
    const size = /^make the text size (bigger|smaller)$/.exec(command)?.[1];
    if (size) {
      const step = size === "bigger" ? 1 : -1;
      const current = textSizes.indexOf(S.prefs.textSize);
      const next = Math.min(textSizes.length - 1, Math.max(0, current + step));
      if (next === current) return `Text is already at the ${size === "bigger" ? "largest" : "smallest"} size.`;
      S.prefs.textSize = textSizes[next];
      return `Alpha text size is now ${S.prefs.textSize}.`;
    }

    const adjust = /^(lower|raise|mute|unmute) the (sound|ring|alarm) volume$/.exec(command);
    const maximum = /^set the (?:(ring|alarm) )?volume to maximum$/.exec(command);
    const silent = command === "set the phone to silent";
    if (!adjust && !maximum && !silent) return undefined;
    const stream = silent ? "ring" : adjust?.[2] ?? maximum?.[1] ?? "sound";
    const volume = S.prefs.volumes[stream];
    if (maximum) volume.level = volume.max;
    else if (silent || adjust?.[1] === "mute") {
      if (volume.level > 0) volume.restore = volume.level;
      volume.level = 0;
    } else if (adjust?.[1] === "unmute") volume.level = volume.level || volume.restore || 1;
    else volume.level = Math.min(volume.max, Math.max(0, volume.level + (adjust?.[1] === "raise" ? 1 : -1)));
    const label = { sound: "Media", ring: "Ring", alarm: "Alarm" }[stream];
    return volume.level > 0 ? `${label} volume is ${Math.round(100 * volume.level / volume.max)}%.`
      : stream === "ring" ? "Your phone is on silent." : `${label} volume is muted.`;
  }

  function workflowReply(text) {
    const command = text.toLowerCase().replace(/[.!?]+$/, "");
    if (command === "which workflows do i have") {
      return `Your workflows and automations: ${S.workflows.map(({ name }) => name).join(", ")}.`;
    }
    if (command === "which workflows are scheduled today") {
      const today = new Date().getDay();
      const weekday = today > 0 && today < 6;
      const scheduled = S.workflows.filter(({ enabled, cadence }) => enabled && (cadence === "daily" || (cadence === "weekdays" && weekday)));
      return scheduled.length === 0 ? "No workflows are scheduled today."
        : `Scheduled today: ${scheduled.map(({ name, time }) => `${name} at ${time}`).join(", ")}.`;
    }
    if (/^run the morning check[ -]in workflow$/.test(command)) {
      const morning = S.workflows.find(({ id }) => id === "w1");
      if (!morning) return "I couldn't find Morning check-in.";
      morning.status = "Ran just now";
      return "Ran “Morning check-in”.";
    }
    if (!/^create a new workflow for every day at? 10\s*pm to summarize everything that happened in slack, telegram, email,? and messages for the day$/.test(command)) return undefined;
    if (S.workflows.some(({ id }) => id === "daily-communications")) return "“Daily communications digest” already exists. Open Workflows to check its schedule.";
    S.workflows.push({
      id: "daily-communications", name: "Daily communications digest", schedule: "Every day · 10:00 PM",
      time: "10:00 PM", cadence: "daily", status: "Scheduled", enabled: true,
    });
    return "Scheduled “Daily communications digest” every day at 10:00 PM. Each recap goes to your conversation. It uses the connected sources available at that time. Phone text messages are unavailable in the background.";
  }

  function sendAssistantMessage() {
    const text = S.assistantDraft.trim();
    if (!text && S.assistantAttachments.length === 0) return;
    S.assistantDetent = S.assistantDetent === "bar" ? "sheet" : S.assistantDetent;
    S.messages.push({ id: `u${Date.now()}`, role: "user", text: text || `Attached ${S.assistantAttachments.join(", ")}` });
    const canUseCommands = S.assistantAttachments.length === 0;
    S.assistantDraft = "";
    S.assistantAttachments = [];
    S.assistantActivity = canUseCommands && previewApp(text) ? "Sure." : "";
    S.assistantStreaming = true;
    render();
    if (replyTimer) clearTimeout(replyTimer);
    replyTimer = setTimeout(() => {
      S.assistantStreaming = false;
      const reply = canUseCommands ? settingsReply(text) ?? workflowReply(text) ?? previewReply(text) : undefined;
      S.messages.push({
        id: `a${Date.now()}`,
        role: "assistant",
        text: reply ?? "Done — I drafted that update and queued it for your review. Nothing is sent or changed without your confirmation.",
      });
      render();
    }, 900);
  }

  root.addEventListener("input", (e) => {
    const t = e.target;
    const key = t.dataset.input;
    if (!key) return;
    if (key === "drawer-query") S.drawerQuery = t.value;
    else if (key === "asst-draft") S.assistantDraft = t.value;
    else if (key === "inbox-query") S.inboxQuery = t.value;
    else if (key === "draft-to") S.inboxDraft.to = t.value;
    else if (key === "draft-subject") S.inboxDraft.subject = t.value;
    else if (key === "draft-body") S.inboxDraft.body = t.value;
    else if (key === "browser-url") {
      const tab = S.browserTabs.find((x) => x.id === S.browserActiveTab);
      if (tab) tab.url = t.value;
      return;
    }
    else if (key === "browser-find") S.browserFindQuery = t.value;
    else if (key === "ct-query") S.contactsQuery = t.value;
    else if (key === "ct-draft" && S.contactsDraft) {
      const { field, slot } = t.dataset;
      if (field === "phones" || field === "emails") S.contactsDraft[field][Number(slot)] = t.value;
      else if (field === "givenName" || field === "familyName" || field === "notes") S.contactsDraft[field] = t.value;
      return;
    }
    else if (key === "files-query") S.filesQuery = t.value;
    else if (key === "signin-address") S.signInFlow.address = t.value;
    else if (key === "signin-code") S.signInFlow.code = t.value;
    else if (key.startsWith("sig-")) handleSignalInput(S, key, t.value);

    const selStart = t.selectionStart;
    const protoId = t.dataset.protoId;
    render();
    if (protoId) {
      const next = root.querySelector(`[data-proto-id="${protoId}"]`);
      if (next) {
        next.focus();
        if (typeof selStart === "number" && typeof next.setSelectionRange === "function") {
          next.setSelectionRange(selStart, selStart);
        }
      }
    }
  });

  root.addEventListener("change", (e) => {
    const t = e.target;
    if (t.dataset.change === "jump-view") {
      navTo(t.value);
    } else if (t.dataset.change === "jump-scenario") {
      applyScenario(t.value);
      render();
    } else if (t.dataset.change === "jump-signal-flow") {
      const f = t.value;
      S.view = "Signal";
      S.signal.sheet = null;
      S.signal.alphaPanelOpen = false;
      S.signal.overflowOpen = false;
      S.signal.actionMsgId = null;
      if (f === "onboarding" || f === "register" || f === "link-secondary" || f === "migrate") {
        S.signal.stage = f;
        S.signal.activeChatId = null;
      } else {
        S.signal.stage = "authenticated";
        if (f === "chats") { S.signal.activeChatId = null; S.signal.filter = "all"; }
        else if (f === "thread-maya") S.signal.activeChatId = "sig-maya";
        else if (f === "thread-safety") S.signal.activeChatId = "sig-elena";
        else if (f === "thread-request") S.signal.activeChatId = "sig-req-sam";
        else if (f === "devices") { S.signal.activeChatId = null; S.signal.sheet = "linked-devices"; }
        else if (f === "settings") { S.signal.activeChatId = null; S.signal.sheet = "settings"; }
        else if (f === "alpha") { S.signal.alphaPanelOpen = true; }
      }
      render();
    }
  });

  root.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && e.target.dataset.enter === "asst-send") {
      e.preventDefault();
      sendAssistantMessage();
    } else if (e.key === "Enter" && e.target.dataset.enter === "sig-composer-send") {
      e.preventDefault();
      handleSignalAction(S, "sig-composer-send", e.target, { render, showToast });
    } else if (e.key === "Enter" && e.target.dataset.enter === "sig-alpha-send") {
      e.preventDefault();
      handleSignalAction(S, "sig-alpha-send", e.target, { render, showToast });
    }
  });

  window.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      if (S.view === "Signal" && handleSignalBack(S)) { render(); return; }
      if (S.voice.open) { S.voice.open = false; render(); return; }
      if (S.forbiddenNotice) { S.forbiddenNotice = null; render(); return; }
      const p = S.approvals.find((x) => x.showing);
      if (p) { p.showing = false; render(); return; }
      if (S.shadeOpen) { S.shadeOpen = false; render(); return; }
      if (S.drawerOpen) { S.drawerOpen = false; render(); return; }
      if (S.assistantDetent !== "bar") { S.assistantDetent = "bar"; render(); }
    }
  });

  window.addEventListener("hashchange", () => {
    applyHashOrInitial(window.location.hash);
    render();
  });

  setInterval(() => {
    let dirty = false;
    if (S.view === "Clock" && S.clockTab === "Timers") {
      for (const tm of S.timers) {
        if (tm.running && tm.remaining > 0) {
          tm.remaining -= 1;
          dirty = true;
          if (tm.remaining === 0) {
            tm.running = false;
            S.clockRinging = { kind: "timer", label: tm.label, time: "Timer done" };
          }
        }
      }
    }
    if (S.view === "Camera" && S.cameraRecording) {
      S.cameraRecordSec += 1;
      dirty = true;
    }
    if (S.view === "Clock" && S.clockTab === "Stopwatch" && S.stopwatch.running) {
      S.stopwatch.elapsedMs += 1000;
      dirty = true;
    }
    if (handleSignalTick(S)) dirty = true;
    if (dirty) render();
  }, 1000);

  render();
}
P.bootPrototype = bootPrototype;
})();
