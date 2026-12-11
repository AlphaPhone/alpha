(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc } = ui;

function defaultApprovalsQueue() {
  return [
    {
      id: "ap-1",
      op: "Change",
      app: "Messages",
      title: "Send message to Jordan Patel",
      detail: "Running 10 minutes late — see you at Sightglass!",
      target: "+1 (415) 555-0138",
      unavailableOnDevice: false,
    },
    {
      id: "ap-2",
      op: "Make",
      app: "Calendar",
      title: "Create event: Design sync",
      detail: "Tomorrow · 2:00 – 2:30 PM · Maya Lin",
      target: "Alpha Calendar",
      unavailableOnDevice: false,
    },
    {
      id: "ap-3",
      op: "Glance",
      app: "Inbox",
      title: "Read recent shipping emails",
      detail: "Last 5 messages matching \"tracking\"",
      target: "alex@alpha.phone",
      unavailableOnDevice: false,
    },
    {
      id: "ap-4",
      op: "OpenPage",
      app: "Browser",
      title: "Open docs.alpha.local/release",
      detail: "Opens in Alpha Browser",
      target: "https://docs.alpha.local/release",
      unavailableOnDevice: false,
    },
  ];
}

function defaultAccessRows() {
  return [
    { id: "notifications", title: "Notifications", detail: "See Alpha updates and reminders", status: "allowed", notice: null },
    { id: "microphone", title: "Microphone", detail: "Talk to Alpha and dictate notes", status: "needed", notice: null },
    { id: "camera", title: "Camera", detail: "Take photos and scan documents", status: "needed", notice: null },
    { id: "location", title: "Location", detail: "Maps directions and nearby places", status: "needed", notice: null },
    { id: "calendar", title: "Calendar", detail: "Read and schedule phone events", status: "needed", notice: null },
    { id: "photos", title: "Photos", detail: "Attach and browse your library", status: "needed", notice: null },
    { id: "files", title: "Files", detail: "Open and save local documents", status: "needed", notice: null },
  ];
}

function defaultNoticesState() {
  return {
    status: "active", // "active" | "paused" | "off" | "locked"
    androidAccess: true,
    collect: true,
    previews: true,
    historyEnabled: true,
    alphaItems: [
      { id: "an-1", title: "Morning digest ready", body: "3 meetings today, 2 unread emails need replies.", time: "8:00 AM" },
      { id: "an-2", title: "Timer finished", body: "Pour-over coffee · 3:30", time: "9:14 AM" },
    ],
    otherItems: [
      { id: "on-1", appId: "app:slack", appLabel: "Slack", title: "#design-review", excerpt: "Maya: Can we check token contrast before 2 PM?", time: "9:42 AM" },
      { id: "on-2", appId: "app:telegram", appLabel: "Telegram", title: "Liam Chen", excerpt: "Flight landed early — grabbing coffee at Terminal 2.", time: "9:35 AM" },
      { id: "on-3", appId: "app:spotify", appLabel: "Spotify", title: "Now playing", excerpt: "Tycho · Awake", time: "9:20 AM" },
    ],
    history: [
      { id: "nh-1", appLabel: "Slack", time: "Yesterday · 6:12 PM" },
      { id: "nh-2", appLabel: "Telegram", time: "Yesterday · 4:05 PM" },
    ],
    askDialogItem: null,
    deletions: [],
    collectionPickerOpen: false,
    collectionHistoryOpen: false,
    collectionApps: [
      { id: "app:slack", label: "Slack", enabled: true, previews: true },
      { id: "app:telegram", label: "Telegram", enabled: true, previews: true },
      { id: "app:signal", label: "Signal", enabled: true, previews: false },
      { id: "app:spotify", label: "Spotify", enabled: false, previews: false },
      { id: "app:firefox", label: "Firefox", enabled: false, previews: false },
    ],
  };
}

function defaultPasswordsState() {
  return {
    open: false,
    vaultState: "locked", // "locked" | "unlocking" | "unlocked" | "damaged"
    query: "",
    autofillEnabled: true,
    autofillOffer: null, // { host, entryId, username }
    notice: null,
    editor: null, // { mode: "new"|"edit", id?, name, username, website, password, revealed, confirmDelete, error }
    revealedIds: {},
    entries: [
      { id: "pw-1", name: "GitHub", username: "alex@alpha.phone", website: "github.com", password: "k9#vQ2!mLp7@xR4nWz8e" },
      { id: "pw-2", name: "Fastmail", username: "alex@fastmail.com", website: "fastmail.com", password: "T4$bN8&yH2*cF6^jK9pL" },
      { id: "pw-3", name: "Stripe Dashboard", username: "ops@studio.co", website: "dashboard.stripe.com", password: "W7!qZ3@xM5#vB9%nR2tY" },
    ],
  };
}

function generatePassword(len) {
  const chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%&*?";
  let out = "";
  let seed = Date.now() % 9973 + len * 31;
  for (let i = 0; i < len; i += 1) {
    seed = (seed * 1103515245 + 12345) & 0x7fffffff;
    out += chars[seed % chars.length];
  }
  return out;
}

/* ============================================================================
   1. Approvals Sheet & EmergencyCall Forbidden Sheet
   ============================================================================ */
function approvalOpMeta(op) {
  switch (op) {
    case "Show":
    case "OpenPage":
      return { icon: "external", label: "Open", variant: "primary" };
    case "Glance":
    case "Look":
      return { icon: "eye", label: "Allow read", variant: "primary" };
    case "Make":
      return { icon: "plus", label: "Create", variant: "primary" };
    case "Change":
    default:
      return { icon: "shield", label: "Approve", variant: "destructive" };
  }
}

function renderApprovalsOverlay(S) {
  const AP = S.approvals;
  if (AP.emergencyOpen) {
    return ui.sheet({
      id: "approvals-emergency-sheet",
      title: "Emergency calls",
      description: "Alpha cannot place emergency calls on your behalf.",
      body: ui.alert({
        variant: "destructive",
        text: "<strong>Dial emergency services yourself.</strong> Use the Phone keypad to call 911 or your local emergency number directly.",
        id: "approvals-emergency-alert",
      }),
      actions: [
        ui.button({ label: "Close", variant: "secondary", act: "approvals-emergency-close", id: "approvals-emergency-close" }),
        ui.button({ label: "Open Phone", variant: "primary", icon: "phone", act: "approvals-emergency-phone", id: "approvals-emergency-phone" }),
      ].join(""),
      closeAct: "approvals-emergency-close",
      scrimAct: "approvals-emergency-close",
      aboveDock: true,
    });
  }

  if (!AP.open || AP.queue.length === 0) return "";
  const idx = Math.min(AP.index || 0, AP.queue.length - 1);
  const req = AP.queue[idx];
  const meta = approvalOpMeta(req.op);

  const navStrip = AP.queue.length > 1
    ? `<div class="ov-approval-pager" data-proto-id="approvals-pager">
        <span class="ov-approval-count tabular">${idx + 1} of ${AP.queue.length}</span>
        <div class="ov-approval-nav-btns">
          ${ui.iconBtn({ icon: "chevronLeft", ariaLabel: "Previous request", act: "approvals-prev", disabled: idx === 0, id: "approvals-prev-btn" })}
          ${ui.iconBtn({ icon: "chevronRight", ariaLabel: "Next request", act: "approvals-next", disabled: idx === AP.queue.length - 1, id: "approvals-next-btn" })}
        </div>
      </div>`
    : "";

  const body = `<div class="ov-approval-body" data-proto-id="approvals-body">
    ${navStrip}
    <div class="ov-approval-card">
      <div class="ov-approval-op-row">
        <span class="ov-approval-op-ico">${ui.icon(meta.icon)}</span>
        <div class="ov-approval-op-meta">
          <div class="ov-approval-app">${esc(req.app)}</div>
          <div class="ov-approval-title">${esc(req.title)}</div>
        </div>
      </div>
      ${req.detail ? `<p class="ov-approval-detail">${esc(req.detail)}</p>` : ""}
      ${req.target ? `<div class="ov-approval-target mono">${esc(req.target)}</div>` : ""}
    </div>
    ${req.unavailableOnDevice ? ui.banner({
      variant: "info",
      text: "This action is not available on this device.",
      id: "approvals-unavailable-banner",
    }) : ""}
  </div>`;

  // spec/app/approvals: when unavailableOnDevice is true, HIDE Approve (not disabled)
  const actions = [
    ui.button({ label: "Decline", variant: "secondary", act: "approvals-decline", attrs: { "data-req-id": req.id }, id: "approvals-decline-btn" }),
    !req.unavailableOnDevice
      ? ui.button({ label: meta.label, variant: meta.variant, icon: meta.icon, act: "approvals-approve", attrs: { "data-req-id": req.id }, id: "approvals-approve-btn" })
      : "",
  ].filter(Boolean).join("");

  return ui.sheet({
    id: "approvals-sheet",
    title: req.app,
    body,
    actions,
    closeAct: "approvals-close",
    scrimAct: "approvals-close",
    aboveDock: true,
  });
}

/* ============================================================================
   2. ControlBanner (Top Alert Layer)
   ============================================================================ */
function renderControlBanner(S) {
  const C = S.control;
  if (!C || C.state === "idle") return "";

  if (C.state === "requesting") {
    return `<div class="ctrl-banner" role="region" aria-label="Control lease request" data-proto-id="control-banner-requesting">
      <div class="ctrl-banner-main">
        ${ui.statusDot({ status: "busy", label: "" })}
        <div class="ctrl-banner-copy">
          <strong>Allow Alpha in ${esc(C.appName)}</strong>
          <span>Up to ${C.maxOps} actions · you can stop at any time</span>
        </div>
      </div>
      <div class="ctrl-banner-actions">
        ${ui.button({ label: "Dismiss", variant: "secondary", size: "sm", act: "ctrl-dismiss", id: "ctrl-dismiss-btn" })}
        ${ui.button({ label: "Approve", variant: "primary", size: "sm", act: "ctrl-approve", id: "ctrl-approve-btn" })}
      </div>
    </div>`;
  }

  if (C.state === "refused") {
    return `<div class="ctrl-banner" role="alert" data-proto-id="control-banner-refused">
      <div class="ctrl-banner-main">
        ${ui.statusDot({ status: "warn", label: "" })}
        <div class="ctrl-banner-copy">
          <strong>Alpha could not start in ${esc(C.appName)}</strong>
          <span>${esc(C.note || "Accessibility control is unavailable.")}</span>
        </div>
      </div>
      <div class="ctrl-banner-actions">
        ${ui.button({ label: "Dismiss", variant: "secondary", size: "sm", act: "ctrl-dismiss", id: "ctrl-refused-dismiss" })}
      </div>
    </div>`;
  }

  if (C.state === "active" || C.state === "acting") {
    const isActing = C.state === "acting";
    return `<div class="ctrl-banner active" role="status" data-proto-id="control-banner-active">
      <div class="ctrl-banner-main">
        ${ui.statusDot({ status: isActing ? "busy" : "ok", label: "" })}
        <div class="ctrl-banner-copy">
          <strong>${isActing ? `Alpha acting in ${esc(C.appName)}` : `Alpha control active in ${esc(C.appName)}`}</strong>
          <span class="tabular">${C.usedOps}/${C.maxOps} steps</span>
        </div>
      </div>
      <div class="ctrl-banner-actions">
        ${ui.button({ label: "Stop", variant: "destructive", size: "sm", act: "ctrl-stop", id: "ctrl-stop-btn" })}
      </div>
    </div>`;
  }

  if (C.state === "protected") {
    return `<div class="ctrl-banner" role="alert" data-proto-id="control-banner-protected">
      <div class="ctrl-banner-main">
        ${ui.statusDot({ status: "warn", label: "" })}
        <div class="ctrl-banner-copy">
          <strong>Paused on protected screen</strong>
          <span>Alpha stopped acting in ${esc(C.appName)}</span>
        </div>
      </div>
      <div class="ctrl-banner-actions">
        ${ui.button({ label: "Stop", variant: "secondary", size: "sm", act: "ctrl-stop", id: "ctrl-protected-stop" })}
      </div>
    </div>`;
  }

  if (C.state === "unconfirmed-stop") {
    return `<div class="ctrl-banner" role="alert" data-proto-id="control-banner-unconfirmed-stop">
      <div class="ctrl-banner-main">
        ${ui.statusDot({ status: "error", label: "" })}
        <div class="ctrl-banner-copy">
          <strong>Alpha could not confirm it stopped</strong>
          <span>Try stopping again or switch apps</span>
        </div>
      </div>
      <div class="ctrl-banner-actions">
        ${ui.button({ label: "Dismiss", variant: "secondary", size: "sm", act: "ctrl-dismiss", id: "ctrl-unconf-dismiss" })}
        ${ui.button({ label: "Stop", variant: "destructive", size: "sm", act: "ctrl-stop-confirm", id: "ctrl-unconf-stop" })}
      </div>
    </div>`;
  }

  return "";
}

/* ============================================================================
   3. Startup (SignIn, 7-row Access Walkthrough, All Set, Failure, Top Notices)
   ============================================================================ */
function renderStartupTopNotices(S) {
  const parts = [];
  const ST = S.startup;

  if (ST.mockModeBanner) {
    parts.push(`<div class="ov-top-strip" role="status" data-proto-id="startup-mock-banner">
      <span>Mock mode · simulated data</span>
      ${ui.button({ label: "Exit mock mode", variant: "secondary", size: "sm", act: "startup-exit-mock", id: "startup-exit-mock-btn" })}
    </div>`);
  }

  if (ST.connectionNotice) {
    const label = ST.connectionNotice === "offline"
      ? "Offline"
      : ST.connectionNotice === "recovering"
        ? "Recovering assistant"
        : "Alpha could not reach your assistant";
    parts.push(ui.banner({
      variant: ST.connectionNotice === "recovering" ? "info" : "warn",
      text: esc(label),
      action: ui.button({ label: "Try again", variant: "secondary", size: "sm", act: "startup-conn-retry", id: "startup-conn-retry-btn" }),
      id: "startup-connection-banner",
    }));
  }

  return parts.join("");
}

function renderStartupSignIn(S) {
  if (!S.startupSignInOpen) return "";
  const ST = S.startup;
  let body = "";

  if (ST.signInStep === "choose") {
    body = `<div class="startup-signin-body">
      ${ST.signInOffline ? ui.banner({ variant: "warn", text: "You appear to be offline. Connect to Wi-Fi or continue without an account.", id: "startup-signin-offline" }) : ""}
      ${ui.tabs({
        items: [["email", "Email"], ["phone", "Phone"]],
        active: ST.signInMethod === "phone" ? "phone" : "email",
        act: "startup-signin-method",
        attrKey: "method",
        id: "startup-signin-tabs",
      })}
      <input type="${ST.signInMethod === "phone" ? "tel" : "email"}" class="field" placeholder="${ST.signInMethod === "phone" ? "+1 (415) 555-0100" : "you@example.com"}" value="${esc(ST.signInIdentifier)}" data-input="startup-signin-id" data-enter="startup-signin-continue" data-proto-id="startup-signin-input" aria-label="${ST.signInMethod === "phone" ? "Phone number" : "Email address"}" />
      ${ui.button({ label: "Continue", variant: "primary", full: true, act: "startup-signin-continue", id: "startup-signin-continue-btn" })}
      <div class="startup-divider"><span>or</span></div>
      ${ui.button({ label: "Continue with Google", variant: "secondary", full: true, icon: "external", act: "startup-signin-google", id: "startup-signin-google-btn" })}
    </div>`;
  } else if (ST.signInStep === "code") {
    body = `<div class="startup-signin-body">
      <p class="startup-lead">Enter the 6-digit code sent to <strong>${esc(ST.signInIdentifier || "alex@alpha.phone")}</strong>.</p>
      <input type="text" inputmode="numeric" maxlength="6" class="field mono" placeholder="000000" value="${esc(ST.signInCode)}" data-input="startup-signin-code" data-enter="startup-signin-verify" data-proto-id="startup-code-input" aria-label="Verification code" />
      ${ui.button({ label: "Verify code", variant: "primary", full: true, act: "startup-signin-verify", id: "startup-code-verify-btn" })}
      <div class="startup-inline-row">
        ${ui.button({
          label: ST.signInResendSec > 0 ? `Resend in ${ST.signInResendSec}s` : "Resend code",
          variant: "ghost",
          size: "sm",
          disabled: ST.signInResendSec > 0,
          act: "startup-signin-resend",
          id: "startup-code-resend-btn",
        })}
        ${ui.button({ label: "Back", variant: "ghost", size: "sm", act: "startup-signin-back", id: "startup-code-back-btn" })}
      </div>
    </div>`;
  } else if (ST.signInStep === "second-factor") {
    body = `<div class="startup-signin-body">
      <p class="startup-lead">Enter your ${ST.signInSecondFactorMethod === "sms" ? "SMS" : "authenticator app"} code.</p>
      ${ui.tabs({
        items: [["totp", "Authenticator"], ["sms", "SMS"]],
        active: ST.signInSecondFactorMethod,
        act: "startup-2fa-method",
        attrKey: "method",
        id: "startup-2fa-tabs",
      })}
      <input type="text" inputmode="numeric" maxlength="6" class="field mono" placeholder="6-digit code" value="${esc(ST.signInCode)}" data-input="startup-signin-code" data-enter="startup-signin-finish" data-proto-id="startup-2fa-input" aria-label="Second factor code" />
      ${ui.button({ label: "Sign in", variant: "primary", full: true, act: "startup-signin-finish", id: "startup-2fa-submit-btn" })}
    </div>`;
  } else if (ST.signInStep === "browser") {
    body = `<div class="startup-signin-body startup-center">
      <span class="spinner" aria-hidden="true"></span>
      <p class="startup-lead">Finish signing in with Google in your browser.</p>
      ${ui.button({ label: "I finished in browser", variant: "primary", full: true, act: "startup-signin-finish", id: "startup-browser-done-btn" })}
      ${ui.button({ label: "Back", variant: "secondary", full: true, act: "startup-signin-back", id: "startup-browser-back-btn" })}
    </div>`;
  } else {
    body = `<div class="startup-signin-body">
      ${ui.alert({ variant: "warn", text: "Alpha sign-in is temporarily unavailable. You can still use Alpha offline on this phone.", id: "startup-signin-unavail" })}
      ${ui.button({ label: "Try again", variant: "secondary", full: true, act: "startup-signin-back", id: "startup-unavail-retry" })}
    </div>`;
  }

  return `<div class="startup-fullscreen" role="dialog" aria-modal="true" aria-label="Sign in to Alpha" data-proto-id="startup-signin">
    <div class="startup-head">
      <span class="alpha-mark-pill">${ui.alphaMark()}</span>
      <h1 class="display-font startup-title">Sign in to Alpha</h1>
      <p class="startup-sub">Sync your assistant, cloud models, and connected services.</p>
    </div>
    <div class="startup-scroll">${body}</div>
    <footer class="startup-footer">
      ${ui.button({ label: "Continue without an account", variant: "ghost", full: true, act: "startup-signin-skip", id: "startup-signin-skip-btn" })}
    </footer>
  </div>`;
}

function renderStartupAccess(S) {
  if (!S.startupAccessOpen) return "";
  const ST = S.startup;
  const rows = ST.accessRows;
  const step = ST.accessStep;
  const isAllSet = step >= rows.length;
  const hasTrouble = rows.some((r) => r.status === "denied" || r.status === "trouble");

  if (isAllSet) {
    return `<div class="startup-fullscreen" role="dialog" aria-modal="true" aria-label="All set" data-proto-id="startup-all-set">
      <div class="startup-allset-body">
        <div class="startup-allset-badge">
          ${ui.icon("checkCircle", "ico-xl")}
          ${hasTrouble ? `<span class="startup-allset-warn-dot" aria-label="Some permissions need attention"></span>` : ""}
        </div>
        <h1 class="display-font startup-title">All set</h1>
        <p class="startup-sub">${hasTrouble ? "Alpha is ready. You can finish any remaining permissions in Settings → Privacy." : "Alpha has the access it needs to help on this phone."}</p>
        ${ui.button({ label: "Review access", variant: "ghost", size: "sm", act: "startup-access-jump", attrs: { "data-step": "0" }, id: "startup-allset-review" })}
      </div>
      <footer class="startup-footer">
        ${ui.button({ label: "Done", variant: "primary", full: true, act: "startup-access-done", id: "startup-allset-done" })}
      </footer>
    </div>`;
  }

  const current = rows[step];
  const allReady = rows.every((r) => r.status === "allowed");

  const statusWord = (st) => {
    if (st === "allowed") return "Allowed";
    if (st === "denied") return "Off";
    if (st === "checking") return "Checking";
    if (st === "trouble") return "Couldn't confirm";
    return "Needed";
  };

  const rowActionLabel = (r) => {
    if (r.status === "denied") return "Settings";
    if (r.status === "checking") return "Check";
    if (r.status === "trouble") return "Try again";
    return "Allow";
  };

  return `<div class="startup-fullscreen" role="dialog" aria-modal="true" aria-label="Access setup" data-proto-id="startup-access">
    <div class="startup-access-top">
      <div class="startup-progress-segments" role="progressbar" aria-valuenow="${step + 1}" aria-valuemin="1" aria-valuemax="${rows.length}" data-proto-id="startup-access-progress">
        ${rows.map((r, i) => `<span class="startup-seg${i < step || r.status === "allowed" ? " done" : i === step ? " current" : ""}"></span>`).join("")}
      </div>
      <div class="startup-step-meta">
        <span>${allReady ? "Ready to continue" : `Step ${step + 1} of ${rows.length}`}</span>
        ${!ST.accessReviewMode ? `<button type="button" class="asst-link-btn" data-act="startup-open-signin" data-proto-id="startup-access-signin-link">Sign in</button>` : ""}
      </div>
      <h1 class="display-font startup-title">Phone access</h1>
      <p class="startup-sub">Allow what you want Alpha to use. You can change these anytime in Settings.</p>
    </div>

    <div class="startup-scroll">
      ${current && current.notice ? ui.alert({ variant: "warn", text: esc(current.notice), id: "startup-access-notice" }) : ""}
      <div class="list-group" data-proto-id="startup-access-list">
        ${rows.map((r, i) => {
          const isCurrent = i === step;
          const allowed = r.status === "allowed";
          return `<div class="startup-access-row${isCurrent ? " current" : ""}" data-proto-id="startup-access-row-${esc(r.id)}">
            <button type="button" class="startup-access-row-hit" data-act="startup-access-jump" data-step="${i}" data-proto-id="startup-access-focus-${esc(r.id)}">
              <span class="startup-access-body">
                <span class="list-row-title">${esc(r.title)}</span>
                <span class="list-row-sub">${esc(r.detail)}</span>
              </span>
              <span class="startup-access-status${allowed ? " ok" : r.status === "denied" || r.status === "trouble" ? " warn" : ""}">${esc(statusWord(r.status))}</span>
            </button>
            ${!allowed ? ui.button({
              label: rowActionLabel(r),
              variant: isCurrent ? "primary" : "secondary",
              size: "sm",
              act: "startup-access-grant",
              attrs: { "data-row-id": r.id },
              id: `startup-access-btn-${r.id}`,
            }) : `<span class="startup-check-ok" aria-hidden="true">${ui.icon("check", "ico-sm")}</span>`}
          </div>`;
        }).join("")}
      </div>
    </div>

    <footer class="startup-footer startup-footer-row">
      ${ST.accessReviewMode
        ? ui.button({ label: "Done", variant: "primary", full: true, act: "startup-access-done", id: "startup-access-review-done" })
        : `
          ${ui.button({ label: "Skip", variant: "secondary", act: "startup-access-skip", id: "startup-access-skip-btn" })}
          ${ui.button({ label: "Continue", variant: "primary", act: "startup-access-continue", id: "startup-access-continue-btn" })}
        `}
    </footer>
  </div>`;
}

function renderStartupFailure(S) {
  if (!S.startupFailure) return "";
  const ST = S.startup;
  const unbuildable = ST.failureKind === "Unbuildable";
  const unsaved = ST.failureUnsaved;

  return `<div class="startup-fullscreen" role="alertdialog" aria-modal="true" aria-label="Alpha could not start" data-proto-id="startup-failure">
    <div class="startup-allset-body">
      <div class="startup-fail-ico">${ui.icon("alertTriangle", "ico-xl")}</div>
      <h1 class="display-font startup-title">${unbuildable ? "Alpha could not build this session" : "Alpha could not start"}</h1>
      <p class="startup-sub">${unbuildable
        ? "Required on-device services failed to initialize. Reload or switch your Android home app."
        : "Your assistant did not respond during boot. Reload to try again, or switch home."}</p>
      ${unsaved ? ui.alert({ variant: "warn", text: "You have unsaved changes. Reloading now may discard them.", id: "startup-fail-unsaved" }) : ""}
    </div>
    <footer class="startup-footer startup-footer-col">
      ${ui.button({ label: unsaved ? "Reload anyway" : "Reload", variant: "primary", full: true, act: "startup-failure-reload", id: "startup-fail-reload-btn" })}
      ${ui.button({ label: "Switch home", variant: "secondary", full: true, act: "startup-failure-switch", id: "startup-fail-switch-btn" })}
    </footer>
  </div>`;
}

/* ============================================================================
   4. Notices: Shade, UndoBar, & SettingsCollection Slot
   ============================================================================ */
function visibleNotices(N) {
  if (!N.collect || !N.androidAccess || N.status !== "active") return [];
  return N.otherItems.filter((it) => N.collectionApps.some((app) => app.enabled && app.id === it.appId));
}

function showsNoticeText(N, it) {
  return N.previews && N.collectionApps.some((app) => app.enabled && app.previews && app.id === it.appId);
}

function clearNoticeHistory(N) {
  N.history = [];
  N.collectionHistoryOpen = false;
}

function reviewNoticePolicy(S, ctx, action, title, apply) {
  const current = S.notices;
  if (current.status === "locked") return;
  ctx.openConfirm({
    id: "notif-review-" + action,
    title,
    confirmLabel: action === "clear" ? "Clear" : "Allow",
    danger: action === "clear",
    onConfirm: () => {
      if (S.notices !== current || current.status === "locked") return;
      current.askDialogItem = null;
      clearNoticeHistory(current);
      apply(current);
    },
  });
}

function clearSavedNotices(S, _el, ctx) {
  reviewNoticePolicy(S, ctx, "clear", "Clear saved notification history?", () => ctx.showToast("Cleared notification history"));
}

function renderShade(S) {
  if (!S.shadeOpen) return "";
  const N = S.notices;
  const dotStatus = N.status === "active" ? "ok" : N.status === "paused" ? "warn" : "idle";
  const statusLabel = N.status === "active" ? "Active" : N.status === "paused" ? "Paused" : N.status === "locked" ? "Locked" : "Off";

  const lockedBanner = N.status === "locked"
    ? ui.banner({
        variant: "warn",
        text: "Unlock to view notifications",
        action: ui.button({ label: "Unlock", variant: "secondary", size: "sm", act: "shade-unlock", id: "shade-unlock-btn" }),
        id: "shade-locked-banner",
      })
    : "";

  const visible = visibleNotices(N);
  const isEmpty = N.alphaItems.length === 0 && visible.length === 0;

  let bodyHtml = "";
  if (N.status !== "locked") {
    const sections = [];

    if (N.alphaItems.length > 0) {
      sections.push(`<section class="list-section" data-proto-id="shade-alpha-section">
        <h2 class="list-heading">Alpha</h2>
        <div class="list-group">
          ${N.alphaItems.map((it) => `<div class="shade-notice-row" data-proto-id="shade-alpha-${esc(it.id)}">
            <div class="shade-notice-body">
              <div class="shade-notice-head"><strong>${esc(it.title)}</strong><span>${esc(it.time)}</span></div>
              ${N.previews ? `<div class="shade-notice-text">${esc(it.body)}</div>` : `<div class="shade-notice-text muted">Preview hidden</div>`}
            </div>
            <button type="button" class="icon-btn" data-act="shade-dismiss-alpha" data-id="${esc(it.id)}" aria-label="Dismiss ${esc(it.title)}" data-proto-id="shade-alpha-dismiss-${esc(it.id)}">${ui.icon("x", "ico-xs")}</button>
          </div>`).join("")}
        </div>
      </section>`);
    }

    if (visible.length > 0) {
      sections.push(`<section class="list-section" data-proto-id="shade-other-section">
        <div class="shade-section-head">
          <h2 class="list-heading">Other apps</h2>
          <button type="button" class="asst-link-btn" data-act="shade-clear-other" data-proto-id="shade-clear-other-btn">Clear all</button>
        </div>
        <div class="list-group">
          ${visible.map((it) => `<div class="shade-notice-row other" data-proto-id="shade-other-${esc(it.id)}">
            <div class="shade-notice-body">
              <div class="shade-notice-head">
                <span class="shade-app-tag">${esc(it.appLabel)}</span>
                <strong>${showsNoticeText(N, it) ? esc(it.title) : "Notification"}</strong>
                <span>${esc(it.time)}</span>
              </div>
              ${showsNoticeText(N, it) ? `<div class="shade-notice-text">${esc(it.excerpt)}</div>` : `<div class="shade-notice-text muted">Preview hidden</div>`}
              <div class="shade-row-actions">
                <button type="button" class="btn btn-sm btn-ghost" data-act="shade-open-other" data-id="${esc(it.id)}" data-proto-id="shade-other-open-${esc(it.id)}">Open</button>
                ${showsNoticeText(N, it) ? `<button type="button" class="btn btn-sm btn-secondary" data-act="shade-ask-open" data-id="${esc(it.id)}" data-proto-id="shade-other-ask-${esc(it.id)}">Ask Alpha about ${esc(it.title)}</button>` : ""}
              </div>
            </div>
            <button type="button" class="icon-btn" data-act="shade-dismiss-other" data-id="${esc(it.id)}" aria-label="Dismiss ${esc(it.appLabel)} notification" data-proto-id="shade-other-dismiss-${esc(it.id)}">${ui.icon("x", "ico-xs")}</button>
          </div>`).join("")}
        </div>
      </section>`);
    }

    if (isEmpty) {
      sections.push(ui.emptyState({
        icon: "bell",
        title: "No notifications",
        detail: "You are all caught up.",
        id: "shade-empty",
      }));
    }

    if (N.historyEnabled && N.history.length > 0) {
      sections.push(`<section class="list-section" data-proto-id="shade-history-section">
        <div class="shade-section-head">
          <h2 class="list-heading">History (${N.history.length})</h2>
          <button type="button" class="asst-link-btn" data-act="shade-clear-history" data-proto-id="shade-clear-history-btn">Clear history</button>
        </div>
        <div class="list-group">
          ${N.history.map((h) => ui.listRow({
            title: esc(h.appLabel),
            trailing: esc(h.time),
            id: `shade-hist-${h.id}`,
          })).join("")}
        </div>
      </section>`);
    }

    bodyHtml = sections.join("");
  }

  let askDialogHtml = "";
  if (visible.includes(N.askDialogItem) && showsNoticeText(N, N.askDialogItem)) {
    const it = N.askDialogItem;
    askDialogHtml = ui.dialog({
      id: "shade-ask-alpha-dialog",
      title: "Ask Alpha about this notice",
      description: `${it.appLabel} · ${it.title}`,
      scrimAct: "shade-ask-cancel",
      body: `<div class="shade-ask-excerpt">${esc(it.excerpt)}</div>`,
      actions: [
        ui.button({ label: "Cancel", variant: "secondary", act: "shade-ask-cancel", id: "shade-ask-cancel-btn" }),
        ui.button({ label: "Ask Alpha", variant: "primary", act: "shade-ask-confirm", id: "shade-ask-confirm-btn" }),
      ].join(""),
    });
  }

  return `<div class="shade-layer" role="dialog" aria-modal="true" aria-label="Notifications" data-proto-id="notification-shade">
    <div class="shade-header">
      <div class="shade-header-top">
        <h1 class="display-font shade-title">Notifications</h1>
        <div class="shade-header-right">
          ${ui.statusDot({ status: dotStatus, label: statusLabel })}
          ${ui.iconBtn({ icon: "x", ariaLabel: "Close notifications", act: "shade-close", id: "shade-close-btn" })}
        </div>
      </div>
      <div class="shade-quick-row">
        ${ui.button({
          label: N.status === "paused" ? "Resume" : "Pause",
          disabled: !N.collect || N.status === "locked",
          variant: "secondary",
          size: "sm",
          act: "shade-toggle-pause",
          id: "shade-pause-btn",
        })}
        ${ui.button({
          label: "Notification access",
          variant: "secondary",
          size: "sm",
          act: "shade-open-settings",
          id: "shade-access-btn",
        })}
      </div>
      <div class="shade-toggles" data-proto-id="shade-toggles">
        <div class="shade-toggle-item">
          <span>Collect notifications</span>
          ${ui.switchEl({ checked: N.collect, ariaLabel: "Collect notifications", act: "shade-toggle-collect", id: "shade-sw-collect" })}
        </div>
        <div class="shade-toggle-item">
          <span>Previews</span>
          ${ui.switchEl({ checked: N.previews, ariaLabel: "Previews", act: "shade-toggle-previews", id: "shade-sw-previews" })}
        </div>
        <div class="shade-toggle-item">
          <span>History</span>
          ${ui.switchEl({ checked: N.historyEnabled, disabled: !N.collect, ariaLabel: "History", act: "shade-toggle-history", id: "shade-sw-history" })}
        </div>
      </div>
    </div>
    <div class="screen-scroll shade-scroll" data-proto-id="shade-scroll">
      <div class="screen-pad">
        ${lockedBanner}
        ${bodyHtml}
      </div>
    </div>
    ${askDialogHtml}
  </div>`;
}

function renderUndoBar(S) {
  const items = S.notices.deletions || [];
  if (items.length === 0) return "";

  const dotFor = (st) => {
    if (st === "deleted") return "ok";
    if (st === "verifying" || st === "queued") return "busy";
    return "warn";
  };

  const labelFor = (st) => ({
    queued: "Queued for deletion",
    paused: "Paused — waiting for network",
    verifying: "Verifying…",
    uncertain: "Could not confirm deletion",
    deleted: "Deleted",
    changed: "Changed before deleting",
    trouble: "Could not delete",
  }[st] || st);

  return `<div class="undo-bar-stack" data-alpha-deletions-bar="" role="region" aria-label="Pending deletions" data-proto-id="undo-deletions-bar">
    ${items.map((d) => `<div class="undo-bar-item" data-proto-id="undo-item-${esc(d.id)}">
      <div class="undo-bar-main">
        ${ui.statusDot({ status: dotFor(d.state), label: "" })}
        <div class="undo-bar-copy">
          <div class="undo-bar-title">${esc(d.title)}</div>
          <div class="undo-bar-state">${esc(labelFor(d.state))}</div>
        </div>
      </div>
      <div class="undo-bar-actions">
        ${d.state === "queued" || d.state === "paused" || d.state === "changed"
          ? ui.button({ label: "Undo", variant: "secondary", size: "sm", act: "undo-del-undo", attrs: { "data-id": d.id }, id: `undo-btn-${d.id}` })
          : d.state === "trouble"
            ? ui.button({ label: "Delete again", variant: "secondary", size: "sm", act: "undo-del-retry", attrs: { "data-id": d.id }, id: `undo-retry-${d.id}` })
            : d.state === "uncertain"
              ? ui.button({ label: "Refresh", variant: "secondary", size: "sm", act: "undo-del-refresh", attrs: { "data-id": d.id }, id: `undo-refresh-${d.id}` })
              : ""}
        <button type="button" class="icon-btn undo-dismiss-x" data-act="undo-del-dismiss" data-id="${esc(d.id)}" aria-label="Dismiss ${esc(d.title)}" data-proto-id="undo-dismiss-${esc(d.id)}">${ui.icon("x", "ico-xs")}</button>
      </div>
    </div>`).join("")}
  </div>`;
}

function renderSettingsNotificationCollection(S) {
  const N = S.notices;
  const enabledApps = N.collectionApps.filter((a) => a.enabled);
  const disabledApps = N.collectionApps.filter((a) => !a.enabled);

  return `<div class="notif-collection-slot" data-proto-id="settings-notif-collection">
    ${ui.listGroup({
      heading: "Notification collection",
      id: "notif-coll-main",
      rows: [
        ui.listRow({
          title: "Other apps",
          detail: "Not shared with agent",
          trailing: ui.switchEl({ checked: N.collect, ariaLabel: "Collect notifications from other apps", act: "shade-toggle-collect", id: "notif-coll-other-sw" }),
          id: "notif-coll-other-row",
        }),
        ui.listRow({
          title: "Android notification access",
          detail: N.androidAccess ? "Allowed" : "Off — open Android settings",
          trailing: ui.statusDot({ status: N.androidAccess ? "ok" : "warn", label: N.androidAccess ? "On" : "Off" }),
          act: "notif-coll-toggle-android",
          id: "notif-coll-android-row",
        }),
        N.status === "paused" ? ui.listRow({
          title: "Collection paused",
          detail: "Tap Resume to collect notifications again",
          trailing: ui.button({ label: "Resume", variant: "primary", size: "sm", act: "shade-toggle-pause", id: "notif-coll-resume-btn" }),
          id: "notif-coll-paused-row",
        }) : "",
      ].filter(Boolean),
    })}

    ${N.collect ? ui.listGroup({
      heading: "Selected apps",
      id: "notif-coll-apps",
      rows: [
        ...enabledApps.map((app) => `<div class="list-row notif-app-row" data-proto-id="notif-app-${esc(app.id)}">
          <div class="list-row-body">
            <span class="list-row-title">${esc(app.label)}</span>
            <span class="list-row-sub">Show previews</span>
          </div>
          <div class="list-row-end">
            ${ui.switchEl({ checked: app.previews, ariaLabel: `Show previews for ${app.label}`, act: "notif-coll-app-preview", attrs: { "data-app-id": app.id }, id: `notif-app-prev-${app.id}` })}
            <button type="button" class="icon-btn" data-act="notif-coll-app-remove" data-app-id="${esc(app.id)}" aria-label="Remove ${esc(app.label)}" data-proto-id="notif-app-rm-${esc(app.id)}">${ui.icon("x", "ico-xs")}</button>
          </div>
        </div>`),
        ui.listRow({
          title: "Choose apps",
          detail: disabledApps.length ? `${disabledApps.length} more available` : "All apps selected",
          trailing: ui.icon(N.collectionPickerOpen ? "chevronUp" : "chevronDown", "ico-sm"),
          act: "notif-coll-toggle-picker",
          id: "notif-coll-choose-row",
        }),
      ],
    }) : ""}

    ${N.collect && N.collectionPickerOpen && disabledApps.length > 0 ? ui.listGroup({
      heading: "Add app",
      id: "notif-coll-picker",
      rows: disabledApps.map((app) => ui.listRow({
        title: esc(app.label),
        trailing: ui.icon("plus", "ico-sm"),
        act: "notif-coll-app-add",
        attrs: { "data-app-id": app.id },
        id: `notif-coll-add-${app.id}`,
      })),
    }) : ""}

    ${ui.listGroup({
      heading: "History",
      id: "notif-coll-history",
      rows: [
        ui.listRow({
          title: "History",
          detail: "24 h · no message text",
          trailing: ui.switchEl({ checked: N.historyEnabled, disabled: !N.collect, ariaLabel: "Notification history", act: "shade-toggle-history", id: "notif-coll-hist-sw" }),
          id: "notif-coll-hist-row",
        }),
        ui.listRow({
          title: "View",
          detail: N.history.length ? `${N.history.length} timestamps` : "None",
          trailing: ui.icon(N.collectionHistoryOpen ? "chevronUp" : "chevronDown", "ico-sm"),
          act: "notif-coll-toggle-hist-view",
          id: "notif-coll-hist-view-row",
        }),
        N.history.length > 0 ? ui.listRow({
          title: "Clear",
          detail: "Erase saved notification timestamps",
          trailing: ui.icon("trash", "ico-sm"),
          act: "notif-coll-clear-hist",
          id: "notif-coll-hist-clear-row",
        }) : "",
      ].filter(Boolean),
    })}

    ${N.collectionHistoryOpen ? ui.listGroup({
      heading: "Last 24 hours",
      id: "notif-coll-hist-list",
      rows: N.history.length > 0
        ? N.history.map((h) => ui.listRow({ title: esc(h.appLabel), trailing: esc(h.time), id: `notif-coll-h-${h.id}` }))
        : [ui.listRow({ title: "None", id: "notif-coll-h-none" })],
    }) : ""}
  </div>`;
}

/* ============================================================================
   5. Passwords Vault Overlay Sheet & Browser AutofillBar
   ============================================================================ */
function renderPasswordsSheet(S) {
  const PW = S.passwords;
  if (!PW.open) return "";

  if (PW.editor) {
    const E = PW.editor;
    const isEdit = E.mode === "edit";
    return ui.sheet({
      id: "passwords-editor-sheet",
      title: isEdit ? "Edit password" : "New password",
      body: `<div class="pw-editor-form" data-proto-id="pw-editor-form">
        ${E.error ? ui.banner({ variant: "destructive", text: esc(E.error), id: "pw-editor-error" }) : ""}
        <label class="asst-field-label" for="pw-name">Name</label>
        <input id="pw-name" type="text" class="field" placeholder="Site or app name" value="${esc(E.name)}" data-input="pw-field" data-field="name" data-proto-id="pw-input-name" />
        <label class="asst-field-label" for="pw-user">Username</label>
        <input id="pw-user" type="text" class="field" placeholder="Email or username" value="${esc(E.username)}" data-input="pw-field" data-field="username" data-proto-id="pw-input-username" />
        <label class="asst-field-label" for="pw-site">Website</label>
        <input id="pw-site" type="text" class="field" placeholder="example.com" value="${esc(E.website)}" data-input="pw-field" data-field="website" data-proto-id="pw-input-website" />
        <label class="asst-field-label" for="pw-pass">Password</label>
        <div class="pw-pass-field-row">
          <input id="pw-pass" type="${E.revealed ? "text" : "password"}" class="field mono" placeholder="Password" value="${esc(E.password)}" data-input="pw-field" data-field="password" data-proto-id="pw-input-password" />
          ${ui.iconBtn({ icon: E.revealed ? "eyeOff" : "eye", ariaLabel: E.revealed ? "Hide password" : "Show password", act: "pw-editor-reveal", id: "pw-editor-reveal-btn" })}
        </div>
        <div class="pw-gen-row" data-proto-id="pw-gen-row">
          <span class="pw-gen-label">Generate:</span>
          ${[16, 20, 32].map((len) => `<button type="button" class="chip" data-act="pw-editor-gen" data-len="${len}" data-proto-id="pw-gen-${len}">${len}</button>`).join("")}
        </div>
      </div>`,
      actions: [
        isEdit
          ? ui.button({
              label: E.confirmDelete ? "Confirm delete" : "Delete",
              variant: E.confirmDelete ? "destructive" : "secondary",
              act: "pw-editor-delete",
              id: "pw-editor-delete-btn",
            })
          : ui.button({ label: "Cancel", variant: "secondary", act: "pw-editor-cancel", id: "pw-editor-cancel-btn" }),
        ui.button({ label: "Save password", variant: "primary", act: "pw-editor-save", id: "pw-editor-save-btn" }),
      ].join(""),
      closeAct: "pw-editor-cancel",
      scrimAct: "pw-editor-cancel",
      aboveDock: true,
    });
  }

  let body = "";
  let actions = "";

  if (PW.vaultState === "locked") {
    body = ui.emptyState({
      icon: "lock",
      title: "Vault locked",
      detail: "Unlock to view, copy, or add saved passwords.",
      action: ui.button({ label: "Unlock passwords", variant: "primary", icon: "key", act: "pw-unlock", id: "pw-unlock-btn" }),
      id: "pw-locked-empty",
    });
  } else if (PW.vaultState === "unlocking") {
    body = `<div class="empty-state" data-proto-id="pw-unlocking">
      <span class="spinner" aria-hidden="true"></span>
      <strong>Unlocking vault…</strong>
    </div>`;
  } else if (PW.vaultState === "damaged") {
    body = ui.emptyState({
      icon: "alertTriangle",
      title: "Vault key lost",
      detail: "This device's vault key is no longer readable. Reset the vault to start fresh.",
      action: ui.button({ label: "Reset vault", variant: "destructive", act: "pw-reset-confirm", id: "pw-reset-btn" }),
      id: "pw-damaged-empty",
    });
  } else {
    const q = (PW.query || "").trim().toLowerCase();
    const filtered = PW.entries.filter(
      (e) => !q || e.name.toLowerCase().includes(q) || e.username.toLowerCase().includes(q) || e.website.toLowerCase().includes(q)
    );

    const autofillCard = `<div class="card-quiet pw-autofill-card" data-proto-id="pw-autofill-card">
      <div class="pw-autofill-copy">
        <strong>Autofill</strong>
        <span>${PW.autofillEnabled ? "Alpha Passwords is ready for Browser sign-ins." : "Enable Alpha Passwords as your autofill service."}</span>
      </div>
      ${ui.button({
        label: PW.autofillEnabled ? "Autofill on" : "Use for autofill",
        variant: PW.autofillEnabled ? "secondary" : "primary",
        size: "sm",
        act: "pw-toggle-autofill",
        id: "pw-autofill-btn",
      })}
    </div>`;

    const listHtml = PW.entries.length === 0
      ? ui.emptyState({ icon: "key", title: "No saved passwords", detail: "Add a password to keep it in this vault.", id: "pw-empty" })
      : filtered.length === 0
        ? ui.emptyState({ icon: "search", title: "No matches", detail: `Nothing matched "${PW.query}".`, id: "pw-no-matches" })
        : ui.listGroup({
            id: "pw-entries-list",
            rows: filtered.map((e) => {
              const rev = Boolean(PW.revealedIds[e.id]);
              return `<div class="pw-entry-row" data-proto-id="pw-entry-${esc(e.id)}">
                <div class="pw-entry-main">
                  <div class="list-row-title">${esc(e.name)}</div>
                  <div class="list-row-sub">${esc(e.username)} · ${esc(e.website)}</div>
                  ${rev ? `<div class="pw-secret mono" data-proto-id="pw-secret-${esc(e.id)}">${esc(e.password)}</div>` : ""}
                </div>
                <div class="pw-entry-actions">
                  ${ui.iconBtn({ icon: rev ? "eyeOff" : "eye", ariaLabel: rev ? `Hide ${e.name}` : `Reveal ${e.name}`, act: "pw-toggle-reveal", attrs: { "data-id": e.id }, id: `pw-rev-${e.id}` })}
                  ${ui.iconBtn({ icon: "copy", ariaLabel: `Copy ${e.name} password`, act: "pw-copy", attrs: { "data-id": e.id }, id: `pw-copy-${e.id}` })}
                  ${ui.iconBtn({ icon: "pencil", ariaLabel: `Edit ${e.name}`, act: "pw-edit-open", attrs: { "data-id": e.id }, id: `pw-edit-${e.id}` })}
                </div>
              </div>`;
            }),
          });

    body = `<div class="pw-unlocked-body" data-proto-id="pw-unlocked-body">
      <div class="pw-toolbar">
        <span class="pw-count tabular">${PW.entries.length} ${PW.entries.length === 1 ? "password" : "passwords"}</span>
        <div class="pw-toolbar-btns">
          ${ui.button({ label: "Add password", variant: "primary", size: "sm", icon: "plus", act: "pw-new-open", id: "pw-add-btn" })}
          ${ui.button({ label: "Lock", variant: "secondary", size: "sm", icon: "lock", act: "pw-lock", id: "pw-lock-btn" })}
        </div>
      </div>
      ${PW.notice ? ui.alert({ variant: "info", text: esc(PW.notice), id: "pw-notice-alert" }) : ""}
      <div class="search-wrap attach-search">
        <span class="search-ico" aria-hidden="true">${ui.icon("search", "ico-sm")}</span>
        <input type="search" class="search-input" placeholder="Search passwords" value="${esc(PW.query)}" data-input="pw-search" data-proto-id="pw-search-input" aria-label="Search passwords" />
      </div>
      ${listHtml}
      ${autofillCard}
    </div>`;
  }

  return ui.sheet({
    id: "passwords-sheet",
    title: "Passwords",
    body,
    actions,
    closeAct: "pw-close",
    scrimAct: "pw-close",
    aboveDock: true,
  });
}

function renderAutofillBar(S) {
  const PW = S.passwords;
  if (S.view !== "Browser" || !PW.autofillOffer || !PW.autofillEnabled) return "";
  const offer = PW.autofillOffer;
  return `<div class="autofill-bar" role="region" aria-label="Autofill password" data-proto-id="browser-autofill-bar">
    <span class="autofill-ico">${ui.icon("key", "ico-sm")}</span>
    <div class="autofill-copy">
      <strong>${esc(offer.host)}</strong>
      <span>${esc(offer.username || "Saved login")}</span>
    </div>
    ${ui.button({ label: "Fill password", variant: "primary", size: "sm", act: "pw-autofill-apply", id: "autofill-apply-btn" })}
    <button type="button" class="icon-btn" data-act="pw-autofill-dismiss" aria-label="Dismiss autofill" data-proto-id="autofill-dismiss-btn">${ui.icon("x", "ico-xs")}</button>
  </div>`;
}

/* ============================================================================
   6. UpdateHolding Full-Screen Light Dialog (Non-Dismissible)
   ============================================================================ */
function renderUpdateHolding(S) {
  if (!S.updateHolding) return "";
  return `<div class="update-holding-screen" role="alertdialog" aria-modal="true" aria-label="Updating Alpha" data-proto-id="update-holding-dialog">
    <div class="update-holding-card">
      <span class="alpha-mark-pill">${ui.alphaMark()}</span>
      ${S.updatePaused
        ? `<div class="update-paused-ico">${ui.icon("pause", "ico-lg")}</div>`
        : `<span class="spinner update-spinner" aria-hidden="true"></span>`}
      <h1 class="display-font update-holding-title">Updating Alpha…</h1>
      <p class="update-holding-sub">${S.updatePaused ? "Update paused. Tap below to continue installing." : "Installing the latest Alpha release. Your apps and data stay safe."}</p>
      ${S.updatePaused ? `<div class="update-holding-actions">
        ${ui.button({ label: "Continue update", variant: "primary", act: "update-continue", id: "update-continue-btn" })}
      </div>` : ""}
    </div>
  </div>`;
}

P.registerDomain("overlays", {
  state: () => ({
    approvals: {
      open: false,
      index: 0,
      queue: defaultApprovalsQueue(),
      emergencyOpen: false,
      history: [],
    },
    control: {
      state: "idle",
      appName: "Spotify",
      usedOps: 2,
      maxOps: 6,
      note: "",
    },
    startup: {
      signInStep: "choose",
      signInMethod: "email",
      signInIdentifier: "",
      signInCode: "",
      signInResendSec: 0,
      signInSecondFactorMethod: "totp",
      signInOffline: false,
      accessStep: 1,
      accessReviewMode: false,
      accessRows: defaultAccessRows(),
      failureKind: "FailedToStart",
      failureUnsaved: false,
      connectionNotice: null,
      mockModeBanner: false,
    },
    notices: defaultNoticesState(),
    passwords: defaultPasswordsState(),
    updatePaused: false,
  }),

  slots: {
    "settings/notification-collection": (S) => renderSettingsNotificationCollection(S),
  },

  overlays: (S) => {
    const top = [
      renderControlBanner(S),
      renderStartupTopNotices(S),
    ].filter(Boolean).join("");

    const modal = [
      renderShade(S),
      renderApprovalsOverlay(S),
      renderPasswordsSheet(S),
      renderStartupSignIn(S),
      renderStartupAccess(S),
      renderStartupFailure(S),
      renderUpdateHolding(S),
    ].filter(Boolean).join("");

    const notice = [
      renderUndoBar(S),
      renderAutofillBar(S),
    ].filter(Boolean).join("");

    return { top, modal, notice };
  },

  actions: {
    /* Approvals */
    "approvals-open": (S) => {
      if (S.approvals.queue.length === 0) S.approvals.queue = defaultApprovalsQueue();
      S.approvals.open = true;
      S.approvals.index = 0;
    },
    "approvals-close": (S) => { S.approvals.open = false; },
    "approvals-prev": (S) => { S.approvals.index = Math.max(0, (S.approvals.index || 0) - 1); },
    "approvals-next": (S) => { S.approvals.index = Math.min(S.approvals.queue.length - 1, (S.approvals.index || 0) + 1); },
    "approvals-approve": (S, el, ctx) => {
      const id = el.dataset.reqId;
      const req = S.approvals.queue.find((r) => r.id === id);
      S.approvals.queue = S.approvals.queue.filter((r) => r.id !== id);
      if (req) {
        S.approvals.history.unshift({ ...req, decision: "approved" });
        if (S.assistant && S.assistant.deviceReview && req.app === "Messages") {
          S.assistant.deviceReview.status = "sent";
        }
        ctx.showToast(`Approved: ${req.title}`);
      }
      if (S.approvals.queue.length === 0) S.approvals.open = false;
      else S.approvals.index = Math.min(S.approvals.index, S.approvals.queue.length - 1);
    },
    "approvals-decline": (S, el, ctx) => {
      const id = el.dataset.reqId;
      const req = S.approvals.queue.find((r) => r.id === id);
      S.approvals.queue = S.approvals.queue.filter((r) => r.id !== id);
      if (req) {
        S.approvals.history.unshift({ ...req, decision: "declined" });
        if (S.assistant && S.assistant.deviceReview && req.app === "Messages") {
          S.assistant.deviceReview.status = "dismissed";
        }
        ctx.showToast(`Declined: ${req.title}`);
      }
      if (S.approvals.queue.length === 0) S.approvals.open = false;
      else S.approvals.index = Math.min(S.approvals.index, S.approvals.queue.length - 1);
    },
    "approvals-emergency-close": (S) => { S.approvals.emergencyOpen = false; },
    "approvals-emergency-phone": (S, _el, ctx) => {
      S.approvals.emergencyOpen = false;
      ctx.navTo("Phone");
    },

    /* ControlBanner */
    "ctrl-approve": (S, _el, ctx) => {
      S.control.state = "active";
      S.control.usedOps = 1;
      ctx.showToast(`Alpha control active in ${S.control.appName}`);
    },
    "ctrl-step": (S) => {
      if (S.control.usedOps < S.control.maxOps) {
        S.control.usedOps += 1;
        S.control.state = S.control.usedOps >= S.control.maxOps ? "protected" : "acting";
      }
    },
    "ctrl-stop": (S, _el, ctx) => {
      S.control.state = "idle";
      ctx.showToast(`Stopped Alpha in ${S.control.appName}`);
    },
    "ctrl-stop-confirm": (S, _el, ctx) => {
      S.control.state = "idle";
      ctx.showToast("Confirmed Alpha stopped");
    },
    "ctrl-dismiss": (S) => {
      S.control.state = "idle";
    },

    /* Startup */
    "startup-open-signin": (S) => {
      S.startupAccessOpen = false;
      S.startupSignInOpen = true;
      S.startup.signInStep = "choose";
    },
    "startup-open-access-review": (S) => {
      S.startup.accessReviewMode = true;
      S.startup.accessStep = 0;
      S.startupAccessOpen = true;
    },
    "startup-signin-method": (S, el) => {
      S.startup.signInMethod = el.dataset.method || "email";
    },
    "startup-signin-continue": (S) => {
      S.startup.signInStep = "code";
      S.startup.signInResendSec = 30;
    },
    "startup-signin-google": (S) => {
      S.startup.signInMethod = "google";
      S.startup.signInStep = "browser";
    },
    "startup-signin-resend": (S, _el, ctx) => {
      S.startup.signInResendSec = 30;
      ctx.showToast("Sent a new code");
    },
    "startup-signin-to-2fa": (S) => {
      S.startup.signInStep = "second-factor";
      S.startup.signInCode = "";
    },
    "startup-2fa-method": (S, el) => {
      S.startup.signInSecondFactorMethod = el.dataset.method || "totp";
    },
    "startup-signin-verify": (S, _el, ctx) => {
      S.startupSignInOpen = false;
      S.startupAccessOpen = true;
      ctx.showToast("Signed in to Alpha");
    },
    "startup-signin-finish": (S, _el, ctx) => {
      S.startupSignInOpen = false;
      S.startupAccessOpen = true;
      ctx.showToast("Signed in to Alpha");
    },
    "startup-signin-back": (S) => {
      S.startup.signInStep = "choose";
    },
    "startup-signin-skip": (S) => {
      S.startupSignInOpen = false;
      S.startupAccessOpen = true;
    },
    "startup-access-jump": (S, el) => {
      S.startup.accessStep = Number(el.dataset.step) || 0;
    },
    "startup-access-grant": (S, el) => {
      const id = el.dataset.rowId;
      const row = S.startup.accessRows.find((r) => r.id === id);
      if (row) {
        row.status = "allowed";
        row.notice = null;
      }
      const nextNeeded = S.startup.accessRows.findIndex((r) => r.status !== "allowed");
      S.startup.accessStep = nextNeeded >= 0 ? nextNeeded : S.startup.accessRows.length;
    },
    "startup-access-continue": (S) => {
      const cur = S.startup.accessRows[S.startup.accessStep];
      if (cur && cur.status !== "allowed") {
        cur.notice = "Allow first — or tap Skip to set this up later.";
        return;
      }
      S.startup.accessStep = Math.min(S.startup.accessRows.length, S.startup.accessStep + 1);
    },
    "startup-access-skip": (S) => {
      const cur = S.startup.accessRows[S.startup.accessStep];
      if (cur && cur.status === "needed") cur.status = "denied";
      S.startup.accessStep = Math.min(S.startup.accessRows.length, S.startup.accessStep + 1);
    },
    "startup-access-done": (S, _el, ctx) => {
      S.startupAccessOpen = false;
      S.startup.accessReviewMode = false;
      ctx.showToast("Access setup complete");
    },
    "startup-failure-reload": (S, _el, ctx) => {
      S.startupFailure = false;
      ctx.showToast("Reloaded Alpha");
    },
    "startup-failure-switch": (S, _el, ctx) => {
      S.startupFailure = false;
      ctx.showToast("Opened Android home app picker");
    },
    "startup-conn-retry": (S, _el, ctx) => {
      S.startup.connectionNotice = null;
      ctx.showToast("Reconnected to Alpha");
    },
    "startup-exit-mock": (S, _el, ctx) => {
      S.startup.mockModeBanner = false;
      ctx.showToast("Exited mock mode");
    },

    /* Shade & Notification Collection */
    "shade-toggle-pause": (S, _el, ctx) => {
      const N = S.notices;
      if (!N.collect || N.status === "locked") return;
      if (N.status === "paused") {
        reviewNoticePolicy(S, ctx, "resume", "Resume collecting from selected apps?", (n) => { n.status = "active"; });
      } else {
        N.status = "paused";
        N.askDialogItem = null;
        clearNoticeHistory(N);
      }
    },
    "shade-unlock": (S) => {
      S.notices.status = "active";
    },
    "shade-open-settings": (S, _el, ctx) => {
      S.shadeOpen = false;
      ctx.navTo("Settings", { settingsPage: "Notifications" });
    },
    "shade-toggle-collect": (S, _el, ctx) => {
      const N = S.notices;
      if (N.status === "locked") return;
      if (!N.collect) {
        reviewNoticePolicy(S, ctx, "collection", "Read notifications from selected apps?", (n) => {
          n.collect = true;
          n.status = "active";
        });
        return;
      }
      N.collect = false;
      N.status = "off";
      N.historyEnabled = false;
      N.collectionPickerOpen = false;
      N.askDialogItem = null;
      N.collectionApps.forEach((app) => { app.previews = false; });
      clearNoticeHistory(N);
    },
    "shade-toggle-previews": (S, _el, ctx) => {
      if (S.notices.status === "locked" || !S.notices.collect) return;
      if (!S.notices.previews) {
        reviewNoticePolicy(S, ctx, "previews", "Show previews for apps you approved?", (n) => { n.previews = true; });
      } else {
        S.notices.previews = false;
        S.notices.askDialogItem = null;
      }
    },
    "shade-toggle-history": (S, _el, ctx) => {
      const N = S.notices;
      if (!N.collect || N.status === "locked") return;
      if (!N.historyEnabled) {
        reviewNoticePolicy(S, ctx, "history", "Keep app names and event times for 24 hours?", (n) => { n.historyEnabled = true; });
      } else {
        N.historyEnabled = false;
        clearNoticeHistory(N);
      }
    },
    "shade-dismiss-alpha": (S, el) => {
      S.notices.alphaItems = S.notices.alphaItems.filter((i) => i.id !== el.dataset.id);
    },
    "shade-dismiss-other": (S, el) => {
      S.notices.otherItems = S.notices.otherItems.filter((i) => i.id !== el.dataset.id);
    },
    "shade-clear-other": (S) => {
      S.notices.otherItems = [];
    },
    "shade-clear-history": clearSavedNotices,
    "shade-open-other": (S, el, ctx) => {
      const it = visibleNotices(S.notices).find((i) => i.id === el.dataset.id);
      S.shadeOpen = false;
      if (it && it.appLabel === "Slack") ctx.navTo("Slack");
      else if (it && it.appLabel === "Telegram") ctx.navTo("Telegram");
      else ctx.showToast(`Opened ${it ? it.appLabel : "app"}`);
    },
    "shade-ask-open": (S, el) => {
      const it = visibleNotices(S.notices).find((i) => i.id === el.dataset.id);
      if (it && showsNoticeText(S.notices, it)) S.notices.askDialogItem = it;
    },
    "shade-ask-cancel": (S) => {
      S.notices.askDialogItem = null;
    },
    "shade-ask-confirm": (S, _el, ctx) => {
      const it = S.notices.askDialogItem;
      S.notices.askDialogItem = null;
      S.shadeOpen = false;
      if (!visibleNotices(S.notices).includes(it) || !showsNoticeText(S.notices, it)) return;
      if (S.assistant) {
        S.assistant.draftText = `Regarding ${it.appLabel} (${it.title}): "${it.excerpt}" — `;
        S.assistantDetent = "Sheet";
      }
      ctx.showToast("Drafted notice in Ask Alpha");
    },
    "notif-coll-toggle-android": (S, _el, ctx) => {
      S.notices.androidAccess = !S.notices.androidAccess;
      S.notices.askDialogItem = null;
      clearNoticeHistory(S.notices);
      ctx.showToast(S.notices.androidAccess ? "Notification access allowed" : "Notification access turned off");
    },
    "notif-coll-app-preview": (S, el, ctx) => {
      const app = S.notices.collectionApps.find((a) => a.id === el.dataset.appId);
      if (!app?.enabled || !S.notices.collect) return;
      if (!app.previews) {
        reviewNoticePolicy(S, ctx, "preview", `Show notification text from ${app.label}?`, () => { app.previews = true; });
      } else {
        app.previews = false;
        clearNoticeHistory(S.notices);
      }
    },
    "notif-coll-app-remove": (S, el) => {
      const app = S.notices.collectionApps.find((a) => a.id === el.dataset.appId);
      if (!app) return;
      app.enabled = false;
      app.previews = false;
      clearNoticeHistory(S.notices);
    },
    "notif-coll-app-add": (S, el) => {
      const app = S.notices.collectionApps.find((a) => a.id === el.dataset.appId);
      if (!app) return;
      app.enabled = true;
      app.previews = false;
      clearNoticeHistory(S.notices);
    },
    "notif-coll-toggle-picker": (S) => {
      S.notices.collectionPickerOpen = !S.notices.collectionPickerOpen;
    },
    "notif-coll-toggle-hist-view": (S) => {
      S.notices.collectionHistoryOpen = !S.notices.collectionHistoryOpen;
    },
    "notif-coll-clear-hist": clearSavedNotices,

    /* UndoBar deferred deletions */
    "undo-del-undo": (S, el, ctx) => {
      const it = S.notices.deletions.find((d) => d.id === el.dataset.id);
      S.notices.deletions = S.notices.deletions.filter((d) => d.id !== el.dataset.id);
      if (it) ctx.showToast(`Restored ${it.title}`);
    },
    "undo-del-retry": (S, el) => {
      const it = S.notices.deletions.find((d) => d.id === el.dataset.id);
      if (it) it.state = "deleted";
    },
    "undo-del-refresh": (S, el) => {
      const it = S.notices.deletions.find((d) => d.id === el.dataset.id);
      if (it) it.state = "deleted";
    },
    "undo-del-dismiss": (S, el) => {
      S.notices.deletions = S.notices.deletions.filter((d) => d.id !== el.dataset.id);
    },

    /* Passwords */
    "pw-open": (S) => { S.passwords.open = true; },
    "pw-close": (S) => { S.passwords.open = false; S.passwords.editor = null; },
    "pw-unlock": (S) => {
      S.passwords.vaultState = "unlocked";
      S.passwords.notice = null;
    },
    "pw-lock": (S, _el, ctx) => {
      S.passwords.vaultState = "locked";
      S.passwords.revealedIds = {};
      S.passwords.editor = null;
      ctx.showToast("Vault locked");
    },
    "pw-simulate-damaged": (S) => {
      S.passwords.vaultState = "damaged";
    },
    "pw-reset-confirm": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "pw-reset-vault-dialog",
        title: "Reset vault?",
        description: "Erases all saved passwords.",
        confirmLabel: "Reset vault",
        danger: true,
        onConfirm: () => {
          S.passwords.entries = [];
          S.passwords.vaultState = "unlocked";
          S.passwords.notice = "Vault reset. Add new passwords below.";
          ctx.showToast("Vault reset");
        },
      });
    },
    "pw-toggle-reveal": (S, el) => {
      const id = el.dataset.id;
      S.passwords.revealedIds[id] = !S.passwords.revealedIds[id];
    },
    "pw-copy": (S, el, ctx) => {
      const e = S.passwords.entries.find((x) => x.id === el.dataset.id);
      if (e) ctx.showToast(`Copied password for ${e.name}`);
    },
    "pw-toggle-autofill": (S, _el, ctx) => {
      S.passwords.autofillEnabled = !S.passwords.autofillEnabled;
      ctx.showToast(S.passwords.autofillEnabled ? "Alpha Passwords set for autofill" : "Autofill turned off");
    },
    "pw-new-open": (S) => {
      S.passwords.editor = { mode: "new", name: "", username: "", website: "", password: "", revealed: false, confirmDelete: false, error: "" };
    },
    "pw-edit-open": (S, el) => {
      const e = S.passwords.entries.find((x) => x.id === el.dataset.id);
      if (!e) return;
      S.passwords.editor = { mode: "edit", id: e.id, name: e.name, username: e.username, website: e.website, password: e.password, revealed: false, confirmDelete: false, error: "" };
    },
    "pw-editor-cancel": (S) => { S.passwords.editor = null; },
    "pw-editor-reveal": (S) => { if (S.passwords.editor) S.passwords.editor.revealed = !S.passwords.editor.revealed; },
    "pw-editor-gen": (S, el) => {
      if (S.passwords.editor) {
        S.passwords.editor.password = generatePassword(Number(el.dataset.len) || 20);
        S.passwords.editor.revealed = true;
      }
    },
    "pw-editor-save": (S, _el, ctx) => {
      const E = S.passwords.editor;
      if (!E) return;
      if (!E.name.trim() || !E.password.trim()) {
        E.error = "Name and password are required.";
        return;
      }
      if (E.mode === "edit") {
        const idx = S.passwords.entries.findIndex((x) => x.id === E.id);
        if (idx >= 0) {
          S.passwords.entries[idx] = { id: E.id, name: E.name.trim(), username: E.username.trim(), website: E.website.trim(), password: E.password };
        }
        ctx.showToast("Password saved");
      } else {
        S.passwords.entries.unshift({
          id: `pw-${Date.now()}`,
          name: E.name.trim(),
          username: E.username.trim(),
          website: E.website.trim(),
          password: E.password,
        });
        ctx.showToast("Added password");
      }
      S.passwords.editor = null;
    },
    "pw-editor-delete": (S, _el, ctx) => {
      const E = S.passwords.editor;
      if (!E) return;
      if (!E.confirmDelete) {
        E.confirmDelete = true;
        return;
      }
      S.passwords.entries = S.passwords.entries.filter((x) => x.id !== E.id);
      S.passwords.editor = null;
      ctx.showToast("Deleted password");
    },
    "pw-autofill-apply": (S, _el, ctx) => {
      const host = S.passwords.autofillOffer ? S.passwords.autofillOffer.host : "site";
      S.passwords.autofillOffer = null;
      ctx.showToast(`Filled password for ${host}`);
    },
    "pw-autofill-dismiss": (S) => {
      S.passwords.autofillOffer = null;
    },

    /* UpdateHolding */
    "update-start-holding": (S) => {
      S.updateHolding = true;
      S.updatePaused = false;
    },
    "update-refuse-dirty": (_S, _el, ctx) => {
      ctx.showToast("Finish your changes, then try updating again.");
    },
    "update-continue": (S) => {
      S.updatePaused = false;
    },
    "update-finish-preview": (S, _el, ctx) => {
      S.updateHolding = false;
      S.updatePaused = false;
      ctx.showToast("Alpha is up to date");
    },
  },

  inputs: {
    "startup-signin-id": (S, el) => { S.startup.signInIdentifier = el.value; return false; },
    "startup-signin-code": (S, el) => { S.startup.signInCode = el.value; return false; },
    "pw-search": (S, el) => { S.passwords.query = el.value; },
    "pw-field": (S, el) => {
      if (S.passwords.editor && el.dataset.field) {
        S.passwords.editor[el.dataset.field] = el.value;
        S.passwords.editor.error = "";
      }
      return false;
    },
  },

  tick: (S) => {
    if (S.startupSignInOpen && S.startup.signInResendSec > 0) {
      S.startup.signInResendSec -= 1;
      return true;
    }
    return false;
  },

  scenarios: {
    approval: (S) => {
      S.approvals.queue = defaultApprovalsQueue();
      S.approvals.index = 0;
      S.approvals.open = true;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.notices.deletions = [];
      S.startup.connectionNotice = null;
    },
    emergency: (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = true;
      S.control.state = "idle";
      S.passwords.open = false;
      S.notices.deletions = [];
      S.startup.connectionNotice = null;
    },
    "control-lease": (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control = { state: "active", appName: "Spotify", usedOps: 2, maxOps: 6, note: "" };
      S.passwords.open = false;
      S.notices.deletions = [];
      S.startup.connectionNotice = null;
    },
    startup: (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.notices.deletions = [];
      S.startup.accessRows = defaultAccessRows();
      S.startup.accessStep = 1;
      S.startup.accessReviewMode = false;
      S.startupAccessOpen = true;
      S.startup.connectionNotice = null;
    },
    "startup-failure": (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.startup.failureKind = "FailedToStart";
      S.startup.failureUnsaved = true;
      S.startupFailure = true;
    },
    passwords: (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords = { ...defaultPasswordsState(), open: true, vaultState: "unlocked" };
      S.notices.deletions = [];
      S.startup.connectionNotice = null;
    },
    "deletions-undo": (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.notices.deletions = [
        { id: "del-1", title: "Weekly sync note", state: "queued" },
        { id: "del-2", title: "Receipt_airport.jpg", state: "paused" },
        { id: "del-3", title: "Old draft to Maya", state: "trouble" },
      ];
      S.startup.connectionNotice = null;
    },
    shade: (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.notices = defaultNoticesState();
      S.shadeOpen = true;
      S.startup.connectionNotice = null;
    },
    offline: (S) => {
      S.approvals.open = false;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.notices.deletions = [];
      S.startup.connectionNotice = "offline";
    },
    "*": (S) => {
      S.approvals.open = false;
      S.approvals.index = 0;
      S.approvals.emergencyOpen = false;
      S.control.state = "idle";
      S.passwords.open = false;
      S.passwords.editor = null;
      S.passwords.autofillOffer = null;
      S.notices.askDialogItem = null;
      S.notices.deletions = [];
      S.notices.collectionPickerOpen = false;
      S.notices.collectionHistoryOpen = false;
      S.startup.connectionNotice = null;
      S.startup.mockModeBanner = false;
      S.startup.accessReviewMode = false;
      S.updatePaused = false;
    },
  },

  onNavigate: (S, nextView) => {
    if (nextView === "Browser" && S.passwords.autofillEnabled && !S.passwords.autofillOffer) {
      S.passwords.autofillOffer = { host: "github.com", entryId: "pw-1", username: "alex@alpha.phone" };
    } else if (nextView !== "Browser") {
      S.passwords.autofillOffer = null;
    }
  },

  onBack: (S) => {
    if (S.notices.askDialogItem) { S.notices.askDialogItem = null; return true; }
    if (S.approvals.emergencyOpen) { S.approvals.emergencyOpen = false; return true; }
    if (S.approvals.open) { S.approvals.open = false; return true; }
    if (S.passwords.editor) { S.passwords.editor = null; return true; }
    if (S.passwords.open) { S.passwords.open = false; return true; }
    if (S.startupSignInOpen) { S.startupSignInOpen = false; return true; }
    if (S.startupAccessOpen) { S.startupAccessOpen = false; return true; }
    return false;
  },
});
})();
