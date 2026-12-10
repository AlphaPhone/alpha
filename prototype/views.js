(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const { alphaMark, icon, BUILTIN_APPS, INSTALLED_APPS } = P;

const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

function fmtTime(sec) {
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return `${m}:${String(s).padStart(2, "0")}`;
}

function fmtStopwatch(ms) {
  const totalSec = Math.floor(ms / 1000);
  const m = Math.floor(totalSec / 60);
  const s = totalSec % 60;
  const cs = Math.floor((ms % 1000) / 10);
  return `${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}.${String(cs).padStart(2, "0")}`;
}

function appMeta(tileId) {
  if (tileId.startsWith("view:")) {
    const id = tileId.slice(5);
    const found = BUILTIN_APPS.find((a) => a.id === id);
    return found ? { id: tileId, view: found.id, label: found.label, icon: found.icon, waiting: found.waiting } : null;
  }
  const inst = INSTALLED_APPS.find((a) => a.id === tileId);
  return inst ? { id: tileId, view: null, label: inst.label, icon: inst.icon, waiting: null } : null;
}

function renderHome(S) {
  const unreadMail = S.mails.filter((m) => m.folder === "Incoming" && m.unread).length;
  const unreadSms = S.smsThreads.filter((t) => t.unread).length;
  const unreadSignal = S.signal.stage === "authenticated"
    ? S.signal.chats.filter((c) => !c.archived && c.requestState === "accepted").reduce((sum, c) => sum + c.unread, 0)
    : 0;
  const nextEvent = S.events.find((e) => e.day === 2) || S.events[0];
  const isEmpty = S.scenario === "empty";
  const isLoading = S.scenario === "loading";
  const isOffline = S.scenario === "offline";
  const hiddenApps = BUILTIN_APPS.filter((a) => !S.homeTiles.includes(`view:${a.id}`));

  const cardsHtml = isEmpty
    ? ""
    : isLoading
      ? `<div class="home-cards-row" data-proto-id="home-cards-loading">
          <div class="home-card row" style="width:260px"><div class="skeleton" style="width:36px;height:36px;border-radius:999px"></div><div class="home-card-col"><div class="skeleton" style="width:140px"></div><div class="skeleton" style="width:100px;height:12px;margin-top:6px"></div></div></div>
          <div class="home-card row" style="width:220px"><div class="skeleton" style="width:36px;height:36px;border-radius:999px"></div><div class="home-card-col"><div class="skeleton" style="width:120px"></div><div class="skeleton" style="width:90px;height:12px;margin-top:6px"></div></div></div>
        </div>`
      : `<section class="home-cards-row" aria-label="Your day" data-proto-id="home-cards-row">
          <button type="button" class="home-card agenda" data-act="nav" data-view="Calendar" data-proto-id="home-card-agenda">
            <span class="home-card-icon">
              <span style="display:flex;flex-direction:column;align-items:center;line-height:1">
                <span style="font-size:10px;font-weight:700;letter-spacing:0.04em;text-transform:uppercase">TUE</span>
                <span style="font-size:15px;font-weight:600">2</span>
              </span>
            </span>
            <span class="home-card-col">
              <span class="home-agenda-title">${esc(nextEvent ? nextEvent.title : "Clear day")}</span>
              <span class="home-agenda-meta">
                <span>${esc(nextEvent ? nextEvent.time : "No more events")}</span>
                <span class="home-agenda-origin">${isOffline ? "Not up to date" : esc(nextEvent ? nextEvent.origin : "Calendar")}</span>
              </span>
            </span>
          </button>
          <button type="button" class="home-card row" data-act="nav" data-view="Signal" data-proto-id="home-card-signal">
            <span class="home-card-icon">${icon("signal", "ico-sm")}${unreadSignal > 0 ? `<span class="home-card-badge">${unreadSignal}</span>` : ""}</span>
            <span class="home-card-col">
              <span class="home-card-line-top"><span class="home-card-title">Signal · Maya Chen</span><span class="home-card-meta">9:46 AM</span></span>
              <span class="home-card-detail">Can we lock Thursday 2:00 PM in Studio B?</span>
            </span>
          </button>
          <button type="button" class="home-card row" data-act="nav" data-view="Messages" data-proto-id="home-card-messages">
            <span class="home-card-icon">${icon("messages", "ico-sm")}${unreadSms > 0 ? `<span class="home-card-badge">${unreadSms}</span>` : ""}</span>
            <span class="home-card-col">
              <span class="home-card-line-top"><span class="home-card-title">Maya Chen</span><span class="home-card-meta">9:35 AM</span></span>
              <span class="home-card-detail">At the coffee bar downstairs whenever you're ready.</span>
            </span>
          </button>
          <button type="button" class="home-card row" data-act="nav" data-view="Phone" data-proto-id="home-card-phone">
            <span class="home-card-icon">${icon("phone", "ico-sm")}<span class="home-card-badge">1</span></span>
            <span class="home-card-col">
              <span class="home-card-line-top"><span class="home-card-title">Daniel Park</span><span class="home-card-meta">9:18 AM</span></span>
              <span class="home-card-detail">Missed call · Voicemail 0:24</span>
            </span>
          </button>
          <button type="button" class="home-card row" data-act="nav" data-view="Workflows" data-proto-id="home-card-workflows">
            <span class="home-card-icon">${icon("workflows", "ico-sm")}</span>
            <span class="home-card-col">
              <span class="home-card-line-top"><span class="home-card-title">Daily Morning Brief</span><span class="home-card-meta">7:30 AM</span></span>
              <span class="home-card-detail">1 approval waiting · Expense Receipt Filing</span>
            </span>
          </button>
          <button type="button" class="home-card row" data-act="nav" data-view="Inbox" data-proto-id="home-card-mail">
            <span class="home-card-icon">${icon("inbox", "ico-sm")}${unreadMail > 0 ? `<span class="home-card-badge">${unreadMail}</span>` : ""}</span>
            <span class="home-card-col">
              <span class="home-card-line-top"><span class="home-card-title">Maya Chen</span><span class="home-card-meta ${isOffline ? "warn" : ""}">${isOffline ? "Not up to date" : "9:42 AM"}</span></span>
              <span class="home-card-detail">Hardware demo timing</span>
            </span>
          </button>
        </section>`;

  const tilesHtml = S.homeTiles.map((tileId, idx) => {
    const m = appMeta(tileId);
    if (!m) return "";
    const showDot = !S.homeEditing && !isEmpty && Boolean(m.waiting);
    return `<div class="tile-cell ${S.homeEditing ? "editing" : ""}" data-proto-id="home-tile-${esc(m.label.toLowerCase())}">
      ${S.homeEditing ? `<button type="button" class="tile-remove" aria-label="Remove ${esc(m.label)}" data-act="home-remove-tile" data-id="${esc(tileId)}">${icon("minus", "ico-sm")}</button>` : ""}
      <button type="button" class="tile-btn" data-act="${S.homeEditing ? "noop" : "open-tile"}" data-id="${esc(tileId)}" aria-label="${esc(m.label)}">
        <span class="tile-face">
          ${icon(m.icon)}
          ${showDot ? `<span class="tile-wait-dot" aria-hidden="true"></span>` : ""}
        </span>
        <span class="tile-label">${esc(m.label)}</span>
      </button>
      ${S.homeEditing ? `<div class="tile-move-row">
        <button type="button" class="tile-move-btn" ${idx === 0 ? "disabled" : ""} data-act="home-move-tile" data-id="${esc(tileId)}" data-dir="-1" aria-label="Move left">‹</button>
        <button type="button" class="tile-move-btn" ${idx === S.homeTiles.length - 1 ? "disabled" : ""} data-act="home-move-tile" data-id="${esc(tileId)}" data-dir="1" aria-label="Move right">›</button>
      </div>` : ""}
    </div>`;
  }).join("");

  return `<div class="screen-scroll" data-proto-id="view-home">
    ${S.homeEditing
      ? `<div class="home-edit-bar" data-proto-id="home-edit-bar">
          <button type="button" class="btn btn-sm btn-secondary" ${hiddenApps.length === 0 ? "disabled" : ""} data-act="home-open-add" data-proto-id="home-add-btn">${icon("plus", "ico-sm")} Add</button>
          <span style="font-size:13px;color:var(--muted-foreground)">Edit Home</span>
          <button type="button" class="btn btn-sm btn-primary" data-act="home-done-edit" data-proto-id="home-done-btn">Done</button>
        </div>`
      : `<div class="home-date-header" data-proto-id="home-date-header">
          <h1 class="home-date-title">Tue, Dec 2</h1>
          <button type="button" class="btn btn-sm btn-ghost" data-act="home-begin-edit" data-proto-id="home-edit-trigger" aria-label="Edit Home">${icon("pencil", "ico-sm")}</button>
        </div>`}
    ${cardsHtml}
    <nav class="home-tile-grid" aria-label="Apps on Home" data-proto-id="home-tile-grid">
      ${tilesHtml}
      ${!S.homeEditing ? `<div class="tile-cell" data-proto-id="home-tile-apps">
        <button type="button" class="tile-btn" data-act="open-drawer" aria-label="Apps">
          <span class="tile-face">${icon("grid")}</span>
          <span class="tile-label">Apps</span>
        </button>
      </div>` : ""}
    </nav>
    ${S.addHomeOpen ? `<div class="modal-scrim" data-act="home-close-add" data-proto-id="home-add-sheet-scrim">
      <div class="modal-sheet" data-stop="1" data-proto-id="home-add-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Add to Home</h2>
          <button type="button" class="icon-btn" data-act="home-close-add" aria-label="Close">${icon("x")}</button>
        </div>
        ${hiddenApps.length === 0
          ? `<p style="margin:0;font-size:14px;color:var(--muted-foreground)">All Alpha apps are already on Home.</p>`
          : `<div class="home-tile-grid" style="padding:8px 0">${hiddenApps.map((a) => `
              <button type="button" class="tile-btn" data-act="home-add-tile" data-id="view:${esc(a.id)}">
                <span class="tile-face">${icon(a.icon)}</span>
                <span class="tile-label">${esc(a.label)}</span>
              </button>`).join("")}</div>`}
      </div>
    </div>` : ""}
  </div>`;
}

function renderAppsDrawer(S) {
  if (!S.drawerOpen) return "";
  const q = S.drawerQuery.trim().toLowerCase();
  const hiddenOwn = BUILTIN_APPS.filter((a) => !S.homeTiles.includes(`view:${a.id}`)).map((a) => ({ id: `view:${a.id}`, label: a.label, icon: a.icon, packageName: "", own: true }));
  const all = [...hiddenOwn, ...INSTALLED_APPS].filter((a) => !q || a.label.toLowerCase().includes(q) || (a.packageName || "").toLowerCase().includes(q));
  const failed = S.drawerCatalog === "unavailable";
  return `<section class="apps-drawer" role="dialog" aria-label="Apps" data-proto-id="apps-drawer">
    <header class="apps-drawer-header">
      <h1>Apps</h1>
      <button type="button" class="icon-btn" data-act="close-drawer" aria-label="Close apps" data-proto-id="drawer-close-btn">${icon("x")}</button>
    </header>
    <div class="search-wrap">
      ${icon("search", "ico-sm")}
      <input class="search-input" type="search" placeholder="Search apps" value="${esc(S.drawerQuery)}" data-input="drawer-query" data-proto-id="drawer-search" />
    </div>
    <div class="screen-scroll" style="padding-top:6px">
      ${failed
        ? `<div class="empty-state" data-proto-id="drawer-error"><p>Apps could not be read.</p><button type="button" class="btn btn-secondary" data-act="drawer-retry">Try again</button></div>`
        : all.length === 0
          ? `<div class="empty-state" data-proto-id="drawer-empty"><p>No apps</p></div>`
          : `<div class="home-tile-grid">${all.map((a) => `
              <div class="tile-cell" data-proto-id="drawer-app-${esc(a.label.toLowerCase())}">
                <button type="button" class="tile-btn" data-act="${a.own ? "open-tile" : "drawer-open-app"}" data-id="${esc(a.id)}">
                  <span class="drawer-face">${icon(a.icon)}</span>
                  <span class="tile-label" style="color:var(--foreground)">${esc(a.label)}</span>
                  ${a.profile ? `<span style="font-size:11px;color:var(--muted-foreground)">${esc(a.profile)}</span>` : ""}
                </button>
                ${!a.own ? `<button type="button" style="font-size:11px;color:var(--primary);margin-top:2px" data-act="drawer-pin" data-id="${esc(a.id)}">${S.homeTiles.includes(a.id) ? "On Home" : "Pin"}</button>` : ""}
              </div>`).join("")}</div>`}
    </div>
  </section>`;
}

function renderInbox(S) {
  const folders = [
    ["Incoming", "Inbox"],
    ["Starred", "Starred"],
    ["Sent", "Sent"],
    ["DraftsFolder", "Drafts"],
    ["AllMail", "All Mail"],
    ["Archived", "Archived"],
    ["Trashed", "Trash"],
  ];
  const openMail = S.inboxOpenId ? S.mails.find((m) => m.id === S.inboxOpenId) : null;
  if (openMail) {
    return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-inbox-message">
      <header class="app-header detail">
        <button type="button" class="icon-btn" data-act="inbox-close-msg" aria-label="Back to Inbox" data-proto-id="inbox-msg-back">${icon("chevronLeft")}</button>
        <h1>${esc(openMail.subject)}</h1>
        <button type="button" class="icon-btn" data-act="inbox-star" data-id="${esc(openMail.id)}" aria-label="Star">${icon("star")}</button>
        <button type="button" class="icon-btn" data-act="inbox-archive" data-id="${esc(openMail.id)}" aria-label="Archive" data-proto-id="inbox-archive-btn">${icon("archive")}</button>
        <button type="button" class="icon-btn" data-act="inbox-trash" data-id="${esc(openMail.id)}" aria-label="Trash" data-proto-id="inbox-trash-btn">${icon("trash")}</button>
      </header>
      <div class="screen-scroll" style="padding:10px 18px 110px">
        <div class="card-quiet" style="margin-bottom:14px">
          <div style="font-weight:600;font-size:15px">${esc(openMail.from)}</div>
          <div style="font-size:12px;color:var(--muted-foreground);margin-top:4px">${esc(openMail.fullDate)}</div>
        </div>
        ${openMail.hasAttachment ? `<div class="banner banner-info" style="margin-bottom:14px">
          <span style="display:inline-flex;align-items:center;gap:8px">${icon("paperclip", "ico-sm")} ${esc(openMail.attachmentName || "Attachment")}</span>
          <button type="button" class="btn btn-sm btn-secondary" data-act="toast-msg" data-text="Saved attachment to Files">Save</button>
        </div>` : ""}
        <div style="white-space:pre-line;font-size:15.5px;line-height:1.6">${esc(openMail.body)}</div>
        <div style="display:flex;gap:8px;margin-top:20px">
          <button type="button" class="btn btn-primary" data-act="inbox-open-compose" data-proto-id="inbox-reply-btn">${icon("reply", "ico-sm")} Reply</button>
          <button type="button" class="btn btn-secondary" data-act="inbox-toggle-unread" data-id="${esc(openMail.id)}">Mark unread</button>
        </div>
      </div>
    </div>`;
  }

  const stateKind = S.scenario === "empty" ? "empty"
    : S.scenario === "loading" ? "checking"
    : S.scenario === "offline" ? "offline"
    : S.scenario === "signed-out" ? "signedOut"
    : S.inboxState;

  const q = S.inboxQuery.trim().toLowerCase();
  const list = S.mails.filter((m) => {
    const folderMatch = S.inboxFolder === "AllMail" ? m.folder !== "Trashed"
      : S.inboxFolder === "Starred" ? m.starred && m.folder !== "Trashed"
      : m.folder === S.inboxFolder;
    const queryMatch = !q || m.subject.toLowerCase().includes(q) || m.from.toLowerCase().includes(q) || m.snippet.toLowerCase().includes(q);
    return folderMatch && queryMatch;
  });

  const bodyHtml = stateKind === "checking"
    ? `<div style="padding:12px 16px;display:flex;flex-direction:column;gap:14px" data-proto-id="inbox-loading">${[1, 2, 3, 4].map(() => `
        <div><div class="skeleton" style="width:45%;margin-bottom:6px"></div><div class="skeleton" style="width:78%;height:14px;margin-bottom:6px"></div><div class="skeleton" style="width:60%;height:12px"></div></div>`).join("")}</div>`
    : stateKind === "signedOut"
      ? `<div class="empty-state" data-proto-id="inbox-signed-out">${icon("inbox", "ico-xl")}<strong style="color:var(--foreground)">Sign in to read mail</strong><span>Sign in to Alpha Cloud to connect Gmail.</span><button type="button" class="btn btn-primary" data-act="nav-account">Open Account</button></div>`
      : stateKind === "offline"
        ? `<div style="padding:10px 16px"><div class="banner banner-warn" data-proto-id="inbox-offline-banner"><span>Offline · showing saved list</span><button type="button" class="btn btn-sm btn-secondary" data-act="set-scenario" data-scenario="happy">Retry</button></div></div>` + renderMailRows(list)
        : stateKind === "empty" || list.length === 0
          ? `<div class="empty-state" data-proto-id="inbox-empty">${icon("inbox", "ico-xl")}<strong style="color:var(--foreground)">${q ? "No matching mail" : "All caught up"}</strong><span>${q ? "Try another sender or subject." : "Nothing waiting in this folder."}</span></div>`
          : renderMailRows(list);

  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-inbox">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back" data-proto-id="inbox-back">${icon("chevronLeft")}</button>
      <h1>Inbox</h1>
      <button type="button" class="icon-btn" data-act="inbox-toggle-search" aria-label="Search mail" data-proto-id="inbox-search-toggle">${icon("search")}</button>
      <button type="button" class="icon-btn primary" data-act="inbox-open-compose" aria-label="Compose" data-proto-id="inbox-compose-btn">${icon("pencil", "ico-sm")}</button>
    </header>
    ${S.inboxSearchOpen ? `<div class="search-wrap">${icon("search", "ico-sm")}<input class="search-input" type="search" placeholder="Search mail" value="${esc(S.inboxQuery)}" data-input="inbox-query" data-proto-id="inbox-search-input" /></div>` : ""}
    <div class="chip-row" data-proto-id="inbox-folder-bar">
      ${folders.map(([k, label]) => `<button type="button" class="chip ${S.inboxFolder === k ? "active" : ""}" data-act="inbox-folder" data-folder="${k}">${label}</button>`).join("")}
    </div>
    <div class="screen-scroll">${bodyHtml}</div>
    ${S.inboxComposeOpen ? `<div class="modal-scrim" data-act="inbox-ask-discard">
      <div class="modal-sheet" data-stop="1" data-proto-id="inbox-compose-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">New message</h2>
          <button type="button" class="icon-btn" data-act="inbox-ask-discard" aria-label="Close">${icon("x")}</button>
        </div>
        <input class="field" placeholder="To" value="${esc(S.inboxDraft.to)}" data-input="draft-to" />
        <input class="field" placeholder="Subject" value="${esc(S.inboxDraft.subject)}" data-input="draft-subject" />
        <textarea class="field" rows="5" placeholder="Write message" data-input="draft-body">${esc(S.inboxDraft.body)}</textarea>
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="inbox-save-draft">Save draft</button>
          <button type="button" class="btn btn-primary" style="flex:1" data-act="inbox-send-draft" data-proto-id="inbox-send-btn">Send</button>
        </div>
      </div>
    </div>` : ""}
    ${S.inboxDiscardConfirm ? `<div class="dialog-scrim" data-proto-id="inbox-discard-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Discard this draft?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Unsent changes will be removed from Drafts.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-sm btn-secondary" data-act="inbox-cancel-discard">Keep editing</button>
          <button type="button" class="btn btn-sm btn-destructive" data-act="inbox-confirm-discard">Discard</button>
        </div>
      </div>
    </div>` : ""}
  </div>`;
}

function renderMailRows(list) {
  return `<div data-proto-id="inbox-list">${list.map((m) => `
    <button type="button" class="mail-row ${m.unread ? "unread" : ""}" data-act="inbox-open-msg" data-id="${esc(m.id)}" data-proto-id="mail-row-${esc(m.id)}">
      <span>${m.unread ? `<span class="mail-unread-dot" aria-label="Unread"></span>` : ""}</span>
      <span style="min-width:0;display:flex;flex-direction:column;gap:2px">
        <span class="mail-sender">${esc(m.from.replace(/<[^>]+>/, "").trim())}</span>
        <span class="mail-subject">${esc(m.subject)}</span>
        <span class="mail-snippet">${esc(m.snippet)}</span>
      </span>
      <span style="display:flex;flex-direction:column;align-items:flex-end;gap:6px;font-size:12px;color:var(--muted-foreground)">
        <span>${esc(m.time)}</span>
        <span style="display:inline-flex;gap:4px">
          ${m.hasAttachment ? icon("paperclip", "ico-sm") : ""}
          ${m.starred ? `<span style="color:var(--primary)">${icon("star", "ico-sm")}</span>` : ""}
        </span>
      </span>
    </button>`).join("")}</div>`;
}

function renderBrowser(S) {
  const active = S.browserTabs.find((t) => t.id === S.browserActiveTab) || S.browserTabs[0];
  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-browser">
    <div class="browser-bar ${S.browserPrivate ? "private" : ""}" data-proto-id="browser-bar">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <div class="browser-address">
        ${active && active.secure ? icon("lock", "ico-sm") : ""}
        <input style="flex:1;min-width:0;border:0;background:transparent;font-size:14px;outline:none" value="${esc(active ? active.url : "")}" data-input="browser-url" aria-label="Address" data-proto-id="browser-address-input" />
      </div>
      <button type="button" class="icon-btn" data-act="browser-toggle-tabs" aria-label="Tabs" data-proto-id="browser-tabs-btn"><span class="tab-count-box">${S.browserTabs.length}</span></button>
      <button type="button" class="icon-btn" data-act="browser-toggle-private" aria-label="Private mode" title="Toggle Private" data-proto-id="browser-private-btn">${icon("eye")}</button>
    </div>
    <div class="loading-track ${S.browserLoading || S.scenario === "loading" ? "active" : ""}"></div>
    <div class="chip-row" style="padding-top:8px">
      <button type="button" class="chip ${S.browserFindOpen ? "active" : ""}" data-act="browser-toggle-find">${icon("search", "ico-sm")} Find</button>
      <button type="button" class="chip ${S.browserLibraryOpen === "bookmarks" ? "active" : ""}" data-act="browser-library" data-kind="bookmarks">${icon("bookmark", "ico-sm")} Bookmarks</button>
      <button type="button" class="chip" data-act="browser-ask-alpha" data-proto-id="browser-ask-page">${icon("sparkles", "ico-sm")} Ask Alpha</button>
      <button type="button" class="chip" data-act="browser-ask-clear">${icon("trash", "ico-sm")} Clear data</button>
    </div>
    ${S.browserFindOpen ? `<div class="search-wrap" style="margin-top:0">${icon("search", "ico-sm")}<input class="search-input" placeholder="Find in page" value="${esc(S.browserFindQuery)}" data-input="browser-find" /></div>` : ""}
    <div class="screen-scroll" style="padding:8px 16px 110px">
      ${S.browserPrivate ? `<div class="banner banner-info" style="margin-bottom:12px" data-proto-id="browser-private-banner"><span>Private browsing — history and cookies are not kept.</span></div>` : ""}
      ${S.browserLibraryOpen ? `<div class="list-group" style="margin-bottom:14px" data-proto-id="browser-bookmarks">
        ${S.bookmarks.map((b) => `<button type="button" class="list-row" data-act="browser-open-url" data-url="${esc(b.url)}" data-title="${esc(b.title)}"><span class="list-row-icon">${icon("bookmark", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">${esc(b.title)}</span><span class="list-row-sub">${esc(b.url)}</span></span></button>`).join("")}
      </div>` : ""}
      ${active ? `<article class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="browser-page-card">
        <div style="font-size:12px;color:var(--muted-foreground)">${esc(active.url)}</div>
        <h2 class="display-font" style="margin:0;font-size:1.75rem">${esc(active.title)}</h2>
        ${active.title === "Google" ? `<label class="search-wrap" data-proto-id="google-search">${icon("search", "ico-sm")}<input type="search" class="search-input" aria-label="Search the web" /></label>` : `<p style="margin:0;font-size:15px;line-height:1.55">${esc(active.excerpt)}</p>`}
        ${active.sensitive ? `<div class="banner banner-warn"><span>Sensitive page — content is never shared with Ask Alpha.</span></div>` : ""}
      </article>` : ""}
    </div>
    ${S.browserTabsOpen ? `<div class="modal-scrim" data-act="browser-toggle-tabs">
      <div class="modal-sheet" data-stop="1" data-proto-id="browser-tabs-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Tabs (${S.browserTabs.length})</h2>
          <button type="button" class="btn btn-sm btn-primary" data-act="browser-new-tab" data-proto-id="browser-new-tab-btn">${icon("plus", "ico-sm")} New tab</button>
        </div>
        <div class="list-group">
          ${S.browserTabs.map((t) => `<div class="list-row">
            <button type="button" style="flex:1;min-width:0;text-align:left" data-act="browser-select-tab" data-id="${esc(t.id)}">
              <div class="list-row-title" style="${t.id === S.browserActiveTab ? "color:var(--primary)" : ""}">${esc(t.title)}</div>
              <div class="list-row-sub">${esc(t.url)}</div>
            </button>
            <button type="button" class="icon-btn" data-act="browser-close-tab" data-id="${esc(t.id)}" aria-label="Close tab">${icon("x", "ico-sm")}</button>
          </div>`).join("")}
        </div>
      </div>
    </div>` : ""}
    ${S.browserClearConfirm ? `<div class="dialog-scrim" data-proto-id="browser-clear-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Clear all browsing data?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Removes history, cookies, and cached site data.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-sm btn-secondary" data-act="browser-cancel-clear">Cancel</button>
          <button type="button" class="btn btn-sm btn-destructive" data-act="browser-confirm-clear">Clear</button>
        </div>
      </div>
    </div>` : ""}
  </div>`;
}

function renderCalendar(S) {
  const days = [
    { d: 30, w: "Sun" }, { d: 1, w: "Mon" }, { d: 2, w: "Tue" }, { d: 3, w: "Wed" },
    { d: 4, w: "Thu" }, { d: 5, w: "Fri" }, { d: 6, w: "Sat" },
  ];
  const openEv = S.calendarOpenEventId ? S.events.find((e) => e.id === S.calendarOpenEventId) : null;
  if (openEv) {
    return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-calendar-event">
      <header class="app-header detail">
        <button type="button" class="icon-btn" data-act="cal-close-event" aria-label="Back to Calendar">${icon("chevronLeft")}</button>
        <h1>Event</h1>
        <button type="button" class="icon-btn" data-act="cal-delete-event" data-id="${esc(openEv.id)}" aria-label="Delete event" data-proto-id="cal-delete-btn">${icon("trash")}</button>
      </header>
      <div class="screen-scroll" style="padding:12px 20px 110px;display:flex;flex-direction:column;gap:14px">
        <h2 class="display-font" style="margin:0;font-size:2.2rem;line-height:1.05">${esc(openEv.title)}</h2>
        <div style="font-size:15px;color:var(--muted-foreground)">${esc(openEv.time)} · ${esc(openEv.origin)}</div>
        ${openEv.location ? `<div class="card-quiet" style="display:flex;align-items:center;gap:10px">${icon("maps", "ico-sm")} <span>${esc(openEv.location)}</span></div>` : ""}
        ${openEv.notes ? `<p style="margin:0;font-size:15px;line-height:1.55">${esc(openEv.notes)}</p>` : ""}
        ${openEv.rsvp ? `<div style="display:flex;flex-direction:column;gap:8px" data-proto-id="cal-rsvp-group">
          <span style="font-size:12px;color:var(--muted-foreground);font-weight:600;text-transform:uppercase;letter-spacing:0.1em">Response</span>
          <div class="tabs-list">${["Going", "Maybe", "Not going"].map((r) => `
            <button type="button" class="tab-trigger ${openEv.rsvp === r ? "active" : ""}" data-act="cal-rsvp" data-id="${esc(openEv.id)}" data-rsvp="${r}">${r}</button>`).join("")}
          </div>
        </div>` : ""}
      </div>
    </div>`;
  }

  const dayEvents = S.scenario === "empty" ? [] : S.events.filter((e) => e.day === S.calendarDay);
  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-calendar">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <h1>December</h1>
      <button type="button" class="icon-btn primary" data-act="cal-open-editor" aria-label="New event" data-proto-id="cal-new-btn">${icon("plus")}</button>
    </header>
    <div style="padding:0 16px 8px">
      <div class="tabs-list" data-proto-id="cal-layout-tabs">
        <button type="button" class="tab-trigger ${S.calendarLayout === "Agenda" ? "active" : ""}" data-act="cal-layout" data-layout="Agenda">Schedule</button>
        <button type="button" class="tab-trigger ${S.calendarLayout === "Timeline" ? "active" : ""}" data-act="cal-layout" data-layout="Timeline">Day</button>
      </div>
    </div>
    <div class="week-strip" data-proto-id="cal-week-strip">
      ${days.map((item) => `<button type="button" class="day-pill ${S.calendarDay === item.d ? "selected" : ""}" data-act="cal-select-day" data-day="${item.d}">
        <span style="opacity:0.75">${item.w}</span>
        <span class="day-pill-num">${item.d}</span>
      </button>`).join("")}
    </div>
    <div class="screen-scroll" style="padding:4px 16px 110px;display:flex;flex-direction:column;gap:10px">
      ${S.calendarAgentReview ? `<div class="decision-card" data-proto-id="cal-agent-review">
        <div class="decision-row">
          <div style="flex:1;min-width:0">
            <div style="font-size:14px;font-weight:600">Alpha proposed: Move Demo to 2:00 PM</div>
            <div style="font-size:13px;color:var(--muted-foreground)">Thu Dec 4 · Studio B (from Maya's email)</div>
          </div>
          <button type="button" class="btn btn-sm btn-primary" data-act="cal-approve-agent">Approve</button>
        </div>
        <div class="decision-row">
          <span style="flex:1;font-size:13px;color:var(--muted-foreground)">Keep things as they are.</span>
          <button type="button" class="decision-decline-btn" data-act="cal-decline-agent">Decline</button>
        </div>
      </div>` : ""}
      ${dayEvents.length === 0
        ? `<div class="empty-state" data-proto-id="cal-empty">${icon("calendar", "ico-xl")}<strong style="color:var(--foreground)">Nothing scheduled</strong><span>Tap + to add an event.</span></div>`
        : `<div class="list-group" data-proto-id="cal-events-list">${dayEvents.map((ev) => `
          <button type="button" class="list-row" data-act="cal-open-event" data-id="${esc(ev.id)}">
            <span class="list-row-icon" style="${ev.origin === "Alpha" ? "background:var(--alpha);color:var(--alpha-foreground)" : ""}">${icon(ev.origin === "Reminder" ? "reminders" : "calendar", "ico-sm")}</span>
            <span class="list-row-body">
              <span class="list-row-title">${esc(ev.title)}</span>
              <span class="list-row-sub">${esc(ev.time)} · ${esc(ev.origin)}</span>
            </span>
            <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
          </button>`).join("")}</div>`}
    </div>
    ${S.calendarEditorOpen ? `<div class="modal-scrim" data-act="cal-close-editor">
      <div class="modal-sheet" data-stop="1" data-proto-id="cal-editor-sheet">
        <h2 class="display-font" style="margin:0;font-size:1.5rem">New event</h2>
        <input class="field" placeholder="Event title" id="cal-new-title" value="Hardware sync" />
        <input class="field" placeholder="Time" id="cal-new-time" value="3:00 PM – 3:30 PM" />
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="cal-close-editor">Cancel</button>
          <button type="button" class="btn btn-primary" style="flex:1" data-act="cal-save-event" data-proto-id="cal-save-btn">Save</button>
        </div>
      </div>
    </div>` : ""}
  </div>`;
}

function renderCamera(S) {
  const denied = S.cameraPermission === "denied";
  const light = S.cameraMode === "Video" ? "Light" : "Flash";
  return `<div class="camera-screen" data-proto-id="view-camera">
    <div class="camera-top">
      <button type="button" class="icon-btn" style="color:oklch(1 0 0)" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <div style="display:flex;gap:8px;align-items:center">
        ${S.cameraRecording ? `<span style="padding:4px 10px;border-radius:999px;background:var(--record);font-size:12px;font-weight:700" class="tabular" data-proto-id="camera-rec-timer">REC ${fmtTime(S.cameraRecordSec)}</span>` : ""}
        ${!denied && !S.cameraRecording && S.cameraLens === "Back" ? `<div role="radiogroup" aria-label="${light}" data-proto-id="camera-flash-btn">
          ${(S.cameraMode === "Video" ? ["Off", "On"] : ["Off", "Auto", "On"]).map((setting) => `<button type="button" class="proto-pill" role="radio" aria-checked="${setting === S.cameraFlash}" aria-label="${light} ${setting.toLowerCase()}" data-act="cam-flash" data-setting="${setting}">${setting}</button>`).join("")}
        </div>` : ""}
        <button type="button" class="proto-pill" style="background:oklch(1 0 0 / 0.14);color:oklch(1 0 0)" data-act="cam-timer" data-proto-id="camera-timer-btn">${S.cameraTimer}</button>
      </div>
      <button type="button" class="icon-btn" style="color:oklch(1 0 0)" data-act="cam-lens" aria-label="Switch to ${S.cameraLens === "Back" ? "front" : "back"} camera" data-proto-id="camera-lens-btn" ${denied || S.cameraRecording ? "disabled" : ""}>${icon("switchCam")}</button>
    </div>
    ${denied
      ? `<div style="flex:1;margin:16px;border-radius:22px;background:var(--camera-panel);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:12px;padding:24px;text-align:center" data-proto-id="camera-permission-panel">
          ${icon("camera", "ico-xl")}
          <strong>Camera access needed</strong>
          <span style="font-size:14px;opacity:0.8">Allow Camera in Android permissions to frame and capture shots.</span>
          <button type="button" class="btn btn-primary" data-act="cam-grant">Allow camera</button>
        </div>`
      : `<div class="camera-viewfinder" data-act="cam-focus" data-proto-id="camera-viewfinder">
          <div class="camera-grid"></div>
          <div class="camera-focus-box" style="left:${S.cameraFocus.x}%;top:${S.cameraFocus.y}%"></div>
          <div style="position:absolute;bottom:12px;left:14px;font-size:12px;opacity:0.75">${S.cameraLens} lens · ${S.cameraZoom}</div>
        </div>`}
    <div class="camera-zoom-row" data-proto-id="camera-zoom-row">
      ${[".5", "1×", "2", "5"].map((z) => `<button type="button" class="zoom-chip ${S.cameraZoom === z ? "active" : ""}" data-act="cam-zoom" data-zoom="${z}">${z}</button>`).join("")}
    </div>
    <div style="display:flex;justify-content:center;gap:18px;padding:4px 0 8px;font-size:13px;font-weight:600" role="radiogroup" aria-label="Camera mode" data-proto-id="camera-mode-row">
      ${["Photo", "Video"].map((mode) => `<button type="button" style="color:${S.cameraMode === mode ? "var(--camera-focus)" : "oklch(1 0 0 / 0.65)"}" role="radio" aria-label="${mode} mode" aria-checked="${S.cameraMode === mode}" data-act="cam-mode" data-mode="${mode}" ${denied || S.cameraRecording ? "disabled" : ""}>${mode}</button>`).join("")}
    </div>
    <div class="camera-controls">
      <button type="button" class="proto-pill" style="background:oklch(1 0 0 / 0.14);color:oklch(1 0 0)" data-act="nav" data-view="Photos" data-proto-id="camera-gallery-btn">${icon("photos", "ico-sm")} ${S.cameraCapturedCount}</button>
      <button type="button" class="shutter-outer" data-act="cam-shutter" aria-label="${S.cameraMode === "Video" ? (S.cameraRecording ? "Stop recording" : "Record video") : "Take photo"}" data-proto-id="camera-shutter-btn">
        <span class="shutter-inner ${S.cameraRecording ? "recording" : S.cameraMode === "Video" ? "video" : ""}"></span>
      </button>
      <button type="button" class="proto-pill" style="background:oklch(1 0 0 / 0.14);color:oklch(1 0 0)" data-act="cam-toggle-perm">${denied ? "Grant" : "Lock"}</button>
    </div>
  </div>`;
}

function renderClock(S) {
  const tabs = [
    ["Alarms", "Alarms", "alarm"],
    ["Timers", "Timers", "timer"],
    ["Stopwatch", "Stopwatch", "gauge"],
    ["World", "World", "browser"],
  ];
  let content = "";
  if (S.clockTab === "Alarms") {
    content = `<div style="display:flex;flex-direction:column;gap:12px" data-proto-id="clock-alarms">
      <div class="list-group">${S.alarms.map((a) => `
        <div class="list-row">
          <div class="list-row-body">
            <div style="display:flex;align-items:baseline;gap:6px"><span class="clock-figure" style="font-size:2rem">${esc(a.time)}</span><span style="font-size:13px;color:var(--muted-foreground)">${esc(a.meridiem)}</span></div>
            <div class="list-row-sub">${esc(a.label)} · ${esc(a.repeat)}</div>
          </div>
          <button type="button" class="switch" role="switch" aria-checked="${a.enabled}" aria-label="Toggle ${esc(a.label)}" data-act="clock-toggle-alarm" data-id="${esc(a.id)}"></button>
        </div>`).join("")}</div>
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-primary" style="flex:1" data-act="clock-add-alarm" data-proto-id="clock-add-alarm-btn">${icon("plus", "ico-sm")} Add alarm</button>
        <button type="button" class="btn btn-secondary" data-act="clock-ring-demo" data-proto-id="clock-test-ring">Test ring</button>
      </div>
    </div>`;
  } else if (S.clockTab === "Timers") {
    content = `<div style="display:flex;flex-direction:column;gap:12px" data-proto-id="clock-timers">
      ${S.timers.map((t) => `<div class="card" style="display:flex;align-items:center;justify-content:space-between;gap:12px">
        <div>
          <div style="font-size:13px;color:var(--muted-foreground)">${esc(t.label)}</div>
          <div class="clock-figure">${fmtTime(t.remaining)}</div>
        </div>
        <div style="display:flex;gap:6px">
          <button type="button" class="icon-btn primary" data-act="clock-toggle-timer" data-id="${esc(t.id)}" aria-label="${t.running ? "Pause" : "Start"}">${icon(t.running ? "pause" : "play", "ico-sm")}</button>
          <button type="button" class="icon-btn" data-act="clock-reset-timer" data-id="${esc(t.id)}" aria-label="Reset">${icon("refresh", "ico-sm")}</button>
        </div>
      </div>`).join("")}
    </div>`;
  } else if (S.clockTab === "Stopwatch") {
    content = `<div style="display:flex;flex-direction:column;align-items:center;gap:18px;padding-top:16px" data-proto-id="clock-stopwatch">
      <div class="stopwatch-figure">${fmtStopwatch(S.stopwatch.elapsedMs)}</div>
      <div style="display:flex;gap:10px">
        <button type="button" class="btn btn-secondary" data-act="sw-lap">${S.stopwatch.running ? "Lap" : "Reset"}</button>
        <button type="button" class="btn btn-primary" data-act="sw-toggle" data-proto-id="sw-toggle-btn">${S.stopwatch.running ? "Pause" : "Start"}</button>
      </div>
      <div class="list-group" style="width:100%">
        ${S.stopwatch.laps.map((lap, i) => `<div class="list-row"><span class="list-row-title">Lap ${S.stopwatch.laps.length - i}</span><span class="list-row-end mono tabular">${esc(lap)}</span></div>`).join("")}
      </div>
    </div>`;
  } else {
    content = `<div class="list-group" data-proto-id="clock-world">
      ${S.worldClocks.map((w) => `<div class="list-row"><span class="list-row-body"><span class="list-row-title">${esc(w.city)}</span><span class="list-row-sub">${esc(w.offset)}</span></span><span class="clock-figure" style="font-size:1.5rem">${esc(w.time)}</span></div>`).join("")}
    </div>`;
  }

  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-clock">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <h1>Clock</h1>
    </header>
    <div style="padding:0 16px 12px">
      <div class="tabs-list" data-proto-id="clock-tabs">
        ${tabs.map(([val, label, ico]) => `<button type="button" class="tab-trigger ${S.clockTab === val ? "active" : ""}" data-act="clock-tab" data-tab="${val}">${icon(ico, "ico-sm")} ${label}</button>`).join("")}
      </div>
    </div>
    <div class="screen-scroll" style="padding:0 16px 110px">${content}</div>
  </div>`;
}

function renderContacts(S) {
  const open = S.contactsOpenId ? S.contacts.find((c) => c.id === S.contactsOpenId) : null;
  const labelFor = (label, index) => index === 0 ? label : `${label} ${index + 1}`;
  const contactValues = (label, values) => values.map((value, index) => `<div class="list-row"><span class="list-row-body"><span class="list-row-sub">${labelFor(label, index)}</span><span class="list-row-title">${esc(value)}</span></span></div>`).join("");
  if (open) {
    return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-contact-detail">
      <header class="app-header detail">
        <button type="button" class="icon-btn" data-act="ct-close" aria-label="Back to Contacts">${icon("chevronLeft")}</button>
        <h1>Contact</h1>
        <button type="button" class="icon-btn" data-act="ct-delete" data-id="${esc(open.id)}" aria-label="Delete contact">${icon("trash")}</button>
      </header>
      <div class="screen-scroll" style="padding:12px 20px 110px;display:flex;flex-direction:column;align-items:center;gap:14px">
        <div class="avatar avatar-lg">${esc(open.initials)}</div>
        <h2 class="display-font" style="margin:0;font-size:2.1rem;text-align:center">${esc(open.name)}</h2>
        <div style="font-size:14px;color:var(--muted-foreground)">${esc(open.role)}</div>
        <div style="display:flex;gap:10px;width:100%">
          <button type="button" class="btn btn-primary" style="flex:1" data-act="ct-call" data-name="${esc(open.name)}" data-proto-id="ct-call-btn">${icon("phone", "ico-sm")} Call</button>
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="nav" data-view="Messages" data-proto-id="ct-msg-btn">${icon("messages", "ico-sm")} Message</button>
        </div>
        <div class="list-group" style="width:100%">
          ${contactValues("Phone", open.phones)}
          ${contactValues("Email", open.emails)}
          ${open.notes ? contactValues("Notes", [open.notes]) : ""}
        </div>
      </div>
    </div>`;
  }

  const q = S.contactsQuery.trim().toLowerCase();
  const list = S.scenario === "empty" ? [] : S.contacts.filter((c) => !q || c.name.toLowerCase().includes(q) || c.emails.some((email) => email.toLowerCase().includes(q)));
  const draft = S.contactsDraft;
  const inputs = (label, field, type) => draft[field].map((value, index) => {
    const name = labelFor(label, index);
    return `<input class="field" type="${type}" aria-label="${name}" placeholder="${name}" value="${esc(value)}" data-input="ct-draft" data-field="${field}" data-slot="${index}" data-proto-id="ct-draft-${field}-${index}" />`;
  }).join("");
  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-contacts">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <h1>Contacts</h1>
      <button type="button" class="icon-btn primary" data-act="ct-open-editor" aria-label="Add contact" data-proto-id="ct-add-btn">${icon("plus")}</button>
    </header>
    <div class="search-wrap">${icon("search", "ico-sm")}<input class="search-input" type="search" placeholder="Search contacts" value="${esc(S.contactsQuery)}" data-input="ct-query" /></div>
    <div class="screen-scroll" style="padding:0 16px 110px">
      ${list.length === 0
        ? `<div class="empty-state" data-proto-id="ct-empty">${icon("contacts", "ico-xl")}<strong style="color:var(--foreground)">No contacts</strong></div>`
        : `<div class="list-group" data-proto-id="ct-list">${list.map((c) => `
          <button type="button" class="list-row" data-act="ct-open" data-id="${esc(c.id)}">
            <span class="avatar">${esc(c.initials)}</span>
            <span class="list-row-body">
              <span class="list-row-title">${esc(c.name)}</span>
              <span class="list-row-sub">${esc(c.role)}</span>
            </span>
            <span class="list-row-end">${c.favorite ? `<span style="color:var(--primary)">${icon("star", "ico-sm")}</span>` : ""}</span>
          </button>`).join("")}</div>`}
    </div>
    ${draft ? `<div class="modal-scrim" data-act="ct-close-editor">
      <div class="modal-sheet" role="dialog" aria-label="New contact" data-stop="1" data-proto-id="ct-editor-sheet">
        <h2 class="display-font" style="margin:0;font-size:1.5rem">New contact</h2>
        <div style="display:grid;gap:8px">
          <input class="field" aria-label="First name" placeholder="First name" value="${esc(draft.givenName)}" data-input="ct-draft" data-field="givenName" data-proto-id="ct-draft-first-name" />
          <input class="field" aria-label="Last name" placeholder="Last name" value="${esc(draft.familyName)}" data-input="ct-draft" data-field="familyName" data-proto-id="ct-draft-last-name" />
          ${inputs("Phone", "phones", "tel")}
          ${inputs("Email", "emails", "email")}
          <textarea class="field" aria-label="Notes" placeholder="Notes" rows="3" data-input="ct-draft" data-field="notes" data-proto-id="ct-draft-notes">${esc(draft.notes)}</textarea>
          <div style="display:flex;gap:8px">
            ${draft.phones.length < 32 ? `<button type="button" class="btn btn-secondary" data-act="ct-add-field" data-field="phones" data-proto-id="ct-add-phone">Add phone</button>` : ""}
            ${draft.emails.length < 32 ? `<button type="button" class="btn btn-secondary" data-act="ct-add-field" data-field="emails" data-proto-id="ct-add-email">Add email</button>` : ""}
          </div>
        </div>
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="ct-close-editor">Cancel</button>
          <button type="button" class="btn btn-primary" style="flex:1" data-act="ct-save">Save</button>
        </div>
      </div>
    </div>` : ""}
  </div>`;
}

function renderFiles(S) {
  const cats = ["Downloads", "Images", "Videos", "Audio", "Documents"];
  const q = S.filesQuery.trim().toLowerCase();
  const base = S.files.filter((f) => (S.filesTrashOpen ? f.trashed : !f.trashed));
  const filtered = S.scenario === "empty" ? [] : base.filter((f) => {
    const catOk = !S.filesCategory || (S.filesCategory === "Images" && f.kind === "Image") || (S.filesCategory === "Audio" && f.kind === "Audio") || (S.filesCategory === "Documents" && (f.kind === "Document" || f.kind === "Pdf"));
    const qOk = !q || f.name.toLowerCase().includes(q);
    return catOk && qOk;
  });
  const folders = filtered.filter((f) => f.kind === "Folder");
  const docs = filtered.filter((f) => f.kind !== "Folder");
  const sortFn = (a, b) => S.filesSort === "Name Z–A" ? b.name.localeCompare(a.name) : a.name.localeCompare(b.name);
  const ordered = [...folders.sort(sortFn), ...docs.sort(sortFn)];
  const preview = S.filesPreviewId ? S.files.find((f) => f.id === S.filesPreviewId) : null;

  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-files">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="${S.filesTrashOpen ? "files-toggle-trash" : "back"}" aria-label="Back">${icon("chevronLeft")}</button>
      <h1>${S.filesTrashOpen ? "Trash" : "Files"}</h1>
      <button type="button" class="icon-btn" data-act="files-scan" aria-label="Scan document" data-proto-id="files-scan-btn">${icon("scan")}</button>
      <button type="button" class="icon-btn" data-act="files-toggle-sort" aria-label="Sort" data-proto-id="files-sort-btn">${icon("filter")}</button>
      <button type="button" class="icon-btn" data-act="files-toggle-trash" aria-label="Trash" data-proto-id="files-trash-btn">${icon("trash")}</button>
    </header>
    <div class="search-wrap">${icon("search", "ico-sm")}<input class="search-input" type="search" placeholder="Search files" value="${esc(S.filesQuery)}" data-input="files-query" /></div>
    ${!S.filesTrashOpen ? `<div class="chip-row" data-proto-id="files-categories">
      <button type="button" class="chip ${!S.filesCategory ? "active" : ""}" data-act="files-cat" data-cat="">All</button>
      ${cats.map((c) => `<button type="button" class="chip ${S.filesCategory === c ? "active" : ""}" data-act="files-cat" data-cat="${c}">${c}</button>`).join("")}
    </div>` : ""}
    ${S.filesSortOpen ? `<div style="padding:0 16px 8px"><div class="card" style="display:flex;flex-wrap:wrap;gap:6px" data-proto-id="files-sort-menu">
      ${["Name A–Z", "Name Z–A", "Newest first", "Largest first"].map((s) => `<button type="button" class="chip ${S.filesSort === s ? "active" : ""}" data-act="files-set-sort" data-sort="${s}">${s}</button>`).join("")}
    </div></div>` : ""}
    <div class="screen-scroll" style="padding:0 16px 110px">
      ${ordered.length === 0
        ? `<div class="empty-state" data-proto-id="files-empty">${icon("files", "ico-xl")}<strong style="color:var(--foreground)">${S.filesTrashOpen ? "Trash is empty" : "No files"}</strong></div>`
        : `<div class="list-group" data-proto-id="files-list">${ordered.map((f) => `
          <div class="list-row">
            <button type="button" style="display:flex;align-items:center;gap:12px;flex:1;min-width:0;text-align:left" data-act="files-preview" data-id="${esc(f.id)}">
              <span class="list-row-icon">${icon(f.kind === "Folder" ? "files" : f.kind === "Image" ? "photos" : "fileText", "ico-sm")}</span>
              <span class="list-row-body">
                <span class="list-row-title">${esc(f.name)}</span>
                <span class="list-row-sub">${esc(f.kind)} · ${esc(f.size)} · ${esc(f.date)}</span>
              </span>
            </button>
            ${S.filesTrashOpen
              ? `<button type="button" class="btn btn-sm btn-secondary" data-act="files-restore" data-id="${esc(f.id)}">Restore</button>`
              : `<button type="button" class="icon-btn" data-act="files-trash-item" data-id="${esc(f.id)}" aria-label="Move to Trash">${icon("trash", "ico-sm")}</button>`}
          </div>`).join("")}</div>`}
    </div>
    ${preview ? `<div class="modal-scrim" data-act="files-close-preview">
      <div class="modal-sheet" data-stop="1" data-proto-id="files-preview-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.4rem">${esc(preview.name)}</h2>
          <button type="button" class="icon-btn" data-act="files-close-preview" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="card-quiet" style="font-size:13.5px;display:flex;flex-direction:column;gap:4px">
          <div><strong>Type:</strong> ${esc(preview.kind)}</div>
          <div><strong>Size:</strong> ${esc(preview.size)}</div>
          <div><strong>Modified:</strong> ${esc(preview.date)}</div>
          <div><strong>Location:</strong> /${esc(preview.parent)}</div>
        </div>
        <button type="button" class="btn btn-primary" data-act="files-close-preview">Done</button>
      </div>
    </div>` : ""}
    ${S.filesScanOpen ? `<div class="modal-scrim" data-act="files-scan">
      <div class="modal-sheet" data-stop="1" data-proto-id="files-scan-sheet">
        <h2 class="display-font" style="margin:0;font-size:1.5rem">Document scan</h2>
        <div class="card-quiet" style="height:120px;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:8px">
          ${icon("scan", "ico-lg")}
          <span style="font-size:13px;color:var(--muted-foreground)">OCR ready · 1 page captured</span>
        </div>
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="files-scan">Cancel</button>
          <button type="button" class="btn btn-primary" style="flex:1" data-act="files-save-scan">Save searchable PDF</button>
        </div>
      </div>
    </div>` : ""}
  </div>`;
}

function renderAccountPanel(S) {
  const signedIn = S.accountSignedIn && S.scenario !== "signed-out";
  const localMode = S.accountAiMode === "local";
  const step = S.signInFlow.step;

  if (step !== "Closed") {
    return `<div class="card" style="display:flex;flex-direction:column;gap:12px" data-proto-id="account-signin-flow">
      <div style="display:flex;align-items:center;justify-content:space-between">
        <strong style="font-size:16px">Sign in to Alpha Cloud</strong>
        <button type="button" class="btn btn-sm btn-ghost" data-act="signin-cancel">Back</button>
      </div>
      ${S.scenario === "offline" ? `<div class="banner banner-warn">Offline</div>` : ""}
      ${S.signInFlow.trouble ? `<div class="banner banner-destructive">${esc(S.signInFlow.trouble)}</div>` : ""}
      ${step === "Choose" ? `
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-sm ${S.signInFlow.method === "Email" ? "btn-primary" : "btn-secondary"}" data-act="signin-method" data-method="Email">Email</button>
          <button type="button" class="btn btn-sm ${S.signInFlow.method === "Phone" ? "btn-primary" : "btn-secondary"}" data-act="signin-method" data-method="Phone">Phone</button>
        </div>
        <input class="field" placeholder="${S.signInFlow.method === "Phone" ? "+1 (415) 555-0199" : "name@example.com"}" value="${esc(S.signInFlow.address)}" data-input="signin-address" data-proto-id="signin-address-input" />
        <button type="button" class="btn btn-primary btn-full" data-act="signin-send-code" data-proto-id="signin-send-code">Send code</button>
        <button type="button" class="btn btn-outline btn-full" data-act="signin-google" data-proto-id="signin-google-btn">Continue with Google</button>
      ` : step === "Code" ? `
        <div style="font-size:13.5px;color:var(--muted-foreground)">Enter the 6-digit code sent to ${esc(S.signInFlow.address)}.</div>
        <input class="field mono" placeholder="000000" value="${esc(S.signInFlow.code)}" data-input="signin-code" data-proto-id="signin-code-input" />
        <div style="display:flex;gap:8px">
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="signin-wrong-code">Wrong code</button>
          <button type="button" class="btn btn-primary" style="flex:1" data-act="signin-verify" data-proto-id="signin-verify-btn">Verify</button>
        </div>
      ` : `
        <div style="font-size:13.5px;color:var(--muted-foreground)">Second check — confirm your authenticator code.</div>
        <button type="button" class="btn btn-primary btn-full" data-act="signin-complete">Complete sign-in</button>
      `}
    </div>`;
  }

  let tabBody = "";
  if (S.accountTab === "overview") {
    tabBody = `<div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="account-overview-card">
      <div style="display:flex;align-items:center;justify-content:space-between;gap:8px">
        <strong style="font-size:15px">Alpha Cloud session</strong>
        <span class="status-dot-wrap"><span class="status-dot ${signedIn || localMode ? "ok" : ""}"></span>${signedIn ? "Signed in" : localMode ? "On-device AI" : "Signed out"}</span>
      </div>
      <div style="font-size:13.5px;color:var(--muted-foreground)">${signedIn ? "alex@alphacompute.ai" : localMode ? S.accountLocalModel : "Sign-in required for Cloud AI & synced services."}</div>
      ${S.accountRenewSoon ? `<div class="banner banner-warn">Sign-in expires soon</div>` : ""}
      <div style="display:flex;flex-wrap:wrap;gap:8px">
        ${!signedIn || S.accountRenewSoon ? `<button type="button" class="btn btn-sm btn-primary" data-act="signin-begin" data-proto-id="account-signin-btn">${S.accountRenewSoon ? "Renew sign-in" : "Sign in"}</button>` : ""}
        ${!signedIn && !localMode ? `<button type="button" class="btn btn-sm btn-secondary" data-act="account-use-local">Use on-device AI</button>` : ""}
        ${signedIn ? `<button type="button" class="btn btn-sm btn-secondary" data-act="account-ask-signout" data-proto-id="account-signout-btn">Sign out</button>` : ""}
      </div>
    </div>`;
  } else if (S.accountTab === "billing") {
    tabBody = `<div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="account-billing-card">
      <div style="display:flex;justify-content:space-between;align-items:center">
        <strong>${esc(S.accountPlan)}</strong>
        <span class="status-dot-wrap"><span class="status-dot ok"></span>Active</span>
      </div>
      <div style="font-size:13px;color:var(--muted-foreground)">Included allowance used: ${S.accountCreditsPct}%</div>
      <div style="height:8px;border-radius:999px;background:var(--secondary);overflow:hidden"><div style="width:${S.accountCreditsPct}%;height:100%;background:var(--alpha)"></div></div>
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-sm btn-primary" data-act="toast-msg" data-text="Opened Alpha Cloud billing in Browser">Manage plan</button>
        <button type="button" class="btn btn-sm btn-secondary" data-act="toast-msg" data-text="Referral code copied">Redeem code</button>
      </div>
    </div>`;
  } else if (S.accountTab === "provider") {
    tabBody = `<div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="account-provider-card">
      <strong>AI Provider</strong>
      <div class="tabs-list">
        <button type="button" class="tab-trigger ${S.accountAiMode === "cloud" ? "active" : ""}" data-act="account-ai-mode" data-mode="cloud">Alpha Cloud</button>
        <button type="button" class="tab-trigger ${S.accountAiMode === "local" ? "active" : ""}" data-act="account-ai-mode" data-mode="local">On-device</button>
      </div>
      <div style="font-size:13px;color:var(--muted-foreground)">${S.accountAiMode === "cloud" ? "Using Alpha Cloud frontier routing under your active session." : `Running locally with ${S.accountLocalModel} — works offline.`}</div>
    </div>`;
  } else {
    tabBody = `<div class="list-group" data-proto-id="account-google-list">
      ${S.googleAccounts.map((g, i) => `
        <div class="list-row"><span class="list-row-body"><span class="list-row-title">${esc(g.email)}</span><span class="list-row-sub">Connected Google account</span></span><span class="status-dot-wrap"><span class="status-dot ok"></span>Connected</span></div>
        <div class="list-row"><span class="list-row-body"><span class="list-row-title">Read Gmail</span><span class="list-row-sub">Allow agent to summarize Inbox</span></span><button type="button" class="switch" role="switch" aria-checked="${g.mailRead}" data-act="google-toggle" data-idx="${i}" data-key="mailRead"></button></div>
        <div class="list-row"><span class="list-row-body"><span class="list-row-title">Draft email</span><span class="list-row-sub">Sending always requires approval</span></span><button type="button" class="switch" role="switch" aria-checked="${g.mailDraft}" data-act="google-toggle" data-idx="${i}" data-key="mailDraft"></button></div>
        <div class="list-row"><span class="list-row-body"><span class="list-row-title">Calendar changes</span><span class="list-row-sub">Reviewed before writing</span></span><button type="button" class="switch" role="switch" aria-checked="${g.calWrite}" data-act="google-toggle" data-idx="${i}" data-key="calWrite"></button></div>
      `).join("")}
    </div>`;
  }

  return `<div style="display:flex;flex-direction:column;gap:12px" data-proto-id="account-panel">
    ${S.accountNotice === "SignedOut" ? `<div class="banner banner-info"><span>Signed out</span><button type="button" class="btn btn-sm btn-ghost" data-act="account-dismiss-notice">Dismiss</button></div>` : ""}
    <div class="tabs-list" data-proto-id="account-tabs">
      ${[["overview", "Overview"], ["billing", "Billing"], ["provider", "AI"], ["google", "Google"]].map(([v, l]) => `
        <button type="button" class="tab-trigger ${S.accountTab === v ? "active" : ""}" data-act="account-tab" data-tab="${v}">${l}</button>`).join("")}
    </div>
    ${tabBody}
    ${S.accountSignOutDialog ? `<div class="dialog-scrim" data-proto-id="account-signout-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Sign out of Alpha Cloud?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Removes saved Alpha Cloud sign-in.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-sm btn-secondary" data-act="account-cancel-signout">Keep signed in</button>
          <button type="button" class="btn btn-sm btn-destructive" data-act="account-confirm-signout">Confirm sign out</button>
        </div>
      </div>
    </div>` : ""}
  </div>`;
}

function renderSettings(S) {
  if (S.settingsPage === "Account") {
    return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-account">
      <header class="app-header detail">
        <button type="button" class="icon-btn" data-act="settings-page" data-page="Top" aria-label="Back to Settings">${icon("chevronLeft")}</button>
        <h1>Account</h1>
      </header>
      <div class="screen-scroll" style="padding:8px 16px 110px">${renderAccountPanel(S)}</div>
    </div>`;
  }
  if (S.settingsPage !== "Top") {
    return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-settings-sub">
      <header class="app-header detail">
        <button type="button" class="icon-btn" data-act="settings-page" data-page="Top" aria-label="Back to Settings">${icon("chevronLeft")}</button>
        <h1>${esc(S.settingsPage)}</h1>
      </header>
      <div class="screen-scroll" style="padding:8px 16px 110px;display:flex;flex-direction:column;gap:12px">
        ${S.settingsPage === "Display" ? `<div class="list-group">
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Dark appearance</span><span class="list-row-sub">True black surfaces</span></span><button type="button" class="switch" role="switch" aria-checked="${S.theme === "dark"}" data-act="toggle-theme"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Text size</span><span class="list-row-sub">${esc(S.prefs.textSize)}</span></span><button type="button" class="btn btn-sm btn-secondary" data-act="cycle-text-size">Cycle</button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Haptics</span><span class="list-row-sub">Tactile feedback on edits & switches</span></span><button type="button" class="switch" role="switch" aria-checked="${S.prefs.haptics}" data-act="pref-toggle" data-key="haptics"></button></div>
        </div>`
        : S.settingsPage === "Updates" ? `<div class="card" style="display:flex;flex-direction:column;gap:10px">
          <strong>Alpha OS ${S.updateState.available ? S.updateState.version + " ready" : "0.4.1 (up to date)"}</strong>
          <span style="font-size:13.5px;color:var(--muted-foreground)">Pages save drafts before any restart.</span>
          <button type="button" class="btn btn-primary" data-act="update-install">${S.updateState.installing ? "Installing…" : S.updateState.available ? "Install update" : "Check for updates"}</button>
        </div>`
        : S.settingsPage === "Activity" ? `<div class="list-group">
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Summarized Inbox (3 unread)</span><span class="list-row-sub">Read-only · 9:43 AM</span></span><span class="status-dot-wrap"><span class="status-dot ok"></span>Allowed</span></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Draft reply to Maya Chen</span><span class="list-row-sub">Awaiting owner approval</span></span><button type="button" class="btn btn-sm btn-primary" data-act="open-approval">Review</button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Emergency dial attempt</span><span class="list-row-sub">Blocked by invariant</span></span><span class="status-dot-wrap"><span class="status-dot err"></span>Refused</span></div>
        </div>`
        : `<div class="list-group">
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Proton Pass vault</span><span class="list-row-sub">18 saved entries · Biometric locked</span></span></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Wake word listener</span><span class="list-row-sub">Listen only when enabled</span></span><button type="button" class="switch" role="switch" aria-checked="${S.prefs.wakeWord}" data-act="pref-toggle" data-key="wakeWord"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Remote email images</span><span class="list-row-sub">Blocked by default for privacy</span></span><button type="button" class="switch" role="switch" aria-checked="${S.prefs.remoteImages}" data-act="pref-toggle" data-key="remoteImages"></button></div>
        </div>`}
      </div>
    </div>`;
  }

  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-settings">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <h1>Settings</h1>
    </header>
    <div class="screen-scroll" style="padding:4px 16px 110px;display:flex;flex-direction:column;gap:14px">
      <button type="button" class="card" style="display:flex;align-items:center;gap:12px;text-align:left" data-act="settings-page" data-page="Account" data-proto-id="settings-account-row">
        <span class="dock-alpha-btn" style="width:42px;height:42px">${alphaMark()}</span>
        <span class="list-row-body">
          <span class="list-row-title">Alpha Account</span>
          <span class="list-row-sub">${S.accountSignedIn && S.scenario !== "signed-out" ? "alex@alphacompute.ai · Pro" : "Sign in or use on-device AI"}</span>
        </span>
        ${icon("chevronRight", "ico-sm")}
      </button>
      <div class="list-group" data-proto-id="settings-list">
        ${[
          ["Display", "Appearance, text size & haptics", "sun"],
          ["Activity", "Agent actions, approvals & leases", "clipboardCheck"],
          ["Privacy & Passwords", "Permissions, listener & Proton Pass", "key"],
          ["Updates", S.updateState.available ? "Alpha OS 0.4.2 ready" : "Alpha OS 0.4.1", "download"],
        ].map(([p, sub, ico]) => `<button type="button" class="list-row" data-act="settings-page" data-page="${p}">
          <span class="list-row-icon">${icon(ico, "ico-sm")}</span>
          <span class="list-row-body"><span class="list-row-title">${p}</span><span class="list-row-sub">${sub}</span></span>
          <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
        </button>`).join("")}
      </div>
      <div class="list-group">
        <div class="list-row"><span class="list-row-icon">${icon("wifi", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Network</span><span class="list-row-sub">${S.scenario === "offline" ? "Offline" : "Alpha-5G · Wi-Fi connected"}</span></span></div>
        <div class="list-row"><span class="list-row-icon">${icon("battery", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Battery</span><span class="list-row-sub">84% · ~19 hr remaining</span></span></div>
        <button type="button" class="list-row" data-act="set-scenario" data-scenario="startup"><span class="list-row-icon">${icon("shield", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Review startup permissions</span><span class="list-row-sub">Walk through Android access</span></span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
      </div>
    </div>
  </div>`;
}

const telegramSamplePhoto = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==";

function renderTelegram(S) {
  const chats = [
    { id: "alex", name: "Alex Morgan", initials: "AM", photo: true, message: "Dinner at 7?" },
    { id: "clara", name: "Clara Lin", initials: "CL", photo: false, message: "See you tomorrow." },
  ];
  const { chat, menu, signedOut } = S.telegram;
  const selected = chats.find((item) => item.id === chat);
  const avatar = ({ initials, photo }) => photo && S.scenario !== "offline" && S.scenario !== "loading"
    ? `<img class="avatar" src="${telegramSamplePhoto}" alt="" style="object-fit:cover">`
    : `<span class="avatar" aria-hidden="true">${esc(initials)}</span>`;
  const options = menu ? `<div class="list-group" data-proto-id="telegram-options"><div class="list-row">${avatar({ initials: "TR", photo: true })}<span class="list-row-title">Taylor Ross</span></div><button type="button" class="list-row" data-act="telegram-sign-out">Sign out</button></div>` : "";
  const list = `<div class="list-group">${chats.map((item) => `<button type="button" class="list-row" data-act="telegram-open-chat" data-id="${item.id}" data-proto-id="telegram-chat-${item.id}">${avatar(item)}<span class="list-row-body"><span class="list-row-title">${esc(item.name)}</span><span class="list-row-sub">${esc(item.message)}</span></span></button>`).join("")}</div>`;
  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-telegram">
    <header class="app-header"><button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button><h1>${esc(selected?.name ?? "Telegram")}</h1>${signedOut ? "" : selected ? avatar(selected) : '<button type="button" class="icon-btn" data-act="telegram-options" aria-label="Telegram options">⋯</button>'}</header>
    <div class="screen-scroll">${signedOut
      ? '<div class="empty-state"><button type="button" class="btn btn-primary" data-act="telegram-sign-in">Sign in to Telegram</button></div>'
      : selected ? `<div class="list-row">${avatar(selected)}<span class="list-row-title">${esc(selected.message)}</span></div>` : options + list}</div>
  </div>`;
}

function renderOtherApp(S) {
  const v = S.view;
  if (v === "Telegram") return renderTelegram(S);
  let inner = "";
  if (v === "Phone") {
    inner = `<div style="padding:0 16px 12px"><div class="tabs-list">${["Recents", "Keypad", "Voicemail"].map((t) => `<button type="button" class="tab-trigger ${S.phoneTab === t ? "active" : ""}" data-act="phone-tab" data-tab="${t}">${t}</button>`).join("")}</div></div>
      ${S.phoneTab === "Keypad" ? `<div style="text-align:center;font-size:2rem;min-height:44px;padding:6px 16px" class="tabular">${esc(S.phoneNumber || " ")}</div>
        <div class="keypad-grid">${[["1", ""], ["2", "ABC"], ["3", "DEF"], ["4", "GHI"], ["5", "JKL"], ["6", "MNO"], ["7", "PQRS"], ["8", "TUV"], ["9", "WXYZ"], ["*", ""], ["0", "+"], ["#", ""]].map(([d, l]) => `
          <button type="button" class="keypad-key" data-act="phone-digit" data-digit="${d}"><span class="keypad-digit">${d}</span><span class="keypad-letters">${l}</span></button>`).join("")}</div>
        <div style="display:flex;justify-content:center;gap:16px;padding:12px">
          <button type="button" class="icon-btn dial" style="width:62px;height:62px" data-act="phone-call" aria-label="Dial">${icon("phone")}</button>
          ${S.phoneNumber ? `<button type="button" class="icon-btn" data-act="phone-bksp" aria-label="Backspace">${icon("x")}</button>` : ""}
        </div>`
      : `<div style="padding:0 16px"><div class="list-group">
          <button type="button" class="list-row" data-act="ct-call" data-name="Daniel Park"><span class="avatar">DP</span><span class="list-row-body"><span class="list-row-title" style="color:var(--destructive)">Daniel Park</span><span class="list-row-sub">Missed · 9:18 AM · Voicemail 0:24</span></span>${icon("phone", "ico-sm")}</button>
          <button type="button" class="list-row" data-act="ct-call" data-name="Maya Chen"><span class="avatar">MC</span><span class="list-row-body"><span class="list-row-title">Maya Chen</span><span class="list-row-sub">Outgoing · Yesterday 4:10 PM</span></span>${icon("phone", "ico-sm")}</button>
        </div></div>`}`;
  } else if (v === "Messages") {
    inner = `<div style="padding:0 16px"><div class="list-group">${S.smsThreads.map((t) => `
      <div class="list-row"><span class="avatar">${esc(t.name.split(" ").map((w) => w[0]).join(""))}</span><span class="list-row-body"><span class="list-row-title">${esc(t.name)}</span><span class="list-row-sub">${esc(t.last)}</span></span><span class="list-row-end">${esc(t.time)}</span></div>`).join("")}</div></div>`;
  } else if (v === "Notes") {
    inner = `<div style="padding:0 16px;display:flex;flex-direction:column;gap:10px">${S.notes.map((n) => `
      <div class="card"><div style="display:flex;justify-content:space-between;align-items:center"><strong>${esc(n.title)}</strong>${n.voice ? icon("mic", "ico-sm") : ""}</div><p style="margin:6px 0 4px;font-size:14px;color:var(--muted-foreground);line-height:1.45">${esc(n.body)}</p><span style="font-size:12px;color:var(--muted-foreground)">${esc(n.updated)}</span></div>`).join("")}</div>`;
  } else if (v === "Reminders") {
    inner = `<div style="padding:0 16px"><div class="list-group">${S.reminders.map((r) => `
      <button type="button" class="list-row" data-act="rem-toggle" data-id="${esc(r.id)}">
        <span class="list-row-icon" style="${r.done ? "background:var(--alpha);color:var(--alpha-foreground)" : ""}">${r.done ? icon("check", "ico-sm") : ""}</span>
        <span class="list-row-body"><span class="list-row-title" style="${r.done ? "text-decoration:line-through;color:var(--muted-foreground)" : ""}">${esc(r.title)}</span><span class="list-row-sub">${esc(r.due)} · ${esc(r.priority)}</span></span>
      </button>`).join("")}</div></div>`;
  } else if (v === "Photos") {
    const albums = S.photosTab === "Albums";
    inner = `<div style="padding:0 16px" data-proto-id="photos-sections">
      <div class="tabs-list" role="tablist" aria-label="Photos sections">${["Library", "Albums"].map((tab) => `<button type="button" class="tab-trigger ${S.photosTab === tab ? "active" : ""}" role="tab" aria-selected="${S.photosTab === tab}" data-act="photos-tab" data-tab="${tab}" data-proto-id="photos-${tab.toLowerCase()}">${tab}</button>`).join("")}</div>
      <div class="list-group" role="tabpanel" aria-label="${S.photosTab}">
        <div class="list-row"><span class="list-row-icon">${icon("photos")}</span><span class="list-row-body"><span class="list-row-title">${albums ? "Camera" : "Recents"}</span><span class="list-row-sub">${S.cameraCapturedCount} items</span></span></div>
      </div>
    </div>`;
  } else if (v === "Workflows") {
    inner = `<div style="padding:0 16px;display:flex;flex-direction:column;gap:12px">
      <div class="list-group">${S.workflows.map((w) => `
        <div class="list-row"><span class="list-row-icon">${icon("workflows", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">${esc(w.name)}</span><span class="list-row-sub">${esc(w.schedule)} · ${esc(w.status)}</span></span><button type="button" class="switch" role="switch" aria-checked="${w.enabled}" data-act="wf-toggle" data-id="${esc(w.id)}"></button></div>`).join("")}</div>
      <button type="button" class="btn btn-primary" data-act="open-approval">Review pending workflow approval</button>
    </div>`;
  } else if (v === "Wallet") {
    inner = `<div style="padding:0 16px;display:flex;flex-direction:column;gap:12px">
      <div class="card" style="background:var(--alpha);color:var(--alpha-foreground);border:0">
        <div style="font-size:12px;opacity:0.85">Resident Wallet · ${esc(S.wallet.address)}</div>
        <div class="display-font" style="font-size:2.4rem;margin:6px 0">${esc(S.wallet.balance)}</div>
        <div style="font-size:13px;opacity:0.85">${esc(S.wallet.eth)} · Keys sealed on device</div>
      </div>
      <div class="decision-card">
        <div class="decision-row">
          <div style="flex:1"><div style="font-weight:600;font-size:14px">Transfer ${esc(S.wallet.pendingTx.amount)} to ${esc(S.wallet.pendingTx.to)}</div><div style="font-size:13px;color:var(--muted-foreground)">${esc(S.wallet.pendingTx.memo)}</div></div>
          <button type="button" class="btn btn-sm btn-primary" data-act="toast-msg" data-text="Transfer signed and broadcast">Approve</button>
        </div>
        <div class="decision-row"><span style="flex:1;font-size:13px;color:var(--muted-foreground)">Keep things as they are.</span><button type="button" class="decision-decline-btn" data-act="toast-msg" data-text="Transfer declined">Decline</button></div>
      </div>
    </div>`;
  } else if (v === "Maps") {
    inner = `<div style="padding:0 16px;display:flex;flex-direction:column;gap:12px">
      <div style="height:240px;border-radius:var(--radius-home-card);background:linear-gradient(135deg,color-mix(in oklch,var(--map) 18%,var(--secondary)),var(--secondary));position:relative;overflow:hidden;border:1px solid var(--border);display:flex;align-items:center;justify-content:center">
        <div style="position:absolute;top:12px;left:12px;right:12px;border-radius:16px;background:var(--alpha-deep);color:var(--alpha-foreground);padding:12px 14px;display:flex;align-items:center;gap:10px;box-shadow:var(--shadow-banner)">
          ${icon("navigation")}
          <div><div style="font-weight:700;font-size:15px">0.4 mi · Turn right on Valencia St</div><div style="font-size:12px;opacity:0.85">8 min · Tartine Manufactory</div></div>
        </div>
        <span style="width:18px;height:18px;border-radius:999px;background:var(--map);box-shadow:0 0 0 6px color-mix(in oklch,var(--map) 25%,transparent)"></span>
      </div>
      <div class="chip-row" style="padding:0"><span class="chip active">Home</span><span class="chip">Studio B</span><span class="chip">SFO Terminal 3</span></div>
    </div>`;
  } else if (v === "Photos") {
    inner = `<div style="padding:0 16px;display:grid;grid-template-columns:repeat(3,1fr);gap:6px">
      ${["Enclosure v4", "Studio B", "Thermal map", "PCB rev C", "Golden Gate", "Receipt"].map((t, i) => `
        <div style="aspect-ratio:1;border-radius:14px;background:var(--secondary);display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px;padding:8px;text-align:center;font-size:12px;color:var(--muted-foreground)">
          ${icon("photos")}
          <span>${t}</span>
        </div>`).join("")}
    </div>`;
  } else {
    inner = `<div style="padding:0 16px"><div class="list-group">
      <div class="list-row"><span class="list-row-icon">${icon("slack", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">${esc(v)} held by resident agent</span><span class="list-row-sub">Connected · 2 unread mentions</span></span><span class="status-dot-wrap"><span class="status-dot ok"></span>Live</span></div>
      <div class="list-row"><span class="list-row-body"><span class="list-row-title">#hardware-pilot</span><span class="list-row-sub">Maya: Thermal test passed on unit #14</span></span><span class="list-row-end">9:20 AM</span></div>
    </div></div>`;
  }

  return `<div style="display:flex;flex-direction:column;height:100%" data-proto-id="view-${esc(v.toLowerCase())}">
    <header class="app-header">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back">${icon("chevronLeft")}</button>
      <h1>${esc(v)}</h1>
    </header>
    <div class="screen-scroll">${inner}</div>
  </div>`;
}

function renderAssistant(S) {
  const resting = S.assistantDetent === "bar";
  const full = S.assistantDetent === "full";
  if (resting && S.view === "Signal") return "";
  const written = S.assistantDraft.trim().length > 0 || S.assistantAttachments.length > 0;
  const activeTab = S.view === "Browser" ? S.browserTabs.find((t) => t.id === S.browserActiveTab) : null;
  const sensitive = Boolean((activeTab && activeTab.sensitive) || (S.view === "Signal" && P.isSignalSensitive && P.isSignalSensitive(S.signal)));

  if (resting) {
    return `<div class="dock-wrap" data-proto-id="ask-dock">
      <div class="dock-bar">
        <button type="button" class="dock-alpha-btn" data-act="asst-open" aria-label="Open conversation" data-proto-id="ask-dock-alpha">${alphaMark()}</button>
        <button type="button" class="icon-btn" data-act="asst-open-attach" aria-label="Attach or search" data-proto-id="ask-dock-plus">${icon("plus")}</button>
        <input class="dock-input" placeholder="Ask Alpha" value="${esc(S.assistantDraft)}" data-input="asst-draft" data-enter="asst-send" data-proto-id="ask-dock-input" />
        ${S.assistantStreaming
          ? `<button type="button" class="icon-btn solid" data-act="asst-stop" aria-label="Stop reply">${icon("square")}</button>`
          : written
            ? `<button type="button" class="icon-btn primary" data-act="asst-send" aria-label="Send" data-proto-id="ask-dock-send">${icon("arrowUp")}</button>`
            : `<button type="button" class="icon-btn" data-act="voice-open" aria-label="Talk" data-proto-id="ask-dock-mic">${icon("mic")}</button>`}
      </div>
    </div>`;
  }

  return `${!full ? `<button type="button" class="assistant-scrim" data-act="asst-minimize" aria-label="Minimize Ask Alpha" data-proto-id="ask-scrim"></button>` : ""}
  <section class="assistant-sheet ${full ? "full" : ""}" aria-label="Ask Alpha" data-proto-id="ask-sheet">
    <header class="assistant-header" data-proto-id="ask-header">
      <div style="display:flex;align-items:center;gap:8px;min-width:0">
        <button type="button" class="dock-alpha-btn" style="width:34px;height:34px" data-act="asst-home" aria-label="Go Home">${alphaMark()}</button>
        ${sensitive ? `<span class="context-chip sensitive" data-proto-id="ask-context-sensitive">${icon("lock", "ico-sm")} Private</span>` : `<span class="context-chip">${esc(S.view)}</span>`}
      </div>
      <button type="button" style="height:28px;width:44px;display:flex;align-items:center" data-act="asst-toggle-full" aria-label="Resize sheet"><span class="grabber"></span></button>
      <div style="display:flex;justify-content:flex-end;gap:2px">
        <button type="button" class="icon-btn" data-act="asst-tab" data-tab="${S.assistantTab === "history" ? "chat" : "history"}" aria-label="Chat history" data-proto-id="ask-history-btn">${icon("history", "ico-sm")}</button>
        <button type="button" class="icon-btn" data-act="asst-toggle-full" aria-label="${full ? "Shrink chat" : "Expand chat"}" data-proto-id="ask-resize-btn">${icon(full ? "minimize" : "maximize", "ico-sm")}</button>
        <button type="button" class="icon-btn" data-act="asst-minimize" aria-label="Minimize chat" data-proto-id="ask-close-btn">${icon("chevronDown")}</button>
      </div>
    </header>
    ${S.assistantTab === "history"
      ? `<div class="assistant-transcript" data-proto-id="ask-history-panel">
          <div style="display:flex;justify-content:space-between;align-items:center">
            <strong style="font-size:15px">Conversations</strong>
            <button type="button" class="btn btn-sm btn-primary" data-act="asst-new-chat" data-proto-id="ask-new-chat">${icon("plus", "ico-sm")} New</button>
          </div>
          <div class="list-group">${S.chats.map((c) => `
            <button type="button" class="list-row" data-act="asst-pick-chat" data-id="${esc(c.id)}">
              <span class="list-row-body"><span class="list-row-title">${esc(c.title)}</span><span class="list-row-sub">${esc(c.updated)}</span></span>
              ${c.id === S.activeChatId ? `<span style="color:var(--primary)">${icon("check", "ico-sm")}</span>` : ""}
            </button>`).join("")}</div>
        </div>`
      : `<div class="assistant-transcript" data-proto-id="ask-transcript">
          ${S.messages.map((m) => m.role === "user"
            ? `<div class="chat-bubble-user">${esc(m.text)}</div>`
            : `<div class="chat-bubble-assistant">
                <div>${esc(m.text)}</div>
                ${m.card ? `<div class="decision-card" data-proto-id="ask-decision-card">
                  <div class="decision-row">
                    <div style="flex:1;min-width:0">
                      <div style="font-size:14px;font-weight:600;${m.card.settled ? "color:var(--muted-foreground)" : ""}">${esc(m.card.title)}</div>
                      <div style="font-size:13px;color:var(--muted-foreground)">${esc(m.card.settled ? `Decision: ${m.card.settled}` : m.card.detail)}</div>
                    </div>
                    ${!m.card.settled ? `<button type="button" class="btn btn-sm btn-primary" data-act="open-approval" data-proto-id="ask-decision-review">${esc(m.card.action)}</button>` : ""}
                  </div>
                  ${!m.card.settled ? `<div class="decision-row">
                    <span style="flex:1;font-size:13px;color:var(--muted-foreground)">Keep things as they are.</span>
                    <button type="button" class="decision-decline-btn" data-act="asst-decline-card" data-id="${esc(m.id)}" data-proto-id="ask-decision-decline">Decline</button>
                  </div>` : ""}
                </div>` : ""}
              </div>`).join("")}
          ${S.assistantStreaming && S.assistantActivity ? `<div role="status">${esc(S.assistantActivity)}</div>` : S.assistantStreaming ? `<div class="chat-thinking-dots" aria-label="Alpha is replying" data-proto-id="ask-streaming"><span></span><span></span><span></span></div>` : ""}
        </div>`}
    <div class="assistant-foot">
      ${S.assistantAttachments.length ? `<div style="display:flex;gap:6px;flex-wrap:wrap">${S.assistantAttachments.map((a, i) => `
        <span class="chip">${icon("paperclip", "ico-sm")} ${esc(a)} <button type="button" data-act="asst-rm-attach" data-idx="${i}" aria-label="Remove">×</button></span>`).join("")}</div>` : ""}
      <div class="sheet-composer" data-proto-id="ask-sheet-composer">
        <button type="button" class="icon-btn" data-act="asst-add-attach" aria-label="Attach file" data-proto-id="ask-attach-btn">${icon("plus")}</button>
        <input class="dock-input" placeholder="Message Alpha" value="${esc(S.assistantDraft)}" data-input="asst-draft" data-enter="asst-send" data-proto-id="ask-sheet-input" />
        ${S.assistantStreaming
          ? `<button type="button" class="icon-btn solid" data-act="asst-stop" aria-label="Stop reply" data-proto-id="ask-stop-btn">${icon("square")}</button>`
          : written
            ? `<button type="button" class="icon-btn primary" data-act="asst-send" aria-label="Send" data-proto-id="ask-sheet-send">${icon("arrowUp")}</button>`
            : `<button type="button" class="icon-btn solid" data-act="voice-open" aria-label="Talk" data-proto-id="ask-sheet-mic">${icon("mic")}</button>`}
      </div>
    </div>
  </section>`;
}

function renderOverlays(S) {
  const parts = [];

  if (S.controlLease) {
    parts.push(`<div class="urgent-banner lease" role="status" data-proto-id="control-lease-banner">
      ${icon("eye")}
      <div style="flex:1;min-width:0">
        <div style="font-weight:700;font-size:13.5px">Alpha acting in ${esc(S.controlLease.app)} · ${esc(S.controlLease.remaining)}</div>
        <div style="font-size:12px;opacity:0.9">${esc(S.controlLease.protectedBlocked ? "Protected screen detected — actuation paused" : S.controlLease.scope)}</div>
      </div>
      <button type="button" class="btn btn-sm btn-destructive" data-act="lease-kill" data-proto-id="control-kill-switch">Stop</button>
    </div>`);
  }

  if (S.clockRinging) {
    parts.push(`<div class="urgent-banner" role="alert" data-proto-id="ringing-alert-banner">
      ${icon("alarm")}
      <div style="flex:1">
        <div style="font-weight:700">${esc(S.clockRinging.label)}</div>
        <div style="font-size:12px;opacity:0.8">${esc(S.clockRinging.time)}</div>
      </div>
      <button type="button" class="btn btn-sm btn-secondary" data-act="ring-snooze" data-proto-id="ring-snooze-btn">Snooze</button>
      <button type="button" class="btn btn-sm btn-primary" data-act="ring-dismiss" data-proto-id="ring-dismiss-btn">Dismiss</button>
    </div>`);
  }

  if (S.liveCall) {
    parts.push(`<div class="urgent-banner call" role="status" data-proto-id="live-call-banner">
      ${icon("phone")}
      <div style="flex:1">
        <div style="font-weight:700">${esc(S.liveCall.name)}</div>
        <div style="font-size:12px;opacity:0.9">${esc(S.liveCall.duration)}</div>
      </div>
      <button type="button" class="btn btn-sm btn-destructive" data-act="call-hangup" data-proto-id="call-hangup-btn">End</button>
    </div>`);
  }

  const openProp = S.approvals.find((p) => p.showing);
  if (S.forbiddenNotice && !openProp) {
    parts.push(`<div class="modal-scrim" data-act="approval-close-forbidden" data-proto-id="approval-forbidden-scrim">
      <div class="modal-sheet" data-stop="1" data-proto-id="approval-forbidden-sheet">
        <h2 class="display-font" style="margin:0;font-size:1.5rem">${esc(S.forbiddenNotice.title)}</h2>
        <div style="display:flex;gap:12px;align-items:flex-start">
          <span style="color:var(--destructive)">${icon("shield")}</span>
          <p style="margin:0;font-size:14px;line-height:1.5">${esc(S.forbiddenNotice.detail)}</p>
        </div>
        <button type="button" class="btn btn-secondary btn-full" data-act="approval-close-forbidden" data-proto-id="approval-forbidden-close">Close</button>
      </div>
    </div>`);
  } else if (openProp) {
    parts.push(`<div class="modal-scrim" data-act="approval-decline" data-id="${esc(openProp.id)}" data-proto-id="approval-sheet-scrim">
      <div class="modal-sheet" data-stop="1" data-proto-id="approval-sheet">
        <div style="font-size:11px;font-weight:700;letter-spacing:0.06em;text-transform:uppercase;color:var(--muted-foreground)">Needs approval</div>
        <h2 class="display-font" style="margin:0;font-size:1.55rem">${esc(openProp.title)}</h2>
        <div style="display:flex;gap:12px;align-items:flex-start">
          <span style="color:${openProp.danger ? "var(--destructive)" : "var(--primary)"}">${icon(openProp.danger ? "shield" : "clipboardCheck")}</span>
          <p style="margin:0;font-size:14px;line-height:1.5;color:var(--muted-foreground)">${esc(openProp.summary)}</p>
        </div>
        ${!openProp.available ? `<div class="banner banner-info">Unavailable on this device</div>` : ""}
        <div style="display:flex;gap:10px;margin-top:4px">
          <button type="button" class="btn btn-secondary" style="flex:1" data-act="approval-decline" data-id="${esc(openProp.id)}" data-proto-id="approval-decline-btn">Decline</button>
          <button type="button" class="btn ${openProp.danger ? "btn-destructive" : "btn-primary"}" style="flex:1" ${!openProp.available ? "disabled" : ""} data-act="approval-approve" data-id="${esc(openProp.id)}" data-proto-id="approval-approve-btn">${esc(openProp.actionLabel)}</button>
        </div>
      </div>
    </div>`);
  }

  if (S.shadeOpen) {
    parts.push(`<div class="modal-scrim" style="justify-content:flex-start" data-act="shade-close" data-proto-id="notification-shade-scrim">
      <div class="modal-sheet" style="border-radius:0 0 var(--radius-sheet) var(--radius-sheet);animation:drop 240ms var(--ease-standard) both" data-stop="1" data-proto-id="notification-shade">
        <div style="display:flex;justify-content:space-between;align-items:center">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Notifications</h2>
          <button type="button" class="icon-btn" data-act="shade-close" aria-label="Close notifications">${icon("x")}</button>
        </div>
        <div class="list-group">
          <button type="button" class="list-row" data-act="shade-open-view" data-view="Inbox"><span class="list-row-icon">${icon("inbox", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Maya Chen · Hardware demo timing</span><span class="list-row-sub">9:42 AM · Inbox</span></span></button>
          <button type="button" class="list-row" data-act="shade-open-approval"><span class="list-row-icon" style="color:var(--primary)">${icon("clipboardCheck", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Approval requested</span><span class="list-row-sub">Send email to Maya Chen</span></span></button>
        </div>
      </div>
    </div>`);
  }

  if (S.startupStep !== null) {
    const steps = [
      { name: "Notifications", desc: "Let Alpha show urgent timers, alarms, and approval alerts." },
      { name: "Microphone", desc: "Talk to Ask Alpha and record voice notes." },
      { name: "Calendar & Contacts", desc: "Build your Home agenda card and assist with replies." },
      { name: "All set", desc: "Alpha is ready as your personal agent phone." },
    ];
    const cur = steps[S.startupStep] || steps[0];
    parts.push(`<div class="apps-drawer" style="z-index:var(--z-dialog);padding:32px 24px;justify-content:space-between" data-proto-id="startup-walkthrough">
      <div style="display:flex;flex-direction:column;gap:16px;margin-top:24px">
        <span class="dock-alpha-btn" style="width:52px;height:52px">${alphaMark()}</span>
        <div style="font-size:12px;font-weight:600;color:var(--muted-foreground);text-transform:uppercase;letter-spacing:0.12em">Step ${S.startupStep + 1} of ${steps.length}</div>
        <h1 class="display-font" style="margin:0;font-size:2.2rem">${esc(cur.name)}</h1>
        <p style="margin:0;font-size:15.5px;line-height:1.55;color:var(--muted-foreground)">${esc(cur.desc)}</p>
      </div>
      <div style="display:flex;flex-direction:column;gap:10px">
        <button type="button" class="btn btn-primary btn-full" data-act="startup-next" data-proto-id="startup-next-btn">${S.startupStep < steps.length - 1 ? "Allow & continue" : "Open Home"}</button>
        ${S.startupStep < steps.length - 1 ? `<button type="button" class="btn btn-ghost btn-full" data-act="startup-skip">Skip for now</button>` : ""}
      </div>
    </div>`);
  }

  if (S.voice.open) {
    const st = S.voice.muted ? "paused" : S.voice.status;
    parts.push(`<section class="voice-overlay" role="dialog" aria-label="Voice conversation" data-proto-id="voice-overlay">
      <div style="width:100%;display:flex;justify-content:space-between;align-items:center">
        <span class="status-dot-wrap"><span class="status-dot ok"></span>${st === "paused" ? "Muted" : st === "processing" ? "Thinking…" : st === "speaking" ? "Alpha speaking" : "Listening"}</span>
        <button type="button" class="icon-btn" data-act="voice-close" aria-label="Close voice" data-proto-id="voice-close-btn">${icon("x")}</button>
      </div>
      <div style="display:flex;flex-direction:column;align-items:center;gap:24px;text-align:center">
        <div class="voice-orb ${st}" data-proto-id="voice-orb">
          <span class="voice-bar"></span><span class="voice-bar"></span><span class="voice-bar"></span><span class="voice-bar"></span><span class="voice-bar"></span>
        </div>
        <p class="display-font" style="margin:0;font-size:1.55rem;max-width:300px;line-height:1.25">"${esc(S.voice.transcript)}"</p>
      </div>
      <div style="display:flex;gap:14px;align-items:center">
        <button type="button" class="icon-btn ${S.voice.muted ? "solid" : ""}" style="width:56px;height:56px;background:${S.voice.muted ? "var(--foreground)" : "var(--secondary)"}" data-act="voice-mute" aria-label="${S.voice.muted ? "Unmute" : "Mute"}" data-proto-id="voice-mute-btn">${icon(S.voice.muted ? "micOff" : "mic")}</button>
        <button type="button" class="btn btn-secondary" data-act="voice-cycle-state" data-proto-id="voice-cycle-btn">Next turn</button>
        <button type="button" class="icon-btn danger" style="width:56px;height:56px" data-act="voice-close" aria-label="End voice" data-proto-id="voice-end-btn">${icon("x")}</button>
      </div>
    </section>`);
  }

  if (S.toast) {
    parts.push(`<div class="toast-region" data-proto-id="toast-region">
      <div class="toast" role="status">
        <span>${esc(S.toast.text)}</span>
        ${S.toast.undoLabel ? `<button type="button" class="toast-undo" data-act="toast-undo" data-proto-id="toast-undo-btn">${esc(S.toast.undoLabel)}</button>` : ""}
      </div>
    </div>`);
  }

  return parts.join("");
}
Object.assign(P, {
  fmtStopwatch,
  renderHome,
  renderAppsDrawer,
  renderInbox,
  renderBrowser,
  renderCalendar,
  renderCamera,
  renderClock,
  renderContacts,
  renderFiles,
  renderAccountPanel,
  renderSettings,
  renderOtherApp,
  renderAssistant,
  renderOverlays,
});
})();
