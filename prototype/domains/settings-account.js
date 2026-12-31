(() => {
const P = window.AlphaProto;
const { ui } = P;
const { esc } = ui;

const PARENT_PAGE = {
  Account: "Top",
  General: "Top",
  Privacy: "Top",
  About: "Top",
  Developer: "Top",
  Carrier: "General",
  Display: "General",
  Notifications: "General",
  Sound: "General",
  Battery: "General",
  Network: "General",
  Phone: "General",
  Permissions: "Privacy",
  PrivacyInbox: "Privacy",
  PrivacyCalendar: "Privacy",
  Passwords: "Privacy",
  PrivacyNotifications: "Permissions",
  Activity: "About",
  Licenses: "About",
  LicenseDetail: "Licenses",
  ProblemLog: "Developer",
};

const PAGE_TITLES = {
  Top: "Settings",
  Account: "Account",
  General: "General",
  Carrier: "Carrier & SIM setup",
  Display: "Display",
  Notifications: "Notifications",
  Sound: "Sound",
  Battery: "Battery",
  Network: "Network",
  Phone: "Phone",
  Privacy: "Privacy",
  Permissions: "Permissions",
  PrivacyInbox: "Inbox",
  PrivacyCalendar: "Calendar",
  Passwords: "Password manager",
  PrivacyNotifications: "Notifications access",
  About: "About",
  Activity: "Agent activity",
  Licenses: "Licenses",
  LicenseDetail: "License",
  Developer: "Developer",
  ProblemLog: "Problem log",
};

const THEME_SWATCHES = {
  "crisp-light": "oklch(0.98 0 0)",
  "ink-dark": "oklch(0.12 0 0)",
  "tokyo-night": "oklch(0.26 0.032 272)",
  "gruvbox": "oklch(0.30 0.012 70)",
  "catppuccin": "oklch(0.28 0.026 280)",
  "everforest": "oklch(0.30 0.018 205)",
};

function createSettingsState() {
  return {
    page: "Top",
    micWarning: false,
    carrier: { status: "Idle", eid: "NotRead" },
    display: {
      appearance: "light", // system | light | dark
      brightness: 74,
      legibleText: false,
      peakHz: 60,
      notice: null,
    },
    notifications: {
      alphaOn: true,
      dnd: false,
      channels: [
        { id: "calls", label: "Calls & voicemail", on: true },
        { id: "messages", label: "Messages & chat", on: true },
        { id: "approvals", label: "Agent approvals", on: true },
        { id: "reminders", label: "Alarms & reminders", on: true },
      ],
    },
    sound: {
      media: { level: 8, max: 15 },
      ring: { level: 4, max: 7 },
      alarm: { level: 5, max: 7 },
    },
    battery: {
      pct: 84,
      detail: "~19 hr remaining · Normal",
      saver: false,
    },
    network: {
      wifiOn: true,
      btOn: true,
      mobileOn: true,
      airplane: false,
      scanning: false,
      joinId: null,
      joinPass: "",
      networks: [
        { id: "w1", ssid: "Alpha-5G", security: "WPA3", connected: true },
        { id: "w2", ssid: "Studio-Guest", security: "WPA2", connected: false },
        { id: "w3", ssid: "CoffeeLab", security: "Open", connected: false },
      ],
    },
    roles: {
      homeApp: "Alpha Phone",
      assistantApp: "Alpha",
      defaultApps: "Browser, Phone, Messages",
      screenLock: "Biometric + PIN",
    },
    update: {
      field: "unavailable",
      auto: true,
      permissionGranted: true,
      status: "upToDate", // upToDate | checking | available | downloading | failed
      currentVersion: "0.4.1",
      currentBuild: 412,
      nextVersion: "0.4.2",
      nextBuild: 418,
      notes: "Improves on-device Gemma 4 startup, Wallet NFC tap reliability, and offline calendar sync.",
    },
    privacy: {
      rebootHours: 0,
      permissions: [
        { id: "camera", label: "Camera", status: "Allowed" },
        { id: "mic", label: "Microphone", status: "Allowed" },
        { id: "location", label: "Location", status: "While using" },
        { id: "calendar", label: "Calendar", status: "Allowed" },
        { id: "photos", label: "Photos", status: "Selected photos" },
        { id: "files", label: "Files", status: "Allowed" },
        { id: "notifications", label: "Notifications", status: "Allowed", opens: "PrivacyNotifications" },
      ],
      askBefore: { web: true, files: true, comms: true, calendar: true },
      seeScreen: true,
      localPii: new Map(),
      locationForAlpha: false,
      browserForAlpha: true,
      inboxLoadImages: false,
      inboxBgWatch: true,
      calBgSync: true,
      listener: { on: true, paused: false, warning: false },
      shares: { gmail: true, calendar: true, telegram: true, slack: true, signal: false },
      devicePrefsFailed: false,
    },
    passwords: {
      unlocked: false,
      query: "",
      adding: false,
      draft: { site: "", user: "", pass: "" },
      revealedId: null,
      menuId: null,
      autofill: true,
      protonConnected: true,
      entries: [
        { id: "pw1", site: "alphacompute.ai", user: "alex@alphacompute.ai", pass: "alPha-94#kL2" },
        { id: "pw2", site: "github.com", user: "alex-alpha", pass: "gh-88vR!mQ9" },
        { id: "pw3", site: "stripe.com", user: "alex@alphacompute.ai", pass: "stR-42pZ@xW1" },
      ],
    },
    activity: {
      recovery: "Ready",
      actions: [
        { id: "act1", title: "Send email to Maya Chen", detail: "Draft queued · waiting for decision", status: "pending", reconciling: false },
        { id: "act2", title: "Archive 3 newsletters", detail: "Sent to Gmail · outcome unconfirmed", status: "unconfirmed", reconciling: false },
        { id: "act3", title: "Summarize unread Inbox", detail: "Read-only · 9:43 AM", status: "done", reconciling: false },
      ],
    },
    licenses: {
      query: "",
      openId: null,
      items: [
        { id: "lic1", name: "Effect", spdx: "MIT", body: "Copyright (c) Effectful Technologies, Inc. Permission is hereby granted, free of charge, to any person obtaining a copy of this software..." },
        { id: "lic2", name: "React", spdx: "MIT", body: "Copyright (c) Meta Platforms, Inc. and affiliates. This source code is licensed under the MIT license." },
        { id: "lic3", name: "Radix Primitives", spdx: "MIT", body: "Copyright (c) WorkOS. Permission is hereby granted, free of charge..." },
        { id: "lic4", name: "Public Sans", spdx: "OFL-1.1", body: "SIL Open Font License Version 1.1 — U.S. Web Design System." },
        { id: "lic5", name: "Lucide Icons", spdx: "ISC", body: "ISC License — Copyright (c) Lucide Contributors." },
      ],
    },
    problemLog: {
      items: [
        { id: "pl1", time: "9:31 AM", area: "Calendar", message: "Google OAuth token refreshed after sleep", brokenStore: false },
        { id: "pl2", time: "Yesterday", area: "Home tiles", message: "Saved layout checksum recovered", brokenStore: true },
      ],
    },
  };
}

const billingStory = 'spec/app/account/billing.md, "Story: Pay in the browser"';
// The prototype mirrors the pinned Cloud catalog and its one-hour billing session.
const planStory = 'spec/app/account/change.md, "Story: Change or cancel my plan"';
const planLink = (event) => ({ "data-story": planStory, "data-quint": event });
const monthlyUsd = { Plus: 30, Pro: 100 };
const monthlyPrice = (plan) => "$" + monthlyUsd[plan] + "/mo";
const freshSession = 3_600_000;
const checkoutLife = 86_400_000;
const visitLimit = 1_800_000;
const cloudDelay = 1500;
let nextVisit = 0;

function accountKnown(S) {
  return S.scenario !== "loading" && S.account.profileStatus === "ready" && S.account.signIn.step === "Closed";
}

function reviewOwner(S) {
  if (!accountKnown(S)) return null;
  const account = S.account;
  const { email, signIn, signedIn } = account;
  return () => accountKnown(S) && S.account === account && account.email === email
    && account.signIn === signIn && account.signedIn === signedIn;
}

P.reviewOwner = reviewOwner;

function billingReady(S) {
  return S.view === "Settings" && S.sys.page === "Account" && S.account.tab === "billing"
    && S.account.signedIn && accountKnown(S)
    && S.assistantDetent === "Bar" && !S.shadeOpen && !S.confirmDialog && !S.sharePanel
    && !["signed-out", "offline"].includes(S.scenario);
}

// spec/app/account/codes.md, "Story: Keep codes to their sign-in"
function codeVisit(S, el) {
  const A = S.account;
  const B = A.billing;
  if (!billingReady(S) || A.trouble || !A.email || A.sheetOpen || S.drawerOpen
    || A.signIn.trouble || A.signIn.method !== "Email" || A.signIn.address.trim().toLowerCase() !== A.email) {
    B.codeVisit = null;
    return null;
  }
  if (A.signIn.codes?.owner !== A.email) {
    A.signIn.codes = { owner: A.email, held: new Set(), unsettled: false };
  }
  if (B.codeVisit?.receipts !== A.signIn.codes) {
    B.codeVisit = { id: String(++nextVisit), receipts: A.signIn.codes, gift: "", friend: "", shown: false };
  }
  return !el || el.dataset.visit === B.codeVisit.id ? B.codeVisit : null;
}

function billingBusy(S) {
  const B = S.account.billing;
  return !!(B.visit || B.purchaseReview || B.stepUpOpen || S.account.signIn.codes?.unsettled);
}

function editCode(S, el, field) {
  const visit = codeVisit(S, el);
  if (visit && !billingBusy(S)) visit[field] = el.value;
  return false;
}

// spec/app/account/codes.md, "After a lost referral answer or an interrupted submission, the plan check never releases that same code"
function previewCode(S, el, ctx, field) {
  const visit = codeVisit(S, el);
  if (!visit || billingBusy(S)) return;
  const sample = ["GIFT-50", "FRIEND-2026"].indexOf(visit[field].trim().toUpperCase());
  visit[field] = "";
  if (visit.receipts.held.has(sample)) return ctx.showToast("Outcome still unknown. This code cannot be sent again.");
  if (sample !== (field === "gift" ? 0 : 1)) return ctx.showToast("Use the sample code for this field.");
  visit.receipts.held.add(sample);
  visit.receipts.unsettled = true;
}

function canManageBilling(S) {
  const B = S.account.billing;
  return billingReady(S) && !S.account.signIn.codes?.unsettled && !B.visit && !B.purchaseReview && (B.standing === "Active" || B.invoices.length > 0);
}

function canSubscribe(S) {
  const B = S.account.billing;
  return billingReady(S) && !S.account.signIn.codes?.unsettled && !B.visit && !B.stepUpOpen && ["NoPlan", "BillingNeeded"].includes(B.standing);
}

function closeBillingReview(billing) {
  // spec/app/account/codes.md, "Leaving or refreshing the account page retires its referral without changing a submission"
  billing.codeVisit = null;
  billing.stepUpOpen = false;
  billing.stepUpCode = "";
  billing.change = null;
  billing.codeUntil = 0;
  billing.purchaseReview = null;
  if (billing.visit?.goal === "Opening") billing.visit.goal = "Unconfirmed";
}

function billingVerified(B) {
  return Date.now() < B.verifiedUntil && B.verifiedOwner?.();
}

// spec/app/account/change.md, "Story: Change or cancel my plan"
function reviewPlanAction(S, ctx, action) {
  const B = S.account.billing;
  const { plan, ending } = B;
  const owner = reviewOwner(S);
  const current = () => owner?.() && billingReady(S) && S.account.billing === B && B.standing === "Active"
    && B.plan === plan && B.ending === ending && !B.pendingPlan && !B.visit && !B.purchaseReview && !S.account.signIn.codes?.unsettled;
  if (!current() || B.stepUpOpen || ending !== (action === "Keep")) return;
  const verify = () => {
    B.change = { current, action, id: String(++nextVisit) };
    B.stepUpOpen = true;
    B.stepUpCode = "";
    B.codeUntil = 0;
  };
  const cancel = action === "Cancel";
  if (!cancel && !billingVerified(B)) return verify();
  if (action === "Keep") {
    B.ending = false;
    ctx.showToast("Plan continues");
    return;
  }
  const next = plan === "Pro" ? "Plus" : "Pro";
  const due = Math.max(0, monthlyUsd[next] - monthlyUsd[plan]) / 2;
  const expiresAt = cancel ? null : Date.now() + 60_000;
  ctx.openConfirm({
    id: cancel ? "billing-cancel-dialog" : "billing-switch-dialog",
    title: cancel ? "Cancel your plan?" : "Switch to Alpha " + next + "?",
    description: cancel ? "Active until the end of this period."
      : "Sample quote · $" + due.toFixed(2) + " now · " + monthlyPrice(next) + (next === "Plus" ? " at renewal" : ""),
    confirmLabel: cancel ? "Confirm cancellation" : "Confirm change",
    confirmAttrs: planLink(cancel ? "cancelPlan" : "confirmChange"),
    cancelLabel: cancel ? "Keep plan" : "Not now",
    danger: cancel,
    expiresAt,
    onConfirm: () => {
      if (!current() || B.stepUpOpen || (expiresAt && Date.now() >= expiresAt)) return;
      if (!billingVerified(B)) return verify();
      if (cancel) {
        B.ending = true;
        ctx.showToast("Ends this period");
      } else if (next === "Plus") {
        B.pendingPlan = next;
        ctx.showToast("Changes at renewal");
      } else {
        B.visit = { id: String(++nextVisit), goal: "Pay", plan: next, started: Date.now(), owner };
      }
    },
  });
}

function setStanding(billing, standing) {
  closeBillingReview(billing);
  const notice = (value) => value === "NoPlan" || value === "BillingNeeded" ? "NeedsPlan"
    : value === "OfflineGrace" ? "KeptOffline" : null;
  if (notice(billing.standing) !== notice(standing)) billing.dismissed = null;
  billing.standing = standing;
  if (standing !== "Active") {
    billing.ending = false;
    billing.pendingPlan = null;
  }
}

function createAccountState() {
  return {
    tab: "overview", // overview | billing | ai | google
    signedIn: true,
    sheetOpen: false,
    profileStatus: "ready", // ready | reading | unavailable
    name: "Alex Mercer",
    email: "alex@alphacompute.ai",
    notice: null, // null | "Signed out" | "Sign-in ended" | "Earlier sign-in unconfirmed"
    trouble: null,
    records: {
      agentState: "Ready", // Ready | Starting | Recovering | Stopped | Offline | Review
      agentReview: null,
      exhausting: false,
      archiveUnconfirmed: false,
      count: 0,
    },
    billing: {
      standing: "Active", // Active | Credits | NoPlan | OfflineGrace | Expired | Unavailable | BillingNeeded
      plan: "Pro",
      creditsUsd: "24.50",
      graceUntil: "Dec 5",
      visit: null,
      ending: false,
      purchaseReview: null,
      verifiedUntil: 0,
      verifiedOwner: null,
      change: null,
      codeUntil: 0,
      pendingPlan: null,
      stepUpOpen: false,
      stepUpCode: "",
      codeVisit: null,
      invoices: [
        { id: "inv1", num: "INV-2026-11", date: "Nov 1, 2026", status: "Paid", amount: "$" + monthlyUsd.Pro.toFixed(2) },
        { id: "inv2", num: "INV-2026-10", date: "Oct 1, 2026", status: "Paid", amount: "$" + monthlyUsd.Pro.toFixed(2) },
      ],
    },
    ai: {
      modelMode: "cloud", // local | cloud | key
      voiceMode: "cloud", // local | cloud
      paradeeReady: true,
      activeModelId: null,
      models: [
        { id: "gemma-4-e2b-it-q4", name: "Gemma 4 E2B IT (Q4_0)", size: "2.65 GB", license: "Apache-2.0", badges: ["Recommended", "Fits"], status: "ready", progress: 100 },
        { id: "gemma-4-e2b-it-q4-vision", parentModelId: "gemma-4-e2b-it-q4", name: "Gemma image understanding", size: "557.4 MB", license: "Apache-2.0", badges: ["Optional"], status: "available", progress: 0 },
        { id: "qwen3.5-4b-q4", name: "Qwen 3.5 4B (Q4_K_M)", size: "2.55 GB", license: "Apache-2.0", badges: ["Fits"], status: "available", progress: 0 },
        { id: "gemma-4-e4b-it-q2xl", name: "Gemma 4 E4B IT (UD-Q2_K_XL)", size: "3.50 GB", license: "Apache-2.0", badges: ["Tight RAM"], status: "ready", progress: 100 },
        { id: "bge-small-en-v1.5", name: "BGE Small EN v1.5 (F16)", size: "64.2 MB", license: "MIT", badges: ["Embeddings", "Fits"], status: "available", progress: 0 },
      ],
      keys: {
        cerebras: { saved: false, editing: false, draft: "" },
        voice: { saved: false, editing: false, draft: "" },
      },
    },
    google: {
      waitingBrowser: false,
      accounts: [{ id: "g1", email: "alex@alphacompute.ai", rights: "Read · Modify · Send" }],
      gmailChanges: true,
      calendarEdits: true,
    },
    signIn: {
      step: "Closed", // Closed | Choose | Browser | Code | Second
      method: "Email", // Email | Phone
      address: "alex@alphacompute.ai",
      code: "",
      resendCooldown: 0,
      expired: false,
      secondKind: "Authenticator", // Authenticator | SMS
      secondCode: "",
      trouble: null,
    },
  };
}

function accountStatusDot(S) {
  const A = S.account;
  const signedIn = A.signedIn && S.scenario !== "signed-out";
  if (S.scenario === "offline") return ui.statusDot({ status: "warn", label: "Offline" });
  if (signedIn) return ui.statusDot({ status: "ok", label: "Signed in" });
  if (!P.nativeSuite && A.ai.modelMode === "local" && activeChatModel(A.ai)) return ui.statusDot({ status: "ok", label: "On-device AI" });
  return ui.statusDot({ status: "idle", label: "Signed out" });
}

/* ============================================================================
   Account Panel & SignInView (slots["settings/account"] + AccountSheetFrame)
   ============================================================================ */
function renderSignInView(S) {
  const F = S.account.signIn;
  return ui.card({
    id: "account-signin-view",
    body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
      <h3 class="card-title">Sign in to Alpha</h3>
      ${ui.button({ label: "Back", size: "sm", variant: "ghost", act: "acct-signin-back", id: "acct-signin-back-btn" })}
    </div>
    ${S.scenario === "offline" ? ui.alert({ id: "acct-signin-offline", variant: "warn", text: "Offline — connect to Wi-Fi or mobile data to sign in." }) : ""}
    ${F.trouble ? ui.alert({ id: "acct-signin-trouble", variant: "destructive", text: esc(F.trouble) }) : ""}
    ${F.step === "Choose" ? `
      <div class="sys-inline-actions" data-proto-id="acct-signin-methods">
        ${ui.chip({ label: "Email", active: F.method === "Email", act: "acct-signin-method", attrs: { "data-method": "Email" }, id: "acct-method-email" })}
        ${ui.chip({ label: "Phone", active: F.method === "Phone", act: "acct-signin-method", attrs: { "data-method": "Phone" }, id: "acct-method-phone" })}
      </div>
      <input class="field" placeholder="${F.method === "Phone" ? "+1 (415) 555-0199" : "name@example.com"}" value="${esc(F.address)}" data-input="acct-signin-address" data-proto-id="acct-signin-address-input" />
      ${ui.button({ label: "Send code", full: true, act: "acct-signin-send", id: "acct-signin-send-btn" })}
      ${ui.button({ label: "Continue with Google", variant: "outline", full: true, act: "acct-signin-google", id: "acct-signin-google-btn" })}
    ` : F.step === "Browser" ? `
      ${ui.alert({ id: "acct-signin-browser-wait", variant: "info", text: "Finish in browser…" })}
      <div class="sys-inline-actions">
        ${ui.button({ label: "Open browser again", size: "sm", variant: "secondary", act: "acct-signin-google", id: "acct-signin-browser-reopen" })}
        ${ui.button({ label: "Complete sign-in", size: "sm", variant: "primary", act: "acct-signin-complete", id: "acct-signin-browser-done" })}
      </div>
    ` : F.step === "Code" ? `
      <div style="font-size:var(--text-sm);color:var(--muted-foreground)">Enter the 6-digit code sent to ${esc(F.address)}.</div>
      ${F.expired ? ui.alert({ id: "acct-signin-expired", variant: "warn", text: "Code expired — request a fresh code." }) : ""}
      <input class="field mono" inputmode="numeric" placeholder="000000" value="${esc(F.code)}" data-input="acct-signin-code" data-proto-id="acct-signin-code-input" />
      <div class="sys-inline-actions">
        ${ui.button({ label: F.resendCooldown > 0 ? `Resend in ${F.resendCooldown}s` : "Resend code", size: "sm", variant: "secondary", disabled: F.resendCooldown > 0, act: "acct-signin-resend", id: "acct-signin-resend-btn" })}
        ${ui.button({ label: "Verify", size: "sm", variant: "primary", disabled: F.expired, act: "acct-signin-verify", id: "acct-signin-verify-btn" })}
      </div>
    ` : `
      <div class="sys-inline-actions">
        ${ui.chip({ label: "Authenticator code", active: F.secondKind === "Authenticator", act: "acct-signin-second-kind", attrs: { "data-kind": "Authenticator" }, id: "acct-2fa-totp" })}
        ${ui.chip({ label: "SMS code", active: F.secondKind === "SMS", act: "acct-signin-second-kind", attrs: { "data-kind": "SMS" }, id: "acct-2fa-sms" })}
      </div>
      <input class="field mono" inputmode="numeric" placeholder="${F.secondKind === "SMS" ? "SMS 6-digit code" : "Authenticator 6-digit code"}" value="${esc(F.secondCode)}" data-input="acct-signin-second" data-proto-id="acct-signin-second-input" />
      ${ui.button({ label: "Confirm second factor", full: true, act: "acct-signin-complete", id: "acct-signin-confirm-2fa" })}
    `}`,
  });
}

function parentInstalled(ai, model) {
  return !model.parentModelId || ai.models.some(m => m.id === model.parentModelId && (m.status === "ready" || m.status === "active"));
}

function canActivateModel(model) {
  return model?.status === "ready" && !model.parentModelId && !model.badges.includes("Embeddings") && !model.badges.includes("Needs more RAM");
}

function activeChatModel(ai) {
  return ai.models.find(m => m.id === ai.activeModelId && m.status === "active" && !m.parentModelId && !m.badges.includes("Embeddings"));
}

const textKeyDisclosure = "Cerebras receives your key, message, conversation and the context you allow.";
const keyReviewAttrs = { "data-story": 'spec/app/account/provider.md, "Story: Use my own key"', "data-screen-observe-only": "" };

function activateProvider(ai, mode) {
  const active = activeChatModel(ai);
  if (active) active.status = "ready";
  ai.activeModelId = null;
  ai.modelMode = mode;
}

function reviewCheckedKey(S, kind, ctx) {
  const ai = S.account.ai;
  const slot = ai.keys[kind];
  if (!slot?.editing || !slot.draft.trim()) return ctx.showToast("Enter a sample key");
  const owner = reviewOwner(S);
  const from = ai.modelMode;
  const active = activeChatModel(ai);
  const voice = kind === "voice";
  const checkedAt = Date.now();
  ai.keys[kind] = { saved: slot.saved, editing: false, draft: "" };
  const { cerebras, voice: speech } = ai.keys;
  const current = () => owner?.() && S.account.ai === ai && S.account.tab === "ai"
    && (S.account.sheetOpen || S.view === "Settings" && S.sys.page === "Account")
    && ai.modelMode === from && activeChatModel(ai) === active && ai.keys.cerebras === cerebras && ai.keys.voice === speech
    && Date.now() >= checkedAt && Date.now() - checkedAt < 120_000;
  const review = (saveOnly) => {
    if (!current()) {
      S.confirmDialog = null;
      return ctx.showToast("Check the key again");
    }
    const alternative = !P.nativeSuite && !saveOnly && !voice && from !== "key";
    ctx.openConfirm({
      id: voice ? "ai-save-voice-dialog" : saveOnly ? "ai-save-key-dialog" : "ai-switch-key-dialog",
      title: voice ? "Save voice key?" : saveOnly ? "Save Cerebras key?" : "Use your Cerebras key?",
      description: voice ? "Saving the Cartesia key leaves Voice unchanged. Sending audio or reply text needs separate approval."
        : saveOnly ? "Keep your current language model. If you select this key later, Cerebras receives your key, message, conversation and the context you allow."
        : textKeyDisclosure,
      confirmLabel: voice ? "Save voice key" : saveOnly ? "Save key" : "Use key",
      confirmAttrs: { ...keyReviewAttrs, "data-quint": "choose" },
      alternative: alternative ? {
        label: "Save without switching", act: "acct-key-save-only", id: "ai-save-only-btn", variant: "secondary",
        attrs: { ...keyReviewAttrs, "data-quint": "saveOnly" },
      } : null,
      onSaveOnly: alternative ? () => review(true) : null,
      keyCurrent: current,
      onConfirm: () => {
        if (!current()) return ctx.showToast("Check the key again");
        ai.keys[kind] = { saved: true, editing: false, draft: "" };
        if (!voice && !saveOnly) activateProvider(ai, "key");
      },
    });
  };
  review(false);
}

function reviewProvider(S, mode, ctx) {
  const ai = S.account.ai;
  const from = ai.modelMode;
  if (mode === from || !["cloud", "key", "local"].includes(mode)) return;
  if (mode === "local") {
    ai.modelMode = mode;
    return;
  }
  const key = ai.keys.cerebras;
  const cloud = mode === "cloud";
  if (!cloud && !key.saved) {
    key.editing = true;
    return;
  }
  const active = activeChatModel(ai);
  const apply = () => {
    if (ai !== S.account.ai || ai.modelMode !== from || activeChatModel(ai) !== active) return;
    if (!cloud && (ai.keys.cerebras !== key || !key.saved)) return;
    activateProvider(ai, mode);
  };
  if (P.nativeSuite) return apply();
  ctx.openConfirm({
    id: cloud ? "ai-switch-cloud-dialog" : "ai-switch-key-dialog",
    title: cloud ? "Switch to Alpha Cloud?" : "Use your Cerebras key?",
    description: cloud
      ? "Alpha Cloud receives your message, conversation and the context you allow."
      : textKeyDisclosure,
    confirmAttrs: { "data-story": 'spec/app/account/provider.md, "Story: Choose Cloud or my key"', "data-quint": "choose", "data-screen-observe-only": "" },
    onConfirm: apply,
  });
}

function offerAgentDecision(S, stop = null, ownerStopped = false) {
  const rec = S.account.records;
  rec.agentReview = { id: String(++nextVisit), stop, ownerStopped };
  rec.agentState = P.nativeSuite || stop === "Erased" ? "Stopped" : "Recovering";
}

function agentAction(S) {
  const { records, ai, signedIn } = S.account;
  if (!records.agentReview || !accountKnown(S) || S.updateHolding) return null;
  if (records.agentReview.stop) return P.nativeSuite ? null : "retryStop";
  if (P.nativeSuite && (ai.modelMode === "cloud" && !signedIn || ai.modelMode === "key" && !ai.keys.cerebras.saved)) return null;
  return "start";
}

function ownerDecision(S, el, action) {
  return (!P.nativeSuite && S.account.sheetOpen || S.view === "Settings" && S.sys.page === "Account") && S.account.tab === "overview"
    && S.assistantDetent === "Bar" && !S.shadeOpen && !S.confirmDialog && !S.sharePanel
    && S.account.records.agentReview?.id === el.dataset.review && agentAction(S) === action;
}

function openAgentAccount(S, ctx, stop, ownerStopped) {
  offerAgentDecision(S, stop, ownerStopped);
  ctx.navTo("Settings", { settingsPage: "Account", accountTab: "overview" });
}

function discardKeyDrafts(ai) {
  for (const slot of Object.values(ai.keys)) {
    slot.editing = false;
    slot.draft = "";
  }
}

function signedOut(S) {
  const ai = S.account.ai;
  discardKeyDrafts(ai);
  S.account = { ...createAccountState(), ai, signedIn: false, notice: "Signed out" };
  S.account.records.count = 0;
  S.account.records.agentState = "Stopped";
  S.account.google = { accounts: [], waitingBrowser: false, gmailChanges: false, calendarEdits: false };
}

function signedOutWithLocalModel(S) {
  signedOut(S);
  S.account.ai = createAccountState().ai;
  const ai = S.account.ai;
  ai.modelMode = "local";
  const model = ai.models.find(canActivateModel);
  model.status = "active";
  ai.activeModelId = model.id;
  S.account.records.agentState = "Ready";
}

function canReviewKept(S) {
  const records = S.account.records;
  return accountKnown(S) && !S.updateHolding && records.agentState === "Review"
    && !records.agentReview && records.count > 0 && !records.archiveUnconfirmed;
}

function renderAccountOverview(S) {
  const A = S.account;
  const signedIn = A.signedIn && S.scenario !== "signed-out";
  const modelSummary = A.ai.modelMode === "local" ? activeChatModel(A.ai)?.name || "Choose a model"
    : A.ai.modelMode === "key" ? (A.ai.keys.cerebras.saved ? "Your key (Cerebras)" : "Save a key to finish setup")
    : signedIn ? "Alpha Cloud" : "Sign in needed";
  const rec = A.records;
  const reviewable = canReviewKept(S);
  const decision = agentAction(S);
  const running = P.nativeSuite && !signedIn && rec.agentState === "Ready";
  const agentStatus = running ? "Running" : S.scenario === "offline" ? "Offline"
    : P.nativeSuite && rec.agentState === "Ready" ? "Connected" : rec.agentState;
  const agentDot = ["Running", "Connected", "Ready"].includes(agentStatus) ? "ok" : agentStatus === "Starting" || agentStatus === "Recovering" ? "busy" : "warn";

  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="account-overview">
    ${A.notice ? ui.banner({ id: "account-session-notice", variant: "info", text: esc(A.notice), action: ui.button({ label: "Dismiss", size: "sm", variant: "ghost", act: "acct-dismiss-notice", id: "account-notice-dismiss" }) }) : ""}
    ${A.trouble ? ui.banner({ id: "account-session-trouble", variant: "destructive", text: esc(A.trouble), action: ui.button({ label: "Try again", size: "sm", variant: "secondary", act: "acct-retry-session", id: "account-retry-btn" }) }) : ""}

    ${ui.card({
      id: "account-alpha-card",
      body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
        <h3 class="card-title">Alpha account</h3>
        ${accountStatusDot(S)}
      </div>
      ${S.scenario === "loading" || A.profileStatus === "reading"
        ? `<div style="display:flex;align-items:center;gap:0.5rem;font-size:var(--text-sm);color:var(--muted-foreground)"><span class="spinner"></span>Reading account…</div>`
        : A.profileStatus === "unavailable"
          ? ui.alert({ id: "account-profile-unavail", variant: "warn", text: "Account unavailable" })
          : `<div style="font-size:var(--text-sm);color:var(--muted-foreground)">${signedIn ? `${esc(A.name)} · ${esc(A.email)}` : "Sign in for Alpha Cloud, Billing, and synced services."}</div>`}
      <div class="sys-inline-actions">
        ${signedIn
          ? ui.button({ label: "Sign out", size: "sm", variant: "secondary", act: "acct-ask-signout", disabled: !accountKnown(S), id: "account-signout-btn" })
          : ui.button({ label: "Sign in", size: "sm", variant: "primary", act: "acct-signin-begin", id: "account-signin-btn" })}
      </div>`,
    })}

    ${ui.listGroup({
      id: "account-model-shortcut",
      rows: [ui.listRow({
        id: "account-model-row",
        title: "Language model",
        detail: esc(modelSummary),
        leading: ui.icon("cpu"),
        trailing: ui.icon("chevronRight", "ico-sm"),
        act: "acct-tab",
        attrs: { "data-tab": "ai", "data-story": 'spec/app/assistant/context.md, "Story: Know when my words leave the phone"', "data-quint": "disclosed" },
      })],
    })}

    ${ui.card({
      id: "account-records-card",
      body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
        <h3 class="card-title">${P.nativeSuite ? "Alpha service" : "Alpha assistant"}</h3>
        ${ui.statusDot({ status: agentDot, label: agentStatus })}
      </div>
      ${running ? "<div>Alpha is running on this device</div>" : ""}
      ${reviewable ? "<div>Alpha kept records after a storage failure.</div>" : ""}
      ${rec.archiveUnconfirmed ? ui.banner({ id: "account-archive-unconfirmed", variant: "warn", text: "Archive unconfirmed. Restart your phone." }) : ""}
      <div class="sys-inline-actions">
        ${decision === "start" ? ui.button({
          label: "Start agent", size: "sm", variant: "primary", act: "acct-agent-start", id: "acct-agent-start-btn",
          attrs: { "data-story": 'spec/app/account/index.md, "Story: Have the agent running"', "data-quint": "start", "data-screen-observe-only": "", "data-review": rec.agentReview.id },
        }) : ""}
        ${decision === "retryStop" ? ui.button({
          label: "Retry stop", size: "sm", variant: "secondary", act: "acct-agent-retry-stop", id: "acct-agent-retry-btn",
          attrs: { "data-story": 'spec/app/account/index.md, "Story: Reopen Alpha"', "data-quint": "retryStop", "data-screen-observe-only": "", "data-review": rec.agentReview.id },
        }) : ""}
        ${reviewable ? ui.button({ label: "Review kept records", size: "sm", variant: "secondary",
          act: "acct-ask-archive-records", id: "acct-review-records-btn", attrs: { "data-screen-observe-only": "" } }) : ""}
      </div>`,
    })}
  </div>`;
}

function renderAccountBilling(S) {
  const codes = codeVisit(S);
  const referralStory = 'spec/app/account/codes.md, "Story: Share or apply a referral"';
  const redeemStory = 'spec/app/account/codes.md, "Story: Redeem a code"';
  const codeAction = (story, action) => ({ "data-story": story, "data-quint": action, "data-visit": codes.id });
  const B = S.account.billing;
  const signedIn = S.account.signedIn && S.scenario !== "signed-out";
  if (!signedIn) return ui.alert({ id: "billing-signed-out", variant: "info", text: "Sign in to see your plan and invoices." });
  const standing = S.scenario === "offline" ? "OfflineGrace"
    : S.scenario === "loading" ? "Checking"
    : B.standing;

  const metered = ["Credits", "NoPlan", "BillingNeeded"].includes(standing);
  const manage = canManageBilling(S);
  const busy = billingBusy(S);
  const review = B.purchaseReview;
  const visit = B.visit;
  const checking = visit?.goal === "CheckPayment";
  const status = visit && {
    Opening: "Opening Stripe…",
    Subscribe: "Waiting for Stripe…",
    Portal: "Managing billing in Stripe",
    Pay: "Waiting for Stripe…",
    FinishPayment: "Finish payment on Stripe",
    CheckPayment: "Payment unconfirmed",
    Confirming: "Checking payment status…",
    Unconfirmed: "Payment unconfirmed. New payments are paused until this checkout expires.",
  }[visit.goal];
  const aiDot = S.account.ai.modelMode === "local" && activeChatModel(S.account.ai)
    ? ui.statusDot({ status: "ok", label: "On-device AI" })
    : standing === "Active" || standing === "Credits" || standing === "OfflineGrace"
      ? ui.statusDot({ status: "ok", label: "AI on" })
      : ui.statusDot({ status: "error", label: "AI off" });

  const standingText = {
    Checking: "Checking…",
    Active: `Alpha ${B.plan} · ${B.ending ? "Ends after this period" : B.pendingPlan ? "Changes to " + B.pendingPlan + " at renewal" : "Active"}`,
    Credits: "Credits",
    NoPlan: "No plan",
    OfflineGrace: `Offline grace · until ${B.graceUntil}`,
    Expired: "Plan check expired",
    Unavailable: "Unavailable",
    SignInRefused: "Sign-in required",
    BillingNeeded: "Billing needed",
  }[standing] || standing;

  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="account-billing">
    ${visit ? ui.banner({
      id: "billing-waiting-stripe", variant: "info",
      text: `<span role="status">${esc(status)}</span>`,
      action: billingReady(S) && visit.goal === "FinishPayment" ? ui.button({
        label: "Continue to Stripe", size: "sm", act: "acct-reopen-invoice", id: "billing-invoice-retry",
        attrs: { "data-story": billingStory, "data-quint": "payInvoice", "data-visit": visit.id },
      }) + ui.button({
        label: "Check plan status", size: "sm", variant: "secondary", act: "acct-check-payment", id: "billing-invoice-check",
        attrs: { ...planLink("planAnswered"), "data-visit": visit.id },
      }) : billingReady(S) && (checking || ["Subscribe", "Portal", "Pay"].includes(visit.goal)) ? ui.button({
        label: checking ? "Check payment status" : visit.goal === "Pay" ? "Check status" : "Done", size: "sm", variant: "primary",
        act: checking ? "acct-check-payment" : "acct-stripe-done", id: "billing-stripe-done",
        attrs: { "data-story": billingStory, "data-quint": checking ? "checkPayment" : "resumed", "data-visit": visit.id },
      }) : "",
    }) : ""}

    ${ui.card({
      id: "billing-standing-card",
      body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
        <h3 class="card-title">${esc(standingText)}</h3>
        ${aiDot}
      </div>
      <div class="sys-kv-list">
        ${standing === "Active" ? '<div class="sys-kv-row"><span class="sys-kv-key">Cloud usage</span><span class="sys-kv-val">Unlimited · Included in your plan</span></div>' : ""}
        ${metered ? `<div class="sys-kv-row"><span class="sys-kv-key">Credits balance</span><span class="sys-kv-val tabular">$${esc(B.creditsUsd)} USD</span></div>` : ""}
        <div class="sys-kv-row"><span class="sys-kv-key">Current tier</span><span class="sys-kv-val">${standing === "Active" ? `Alpha ${esc(B.plan)} · ${monthlyPrice(B.plan)}` : "None"}</span></div>
      </div>
      <div class="sys-inline-actions">
        ${busy || B.pendingPlan ? "" : standing === "Active" ? `
          ${B.ending ? "" : ui.button({ label: B.plan === "Pro" ? "Switch to Plus" : "Switch to Pro", size: "sm", variant: "secondary", act: "acct-ask-switch-plan", id: "billing-switch-plan-btn", attrs: planLink("reviewChange") })}
          ${ui.button({ label: B.ending ? "Keep plan" : "Cancel plan", size: "sm", variant: "ghost", act: "acct-ask-cancel-plan", id: "billing-cancel-plan-btn", attrs: planLink(B.ending ? "keepPlan" : "askCancel") })}
        ` : canSubscribe(S) ? ["Plus", "Pro"].map(plan => ui.button({
          label: `Subscribe to ${plan} (${monthlyPrice(plan)})`, size: "sm", variant: plan === "Pro" ? "primary" : "secondary",
          act: "acct-purchase-review", attrs: { "data-plan": plan, "data-story": billingStory, "data-quint": "reviewPlan" }, id: `billing-subscribe-${plan.toLowerCase()}-btn`,
        })).join("") : ""}
        ${manage && !B.stepUpOpen ? ui.button({ label: "Manage billing", size: "sm", variant: "outline", act: "acct-stepup-open", id: "billing-manage-btn", attrs: { "data-story": billingStory, "data-quint": "manageBilling" } }) : ""}
      </div>`,
    })}

    ${review && canSubscribe(S) ? ui.card({
      id: "billing-purchase-review",
      title: `Subscribe to Alpha ${review.plan}`,
      body: `<div class="sys-kv-list">
        <div class="sys-kv-row"><span class="sys-kv-key">Due today</span><span class="sys-kv-val tabular">$${monthlyUsd[review.plan].toFixed(2)}</span></div>
        <div class="sys-kv-row"><span class="sys-kv-key">Recurring</span><span class="sys-kv-val">${monthlyPrice(review.plan)}</span></div>
      </div>`,
      footer: ui.button({
        label: "Cancel", size: "sm", variant: "secondary", act: "acct-purchase-cancel", id: "billing-purchase-cancel",
        attrs: { "data-story": billingStory, "data-quint": "closePurchaseReview", "data-review": review.id },
      }) + ui.button({
        label: "Continue to Stripe", size: "sm", variant: "primary", act: "acct-purchase-stripe", id: "billing-purchase-stripe",
        attrs: { "data-story": billingStory, "data-quint": "choosePlan", "data-plan": review.plan, "data-review": review.id },
      }),
    }) : ""}

    ${manage && B.stepUpOpen ? ui.card({
      id: "billing-stepup-card",
      title: "Confirm it’s you",
      body: B.change && !B.codeUntil ? "" : `<label class="sys-stack">Sample email code 123456
        <input class="field mono" data-secret autocomplete="one-time-code" inputmode="numeric" aria-label="Confirmation code" maxlength="6" placeholder="6-digit code" value="${esc(B.stepUpCode)}" data-input="acct-stepup-code" data-proto-id="billing-stepup-input" /></label>`,
      footer: ui.button({ label: B.change ? "Not now" : "Cancel", size: "sm", variant: "secondary", act: "acct-stepup-cancel", id: "billing-stepup-cancel" })
        + (B.change && !B.codeUntil ? ui.button({
          label: "Email me a code", size: "sm", act: "acct-plan-email", id: "billing-plan-email",
          attrs: { ...planLink("askToVerify"), "data-review": B.change.id },
        }) : ui.button({
          label: B.change ? "Verify code" : "Verify", size: "sm", act: "acct-stepup-confirm", id: "billing-stepup-confirm",
          attrs: B.change ? { "data-review": B.change.id } : {},
        })),
    }) : ""}

    ${codes ? ui.card({
      id: "billing-codes-card",
      title: metered ? "Gift & referral codes" : "Referral codes",
      body: `<div class="sys-stack" data-screen-withheld>
        <small>Preview an interrupted request with ${metered ? "GIFT-50 or " : ""}FRIEND-2026. Use sample codes only.</small>
        ${metered ? `<div style="display:flex;gap:0.5rem">
          <input class="field mono" placeholder="Gift code" value="${esc(codes.gift)}" data-secret autocomplete="off" maxlength="64" data-visit="${codes.id}" data-input="acct-gift-code" data-proto-id="billing-gift-input" ${busy ? "disabled" : ""} />
          ${ui.button({ label: "Redeem code", size: "sm", variant: "secondary", disabled: busy, act: "acct-redeem-gift", attrs: codeAction(redeemStory, "redeem"), id: "billing-redeem-btn" })}
        </div>` : ""}
        <div style="display:flex;gap:0.5rem">
          <input class="field mono" placeholder="Friend's referral code" value="${esc(codes.friend)}" data-secret autocomplete="off" maxlength="64" data-visit="${codes.id}" data-input="acct-friend-code" data-proto-id="billing-friend-input" ${busy ? "disabled" : ""} />
          ${ui.button({ label: "Apply", size: "sm", variant: "secondary", disabled: busy, act: "acct-apply-referral", attrs: codeAction(referralStory, "applyReferral"), id: "billing-apply-ref-btn" })}
        </div>
        ${codes.receipts.unsettled ? `<div class="sys-inline-actions">
          <span role="status">Status unconfirmed</span>
          ${ui.button({ label: "Check plan", size: "sm", variant: "ghost", act: "acct-code-check", attrs: codeAction(redeemStory, "planAnswered"), id: "billing-code-check" })}
        </div>` : ""}
        <div class="sys-code-box" data-proto-id="billing-own-referral">
          ${codes.shown ? `<span>Sample referral <strong style="user-select:all">ALPHA-ALEX-42</strong></span>
            ${ui.button({ label: "Refresh account", size: "sm", variant: "ghost", act: "acct-code-refresh", attrs: codeAction(referralStory, "retireReferral"), id: "billing-code-refresh" })}`
            : ui.button({ label: "Show my referral code", size: "sm", variant: "ghost", act: "acct-read-referral", attrs: codeAction(referralStory, "readReferral"), id: "billing-read-ref-btn" })}
        </div>
      </div>`,
    }) : ""}

    ${B.invoices.length ? ui.listGroup({
      id: "billing-invoices",
      heading: "Invoices",
      rows: B.invoices.map((inv) => ui.listRow({
        id: `billing-inv-${inv.id}`,
        title: `${esc(inv.num)} · ${esc(inv.amount)}`,
        detail: `${esc(inv.date)} · ${esc(inv.status)}`,
        trailing: ui.icon("external", "ico-sm"),
        act: "toast-msg",
        attrs: { "data-text": `Opened ${inv.num} in Browser` },
      })),
    }) : ""}
  </div>`;
}

function renderAccountAi(S) {
  const AI = S.account.ai;
  const signedIn = S.account.signedIn && S.scenario !== "signed-out";
  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="account-ai">
    ${ui.card({
      id: "ai-model-mode-card",
      title: "Language model",
      body: `${ui.tabs({
        id: "ai-model-mode-tabs",
        ariaLabel: "Language model provider",
        active: AI.modelMode,
        act: "acct-ai-mode",
        attrKey: "mode",
        items: [["local", "On-Device"], ["cloud", "Alpha Cloud"], ["key", "Own API Key"]],
      })}
      <div style="font-size:var(--text-caption);color:var(--muted-foreground)">
        ${AI.modelMode === "local" ? (activeChatModel(AI) ? esc(activeChatModel(AI).name) + " runs on this phone." : "Activate a downloaded chat model to finish setup.")
          : AI.modelMode === "key" ? (AI.keys.cerebras.saved ? "Using your saved Cerebras text key." : "Save a text key to finish setup.")
          : signedIn ? "Alpha Cloud — routed through your Alpha account." : "Sign in to Alpha to use Alpha Cloud."}
      </div>
      ${AI.modelMode === "cloud" && !signedIn ? ui.button({ label: "Sign in", size: "sm", variant: "primary", act: "acct-signin-begin", id: "ai-cloud-signin-btn" }) : ""}`,
    })}

    ${ui.card({
      id: "ai-voice-mode-card",
      title: "Voice",
      body: `${ui.tabs({
        id: "ai-voice-mode-tabs",
        ariaLabel: "Voice engine",
        active: AI.voiceMode,
        act: "acct-voice-mode",
        attrKey: "mode",
        items: [["local", "On-Device (Paradee)"], ["cloud", "Alpha Cloud"]],
      })}
      <div style="display:flex;align-items:center;justify-content:space-between;font-size:var(--text-caption);color:var(--muted-foreground)">
        <span>${AI.voiceMode === "local" ? "Paradee TTS & STT ready" : "Cloud speech relay with on-device fallback"}</span>
        ${ui.statusDot({ status: "ok", label: AI.paradeeReady ? "Ready" : "Fallback" })}
      </div>`,
    })}

    ${ui.listGroup({
      id: "ai-local-models",
      heading: "On-device models",
      rows: AI.models.filter(m => parentInstalled(AI, m)).map((m) => `<div class="list-row" data-proto-id="ai-model-${esc(m.id)}">
        <span class="list-row-body">
          <span class="list-row-title">${esc(m.name)}</span>
          <span class="list-row-sub">${esc(m.size)} · ${esc(m.license)}</span>
          <div style="display:flex;flex-wrap:wrap;gap:0.25rem;margin-top:0.25rem">
            ${m.status === "active" ? '<span class="sys-badge ok">Active</span>' : m.status === "ready" && !m.badges.includes("Needs more RAM") ? '<span class="sys-badge primary">Ready</span>' : ""}
            ${m.badges.map((b) => `<span class="sys-badge${b === "Needs more RAM" ? " err" : b === "Tight RAM" ? " warn" : ""}">${esc(b)}</span>`).join("")}
          </div>
          ${m.status === "downloading" ? `<div style="margin-top:0.375rem">${ui.progress({ value: m.progress, label: `Downloading ${m.name}` })}</div>` : ""}
        </span>
        <span class="list-row-end">
          ${m.status === "active"
            ? ui.button({ label: "Unload", size: "sm", variant: "secondary", act: "acct-model-unload", attrs: { "data-id": m.id }, id: `ai-model-unload-${m.id}` })
            : m.status === "ready"
              ? `${m.parentModelId ? "" : ui.button({ label: "Activate", disabled: !canActivateModel(m), size: "sm", variant: "primary", act: "acct-model-activate", attrs: { "data-id": m.id }, id: `ai-model-act-${m.id}` })}${ui.iconBtn({ icon: "trash", ariaLabel: `Delete ${m.name}`, act: "acct-model-ask-delete", disabled: AI.models.some(child => child.parentModelId === m.id && child.status === "downloading"), attrs: { "data-id": m.id }, id: `ai-model-del-${m.id}` })}`
              : m.status === "downloading"
                ? ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "acct-model-cancel", attrs: { "data-id": m.id }, id: `ai-model-cancel-${m.id}` })
                : ui.button({ label: m.progress ? "Resume download" : "Download", disabled: m.badges.includes("Needs more RAM"), size: "sm", variant: "secondary", act: "acct-model-download", attrs: { "data-id": m.id, ...(m.parentModelId ? { "data-screen-observe-only": "" } : {}) }, id: `ai-model-dl-${m.id}` })}
        </span>
      </div>`),
    })}

    ${ui.listGroup({
      id: "ai-saved-keys",
      heading: "Saved keys",
      rows: [
        ["cerebras", "Cerebras text key"],
        ["voice", "Voice key"],
      ].map(([k, label]) => {
        const slot = AI.keys[k];
        return `<div class="list-row" style="flex-direction:column;align-items:stretch;gap:0.5rem" data-proto-id="ai-key-${k}">
          <div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
            <span class="list-row-body"><span class="list-row-title">${label}</span><span class="list-row-sub">${slot.saved ? "Saved on device" : "None"}</span></span>
            <span class="list-row-end">
              ${ui.button({ label: slot.saved ? "Replace" : "Add key", size: "sm", variant: "secondary", act: "acct-key-edit", attrs: { "data-key": k }, id: `ai-key-edit-${k}` })}
              ${slot.saved ? ui.button({ label: "Remove", size: "sm", variant: "ghost", act: "acct-key-remove", attrs: { "data-key": k, "data-screen-observe-only": "" }, id: `ai-key-rm-${k}` }) : ""}
            </span>
          </div>
          ${slot.editing ? `<div style="display:flex;gap:0.5rem">
            <input class="field mono" type="password" placeholder="Paste API key" aria-label="Sample API key" autocomplete="off" data-screen-observe-only="" value="${esc(slot.draft)}" data-input="acct-key-draft" data-key="${k}" data-proto-id="ai-key-input-${k}" />
            ${ui.button({ label: "Check key", size: "sm", variant: "primary", act: "acct-key-save", attrs: { ...keyReviewAttrs, "data-quint": "enterKey", "data-key": k }, id: `ai-key-save-${k}` })}
          </div>` : ""}
        </div>`;
      }),
    })}
  </div>`;
}

function renderAccountGoogle(S) {
  const G = S.account.google;
  const signedIn = S.account.signedIn && S.scenario !== "signed-out";
  const canStart = signedIn && !G.waitingBrowser;
  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="account-google">
    ${!signedIn ? ui.alert({ id: "google-signed-out", variant: "info", text: "Sign in to your Alpha account to connect Gmail, Calendar, and Drive." }) : ""}
    ${G.waitingBrowser ? ui.banner({ id: "google-browser-wait", variant: "info", text: "Finish connecting Google in your browser…", action: ui.button({ label: "Check accounts", size: "sm", variant: "primary", act: "acct-google-check", id: "google-check-btn" }) }) : ""}

    <div style="display:flex;flex-wrap:wrap;gap:0.5rem">
      ${ui.button({ label: "Connect Google", icon: "plus", variant: "primary", disabled: !canStart, act: "acct-google-connect", id: "google-connect-btn" })}
      ${signedIn ? ui.button({ label: "Connect Drive for reading", size: "sm", variant: "secondary", disabled: !canStart, act: "acct-google-connect-drive-read", id: "google-connect-drive-read-btn" }) : ""}
      ${signedIn ? ui.button({ label: "Connect Drive for reading and writing", size: "sm", variant: "secondary", disabled: !canStart, act: "acct-google-connect-drive-write", id: "google-connect-drive-write-btn" }) : ""}
    </div>

    ${G.accounts.length > 0 ? ui.listGroup({
      id: "google-connected-list",
      heading: "Connected accounts",
      rows: G.accounts.map((acc) => `<div class="list-row" data-proto-id="google-acc-${esc(acc.id)}">
        <span class="list-row-body">
          <span class="list-row-title">${esc(acc.email)}</span>
          <span class="list-row-sub">${esc(acc.rights)}</span>
        </span>
        ${ui.button({ label: "Disconnect", size: "sm", variant: "secondary", act: "acct-google-ask-disconnect", attrs: { "data-id": acc.id }, id: `google-disconnect-${acc.id}` })}
      </div>`),
    }) : ui.emptyState({ id: "google-empty", icon: "inbox", title: "No Google accounts", detail: "Connect Google to read Gmail and sync Calendar." })}

    ${ui.listGroup({
      id: "google-agent-access",
      heading: "Agent access",
      rows: [
        ui.listRow({
          id: "google-access-gmail",
          title: "Gmail changes",
          detail: "Allow Alpha to draft and propose Gmail actions",
          trailing: ui.switchEl({ checked: G.gmailChanges, ariaLabel: "Gmail changes", act: "acct-google-toggle", attrs: { "data-key": "gmailChanges" }, id: "google-sw-gmail" }),
        }),
        ui.listRow({
          id: "google-access-calendar",
          title: "Calendar edits",
          detail: "Allow Alpha to propose Calendar event changes",
          trailing: ui.switchEl({ checked: G.calendarEdits, ariaLabel: "Calendar edits", act: "acct-google-toggle", attrs: { "data-key": "calendarEdits" }, id: "google-sw-calendar" }),
        }),
      ],
    })}
  </div>`;
}

function renderAccountPanel(S) {
  const A = S.account;
  if (A.signIn.step !== "Closed") return renderSignInView(S);
  return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="account-panel">
    ${ui.tabs({
      id: "account-tabs",
      ariaLabel: "Account sections",
      active: A.tab,
      act: "acct-tab",
      items: [["overview", "Overview"], ["billing", "Billing"], ["ai", "AI"], ["google", "Google"]],
    })}
    ${A.tab === "overview" ? renderAccountOverview(S)
      : A.tab === "billing" ? renderAccountBilling(S)
      : A.tab === "ai" ? renderAccountAi(S)
      : renderAccountGoogle(S)}
  </div>`;
}

/* ============================================================================
   UpdateRows (slots["settings/update"], embedded inside Settings -> General)
   ============================================================================ */
function renderUpdateRows(S) {
  const U = S.sys.update;
  const checkText = U.status === "checking" ? "Checking…"
    : U.status === "available" ? `Version ${U.nextVersion} (${U.nextBuild}) available`
    : U.status === "downloading" ? `Downloading ${U.nextVersion}…`
    : U.status === "failed" ? "Couldn't check for updates"
    : "Nothing new";

  return ui.listGroup({
    id: "settings-update-rows",
    heading: "Alpha updates",
    rows: [
      ...(U.field === "eligible" ? [ui.listRow({ id: "field-update-row", title: "Enable system updates", act: "sys-field-update" })]
        : U.field === "enabled" ? [ui.listRow({ id: "system-update-row", title: "System update", act: "sys-open-system-update" })] : []),
      ui.listRow({
        id: "update-auto-row",
        title: "Automatic updates",
        detail: U.auto ? "On · installs overnight when idle" : "Off",
        trailing: ui.switchEl({ checked: U.auto, ariaLabel: "Automatic updates", act: "sys-update-toggle-auto", id: "update-auto-switch" }),
      }),
      ...(!U.permissionGranted ? [ui.listRow({
        id: "update-allow-row",
        title: "Allow automatic updates",
        detail: "Required by Android to install Alpha updates",
        trailing: ui.button({ label: "Allow", size: "sm", variant: "secondary", act: "sys-update-allow", id: "update-allow-btn" }),
      })] : []),
      ui.listRow({
        id: "update-check-row",
        title: "Check for updates",
        detail: `Current: Version ${U.currentVersion} (${U.currentBuild})`,
        trailing: U.status === "checking" ? '<span class="spinner" aria-label="Checking"></span>' : ui.button({ label: "Check", size: "sm", variant: "secondary", act: "sys-update-check", id: "update-check-btn" }),
      }),
      ui.listRow({
        id: "update-status-row",
        title: "Update check",
        detail: esc(checkText),
        trailing: ui.statusDot({ status: U.status === "failed" ? "warn" : U.status === "available" ? "busy" : "ok", label: U.status === "available" ? "Ready" : U.status === "failed" ? "Failed" : "OK" }),
      }),
      ...(U.status === "available" || U.status === "downloading" ? [
        ui.listRow({
          id: "update-install-row",
          title: `Install update`,
          detail: `Version ${U.nextVersion} (${U.nextBuild})`,
          trailing: U.status === "downloading"
            ? '<span class="spinner" aria-label="Downloading"></span>'
            : ui.button({ label: "Install", size: "sm", variant: "primary", act: "sys-update-install", id: "update-install-btn" }),
        }),
        `<p class="sys-release-notes" data-proto-id="update-release-notes">${esc(U.notes)}</p>`,
      ] : []),
    ],
  });
}

/* ============================================================================
   Settings -> Activity Slot (slots["settings/activity"])
   ============================================================================ */
function renderActivitySlot(S) {
  const chats = (S.assistant && Array.isArray(S.assistant.chats))
    ? S.assistant.chats
    : [
        { id: "c1", title: "Morning brief & flight check", updated: "Now" },
        { id: "c2", title: "Draft reply to Maya Chen", updated: "Yesterday" },
      ];
  return ui.listGroup({
    id: "settings-activity-conversations",
    heading: "Conversations",
    rows: [
      `<div class="list-row" data-proto-id="activity-conv-controls">
        <span class="list-row-body"><span class="list-row-title">Ask Alpha history</span><span class="list-row-sub">${chats.length} saved conversations</span></span>
        <span class="list-row-end">
          ${ui.button({ label: "New", size: "sm", variant: "primary", act: "sys-activity-new-chat", id: "activity-new-chat-btn" })}
          ${ui.button({ label: "History", size: "sm", variant: "secondary", act: "sys-activity-open-history", id: "activity-history-btn" })}
        </span>
      </div>`,
      ...chats.slice(0, 3).map((c) => ui.listRow({
        id: `activity-chat-${c.id}`,
        title: esc(c.title),
        detail: esc(c.updated || "Saved"),
        trailing: ui.icon("chevronRight", "ico-sm"),
        act: "sys-activity-open-history",
      })),
    ],
  });
}

/* ============================================================================
   Settings Pages Renderer (hierarchy, depth <= 2)
   ============================================================================ */
const carrierStory = 'spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM"';

function forgetCarrier(S) {
  const { retire } = S.sys.carrier;
  if (retire) {
    window.removeEventListener("blur", retire);
    window.removeEventListener("pagehide", retire);
    document.removeEventListener("visibilitychange", retire);
  }
  S.sys.carrier = { status: "Idle", eid: "NotRead" };
}

function askCarrier(S, ctx, eidOnly) {
  const before = S.sys.carrier;
  if (S.view !== "Settings" || S.sys.page !== "Carrier" || before.status === "Loading" || before.eid === "Loading") return;
  if (eidOnly && (before.status !== "Loaded" || S.scenario === "empty")) return;
  forgetCarrier(S);
  const read = S.sys.carrier;
  read.status = eidOnly ? "Loaded" : "Loading";
  read.eid = eidOnly ? "Loading" : "NotRead";
  read.due = Date.now() + 10000;
  read.retire = () => {
    if (S.sys.carrier !== read) return;
    forgetCarrier(S);
    ctx.render();
  };
  window.addEventListener("blur", read.retire);
  window.addEventListener("pagehide", read.retire);
  document.addEventListener("visibilitychange", read.retire);
}

function advanceCarrier(S) {
  const read = S.sys.carrier;
  if (read.status !== "Loading" && read.eid !== "Loading") return false;
  if (S.view !== "Settings" || S.sys.page !== "Carrier" || document.hidden) {
    forgetCarrier(S);
    return true;
  }
  const expired = Date.now() >= read.due;
  if (S.scenario === "loading" && !expired) return false;
  const failed = expired || S.scenario === "carrier-error";
  if (read.eid === "Loading") read.eid = failed ? "NotRead" : "Returned";
  else {
    read.status = failed ? "Failed" : "Loaded";
    read.smsChoice = !failed && S.scenario !== "empty";
  }
  return true;
}

function carrierIds(S) {
  if (S.view !== "Settings" || S.sys.page !== "Carrier" || S.sys.carrier.status !== "Loaded") return [];
  return [
    ["IMEI", "000000000000000"],
    ...(S.scenario === "empty" ? [] : [["ICCID", "00000000000000000000"]]),
    ...(S.sys.carrier.eid === "Returned" ? [["EID", "00000000000000000000000000000000"]] : []),
  ];
}

function settingsParent(S) {
  const page = S.sys.page;
  forgetCarrier(S);
  return P.nativeSuite && (page === "Carrier" || HUB.some(([id]) => page === id)) ? "Top" : PARENT_PAGE[page] || "Top";
}

function renderSettingsSubPage(S, ctx) {
  const sys = S.sys;
  const p = sys.page;

  if (p === "Account") {
    return renderAccountPanel(S);
  }

  if (p === "General") {
    const net = sys.network;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-general">
      ${ui.listGroup({
        id: "general-core-group",
        rows: [
          ui.listRow({ id: "gen-carrier-row", title: "Carrier & SIM setup", detail: "IMEI, SIM status and activation", leading: ui.icon("phone"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Carrier", "data-story": 'spec/app/settings/index.md, "Story: Find a setting and come back"', "data-quint": "open" } }),
          ui.listRow({ id: "gen-display-row", title: "Display", detail: `${esc(S.themePack)} · Text ${esc(S.textSize)}`, leading: ui.icon("sun"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Display" } }),
          ui.listRow({ id: "gen-notif-row", title: "Notifications", detail: sys.notifications.dnd ? "Do Not Disturb on" : "Alpha notifications on", leading: ui.icon("bell"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Notifications" } }),
          ui.listRow({ id: "gen-sound-row", title: "Sound", detail: `Media ${Math.round((sys.sound.media.level / sys.sound.media.max) * 100)}%`, leading: ui.icon("volume"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Sound" } }),
          ui.listRow({ id: "gen-battery-row", title: "Battery", detail: `${sys.battery.pct}% · ${sys.battery.saver ? "Battery saver on" : "Normal"}`, leading: ui.icon("battery"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Battery" } }),
          ui.listRow({ id: "gen-network-row", title: "Network", detail: S.scenario === "offline" || net.airplane ? "Offline" : "Alpha-5G · Wi-Fi", leading: ui.icon(S.scenario === "offline" ? "wifiOff" : "wifi"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Network" } }),
          ui.listRow({ id: "gen-phone-row", title: "Phone", detail: "Calls, voicemail & SIM", leading: ui.icon("phone"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Phone" } }),
        ],
      })}

      ${ui.listGroup({
        id: "general-radios-group",
        heading: "Android controls",
        rows: [
          ui.listRow({ id: "gen-wifi-sw", title: "Wi-Fi", trailing: ui.switchEl({ checked: net.wifiOn && !net.airplane, ariaLabel: "Wi-Fi", act: "sys-net-toggle", attrs: { "data-key": "wifiOn" }, id: "sw-wifi" }) }),
          ui.listRow({ id: "gen-bt-sw", title: "Bluetooth", trailing: ui.switchEl({ checked: net.btOn && !net.airplane, ariaLabel: "Bluetooth", act: "sys-net-toggle", attrs: { "data-key": "btOn" }, id: "sw-bt" }) }),
          ui.listRow({ id: "gen-mobile-sw", title: "Mobile data", trailing: ui.switchEl({ checked: net.mobileOn && !net.airplane, ariaLabel: "Mobile data", act: "sys-net-toggle", attrs: { "data-key": "mobileOn" }, id: "sw-mobile" }) }),
          ui.listRow({ id: "gen-airplane-sw", title: "Airplane mode", trailing: ui.switchEl({ checked: net.airplane, ariaLabel: "Airplane mode", act: "sys-net-toggle", attrs: { "data-key": "airplane" }, id: "sw-airplane" }) }),
        ],
      })}

      ${ui.listGroup({
        id: "general-roles-group",
        heading: "Device roles",
        rows: [
          ui.listRow({ id: "gen-role-home", title: "Home app", detail: esc(sys.roles.homeApp), trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Android Home app role" } }),
          ui.listRow({ id: "gen-role-asst", title: "Assistant app", detail: esc(sys.roles.assistantApp), trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Android Assistant role" } }),
          ui.listRow({ id: "gen-role-default", title: "Default apps", detail: esc(sys.roles.defaultApps), trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Default apps" } }),
          ui.listRow({ id: "gen-role-lock", title: "Screen lock", detail: esc(sys.roles.screenLock), trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Screen lock settings" } }),
        ],
      })}

      ${ctx.slot("settings/update")}

      ${ui.listGroup({
        id: "general-reset-group",
        heading: "Reset",
        rows: [ui.listRow({
          id: "gen-erase-row",
          title: '<span style="color:var(--destructive);font-weight:600">Erase all data</span>',
          detail: "Clears local Alpha data and restores defaults",
          leading: ui.icon("trash"),
          act: "sys-ask-erase",
        })],
      })}
    </div>`;
  }

  if (p === "Carrier") {
    const c = sys.carrier;
    const loaded = c.status === "Loaded";
    const empty = S.scenario === "empty";
    const reading = c.status === "Loading" || c.eid === "Loading";
    const control = (name, action, transition, id) => ui.listRow({
      title: name, act: action, id, attrs: { "data-story": carrierStory, "data-quint": transition },
    });
    return `<div class="sys-stack" data-proto-id="settings-carrier" data-screen-withheld>
      ${ui.listGroup({
        id: "carrier-summary",
        rows: [
          ui.listRow({ title: "Private device information", detail: "You can check the IMEI before installing a SIM. Details clear when you leave this page." }),
          ...(c.status === "Failed" ? [ui.listRow({ title: "Read unavailable", detail: "Try again or open About phone." })] : []),
          ...(reading ? [ui.listRow({ title: loaded ? "Reading EID…" : "Reading identifiers…" })]
            : [control(loaded ? "Refresh identifiers" : "Show identifiers", "sys-carrier-read", "showIdentifiers", "carrier-toggle-ids")]),
          ...(loaded && !empty && !reading ? [control("Read EID", "sys-carrier-eid", "askEid", "carrier-request-eid")] : []),
        ],
      })}
      ${loaded ? ui.listGroup({
        id: "carrier-identifiers", heading: "Identifiers",
        rows: [
          ...carrierIds(S).map(([name, value]) => ui.listRow({
            id: "carrier-id-" + name.toLowerCase(), title: name, detail: value, trailing: "Copy",
            act: "sys-carrier-copy", attrs: { "data-story": carrierStory, "data-quint": "copyValue", "data-field": name },
          })),
          ui.listRow({ title: "IMEI 2", detail: "Access denied by Android" }),
          ui.listRow({ id: "carrier-sim", title: "SIM status", detail: empty ? "No SIM" : "Active · eSIM 1" }),
          ui.listRow({ title: "Active SIMs", detail: empty ? "0" : "1" }),
          ...(empty ? [] : [
            ui.listRow({ id: "carrier-name", title: "Carrier", detail: "Alpha Wireless" }),
            ui.listRow({ id: "carrier-id-mcc-mnc", title: "MCC/MNC", detail: "310-410" }),
            ui.listRow({ title: "Mobile data", detail: "On · Connected · 5G NR" }),
            ui.listRow({ title: "Roaming", detail: "Not roaming" }),
          ]),
        ],
      }) : ""}
      ${ui.listGroup({
        heading: "Android settings",
        rows: ["About phone", "SIMs", "Mobile networks", "Access point names", ...(loaded && c.smsChoice ? ["Choose default SMS app"] : [])]
          .map(label => ui.listRow({ title: label, trailing: ui.icon("chevronRight"), act: "sys-carrier-settings" })),
      })}
    </div>`;
  }

  if (p === "Display") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-display">
      <div class="sys-aa-preview" data-proto-id="display-aa-preview">
        <span class="sys-aa-glyph">Aa</span>
        <span style="font-size:var(--text-sm);color:var(--muted-foreground)">Public Sans · Denton · ${esc(S.textSize)}</span>
      </div>
      ${sys.display.notice ? ui.alert({ id: "display-pref-notice", variant: "warn", text: esc(sys.display.notice) }) : ""}
      ${ui.card({
        id: "display-appearance-card",
        title: "Theme",
        body: `${ui.tabs({
          id: "display-mode-tabs",
          ariaLabel: "Appearance mode",
          active: sys.display.appearance,
          act: "sys-display-appearance",
          attrKey: "mode",
          items: [["system", "System"], ["light", "Light"], ["dark", "Dark"]],
        })}
        <div class="sys-theme-grid" data-proto-id="display-theme-packs">
          ${P.THEME_PACKS.map((t) => `<button type="button" class="sys-theme-btn${S.themePack === t.id ? " active" : ""}" data-act="set-theme" data-theme="${esc(t.id)}" data-proto-id="display-pack-${esc(t.id)}">
            <span class="sys-theme-swatch" style="background:${THEME_SWATCHES[t.id] || "var(--secondary)"}"></span>
            <span>${esc(t.label)}</span>
          </button>`).join("")}
        </div>`,
      })}
      ${ui.card({
        id: "display-text-size-card",
        title: "Text size",
        body: `<div class="sys-size-row" role="radiogroup" aria-label="Text size" data-proto-id="display-size-picker">
          ${P.TEXT_SIZES.map((sz) => `<button type="button" class="sys-size-btn${S.textSize === sz.label ? " active" : ""}" role="radio" aria-checked="${S.textSize === sz.label}" data-act="set-text-size" data-size="${esc(sz.label)}" data-proto-id="display-size-${esc(sz.label.replace("%", ""))}">${esc(sz.label)}</button>`).join("")}
        </div>`,
      })}
      ${ui.listGroup({
        id: "display-more-rows",
        rows: [
          ui.listRow({ id: "display-brightness", title: "Brightness", detail: `${sys.display.brightness}% · Adaptive`, trailing: ui.button({ label: "Adjust", size: "sm", variant: "secondary", act: "sys-brightness-step", id: "display-brightness-btn" }) }),
          ui.listRow({ id: "display-legible", title: "Legible text", detail: "High-contrast weights across menus", trailing: ui.switchEl({ checked: sys.display.legibleText, ariaLabel: "Legible text", act: "sys-toggle-legible", id: "display-legible-sw" }) }),
          ui.listRow({ id: "display-android-row", title: "Display settings", detail: "Android screen timeout & refresh rate", trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Android Display settings" } }),
        ],
      })}
    </div>`;
  }

  if (p === "Notifications") {
    const N = sys.notifications;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-notifications">
      ${ui.listGroup({
        id: "notif-main-group",
        rows: [
          ui.listRow({ id: "notif-alpha-row", title: "Alpha notifications", trailing: ui.switchEl({ checked: N.alphaOn, ariaLabel: "Alpha notifications", act: "sys-notif-toggle", attrs: { "data-key": "alphaOn" }, id: "notif-alpha-sw" }) }),
          ui.listRow({ id: "notif-dnd-row", title: "Do Not Disturb", detail: N.dnd ? "Silencing non-urgent alerts" : "Off", trailing: ui.switchEl({ checked: N.dnd, ariaLabel: "Do Not Disturb", act: "sys-notif-toggle", attrs: { "data-key": "dnd" }, id: "notif-dnd-sw" }) }),
        ],
      })}
      ${ui.listGroup({
        id: "notif-channels-group",
        heading: "Channels",
        rows: N.channels.map((ch) => ui.listRow({
          id: `notif-ch-${ch.id}`,
          title: esc(ch.label),
          trailing: ui.switchEl({ checked: ch.on, ariaLabel: ch.label, act: "sys-notif-channel", attrs: { "data-id": ch.id }, id: `notif-sw-${ch.id}` }),
        })),
      })}
      ${ctx.slot("settings/notification-collection")}
    </div>`;
  }

  if (p === "Sound") {
    const snd = sys.sound;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-sound">
      ${ui.listGroup({
        id: "sound-volumes-group",
        heading: "Volumes",
        rows: [
          ["media", "Media volume"],
          ["ring", "Ring volume"],
          ["alarm", "Alarm volume"],
        ].map(([k, label]) => {
          const v = snd[k];
          const pct = Math.round((v.level / v.max) * 100);
          return `<div class="list-row" data-proto-id="sound-row-${k}">
            <span class="list-row-body"><span class="list-row-title">${label}</span><span class="list-row-sub tabular">${pct}% (${v.level}/${v.max})</span></span>
            <span class="list-row-end">
              ${ui.iconBtn({ icon: "minus", ariaLabel: `Lower ${label}`, act: "sys-vol-step", attrs: { "data-stream": k, "data-dir": "-1" }, id: `sound-dec-${k}` })}
              ${ui.iconBtn({ icon: "plus", ariaLabel: `Raise ${label}`, act: "sys-vol-step", attrs: { "data-stream": k, "data-dir": "1" }, id: `sound-inc-${k}` })}
            </span>
          </div>`;
        }),
      })}
      ${ui.listGroup({
        id: "sound-more-group",
        rows: [
          ui.listRow({ id: "sound-dnd-row", title: "Do Not Disturb", trailing: ui.switchEl({ checked: sys.notifications.dnd, ariaLabel: "Do Not Disturb", act: "sys-notif-toggle", attrs: { "data-key": "dnd" }, id: "sound-dnd-sw" }) }),
          ui.listRow({ id: "sound-android-row", title: "Sound settings", detail: "Ringtones & vibration in Android", trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Android Sound settings" } }),
        ],
      })}
    </div>`;
  }

  if (p === "Battery") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-battery">
      ${ui.card({
        id: "battery-summary-card",
        body: `<div style="display:flex;align-items:baseline;justify-content:space-between">
          <span class="wallet-amount-lg">${sys.battery.pct}%</span>
          ${ui.statusDot({ status: "ok", label: sys.battery.saver ? "Battery saver" : "Normal" })}
        </div>
        ${ui.progress({ value: sys.battery.pct, label: "Battery level", id: "battery-progress" })}
        <span style="font-size:var(--text-caption);color:var(--muted-foreground)">${esc(sys.battery.detail)}</span>`,
      })}
      ${ui.listGroup({
        id: "battery-controls",
        rows: [
          ui.listRow({ id: "battery-saver-row", title: "Battery saver", detail: "Limits background sync when unplugged", trailing: ui.switchEl({ checked: sys.battery.saver, ariaLabel: "Battery saver", act: "sys-battery-saver", id: "battery-saver-sw" }) }),
        ],
      })}
    </div>`;
  }

  if (p === "Network") {
    const net = sys.network;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-network">
      ${ui.banner({
        id: "network-status-banner",
        variant: S.scenario === "offline" || net.airplane ? "warn" : "info",
        text: S.scenario === "offline" || net.airplane ? "Offline" : "Online · Alpha-5G",
        action: ui.button({ label: net.scanning ? "Scanning…" : "Rescan", size: "sm", variant: "secondary", act: "sys-wifi-rescan", id: "network-rescan-btn" }),
      })}
      ${ui.listGroup({
        id: "network-wifi-list",
        heading: "Wi-Fi networks",
        rows: net.networks.map((w) => ui.listRow({
          id: `wifi-row-${w.id}`,
          title: esc(w.ssid),
          detail: w.connected ? `Connected · ${w.security}` : w.security,
          leading: ui.icon("wifi"),
          trailing: `<span class="sys-badge${w.connected ? " ok" : ""}">${esc(w.connected ? "Connected" : w.security)}</span>`,
          act: "sys-wifi-pick",
          attrs: { "data-id": w.id },
        })),
      })}
      ${net.joinId ? ui.card({
        id: "network-join-card",
        title: `Join ${esc((net.networks.find((w) => w.id === net.joinId) || {}).ssid || "network")}`,
        body: `<input class="field" type="password" placeholder="Wi-Fi passphrase" value="${esc(net.joinPass)}" data-input="sys-wifi-pass" data-proto-id="network-join-pass-input" />`,
        footer: `${ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "sys-wifi-cancel", id: "network-join-cancel" })}${ui.button({ label: "Connect", size: "sm", variant: "primary", act: "sys-wifi-connect", id: "network-join-connect" })}`,
      }) : ""}
    </div>`;
  }

  if (p === "Phone") {
    const phoneSlot = ctx.slot("settings/phone");
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-phone">
      ${phoneSlot || ui.listGroup({
        id: "settings-phone-fallback",
        heading: "Phone & voicemail",
        rows: [
          ui.listRow({ id: "phone-set-line", title: "Active line", detail: "Alpha Wireless · +1 (415) 555-0100" }),
          ui.listRow({ id: "phone-set-vm", title: "Visual voicemail", detail: "On · transcripts kept on device" }),
          ui.listRow({ id: "phone-set-spam", title: "Caller ID & spam", detail: "Verified on device" }),
        ],
      })}
    </div>`;
  }

  if (p === "Privacy") {
    const pr = sys.privacy;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-privacy">
      ${pr.devicePrefsFailed ? ui.banner({ id: "privacy-prefs-failed", variant: "warn", text: "Couldn't read device settings.", action: ui.button({ label: "Recover", size: "sm", variant: "secondary", act: "sys-ask-recover-prefs", id: "privacy-recover-btn" }) }) : ""}

      ${ui.listGroup({
        id: "privacy-nav-group",
        rows: [
          ui.listRow({ id: "priv-perms-row", title: "Permissions", detail: "Camera, Microphone, Location, Calendar, Photos, Files, Notifications", leading: ui.icon("shieldCheck"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Permissions" } }),
          ui.listRow({ id: "priv-inbox-row", title: "Inbox", detail: pr.inboxLoadImages ? "Remote images allowed" : "Remote images blocked", leading: ui.icon("inbox"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "PrivacyInbox" } }),
          ui.listRow({ id: "priv-cal-row", title: "Calendar", detail: pr.calBgSync ? "Sync connected" : "Sync paused", leading: ui.icon("calendar"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "PrivacyCalendar" } }),
          ui.listRow({ id: "priv-pw-row", title: "Password manager", detail: `${sys.passwords.entries.length} entries · Proton Pass`, leading: ui.icon("key"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Passwords" } }),
          ui.listRow({ id: "priv-access-setup-row", title: "Access setup", detail: "Review Android permissions walkthrough", leading: ui.icon("shield"), trailing: ui.icon("chevronRight", "ico-sm"), act: "set-scenario", attrs: { "data-scenario": "startup" } }),
        ],
      })}

      ${ui.listGroup({
        id: "privacy-ask-before",
        heading: "Ask before Alpha acts",
        rows: [
          ["web", "Web"],
          ["files", "Files"],
          ["comms", "Recent calls & texts"],
          ["calendar", "Calendar"],
        ].map(([k, label]) => ui.listRow({
          id: `priv-ask-${k}`,
          title: label,
          trailing: ui.switchEl({ checked: pr.askBefore[k], ariaLabel: `Ask before ${label}`, act: "sys-priv-ask", attrs: { "data-key": k }, id: `priv-ask-sw-${k}` }),
        })),
      })}

      ${ui.listGroup({
        id: "privacy-context-group",
        heading: "Context for Alpha",
        rows: [
          ui.listRow({ id: "priv-loc-row", title: "Location for Alpha", detail: "Never shared unless turned on", trailing: ui.switchEl({ checked: pr.locationForAlpha, ariaLabel: "Location for Alpha", act: "sys-priv-toggle", attrs: { "data-key": "locationForAlpha" }, id: "priv-loc-sw" }) }),
          ui.listRow({ id: "priv-browser-row", title: "Browser page for Alpha", detail: "Private tabs are never shared", trailing: ui.switchEl({ checked: pr.browserForAlpha, ariaLabel: "Browser page for Alpha", act: "sys-priv-toggle", attrs: { "data-key": "browserForAlpha" }, id: "priv-browser-sw" }) }),
        ],
      })}

      ${ctx.slot("settings/voice")}

      ${ui.card({
        id: "privacy-listener-card",
        body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
          <h3 class="card-title">Listening</h3>
          ${ui.statusDot({ status: pr.listener.on ? (pr.listener.paused ? "warn" : "ok") : "idle", label: pr.listener.on ? (pr.listener.paused ? "Paused" : "Listening") : "Off" })}
        </div>
        ${pr.listener.warning ? ui.banner({ id: "listener-warning-banner", variant: "warn", text: "Microphone may still be active", action: ui.button({ label: "Dismiss", size: "sm", variant: "ghost", act: "sys-listener-dismiss", id: "listener-dismiss-btn" }) }) : ""}
        <div class="sys-inline-actions">
          ${ui.switchEl({ checked: pr.listener.on, ariaLabel: "Listening", act: "sys-listener-toggle", id: "listener-sw" })}
          ${pr.listener.on ? ui.button({ label: pr.listener.paused ? "Resume" : "Pause", size: "sm", variant: "secondary", act: "sys-listener-pause", id: "listener-pause-btn" }) : ""}
          ${pr.listener.on ? ui.button({ label: "Turn off", size: "sm", variant: "ghost", act: "sys-listener-off", id: "listener-off-btn" }) : ""}
          ${ui.button({ label: "Listening settings", size: "sm", variant: "ghost", act: "toast-msg", attrs: { "data-text": "Opened Listening settings" }, id: "listener-settings-btn" })}
        </div>`,
      })}

      ${ui.listGroup({
        id: "privacy-shares-group",
        heading: "Connected app sharing",
        rows: [
          ["gmail", "Gmail changes"],
          ["calendar", "Calendar edits"],
          ["telegram", "Telegram screen"],
          ["slack", "Slack screen"],
          ["signal", "Signal screen"],
        ].map(([k, label]) => ui.listRow({
          id: `priv-share-${k}`,
          title: label,
          trailing: ui.switchEl({ checked: pr.shares[k], ariaLabel: label, act: "sys-priv-share", attrs: { "data-key": k }, id: `priv-share-sw-${k}` }),
        })),
      })}
    </div>`;
  }

  if (p === "Permissions") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-permissions">
      ${ui.listGroup({
        id: "permissions-list",
        rows: sys.privacy.permissions.map((perm) => ui.listRow({
          id: `perm-row-${perm.id}`,
          title: esc(perm.label),
          detail: esc(perm.status),
          trailing: perm.opens ? ui.icon("chevronRight", "ico-sm") : ui.statusDot({ status: perm.status === "Denied" ? "warn" : "ok", label: perm.status }),
          act: perm.opens ? "sys-page" : "sys-perm-cycle",
          attrs: perm.opens ? { "data-page": perm.opens } : { "data-id": perm.id },
        })),
      })}
    </div>`;
  }

  if (p === "PrivacyNotifications") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-priv-notifications">
      ${ui.alert({ id: "priv-notif-info", variant: "info", text: "Notifications access lets Alpha show urgent alarms, timers, and approval alerts." })}
      ${ctx.slot("settings/notification-collection") || ui.listGroup({
        id: "priv-notif-fallback",
        rows: [ui.listRow({ id: "priv-notif-open-android", title: "Android notification access", detail: "Allowed for Alpha", trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Android Notification access" } })],
      })}
    </div>`;
  }

  if (p === "PrivacyInbox") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-priv-inbox">
      ${ui.listGroup({
        id: "priv-inbox-list",
        rows: [
          ui.listRow({ id: "priv-inbox-img", title: "Load images", detail: "Remote images stay blocked by default", trailing: ui.switchEl({ checked: sys.privacy.inboxLoadImages, ariaLabel: "Load images", act: "sys-priv-toggle", attrs: { "data-key": "inboxLoadImages" }, id: "priv-inbox-img-sw" }) }),
          ui.listRow({ id: "priv-inbox-watch", title: "Background watch", detail: "Keep Inbox summary fresh", trailing: ui.switchEl({ checked: sys.privacy.inboxBgWatch, ariaLabel: "Background watch", act: "sys-priv-toggle", attrs: { "data-key": "inboxBgWatch" }, id: "priv-inbox-watch-sw" }) }),
          ui.listRow({ id: "priv-inbox-grants", title: "Account grants", detail: "Read · Modify · Send via Google", trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-open-google" }),
        ],
      })}
    </div>`;
  }

  if (p === "PrivacyCalendar") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-priv-calendar">
      ${ui.listGroup({
        id: "priv-cal-list",
        rows: [
          ui.listRow({ id: "priv-cal-sync", title: "Background calendar sync", trailing: ui.switchEl({ checked: sys.privacy.calBgSync, ariaLabel: "Background calendar sync", act: "sys-priv-toggle", attrs: { "data-key": "calBgSync" }, id: "priv-cal-sync-sw" }) }),
          ui.listRow({ id: "priv-cal-grants", title: "Connected Google Calendar", detail: "alex@alphacompute.ai · Reviewed before writing", trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-open-google" }),
        ],
      })}
    </div>`;
  }

  if (p === "Passwords") {
    const PW = sys.passwords;
    const q = PW.query.trim().toLowerCase();
    const list = PW.entries.filter((e) => !q || e.site.toLowerCase().includes(q) || e.user.toLowerCase().includes(q));
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-passwords">
      ${ui.card({
        id: "passwords-proton-card",
        body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
          <h3 class="card-title">Proton Pass</h3>
          ${ui.statusDot({ status: PW.protonConnected ? "ok" : "idle", label: PW.protonConnected ? "Connected" : "Off" })}
        </div>
        <div style="font-size:var(--text-caption);color:var(--muted-foreground)">Vault stays biometric-locked until you unlock it.</div>`,
      })}

      ${ui.listGroup({
        id: "passwords-autofill-group",
        rows: [
          ui.listRow({ id: "pw-autofill-row", title: "Autofill service", detail: "Offer saved logins in Alpha Browser", trailing: ui.switchEl({ checked: PW.autofill, ariaLabel: "Autofill service", act: "sys-pw-autofill", id: "pw-autofill-sw" }) }),
        ],
      })}

      ${!PW.unlocked ? ui.card({
        id: "passwords-locked-card",
        body: `<div style="display:flex;align-items:center;gap:0.75rem">${ui.icon("lock")}<span>Vault locked · ${PW.entries.length} saved entries</span></div>
        ${ui.button({ label: "Unlock vault", full: true, act: "sys-pw-unlock", id: "pw-unlock-btn" })}`,
      }) : `<div style="display:flex;flex-direction:column;gap:0.75rem" data-proto-id="passwords-unlocked">
        <div class="sys-inline-actions" style="justify-content:space-between">
          ${ui.button({ label: "Add entry", size: "sm", variant: "primary", icon: "plus", act: "sys-pw-open-add", id: "pw-add-btn" })}
          ${ui.button({ label: "Lock", size: "sm", variant: "secondary", icon: "lock", act: "sys-pw-lock", id: "pw-lock-btn" })}
        </div>
        <input class="field" type="search" placeholder="Search passwords" value="${esc(PW.query)}" data-input="sys-pw-query" data-proto-id="pw-search-input" />
        ${PW.adding ? ui.card({
          id: "pw-add-form",
          title: "New password",
          body: `<input class="field" placeholder="Website (e.g. example.com)" value="${esc(PW.draft.site)}" data-input="sys-pw-draft" data-field="site" data-proto-id="pw-draft-site" />
          <input class="field" placeholder="Username or email" value="${esc(PW.draft.user)}" data-input="sys-pw-draft" data-field="user" data-proto-id="pw-draft-user" />
          <input class="field mono" placeholder="Password" value="${esc(PW.draft.pass)}" data-input="sys-pw-draft" data-field="pass" data-proto-id="pw-draft-pass" />`,
          footer: `${ui.button({ label: "Cancel", size: "sm", variant: "secondary", act: "sys-pw-cancel-add", id: "pw-draft-cancel" })}${ui.button({ label: "Save", size: "sm", variant: "primary", act: "sys-pw-save", id: "pw-draft-save" })}`,
        }) : ""}
        ${ui.listGroup({
          id: "pw-entries-list",
          rows: list.map((e) => `<div class="list-row" style="flex-direction:column;align-items:stretch;gap:0.375rem" data-proto-id="pw-entry-${esc(e.id)}">
            <div style="display:flex;align-items:center;gap:0.5rem">
              <span class="list-row-body">
                <span class="list-row-title">${esc(e.site)}</span>
                <span class="list-row-sub">${esc(e.user)} · <span class="mono">${PW.revealedId === e.id ? esc(e.pass) : "••••••••••"}</span></span>
              </span>
              <span class="list-row-end">
                ${ui.button({ label: PW.revealedId === e.id ? "Hide" : "Reveal", size: "sm", variant: "ghost", act: "sys-pw-reveal", attrs: { "data-id": e.id }, id: `pw-reveal-${e.id}` })}
                ${ui.iconBtn({ icon: "copy", ariaLabel: `Copy password for ${e.site}`, act: "toast-msg", attrs: { "data-text": `Copied password for ${e.site}` }, id: `pw-copy-${e.id}` })}
                ${ui.iconBtn({ icon: "trash", ariaLabel: `Delete ${e.site}`, act: "sys-pw-ask-delete", attrs: { "data-id": e.id }, id: `pw-del-${e.id}` })}
              </span>
            </div>
          </div>`),
        })}
      </div>`}
    </div>`;
  }

  if (p === "About") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-about">
      <div class="sys-about-hero" data-proto-id="about-hero">
        <span class="alpha-mark-pill" style="width:3.5rem;height:3.5rem">${ui.alphaMark()}</span>
        <strong style="font-size:var(--text-xl)">Alpha Phone</strong>
        <span style="font-size:var(--text-caption);color:var(--muted-foreground)">Version ${esc(sys.update.currentVersion)} (${sys.update.currentBuild})</span>
      </div>
      ${ui.listGroup({
        id: "about-rows",
        rows: [
          ui.listRow({ id: "about-android-ver", title: "Android version", detail: "Android 15 · Security patch Dec 2026" }),
          ui.listRow({ id: "about-activity-row", title: "Agent activity", detail: "Conversations, phone actions & recovery", leading: ui.icon("clipboardCheck"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Activity" } }),
          ui.listRow({ id: "about-licenses-row", title: "Licenses", detail: "Open-source notices", leading: ui.icon("fileText"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Licenses" } }),
        ],
      })}
    </div>`;
  }

  if (p === "Activity") {
    const act = sys.activity;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-activity">
      ${ui.card({
        id: "activity-recovery-card",
        body: `<div style="display:flex;align-items:center;justify-content:space-between">
          <h3 class="card-title">Resident agent</h3>
          ${ui.statusDot({ status: "ok", label: act.recovery })}
        </div>
        <div style="font-size:var(--text-caption);color:var(--muted-foreground)">Every outward or destructive action requires your approval.</div>`,
      })}

      ${ctx.slot("settings/activity")}

      <div style="display:flex;align-items:center;justify-content:space-between;padding:0 0.25rem">
        <h2 class="list-heading" style="padding:0">Phone actions</h2>
        ${ui.button({ label: "Refresh", size: "sm", variant: "ghost", icon: "refresh", act: "toast-msg", attrs: { "data-text": "Phone actions refreshed" }, id: "activity-refresh-btn" })}
      </div>
      ${act.actions.map((item) => ui.card({
        id: `activity-action-${item.id}`,
        body: `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem">
          <strong>${esc(item.title)}</strong>
          ${ui.statusDot({ status: item.status === "done" ? "ok" : item.status === "unconfirmed" ? "warn" : "busy", label: item.status === "done" ? "Allowed" : item.status === "unconfirmed" ? "Unconfirmed" : "Pending" })}
        </div>
        <span style="font-size:var(--text-caption);color:var(--muted-foreground)">${esc(item.detail)}</span>
        ${item.status === "pending" ? `<div class="sys-inline-actions">
          ${ui.button({ label: "Decline", size: "sm", variant: "secondary", act: "sys-act-decline", attrs: { "data-id": item.id }, id: `act-decline-${item.id}` })}
        </div>` : item.status === "unconfirmed" ? (item.reconciling
          ? `<div style="display:flex;align-items:center;justify-content:space-between;gap:0.5rem;padding-top:0.25rem">
              <span style="font-size:var(--text-sm);font-weight:600">Did it happen?</span>
              <span class="sys-inline-actions">
                ${ui.button({ label: "Yes", size: "sm", variant: "primary", act: "sys-act-reconcile-ans", attrs: { "data-id": item.id, "data-ans": "yes" }, id: `act-rec-yes-${item.id}` })}
                ${ui.button({ label: "No", size: "sm", variant: "secondary", act: "sys-act-reconcile-ans", attrs: { "data-id": item.id, "data-ans": "no" }, id: `act-rec-no-${item.id}` })}
              </span>
            </div>`
          : `<div class="sys-inline-actions">
              ${ui.button({ label: "Reconcile", size: "sm", variant: "secondary", act: "sys-act-reconcile", attrs: { "data-id": item.id }, id: `act-reconcile-${item.id}` })}
            </div>`) : ""}`,
      })).join("")}
    </div>`;
  }

  if (p === "Licenses") {
    const q = sys.licenses.query.trim().toLowerCase();
    const list = sys.licenses.items.filter((l) => !q || l.name.toLowerCase().includes(q) || l.spdx.toLowerCase().includes(q));
    return `<div style="display:flex;flex-direction:column;gap:0.75rem" data-proto-id="settings-licenses">
      <input class="field" type="search" placeholder="Search licenses" value="${esc(sys.licenses.query)}" data-input="sys-lic-query" data-proto-id="licenses-search-input" />
      ${ui.listGroup({
        id: "licenses-list",
        rows: list.map((l) => ui.listRow({
          id: `lic-row-${l.id}`,
          title: esc(l.name),
          detail: esc(l.spdx),
          trailing: ui.icon("chevronRight", "ico-sm"),
          act: "sys-lic-open",
          attrs: { "data-id": l.id },
        })),
      })}
    </div>`;
  }

  if (p === "LicenseDetail") {
    const lic = sys.licenses.items.find((l) => l.id === sys.licenses.openId) || sys.licenses.items[0];
    return ui.card({
      id: "settings-license-detail",
      title: `${lic.name} (${lic.spdx})`,
      body: `<p style="margin:0;font-size:var(--text-sm);line-height:var(--leading-relaxed);color:var(--muted-foreground)">${esc(lic.body)}</p>`,
    });
  }

  if (p === "Developer") {
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-developer">
      ${ui.listGroup({
        id: "dev-rows",
        rows: [
          ui.listRow({ id: "dev-ver-row", title: "Build", detail: `Alpha ${sys.update.currentVersion} (${sys.update.currentBuild}) · Node 26` }),
          ui.listRow({ id: "dev-export-row", title: "Export diagnostics", detail: "Redacted local bundle", leading: ui.icon("download"), act: "toast-msg", attrs: { "data-text": "Diagnostics exported to Files" } }),
          ui.listRow({ id: "dev-log-row", title: "Problem log", detail: `${sys.problemLog.items.length} entries`, leading: ui.icon("terminal"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "ProblemLog" } }),
        ],
      })}
    </div>`;
  }

  if (p === "ProblemLog") {
    const items = sys.problemLog.items;
    return `<div style="display:flex;flex-direction:column;gap:0.875rem" data-proto-id="settings-problem-log">
      <div class="sys-inline-actions" style="justify-content:flex-end">
        ${ui.button({ label: "Clear log", size: "sm", variant: "secondary", disabled: items.length === 0, act: "sys-ask-clear-log", id: "problog-clear-btn" })}
      </div>
      ${items.length === 0
        ? ui.emptyState({ id: "problog-empty", icon: "checkCircle", title: "No problems recorded" })
        : ui.listGroup({
            id: "problog-list",
            rows: items.map((item) => `<div class="list-row" data-proto-id="problog-${esc(item.id)}">
              <span class="list-row-body">
                <span class="list-row-title">${esc(item.area)} · ${esc(item.time)}</span>
                <span class="list-row-sub">${esc(item.message)}</span>
              </span>
              ${item.brokenStore ? ui.button({ label: "Recover", size: "sm", variant: "primary", act: "sys-recover-store", attrs: { "data-id": item.id }, id: `problog-rec-${item.id}` }) : ""}
            </div>`),
          })}
    </div>`;
  }

  return "";
}

const HUB = [
  ["Account", "Account", "user"],
  ["LocalAI", "Resident Agent", "settings"],
  ["LocalAI", "Local AI", "sparkles"],
  ["ProviderKeys", "AI engine & API keys", "sliders"],
  ["Passwords", "Passwords & autofill", "key"],
  ["SystemUpdates", "System updates", "refresh"],
  ["PhoneUse", "Phone Use", "phone"],
  ["Summaries", "Notification summaries", "bell"],
  ["Themes", "Themes & navigation", "palette"],
  ["DevicePrivacy", "Device & privacy", "shield"],
  ["Play", "Sandboxed Google Play", "grid"],
  ["Linux", "Linux Terminal (AVF)", "terminal"],
];

const NATIVE_PAGES = {
  Top: "Alpha OS", LocalAI: "Local AI", Summaries: "Notifications", Play: "Sandboxed Play", Linux: "Linux Terminal",
};

const devicePreferenceStory = 'spec/app/settings/preferences.md, "Story: Check which device settings took effect"';
const rebootChoices = [0, 12, 18, 24, 72];

const localPiiStory = 'spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"';

function localPiiState(S) {
  const account = S.account;
  const owner = !accountKnown(S) ? null : account.signedIn ? account.email : "device";
  const offline = S.scenario === "offline" || account.records.agentState !== "Ready";
  return { owner, offline, saved: S.sys.privacy.localPii.get(owner) };
}

function localPiiRows(S) {
  const { owner, offline, saved } = localPiiState(S);
  const title = "Local PII redaction";
  const attrs = { "data-story": localPiiStory, "data-quint": "setEnabled" };
  if (!owner) return [ui.listRow({ title, detail: "Checking the setting…", attrs: { role: "status" } })];
  if (offline && !saved) return [
    ui.listRow({ title, detail: "Alpha is offline. Choose what happens when it reconnects." }),
    ui.listRow({ title: "Turn on local redaction", id: "os-pii-on", act: "os-pii", attrs: { ...attrs, "data-on": "true" } }),
    ui.listRow({ title: "Leave local redaction off", id: "os-pii-off", act: "os-pii", attrs: { ...attrs, "data-on": "false" } }),
  ];
  if (!offline && saved?.pending) return [ui.listRow({ title, detail: "Updating the setting…", attrs: { role: "status" } })];
  const enabled = saved?.enabled ?? true;
  const detail = offline ? (saved.pending ? "Saved. Change pending until Alpha reconnects." : "Saved preference. Alpha is offline.")
    : saved?.unconfirmed ? "Local protection hasn’t been confirmed."
    : enabled ? "Hides personal details on this phone before cloud requests." : "Local scanning is off. Secret protection stays on.";
  const rows = [ui.listRow({
    title, detail, attrs: { "aria-live": "polite" },
    trailing: ui.switchEl({ checked: enabled, ariaLabel: title, act: "os-pii", id: "os-pii-switch", attrs: { ...attrs, "data-on": String(!enabled) } }),
  })];
  if (!offline && saved?.unconfirmed) rows.push(ui.listRow({
    title: "Retry loading the model", id: "os-pii-retry", act: "os-pii", attrs: { ...attrs, "data-on": "true" },
  }));
  return rows;
}

function renderNativeSettings(S, ctx) {
  const sys = S.sys;
  const page = sys.page === "Privacy" ? "DevicePrivacy" : sys.page;
  const title = NATIVE_PAGES[page] || HUB.find(([id]) => id === page)?.[1];
  if (!title) return;
  const top = page === "Top";
  const row = (label, action, attrs = {}, icon) => ui.listRow({
    title: esc(label), act: action, attrs: { ...ui.native(label), ...attrs },
    detail: top && agentAction(S) === "start" ? ({ Account: "Start agent", "Resident Agent": "Start agent in Account" })[label] : undefined,
    id: "os-" + label.toLowerCase().replace(/[^a-z0-9]+/g, "-"),
    leading: icon && ui.icon(icon), trailing: action === "sys-page" ? ui.icon("chevronRight") : "",
  });
  const choice = (label, active) => row(label, "os-owner-control", { "aria-pressed": String(active), disabled: true });
  const group = rows => ui.listGroup({ rows: rows.join("") });
  let body;
  if (top) {
    body = group(HUB.map(([id, label, icon]) => row(label, "sys-page", { "data-page": id }, icon)))
      + ui.listGroup({ heading: "System", rows: [ui.listRow({
        id: "gen-carrier-row", title: "Carrier &amp; SIM setup", leading: ui.icon("phone"), trailing: ui.icon("chevronRight"),
        act: "sys-page", attrs: { "data-page": "Carrier" },
      })] });
  } else if (page === "Themes") {
    body = group(P.THEME_PACKS.map(t => row(t.label, "set-theme", {
      "data-theme": t.id, "aria-pressed": String(t.id === S.themePack), disabled: t.id === S.themePack,
    }))) + group([choice("Stock Android gestures", true), choice("Focused Home & Back", false)]);
  } else if (page === "Summaries") {
    body = group([
      row("Smart bundles", "os-bundles", { role: "switch", "aria-checked": String(sys.smartBundles !== false) }),
      row("Notification summaries", "os-owner-control", { role: "switch", "aria-checked": "false", disabled: true }),
    ]);
  } else if (page === "PhoneUse") {
    body = group([
      ui.listRow({
        id: "os-see-screen-row", title: "See screen", detail: "Let Alpha read the current screen when you ask for help",
        trailing: ui.switchEl({
          checked: sys.privacy.seeScreen, ariaLabel: "See screen", act: "sys-priv-toggle", id: "os-see-screen",
          attrs: { "data-key": "seeScreen", "data-story": 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"', "data-quint": "screenStepAllowed" },
        }),
      }),
      row("Accessibility fallback", "os-owner-control", { role: "switch", "aria-checked": "false", disabled: true }),
      choice("Foreground display", true), choice("Background VirtualDisplay", false),
      ...["Focus Mode", "Recording Mode"].map(mode => row("Preview diff for " + mode, "os-preview", { "data-mode": mode })),
    ]);
    if (sys.preview) body += ui.sheet({
      title: "Preview: " + sys.preview,
      id: "os-mode-preview",
      body: `<div data-native-title="Preview: ${esc(sys.preview)}">Preview only. Your phone settings have not changed.</div>`,
      actions: ui.button({ label: "Cancel", act: "os-cancel", attrs: ui.native("Cancel"), id: "os-cancel" }),
    });
  } else if (page === "Play") {
    body = group([row("Install Play services", "os-owner-control", { disabled: true })]);
  } else if (["SystemUpdates", "LocalAI", "Linux"].includes(page)) {
    const refresh = { SystemUpdates: "Refresh update status", Linux: "Refresh status", LocalAI: "Refresh local AI status" };
    body = group([row(refresh[page], "os-status")])
      + ui.banner({ text: sys.statusChecked ? "No device connected to this prototype." : "Device status unavailable." });
  } else if (page === "Account" || page === "Passwords") {
    body = renderSettingsSubPage(S, ctx);
  } else if (page === "DevicePrivacy") {
    const limit = S.scenario === "display-60" ? 60 : 90;
    const peak = S.scenario === "device-unconfirmed" ? null : Math.min(sys.display.peakHz, limit);
    const hours = sys.privacy.rebootHours;
    const displayRows = [ui.listRow({
      title: "Smooth display", id: "os-peak",
      detail: limit < 90 ? `This display reports up to ${limit} Hz.`
        : peak === null ? `Peak setting unavailable. This display supports up to ${limit} Hz.`
        : `Peak refresh rate set to ${peak} Hz`,
      trailing: ui.switchEl({
        checked: peak !== null && peak >= 90, disabled: limit < 90, ariaLabel: "Smooth display",
        id: "os-smooth", act: "os-smooth",
        attrs: { "data-story": devicePreferenceStory, "data-quint": "requestedPeak" },
      }),
    })];
    if (S.scenario === "display-access") displayRows.unshift(ui.listRow({
      title: "Modify system settings", id: "os-display-access", act: "os-smooth", trailing: ui.icon("external"),
      attrs: { "data-story": devicePreferenceStory, "data-quint": "requestedPeak" },
    }));
    body = ui.listGroup({ id: "os-local-pii", heading: "Privacy", rows: localPiiRows(S) })
      + ui.listGroup({ id: "os-display", heading: "Display", rows: displayRows })
      + ui.listGroup({ id: "os-reboot", heading: "Auto-reboot", rows: [
        ui.listRow({
          title: "Inactivity reboot timer", id: "os-reboot-status", trailing: hours ? "Saved" : "Off",
          detail: "Preference only. This build does not restart your phone after inactivity.",
        }),
        ...rebootChoices.map(value => ui.listRow({
          title: value ? `${value} hours` : "Off", selected: value === hours,
          id: `os-reboot-${value}`, act: "os-reboot", trailing: value === hours ? ui.icon("check") : "",
          attrs: { "aria-pressed": String(value === hours), "data-hours": value,
            "data-story": devicePreferenceStory, "data-quint": "rebootPreferenceSaved" },
        })),
      ] })
      + renderSettingsSubPage({ ...S, sys: { ...sys, page: "Privacy" } }, ctx);
  } else {
    body = ui.banner({ text: page === "ProviderKeys" ? "Manage provider access on your phone. This prototype collects no keys."
      : "Check for updates on your phone." });
  }
  return `<div class="view-layer" data-native-title="${esc(title)}" data-proto-id="view-settings-${esc(page.toLowerCase())}">
    ${ui.header({ title, back: !top, backAct: "sys-back", backAttrs: ui.native("Back"), id: "os-header" })}
    <div class="screen-scroll"><div class="sys-stack">${body}</div></div>
  </div>`;
}

function renderSettingsView(S, ctx) {
  if (P.nativeSuite) {
    const settings = renderNativeSettings(S, ctx);
    if (settings) return settings;
  }
  const sys = S.sys;
  const p = sys.page;
  const isTop = p === "Top";

  if (!isTop) {
    return `<div class="view-layer" data-proto-id="view-settings-${esc(p.toLowerCase())}">
      ${ui.header({ title: PAGE_TITLES[p] || p, detail: true, back: true, backAct: "sys-back", id: `settings-header-${p.toLowerCase()}` })}
      <div class="screen-scroll">
        <div class="sys-stack">${renderSettingsSubPage(S, ctx)}</div>
      </div>
    </div>`;
  }

  const A = S.account;
  const signedIn = A.signedIn && S.scenario !== "signed-out";

  return `<div class="view-layer" data-proto-id="view-settings">
    ${ui.header({ title: "Settings", view: "Settings", id: "settings-header" })}
    <div class="screen-scroll">
      <div class="sys-stack">
        ${sys.micWarning ? ui.banner({ id: "settings-mic-warning", variant: "warn", text: "Microphone may be on", action: ui.button({ label: "Privacy", size: "sm", variant: "secondary", act: "sys-page", attrs: { "data-page": "Privacy" }, id: "settings-mic-open-priv" }) }) : ""}

        <button type="button" class="card" style="flex-direction:row;align-items:center;gap:0.875rem;text-align:left" data-act="sys-page" data-page="Account" data-proto-id="settings-account-card">
          <span class="alpha-mark-pill">${ui.alphaMark()}</span>
          <span class="list-row-body">
            <span class="list-row-title" style="font-weight:600">Account</span>
            <span class="list-row-sub">${signedIn ? `${esc(A.email)} · ${esc(A.billing.plan ?? "No plan")}` : "Sign in or use on-device AI"}</span>
          </span>
          <span class="list-row-end">${accountStatusDot(S)}${ui.icon("chevronRight", "ico-sm")}</span>
        </button>

        ${ui.listGroup({
          id: "settings-top-list",
          rows: [
            ui.listRow({ id: "settings-row-general", title: "General", detail: "Display, Sound, Network, Updates & Reset", leading: ui.icon("sliders"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "General" } }),
            ui.listRow({ id: "settings-row-privacy", title: "Privacy", detail: "Permissions, Passwords, Voice & Sharing", leading: ui.icon("shield"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Privacy" } }),
            ui.listRow({ id: "settings-row-about", title: "About", detail: "Alpha Phone, Agent activity & Licenses", leading: ui.icon("info"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "About" } }),
            ui.listRow({ id: "settings-row-developer", title: "Developer", detail: "Diagnostics & Problem log", leading: ui.icon("terminal"), trailing: ui.icon("chevronRight", "ico-sm"), act: "sys-page", attrs: { "data-page": "Developer" } }),
            ui.listRow({ id: "settings-row-android", title: "Android settings", detail: "Open device system settings", leading: ui.icon("external"), trailing: ui.icon("external", "ico-sm"), act: "toast-msg", attrs: { "data-text": "Opened Android system settings" } }),
          ],
        })}
      </div>
    </div>
  </div>`;
}

P.registerDomain("settings-account", {
  state: () => ({
    sys: createSettingsState(),
    account: createAccountState(),
  }),

  views: {
    Settings: renderSettingsView,
  },

  slots: {
    "settings/account": (S) => renderAccountPanel(S),
    "settings/update": (S) => renderUpdateRows(S),
    "settings/activity": (S) => renderActivitySlot(S),
  },

  overlays: (S) => {
    if (!S.account.sheetOpen) return null;
    return {
      modal: ui.sheet({
        id: "account-overlay-sheet",
        title: "Account",
        closeAct: "acct-sheet-close",
        scrimAct: "acct-sheet-close",
        body: renderAccountPanel(S),
      }),
    };
  },

  scenarios: {
    "no-plan": (S, ctx) => {
      setStanding(S.account.billing, "NoPlan");
      Object.assign(S.account.billing, { plan: null, creditsUsd: "0.00", invoices: [] });
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: "billing" });
    },
    "display-60": (_S, ctx) => ctx.navTo("Settings", { settingsPage: "DevicePrivacy" }),
    "display-access": (_S, ctx) => ctx.navTo("Settings", { settingsPage: "DevicePrivacy" }),
    "device-unconfirmed": (_S, ctx) => ctx.navTo("Settings", { settingsPage: "DevicePrivacy" }),
    "pii-retry": (S, ctx) => {
      if (!P.nativeSuite) return;
      S.account.records.agentState = "Ready";
      const { owner } = localPiiState(S);
      if (owner) S.sys.privacy.localPii.set(owner, { enabled: true, unconfirmed: true });
      ctx.navTo("Settings", { settingsPage: "DevicePrivacy" });
    },
    "model-memory": (S) => {
      S.view = "Settings";
      S.sys.page = "Account";
      S.account.tab = "ai";
      const ai = S.account.ai;
      ai.activeModelId = null;
      ai.models = createAccountState().ai.models;
      for (const m of ai.models) {
        if (!m.badges.includes("Embeddings")) m.badges = ["Needs more RAM"];
      }
    },
    "field-updater": (S) => { S.sys.update.field = "eligible"; },
    update: (S, ctx) => {
      S.sys.update.status = "available";
      S.sys.page = "General";
      ctx.navTo("Settings", { settingsPage: "General" });
    },
    "signed-out": signedOut,
    "signed-out-local": signedOutWithLocalModel,
    "agent-kept": (S, ctx) => {
      Object.assign(S.account.records, { agentState: "Review", count: 14 });
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: "overview" });
    },
    "agent-lost-archive": (S, ctx) => {
      Object.assign(S.account.records, { agentState: "Review", archiveUnconfirmed: true });
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: "overview" });
    },
    "agent-stopped": (S, ctx) => {
      S.account.ai = createAccountState().ai;
      openAgentAccount(S, ctx, null, true);
    },
    "agent-local": (S, ctx) => {
      signedOutWithLocalModel(S);
      S.account.records.agentState = "Starting";
      S.account.records.exhausting = true;
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: "overview" });
    },
    "stop-change": (S, ctx) => openAgentAccount(S, ctx, "ForChange"),
    "stop-held": (S, ctx) => openAgentAccount(S, ctx, "ForChange", true),
    "stop-cancelled": (S, ctx) => openAgentAccount(S, ctx, "Cancelled"),
    "stop-erased": (S, ctx) => openAgentAccount(S, ctx, "Erased"),
    happy: (S) => {
      S.account.signedIn = true;
      S.account.notice = null;
      S.account.trouble = null;
      S.sys.update.status = "upToDate";
    },
    "*": (S, name) => {
      forgetCarrier(S);
      if (S.account.ai.models.some(m => m.badges.includes("Needs more RAM"))) {
        S.account.ai.models = createAccountState().ai.models;
        S.account.ai.activeModelId = null;
      }
      if (name !== "update") {
        S.updateHolding = false;
        S.sys.update.status = "upToDate";
      }
      discardKeyDrafts(S.account.ai);
      S.account.sheetOpen = false;
      S.account.signIn.step = "Closed";
      S.account.billing = createAccountState().billing;
      S.account.google.waitingBrowser = false;
      S.sys.network.joinId = null;
      S.sys.passwords.adding = false;
      if (name !== "signed-out") {
        S.account.records = createAccountState().records;
        S.account.signedIn = true;
        S.account.notice = null;
      }
    },
  },

  onNavigate: (S, view, opts) => {
    forgetCarrier(S);
    discardKeyDrafts(S.account.ai);
    if (S.confirmDialog?.keyCurrent || ["account-signout-dialog", "account-archive-records-dialog", "billing-switch-dialog", "billing-cancel-dialog",
      "ai-switch-key-dialog", "ai-switch-cloud-dialog"].includes(S.confirmDialog?.id)) S.confirmDialog = null;
    if (S.account.records.agentReview) S.account.records.agentReview.id = String(++nextVisit);
    closeBillingReview(S.account.billing);
    if (view === "Settings" && opts && opts.settingsPage) {
      S.sys.page = opts.settingsPage === "Carrier" ? "Top" : opts.settingsPage;
    }
    if (opts && opts.accountTab) {
      S.account.tab = opts.accountTab;
    }
  },

  onBack: (S) => {
    discardKeyDrafts(S.account.ai);
    closeBillingReview(S.account.billing);
    if (S.account.sheetOpen) { S.account.sheetOpen = false; return true; }
    if (S.view === "Settings") {
      if (P.nativeSuite && S.sys.preview) { S.sys.preview = null; return true; }
      if (S.account.signIn.step !== "Closed") {
        S.account.signIn.step = "Closed";
        return true;
      }
      if (S.sys.page !== "Top") {
        S.sys.page = settingsParent(S);
        return true;
      }
    }
    return false;
  },

  tick: (S, ctx) => {
    const B = S.account.billing;
    const visit = B.visit;
    let dirty = advanceCarrier(S);
    const rec = S.account.records;
    if (rec.agentState === "Starting" && accountKnown(S) && !S.updateHolding) {
      if (rec.exhausting) offerAgentDecision(S);
      else rec.agentState = "Ready";
      rec.exhausting = false;
      dirty = true;
    }
    if (P.nativeSuite) {
      const { owner, offline, saved } = localPiiState(S);
      if (owner && !offline && saved?.pending) {
        saved.pending = false;
        dirty = true;
      }
    }
    if (S.confirmDialog?.keyCurrent && !S.confirmDialog.keyCurrent()) {
      S.confirmDialog = null;
      ctx.showToast("Check the key again");
      dirty = true;
    }
    if (S.confirmDialog?.id === "billing-switch-dialog" && Date.now() >= S.confirmDialog.expiresAt) {
      S.confirmDialog = null;
      dirty = true;
    }
    if (visit) {
      const now = Date.now();
      const elapsed = now - visit.started;
      if (visit.owner && !visit.owner()) {
        B.visit = null;
        dirty = true;
      } else if (visit.goal === "Pay" && elapsed >= visitLimit) {
        visit.goal = "FinishPayment";
        dirty = true;
      } else if (visit.goal === "Portal" && elapsed >= visitLimit) {
        B.visit = null;
        if (billingReady(S)) ctx.showToast("Plan checked");
        dirty = true;
      } else if (elapsed >= checkoutLife && !["Confirming", "FinishPayment"].includes(visit.goal)) {
        B.visit = null;
        if (billingReady(S)) ctx.showToast("Checkout expired");
        dirty = true;
      } else if (visit.goal === "Opening" && elapsed >= cloudDelay) {
        visit.goal = elapsed < visitLimit && billingReady(S) ? "Subscribe" : "Unconfirmed";
        dirty = true;
      } else if (visit.goal === "Subscribe" && elapsed >= visitLimit) {
        visit.goal = "CheckPayment";
        dirty = true;
      } else if (visit.goal === "Confirming" && now >= visit.answerAt) {
        B.plan = visit.plan;
        B.visit = null;
        setStanding(B, "Active");
        if (billingReady(S)) ctx.showToast(`Cloud confirmed Alpha ${B.plan}`);
        dirty = true;
      }
    }
    if (S.account.signIn.resendCooldown > 0) {
      S.account.signIn.resendCooldown -= 1;
      dirty = true;
    }
    return dirty;
  },

  reply: (S, text, ctx) => {
    const cmd = text.trim().toLowerCase().replace(/[.!?]+$/, "");
    const sec = /^go to my (account|billing|ai|google) settings$/.exec(cmd)?.[1];
    if (sec) {
      const tab = sec === "account" ? "overview" : sec;
      S.account.tab = tab;
      S.assistantDetent = "Bar";
      ctx.navTo("Settings", { settingsPage: "Account", accountTab: tab });
      return `Opened ${sec === "ai" ? "AI" : sec[0].toUpperCase() + sec.slice(1)} settings.`;
    }
    if (cmd === "what account am i signed in with to alpha") {
      return S.account.signedIn && S.scenario !== "signed-out"
        ? `You're signed in to Alpha as ${S.account.email}.`
        : "You're signed out of Alpha.";
    }
    if (cmd === "how much battery do i have left") {
      return `Battery is at ${S.sys.battery.pct}%.`;
    }
    const voice = /^change the ai voice to use (local|cloud) voice$/.exec(cmd)?.[1];
    if (voice) {
      S.account.ai.voiceMode = voice;
      return voice === "cloud" && !S.account.signedIn
        ? "Cloud voice is selected. Sign in to Alpha to use it."
        : `${voice === "local" ? "On-Device (Paradee)" : "Alpha Cloud"} voice is selected.`;
    }
    const mode = /^change the display to (light|dark|system) mode$/.exec(cmd)?.[1];
    if (mode) {
      S.sys.display.appearance = mode;
      S.themePack = mode === "dark" ? "ink-dark" : "crisp-light";
      return `Alpha is set to ${mode} mode.`;
    }
    const sz = /^make the text size (bigger|smaller)$/.exec(cmd)?.[1];
    if (sz) {
      const labels = P.TEXT_SIZES.map((x) => x.label);
      const cur = labels.indexOf(S.textSize);
      const next = Math.min(labels.length - 1, Math.max(0, cur + (sz === "bigger" ? 1 : -1)));
      if (next === cur) return `Text is already at the ${sz === "bigger" ? "largest" : "smallest"} size.`;
      S.textSize = labels[next];
      return `Alpha text size is now ${S.textSize}.`;
    }
    const vol = /^(lower|raise|mute|unmute) the (sound|ring|alarm) volume$/.exec(cmd);
    if (vol) {
      const stream = vol[2] === "sound" ? "media" : vol[2];
      const v = S.sys.sound[stream];
      if (vol[1] === "mute") { v.restore = v.level || 1; v.level = 0; }
      else if (vol[1] === "unmute") { v.level = v.level || v.restore || 1; }
      else { v.level = Math.min(v.max, Math.max(0, v.level + (vol[1] === "raise" ? 1 : -1))); }
      const pct = Math.round((v.level / v.max) * 100);
      return v.level > 0 ? `${stream[0].toUpperCase() + stream.slice(1)} volume is ${pct}%.` : `${stream[0].toUpperCase() + stream.slice(1)} volume is muted.`;
    }
    return undefined;
  },

  inputs: {
    "acct-signin-address": (S, el) => { S.account.signIn.address = el.value; return false; },
    "acct-signin-code": (S, el) => { S.account.signIn.code = el.value; return false; },
    "acct-signin-second": (S, el) => { S.account.signIn.secondCode = el.value; return false; },
    "acct-stepup-code": (S, el) => { S.account.billing.stepUpCode = el.value; return false; },
    "acct-gift-code": (S, el) => editCode(S, el, "gift"),
    "acct-friend-code": (S, el) => editCode(S, el, "friend"),
    "acct-key-draft": (S, el) => { const k = el.dataset.key; if (S.account.ai.keys[k]) S.account.ai.keys[k].draft = el.value.trim() ? "••••••••" : ""; return false; },
    "sys-wifi-pass": (S, el) => { S.sys.network.joinPass = el.value; return false; },
    "sys-pw-query": (S, el) => { S.sys.passwords.query = el.value; },
    "sys-pw-draft": (S, el) => { const f = el.dataset.field; if (f) S.sys.passwords.draft[f] = el.value; return false; },
    "sys-lic-query": (S, el) => { S.sys.licenses.query = el.value; },
  },

  actions: {
    "nav-account": (S, _el, ctx) => { ctx.navTo("Settings", { settingsPage: "Account" }); },
    "acct-sheet-open": (S) => { S.account.sheetOpen = true; },
    "acct-sheet-close": (S) => {
      discardKeyDrafts(S.account.ai);
      closeBillingReview(S.account.billing);
      S.account.sheetOpen = false;
    },

    "os-smooth": (S, _el, ctx) => {
      if (S.scenario === "display-60") return;
      if (S.scenario === "display-access") return ctx.showToast("Allow Modify system settings to adjust display refresh rate.");
      if (S.scenario === "device-unconfirmed") return ctx.showToast("Could not confirm the display refresh rate.");
      S.sys.display.peakHz = S.sys.display.peakHz >= 90 ? 60 : 90;
    },
    "os-reboot": (S, el, ctx) => {
      const hours = Number(el.dataset.hours);
      if (!rebootChoices.includes(hours)) return;
      if (S.scenario === "device-unconfirmed" && S.sys.privacy.rebootHours !== hours) {
        return ctx.showToast("Could not confirm the saved reboot preference.");
      }
      S.sys.privacy.rebootHours = hours;
    },
    "os-pii": (S, el) => {
      const { owner, offline, saved } = localPiiState(S);
      if (owner && (offline || !saved?.pending)) {
        S.sys.privacy.localPii.set(owner, { enabled: el.dataset.on === "true", pending: true });
      }
    },
    "os-bundles": (S) => { S.sys.smartBundles = S.sys.smartBundles === false; },
    "os-preview": (S, el) => { S.sys.preview = el.dataset.mode; },
    "os-cancel": (S) => { S.sys.preview = null; },
    "os-status": (S) => { S.sys.statusChecked = true; },
    "sys-page": (S, el) => {
      closeBillingReview(S.account.billing);
      forgetCarrier(S);
      S.sys.page = el.dataset.page || "Top";
      S.sys.statusChecked = false;
      S.sys.preview = null;
    },
    "sys-back": (S) => {
      closeBillingReview(S.account.billing);
      S.sys.page = settingsParent(S);
    },
    "sys-open-google": (S) => { S.sys.page = "Account"; S.account.tab = "google"; },

    "sys-carrier-read": (S, _el, ctx) => askCarrier(S, ctx, false),
    "sys-carrier-eid": (S, _el, ctx) => askCarrier(S, ctx, true),
    "sys-carrier-copy": (S, el, ctx) => {
      if (el.isConnected && carrierIds(S).some(([name]) => name === el.dataset.field)) ctx.showToast("Copied");
    },
    "sys-carrier-settings": (S, _el, ctx) => {
      forgetCarrier(S);
      ctx.showToast("Opened Android settings");
    },
    "sys-display-appearance": (S, el) => {
      const m = el.dataset.mode || "light";
      S.sys.display.appearance = m;
      S.themePack = m === "dark" ? "ink-dark" : "crisp-light";
    },
    "sys-brightness-step": (S) => { S.sys.display.brightness = S.sys.display.brightness >= 100 ? 30 : S.sys.display.brightness + 14; },
    "sys-toggle-legible": (S) => { S.sys.display.legibleText = !S.sys.display.legibleText; },

    "sys-notif-toggle": (S, el) => { const k = el.dataset.key; if (k) S.sys.notifications[k] = !S.sys.notifications[k]; },
    "sys-notif-channel": (S, el) => {
      const ch = S.sys.notifications.channels.find((c) => c.id === el.dataset.id);
      if (ch) ch.on = !ch.on;
    },
    "sys-vol-step": (S, el) => {
      const v = S.sys.sound[el.dataset.stream];
      if (!v) return;
      v.level = Math.min(v.max, Math.max(0, v.level + Number(el.dataset.dir || 0)));
    },
    "sys-battery-saver": (S) => { S.sys.battery.saver = !S.sys.battery.saver; },
    "sys-net-toggle": (S, el) => { const k = el.dataset.key; if (k) S.sys.network[k] = !S.sys.network[k]; },
    "sys-wifi-rescan": (S, _el, ctx) => {
      S.sys.network.scanning = true;
      ctx.render();
      setTimeout(() => { S.sys.network.scanning = false; ctx.showToast("Found 3 Wi-Fi networks"); }, 450);
      return false;
    },
    "sys-wifi-pick": (S, el, ctx) => {
      const w = S.sys.network.networks.find((n) => n.id === el.dataset.id);
      if (!w) return;
      if (w.security === "Open") {
        S.sys.network.networks.forEach((n) => { n.connected = n.id === w.id; });
        S.sys.network.joinId = null;
        ctx.showToast(`Connected to ${w.ssid}`);
      } else {
        S.sys.network.joinId = w.id;
        S.sys.network.joinPass = "";
      }
    },
    "sys-wifi-cancel": (S) => { S.sys.network.joinId = null; },
    "sys-wifi-connect": (S, _el, ctx) => {
      const w = S.sys.network.networks.find((n) => n.id === S.sys.network.joinId);
      if (w) {
        S.sys.network.networks.forEach((n) => { n.connected = n.id === w.id; });
        ctx.showToast(`Connected to ${w.ssid}`);
      }
      S.sys.network.joinId = null;
    },

    /* UpdateRows actions */
    "sys-field-update": (S, _el, ctx) => {
      if (S.sys.update.field !== "eligible") return;
      ctx.openConfirm({
        id: "system-updater-install",
        title: "Update System Updater?",
        confirmLabel: "Update",
        cancelLabel: "Cancel",
        onConfirm: () => { S.sys.update.field = "enabled"; },
      });
    },
    "sys-open-system-update": (_S, _el, ctx) => { ctx.showToast("Opened Android system update settings"); },
    "sys-update-toggle-auto": (S) => { S.sys.update.auto = !S.sys.update.auto; },
    "sys-update-allow": (S, _el, ctx) => { S.sys.update.permissionGranted = true; ctx.showToast("Automatic updates allowed"); },
    "sys-update-check": (S, _el, ctx) => {
      S.sys.update.status = "checking";
      ctx.render();
      setTimeout(() => {
        S.sys.update.status = S.scenario === "offline" ? "failed" : "available";
        ctx.render();
      }, 500);
      return false;
    },
    "sys-update-install": (S, _el, ctx) => {
      // Refuse if an unsaved draft exists (spec/app/update/page.md)
      if (S.inbox && S.inbox.composeOpen) {
        ctx.showToast("Finish your changes, then try updating again.");
        return;
      }
      S.sys.update.status = "downloading";
      S.updateHolding = true;
      ctx.showToast("Updating Alpha…");
    },
    "sys-ask-erase": (_S, _el, ctx) => {
      ctx.openConfirm({
        id: "settings-erase-dialog",
        title: "Erase all data?",
        description: "Removes local Alpha data, saved chats, and preferences from this phone.",
        confirmLabel: "Erase all data",
        cancelLabel: "Cancel",
        danger: true,
        onConfirm: () => { ctx.showToast("Local Alpha data erased"); },
      });
    },

    /* Privacy & Passwords actions */
    "sys-priv-ask": (S, el) => { const k = el.dataset.key; if (k) S.sys.privacy.askBefore[k] = !S.sys.privacy.askBefore[k]; },
    "sys-priv-toggle": (S, el) => { const k = el.dataset.key; if (k) S.sys.privacy[k] = !S.sys.privacy[k]; },
    "sys-priv-share": (S, el) => { const k = el.dataset.key; if (k) S.sys.privacy.shares[k] = !S.sys.privacy.shares[k]; },
    "sys-perm-cycle": (S, el) => {
      const perm = S.sys.privacy.permissions.find((x) => x.id === el.dataset.id);
      if (!perm) return;
      const order = ["Allowed", "While using", "Denied"];
      perm.status = order[(order.indexOf(perm.status) + 1) % order.length];
    },
    "sys-listener-toggle": (S) => { S.sys.privacy.listener.on = !S.sys.privacy.listener.on; S.sys.privacy.listener.paused = false; },
    "sys-listener-pause": (S) => { S.sys.privacy.listener.paused = !S.sys.privacy.listener.paused; },
    "sys-listener-off": (S) => { S.sys.privacy.listener.on = false; S.sys.privacy.listener.paused = false; },
    "sys-listener-dismiss": (S) => { S.sys.privacy.listener.warning = false; },
    "sys-ask-recover-prefs": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "privacy-recover-dialog",
        title: "Recover device settings?",
        description: "Rebuilds unreadable local preference records using safe defaults.",
        confirmLabel: "Recover",
        cancelLabel: "Cancel",
        onConfirm: () => { S.sys.privacy.devicePrefsFailed = false; ctx.showToast("Device settings recovered"); },
      });
    },

    "sys-pw-autofill": (S) => { S.sys.passwords.autofill = !S.sys.passwords.autofill; },
    "sys-pw-unlock": (S) => { S.sys.passwords.unlocked = true; },
    "sys-pw-lock": (S) => { S.sys.passwords.unlocked = false; S.sys.passwords.revealedId = null; },
    "sys-pw-open-add": (S) => { S.sys.passwords.adding = true; },
    "sys-pw-cancel-add": (S) => { S.sys.passwords.adding = false; },
    "sys-pw-save": (S, _el, ctx) => {
      const d = S.sys.passwords.draft;
      if (!d.site.trim() || !d.pass.trim()) { ctx.showToast("Enter website and password"); return; }
      S.sys.passwords.entries.unshift({ id: `pw-${Date.now()}`, site: d.site.trim(), user: d.user.trim() || "user", pass: d.pass.trim() });
      S.sys.passwords.draft = { site: "", user: "", pass: "" };
      S.sys.passwords.adding = false;
      ctx.showToast("Password saved");
    },
    "sys-pw-reveal": (S, el) => { S.sys.passwords.revealedId = S.sys.passwords.revealedId === el.dataset.id ? null : el.dataset.id; },
    "sys-pw-ask-delete": (S, el, ctx) => {
      const id = el.dataset.id;
      ctx.openConfirm({
        id: "pw-delete-dialog",
        title: "Delete password?",
        description: "Removes this entry from your vault.",
        confirmLabel: "Delete",
        cancelLabel: "Cancel",
        danger: true,
        onConfirm: () => { S.sys.passwords.entries = S.sys.passwords.entries.filter((e) => e.id !== id); ctx.showToast("Password deleted"); },
      });
    },

    /* Activity, Licenses & Problem Log */
    "sys-activity-new-chat": (S) => { S.assistantDetent = "Sheet"; },
    "sys-activity-open-history": (S) => { S.assistantDetent = "Sheet"; },
    "sys-act-decline": (S, el, ctx) => {
      S.sys.activity.actions = S.sys.activity.actions.filter((a) => a.id !== el.dataset.id);
      ctx.showToast("Action declined");
    },
    "sys-act-reconcile": (S, el) => {
      const a = S.sys.activity.actions.find((x) => x.id === el.dataset.id);
      if (a) a.reconciling = true;
    },
    "sys-act-reconcile-ans": (S, el, ctx) => {
      const a = S.sys.activity.actions.find((x) => x.id === el.dataset.id);
      if (a) {
        a.reconciling = false;
        a.status = "done";
        a.detail = el.dataset.ans === "yes" ? "Reconciled · confirmed completed" : "Reconciled · did not happen";
        ctx.showToast("Action reconciled");
      }
    },
    "sys-lic-open": (S, el) => { S.sys.licenses.openId = el.dataset.id; S.sys.page = "LicenseDetail"; },
    "sys-ask-clear-log": (S, _el, ctx) => {
      ctx.openConfirm({
        id: "problog-clear-dialog",
        title: "Clear problem log?",
        description: "Removes all diagnostic entries recorded on this device.",
        confirmLabel: "Clear log",
        cancelLabel: "Cancel",
        danger: true,
        onConfirm: () => { S.sys.problemLog.items = []; ctx.showToast("Problem log cleared"); },
      });
    },
    "sys-recover-store": (S, el, ctx) => {
      const item = S.sys.problemLog.items.find((i) => i.id === el.dataset.id);
      if (item) { item.brokenStore = false; item.message = "Store recovered cleanly"; ctx.showToast("Store recovered"); }
    },

    /* Account Tabs, Overview, Records */
    "acct-tab": (S, el) => {
      const tab = el.dataset.tab || "overview";
      if (tab !== S.account.tab) {
        discardKeyDrafts(S.account.ai);
        closeBillingReview(S.account.billing);
      }
      S.account.tab = tab;
    },
    "acct-dismiss-notice": (S) => { S.account.notice = null; },
    "acct-retry-session": (S) => { S.account.trouble = null; },
    "acct-ask-signout": (S, _el, ctx) => {
      const current = reviewOwner(S);
      if (!current || !S.account.signedIn) return;
      const email = S.account.email;
      ctx.openConfirm({
        id: "account-signout-dialog",
        title: "Sign out of Alpha?",
        description: `Sign out ${email} on this device? Listening and pending actions will stop.`,
        confirmLabel: "Sign out",
        cancelLabel: "Keep signed in",
        danger: true,
        onConfirm: () => {
          if (!current()) return;
          ctx.applyScenario("signed-out");
          ctx.navTo("Settings", { settingsPage: "Account" });
          ctx.showToast("Signed out");
        },
      });
    },
    "acct-agent-start": (S, el) => {
      if (!ownerDecision(S, el, "start")) return;
      S.account.records.agentReview = null;
      S.account.records.agentState = "Starting";
    },
    "acct-agent-retry-stop": (S, el) => {
      if (!ownerDecision(S, el, "retryStop")) return;
      const rec = S.account.records;
      const { stop, ownerStopped } = rec.agentReview;
      rec.agentReview = null;
      if (stop === "Erased") {
        rec.agentState = "Stopped";
        rec.count = 0;
      } else if (stop === "Cancelled" || ownerStopped) offerAgentDecision(S, null, true);
      else rec.agentState = "Starting";
    },
    "acct-ask-archive-records": (S, _el, ctx) => {
      const current = reviewOwner(S);
      const records = S.account.records;
      const count = records.count;
      const available = () => current?.() && canReviewKept(S) && S.account.records === records && records.count === count
        && S.view === "Settings" && S.sys.page === "Account" && S.account.tab === "overview"
        && S.assistantDetent === "Bar" && !S.shadeOpen && !S.confirmDialog && !S.sharePanel;
      if (!available()) return;
      ctx.openConfirm({
        id: "account-archive-records-dialog",
        title: "Archive kept records?",
        description: `The agent kept ${count} records. Archiving moves them aside on this phone so the agent can start again.`,
        confirmId: "acct-archive-confirm",
        confirmAttrs: { "data-story": 'spec/app/account/records.md, "Story: Restart after a failure that kept records"', "data-quint": "archive", "data-screen-observe-only": "" },
        confirmLabel: "Archive and restart",
        cancelLabel: "Close review",
        danger: true,
        onConfirm: () => {
          if (!available()) return;
          records.count = 0;
          records.agentState = "Starting";
          ctx.showToast("Kept records archived");
        },
      });
    },

    /* Account Billing */
    "acct-ask-switch-plan": (S, _el, ctx) => reviewPlanAction(S, ctx, "Switch"),
    "acct-ask-cancel-plan": (S, _el, ctx) => reviewPlanAction(S, ctx, S.account.billing.ending ? "Keep" : "Cancel"),
    "acct-plan-email": (S, el) => {
      const B = S.account.billing;
      if (!B.change || !B.stepUpOpen || !B.change.current() || B.change.id !== el.dataset.review || B.codeUntil) return;
      B.codeUntil = Date.now() + 600_000;
    },
    "acct-purchase-review": (S, el) => {
      const B = S.account.billing;
      const plan = el.dataset.plan;
      if (!canSubscribe(S) || B.purchaseReview || !["Plus", "Pro"].includes(plan)) return;
      B.purchaseReview = { id: String(++nextVisit), plan };
    },
    "acct-purchase-cancel": (S, el) => {
      const B = S.account.billing;
      if (billingReady(S) && B.purchaseReview?.id === el.dataset.review) B.purchaseReview = null;
    },
    "acct-purchase-stripe": (S, el) => {
      const B = S.account.billing;
      const review = B.purchaseReview;
      if (!canSubscribe(S) || !review || review.id !== el.dataset.review || review.plan !== el.dataset.plan) return;
      B.visit = { ...review, goal: "Opening", started: Date.now() };
      B.purchaseReview = null;
    },
    "acct-stripe-done": (S, el, ctx) => {
      const B = S.account.billing;
      if (!billingReady(S) || !B.visit || B.visit.id !== el.dataset.visit) return;
      if (B.visit.goal === "Subscribe") B.visit.goal = "CheckPayment";
      else if (B.visit.goal === "Pay" && B.visit.owner()) B.visit.goal = "FinishPayment";
      else if (B.visit.goal === "Portal") {
        B.visit = null;
        ctx.showToast("Plan checked");
      }
    },
    "acct-reopen-invoice": (S, el) => {
      const visit = S.account.billing.visit;
      if (!billingReady(S) || visit?.goal !== "FinishPayment" || !visit.owner() || visit.id !== el.dataset.visit) return;
      visit.goal = "Pay";
      visit.started = Date.now();
    },
    "acct-check-payment": (S, el) => {
      const B = S.account.billing;
      if (!billingReady(S) || !B.visit || B.visit.id !== el.dataset.visit) return;
      if (B.visit.goal === "FinishPayment" ? !B.visit.owner() : B.visit.goal !== "CheckPayment" || Date.now() >= B.visit.started + checkoutLife) return;
      B.visit.goal = "Confirming";
      B.visit.answerAt = Date.now() + cloudDelay;
    },
    "acct-stepup-open": (S, _el, ctx) => {
      const B = S.account.billing;
      if (!canManageBilling(S) || B.stepUpOpen) return;
      const now = Date.now();
      if (!billingVerified(B)) { B.stepUpOpen = true; return; }
      B.visit = { goal: "Portal", id: String(++nextVisit), started: now };
      ctx.showToast("Opened billing portal");
    },
    "acct-stepup-cancel": (S) => closeBillingReview(S.account.billing),
    "acct-stepup-confirm": (S, el, ctx) => {
      const B = S.account.billing;
      if (!B.stepUpOpen || !canManageBilling(S)) return;
      const change = B.change;
      if (change && (!change.current() || change.id !== el.dataset.review || !B.codeUntil)) return;
      if (change && Date.now() >= B.codeUntil) {
        B.codeUntil = 0;
        B.stepUpCode = "";
        return ctx.showToast("Code expired");
      }
      if (B.stepUpCode !== "123456") {
        B.stepUpCode = "";
        return ctx.showToast("Check the code and try again.");
      }
      closeBillingReview(B);
      B.verifiedUntil = Date.now() + freshSession;
      B.verifiedOwner = reviewOwner(S);
      if (change) reviewPlanAction(S, ctx, change.action);
      else ctx.showToast("Verified. Tap Manage billing to open Stripe.");
    },
    "acct-redeem-gift": (S, el, ctx) => previewCode(S, el, ctx, "gift"),
    "acct-apply-referral": (S, el, ctx) => previewCode(S, el, ctx, "friend"),
    "acct-read-referral": (S, el, ctx) => {
      const visit = codeVisit(S, el);
      if (!visit) return;
      if (visit.receipts.owner !== "alex@alphacompute.ai") return ctx.showToast("Referral unavailable");
      visit.shown = true;
    },
    "acct-code-refresh": (S, el) => {
      if (codeVisit(S, el)) S.account.billing.codeVisit = null;
    },
    "acct-code-check": (S, el, ctx) => {
      const visit = codeVisit(S, el);
      if (!visit?.receipts.unsettled) return;
      visit.receipts.unsettled = false;
      S.account.billing.codeVisit = null;
      ctx.showToast("Sample plan checked. Code outcome still unknown.");
    },

    /* Account AI & Models & Keys */
    "acct-ai-mode": (S, el, ctx) => reviewProvider(S, el.dataset.mode, ctx),
    "acct-voice-mode": (S, el) => { S.account.ai.voiceMode = el.dataset.mode || "cloud"; },
    "acct-model-download": (S, el, ctx) => {
      const m = S.account.ai.models.find((x) => x.id === el.dataset.id);
      if (!m || m.status !== "available" || !parentInstalled(S.account.ai, m) || m.badges.includes("Needs more RAM")) return;
      const attempt = m.attempt = (m.attempt || 0) + 1;
      m.status = "downloading";
      m.progress = 45;
      ctx.render();
      setTimeout(() => {
        if (m.attempt === attempt && m.status === "downloading" && S.account.ai.models.includes(m)) { m.status = "ready"; m.progress = 100; ctx.showToast(`${m.name} ready`); }
      }, 650);
      return false;
    },
    "acct-model-cancel": (S, el) => {
      const m = S.account.ai.models.find((x) => x.id === el.dataset.id);
      if (m?.status === "downloading") m.status = "available";
    },
    "acct-model-activate": (S, el, ctx) => {
      const target = S.account.ai.models.find(m => m.id === el.dataset.id);
      if (!canActivateModel(target)) return;
      S.account.ai.modelMode = "local";
      S.account.ai.models.forEach((m) => {
        if (m.status === "active") m.status = "ready";
        if (m.id === el.dataset.id) m.status = "active";
      });
      S.account.ai.activeModelId = el.dataset.id;
      ctx.showToast("Model activated");
    },
    "acct-model-unload": (S, el) => {
      const m = S.account.ai.models.find((x) => x.id === el.dataset.id);
      if (m?.status !== "active") return;
      m.status = "ready";
      S.account.ai.activeModelId = null;
    },
    "acct-model-ask-delete": (S, el, ctx) => {
      const id = el.dataset.id;
      const m = S.account.ai.models.find((x) => x.id === id);
      const child = S.account.ai.models.find(x => x.parentModelId === id);
      if (child?.status === "downloading") return;
      ctx.openConfirm({
        id: "ai-model-delete-dialog",
        title: `Delete ${m ? m.name : "model"}?`,
        description: child?.progress ? `Also removes ${child.name}.` : "Frees local storage on this phone. You can download it again later.",
        confirmLabel: "Delete",
        cancelLabel: "Keep",
        danger: true,
        onConfirm: () => {
          if (m?.status !== "ready" || !S.account.ai.models.includes(m)) return;
          if (child) { child.status = "available"; child.progress = 0; }
          m.status = "available";
          m.progress = 0;
          if (S.account.ai.activeModelId === id) S.account.ai.activeModelId = null;
          ctx.showToast("Model deleted");
        },
      });
    },
    "acct-key-edit": (S, el) => {
      const k = el.dataset.key;
      const slot = S.account.ai.keys[k];
      if (slot) S.account.ai.keys[k] = { saved: slot.saved, editing: !slot.editing, draft: "" };
    },
    "acct-key-remove": (S, el, ctx) => {
      const k = el.dataset.key;
      if (S.account.ai.keys[k]) {
        S.account.ai.keys[k] = { saved: false, editing: false, draft: "" };
        ctx.showToast("Key removed");
      }
    },
    "acct-key-save": (S, el, ctx) => reviewCheckedKey(S, el.dataset.key, ctx),
    "acct-key-save-only": (S) => S.confirmDialog?.onSaveOnly?.(),

    /* Account Google */
    "acct-google-connect": (S) => {
      S.account.google.waitingBrowser = true;
      S.account.google.pendingScope = "mail";
    },
    "acct-google-connect-drive-read": (S) => {
      S.account.google.waitingBrowser = true;
      S.account.google.pendingScope = "drive-read";
    },
    "acct-google-connect-drive-write": (S) => {
      S.account.google.waitingBrowser = true;
      S.account.google.pendingScope = "drive-write";
    },
    "acct-google-check": (S, _el, ctx) => {
      const scope = S.account.google.pendingScope || "mail";
      S.account.google.waitingBrowser = false;
      S.account.google.pendingScope = null;
      if (!S.account.google.accounts.length) {
        const rights = scope === "drive-write" ? "Drive" : scope === "drive-read" ? "Drive (read-only)" : "Read · Modify · Send";
        S.account.google.accounts.push({ id: "g1", email: "alex@alphacompute.ai", rights });
      } else if (scope === "drive-write") {
        S.account.google.accounts[0].rights = "Read · Modify · Send · Drive";
      } else if (scope === "drive-read" && !S.account.google.accounts[0].rights.includes("Drive")) {
        S.account.google.accounts[0].rights = `${S.account.google.accounts[0].rights} · Drive (read-only)`;
      }
      ctx.showToast("Google account connected");
    },
    "acct-google-ask-disconnect": (S, el, ctx) => {
      const id = el.dataset.id;
      ctx.openConfirm({
        id: "google-disconnect-dialog",
        title: "Disconnect Google account?",
        description: "Pauses Calendar sync & clears cached mail.",
        confirmLabel: "Disconnect",
        cancelLabel: "Keep connected",
        danger: true,
        onConfirm: () => {
          S.account.google.accounts = S.account.google.accounts.filter((a) => a.id !== id);
          ctx.showToast("Google account disconnected");
        },
      });
    },
    "acct-google-toggle": (S, el) => { const k = el.dataset.key; if (k) S.account.google[k] = !S.account.google[k]; },

    /* Sign-In Flow */
    "acct-signin-begin": (S) => {
      closeBillingReview(S.account.billing);
      S.account.signIn = { step: "Choose", method: "Email", address: S.account.email, code: "", resendCooldown: 0, expired: false, secondKind: "Authenticator", secondCode: "", trouble: null };
    },
    "acct-signin-back": (S) => {
      const st = S.account.signIn.step;
      S.account.signIn.step = st === "Second" ? "Code" : st === "Code" || st === "Browser" ? "Choose" : "Closed";
      S.account.signIn.trouble = null;
    },
    "acct-signin-method": (S, el) => { S.account.signIn.method = el.dataset.method || "Email"; },
    "acct-signin-send": (S) => {
      S.account.signIn.step = "Code";
      S.account.signIn.resendCooldown = 30;
      S.account.signIn.expired = false;
      S.account.signIn.trouble = null;
    },
    "acct-signin-resend": (S, _el, ctx) => {
      S.account.signIn.resendCooldown = 30;
      S.account.signIn.expired = false;
      ctx.showToast("Code resent");
    },
    "acct-signin-sim-expired": (S) => { S.account.signIn.expired = true; },
    "acct-signin-google": (S) => { S.account.signIn.step = "Browser"; },
    "acct-signin-verify": (S) => { S.account.signIn.step = "Second"; S.account.signIn.trouble = null; },
    "acct-signin-second-kind": (S, el) => { S.account.signIn.secondKind = el.dataset.kind || "Authenticator"; },
    "acct-signin-complete": (S, _el, ctx) => {
      S.account.signIn.step = "Closed";
      S.account.records.agentReview = null;
      S.account.records.exhausting = false;
      S.account.records.agentState = "Starting";
      S.account.signedIn = true;
      S.account.notice = null;
      S.account.sheetOpen = false;
      if (["signed-out", "signed-out-local", "agent-local"].includes(S.scenario)) S.scenario = "happy";
      ctx.showToast("Signed in to Alpha");
    },
  },
});
})();
