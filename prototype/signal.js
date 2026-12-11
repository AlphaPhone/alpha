(() => {
const P = (window.AlphaProto = window.AlphaProto || {});
const { alphaMark, icon, signalQrSvg, ui } = P;
const esc = ui ? ui.esc : (s) =>
  String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));

const TIMER_OPTIONS = [
  [0, "Off"],
  [30, "30 seconds"],
  [300, "5 minutes"],
  [3600, "1 hour"],
  [86400, "24 hours"],
  [604800, "1 week"],
  [2419200, "4 weeks"],
];

const DEFAULT_SIGNAL_CONTACTS = [
  { id: "ct1", name: "Daniel Park", initials: "DP", phones: ["+1 (415) 555-0194"] },
  { id: "ct2", name: "Elena Rostova", initials: "ER", phones: ["+1 (415) 555-0148"] },
  { id: "ct3", name: "Marcus Vance", initials: "MV", phones: ["+1 (650) 555-0122"] },
  { id: "ct4", name: "Maya Chen", initials: "MC", phones: ["+1 (415) 555-0183"] },
];

function createInitialSignalState() {
  return {
    stage: "authenticated", // onboarding | register | link-secondary | migrate | authenticated
    accountMode: "primary", // primary | linked
    profile: {
      name: "Alex Rivera",
      initials: "AR",
      phone: "+1 (415) 555-0199",
      username: "alex.42",
      deviceId: 1,
      aci: "7f4e9b21-4c8d-41a0-a319-10c2e8a4d501",
    },
    reg: {
      step: 1, // 1 phone, 2 captcha, 3 code, 4 profile+pin
      phone: "+14155550199",
      transport: "sms", // sms | voice
      requireCaptcha: true,
      captchaToken: "",
      code: "",
      resendSec: 42,
      displayName: "Alex Rivera",
      pin: "",
      pinConfirm: "",
      regLock: true,
      error: null,
    },
    linkSecondary: {
      substep: "qr", // qr | naming
      nonce: 1,
      uri: "sgnl://linkdevice?uuid=8d4c2a19-6f3b-42e1-b9a0-3c7f1e8b4d22&pub_key=BXi7K2q9vL3nR8pT4wM1cF6yH5jD0sA2eG9uQ3zV7xN4",
      expiresSec: 294,
      deviceName: "Alpha Phone",
      error: null,
    },
    migrate: {
      tab: "pin", // pin | transfer | backup
      phone: "+14155550199",
      pin: "",
      pinTriesLeft: 10,
      pinError: null,
      pinLocked: false,
      transferStep: "qr", // qr | sas
      sasCode: "482 917",
      transferUri: "sgnl://transfer?session=tr-9941&sas_hash=482917a1",
      transferError: null,
      backupFile: "signal-2026-12-01.backup",
      backupSize: "48.2 MB",
      backupPassphrase: "",
      backupError: null,
    },
    filter: "all", // all | unread | groups | requests | archived
    searchOpen: false,
    searchQuery: "",
    overflowOpen: false,
    activeChatId: null,
    inChatSearchOpen: false,
    inChatSearchQuery: "",
    composerMode: "chat", // chat | alpha
    composerText: "",
    replyToMsgId: null,
    editingMsgId: null,
    stagedDraft: null, // { chatId, text, proposalId }
    actionMsgId: null,
    deleteConfirm: null, // { chatId, msgId, forEveryone }
    sheet: null, // new-chat | new-group | chat-info | safety-number | linked-devices | settings | attach | disappearing
    alphaPanelOpen: false,
    alphaDraft: "",
    alphaMessages: [
      {
        id: "sa-1",
        role: "assistant",
        text: "Signal is connected as Primary Device. You have 3 unread messages and 1 message request. I staged a reply to Maya Chen for your approval.",
        proposalId: "sp-1",
      },
    ],
    proposals: [
      {
        id: "sp-1",
        revision: 1,
        kind: "send",
        chatId: "sig-maya",
        chatTitle: "Maya Chen",
        title: "Reply to Maya Chen",
        text: "Thursday 2:00 PM in Studio B works — I'll bring unit #14.",
        status: "pending", // pending | approved | declined
      },
    ],
    devices: [
      { id: 1, name: "Alpha Phone", kind: "primary", lastSeen: "Active now", created: "Nov 12, 2026" },
      { id: 2, name: "MacBook Pro · Desktop", kind: "linked", lastSeen: "Today · 9:14 AM", created: "Nov 18, 2026" },
      { id: 3, name: "iPad mini", kind: "linked", lastSeen: "Yesterday", created: "Nov 24, 2026" },
    ],
    companionLink: {
      uri: "",
      fingerprint: null,
      reviewOpen: false,
      error: null,
    },
    unlinkConfirmId: null,
    signOutConfirm: false,
    newChatQuery: "",
    newGroupDraft: {
      name: "",
      members: ["Maya Chen", "Elena Rostova"],
      timer: 86400,
    },
    settings: {
      readReceipts: true,
      typingIndicators: true,
      sealedSender: true,
      defaultTimer: 0,
      pinEnabled: true,
      regLock: true,
      agentPolicy: "proposal-only", // proposal-only | auto-allowlist
      autoChats: ["sig-note", "sig-maya"],
      undoWindowSec: 5,
    },
    chats: [
      {
        id: "sig-note",
        kind: "note",
        title: "Note to Self",
        initials: "AR",
        phone: "+1 (415) 555-0199",
        pinned: true,
        muted: false,
        archived: false,
        requestState: "accepted",
        safetyState: "verified",
        safetyNumber: "19482 77310 55291 04827 33918 66204 81739 40512 92841 63057 21948 77503",
        disappearingSec: 0,
        unread: 0,
        typing: false,
        lastTime: "8:05 AM",
        messages: [
          { id: "sn-1", from: "me", senderName: "You", text: "Flight UA 524 confirmation: H8K2LM · Gate F14", time: "Yesterday", status: "read", reactions: ["✈️"] },
          { id: "sn-2", from: "me", senderName: "You", text: "Bring 65W charger + thermal probe to Studio B", time: "8:05 AM", status: "read", attachment: { name: "studio-b-checklist.pdf", size: "420 KB" } },
        ],
      },
      {
        id: "sig-maya",
        kind: "direct",
        title: "Maya Chen",
        initials: "MC",
        phone: "+1 (415) 555-0183",
        pinned: true,
        muted: false,
        archived: false,
        requestState: "accepted",
        safetyState: "verified",
        safetyNumber: "48291 03948 11827 65042 99184 20375 61829 44012 73915 88204 51639 02741",
        disappearingSec: 86400,
        unread: 2,
        typing: true,
        lastTime: "9:46 AM",
        messages: [
          { id: "sm-1", from: "them", senderName: "Maya Chen", text: "Morning! Pilot units cleared thermal soak overnight.", time: "9:38 AM", status: "read" },
          { id: "sm-2", from: "me", senderName: "You", text: "Awesome — did unit #14 hold under 39°C?", time: "9:40 AM", status: "read", edited: true },
          { id: "sm-3", from: "them", senderName: "Maya Chen", text: "Peaked at 37.8°C. Attached the bench sheet.", time: "9:44 AM", status: "read", quote: { sender: "You", text: "Awesome — did unit #14 hold under 39°C?" }, attachment: { name: "thermal-bench-v4.pdf", size: "2.4 MB" }, reactions: ["🔥", "👍"] },
          { id: "sm-4", from: "them", senderName: "Maya Chen", text: "Can we lock Thursday 2:00 PM in Studio B for the hardware demo?", time: "9:46 AM", status: "read" },
        ],
      },
      {
        id: "sig-group-hw",
        kind: "group",
        title: "Alpha Hardware Pilot",
        initials: "AH",
        members: [
          { name: "Alex Rivera (You)", role: "Admin" },
          { name: "Maya Chen", role: "Admin" },
          { name: "Elena Rostova", role: "Member" },
          { name: "Marcus Vance", role: "Member" },
          { name: "Daniel Park", role: "Member" },
        ],
        isAdmin: true,
        pinned: true,
        muted: false,
        archived: false,
        requestState: "accepted",
        safetyState: "verified",
        safetyNumber: "81726 39405 11298 47563 20914 88372 56109 34827 90123 45678 19283 74650",
        disappearingSec: 604800,
        unread: 1,
        typing: false,
        lastTime: "9:22 AM",
        messages: [
          { id: "sg-1", from: "them", senderName: "Marcus Vance", text: "Build 412 OTA signature verified on Pixel + Alpha PVT.", time: "9:10 AM", status: "read", reactions: ["✅"] },
          { id: "sg-2", from: "me", senderName: "You", text: "Shipping carrier bundle checklist right after Design Review.", time: "9:15 AM", status: "delivered" },
          { id: "sg-3", from: "them", senderName: "Elena Rostova", text: "FYI I switched to my new Alpha test handset — safety number reset.", time: "9:22 AM", status: "read" },
        ],
      },
      {
        id: "sig-elena",
        kind: "direct",
        title: "Elena Rostova",
        initials: "ER",
        phone: "+1 (415) 555-0148",
        pinned: false,
        muted: false,
        archived: false,
        requestState: "accepted",
        safetyState: "changed",
        safetyNumber: "92041 58372 64910 38275 19402 77581 30492 61847 25903 84176 50291 63847",
        disappearingSec: 0,
        unread: 0,
        typing: false,
        lastTime: "8:54 AM",
        messages: [
          { id: "se-1", from: "them", senderName: "Elena Rostova", text: "Just moved Signal over to PVT handset #09.", time: "8:52 AM", status: "read" },
          { id: "se-2", from: "them", senderName: "Elena Rostova", text: "Let me know once you verify my new safety number.", time: "8:54 AM", status: "read" },
        ],
      },
      {
        id: "sig-daniel",
        kind: "direct",
        title: "Daniel Park",
        initials: "DP",
        phone: "+1 (415) 555-0194",
        pinned: false,
        muted: true,
        archived: false,
        requestState: "accepted",
        safetyState: "unverified",
        safetyNumber: "30581 94726 18293 40596 71829 30485 61928 47362 50194 82736 19485 62037",
        disappearingSec: 0,
        unread: 0,
        typing: false,
        lastTime: "Yesterday",
        messages: [
          { id: "sd-1", from: "them", senderName: "Daniel Park", text: "Denton display optical metrics look clean at 150% scale.", time: "Yesterday", status: "read" },
          { id: "sd-2", from: "me", senderName: "You", text: "Perfect, pulling them into the Signal build today.", time: "Yesterday", status: "sent" },
        ],
      },
      {
        id: "sig-req-sam",
        kind: "direct",
        title: "Samira Patel",
        initials: "SP",
        phone: "+1 (650) 555-0177",
        pinned: false,
        muted: false,
        archived: false,
        requestState: "pending",
        safetyState: "unverified",
        safetyNumber: "61920 48371 92048 57162 83940 12847 59301 64829 73018 49265 18394 72051",
        disappearingSec: 0,
        unread: 1,
        typing: false,
        lastTime: "9:12 AM",
        messages: [
          { id: "sr-1", from: "them", senderName: "Samira Patel", text: "Hi Alex — Elena shared your Signal for the Shenzhen CNC pilot quote. Mind if I send the revised tolerances?", time: "9:12 AM", status: "delivered" },
        ],
      },
      {
        id: "sig-archived-ops",
        kind: "group",
        title: "Carrier Certification",
        initials: "CC",
        members: [
          { name: "Alex Rivera (You)", role: "Admin" },
          { name: "Marcus Vance", role: "Member" },
          { name: "Priya Nair", role: "Member" },
        ],
        isAdmin: true,
        pinned: false,
        muted: true,
        archived: true,
        requestState: "accepted",
        safetyState: "verified",
        safetyNumber: "55102 84937 26104 93857 12049 68372 41905 82736 19402 58371 64920 38174",
        disappearingSec: 0,
        unread: 0,
        typing: false,
        lastTime: "Nov 28",
        messages: [
          { id: "sa-arch-1", from: "them", senderName: "Priya Nair", text: "PTCRB lab sign-off completed and archived.", time: "Nov 28", status: "read" },
        ],
      },
    ],
  };
}

function fmtTimerShort(sec) {
  if (!sec) return "";
  if (sec < 60) return `${sec}s`;
  if (sec < 3600) return `${Math.round(sec / 60)}m`;
  if (sec < 86400) return `${Math.round(sec / 3600)}h`;
  if (sec < 604800) return `${Math.round(sec / 86400)}d`;
  return `${Math.round(sec / 604800)}w`;
}

function fmtCountdown(sec) {
  const s = Math.max(0, Number(sec) || 0);
  const m = Math.floor(s / 60);
  const r = s % 60;
  return `${m}:${String(r).padStart(2, "0")}`;
}

function getActiveChat(sig) {
  return sig.activeChatId ? sig.chats.find((c) => c.id === sig.activeChatId) || null : null;
}

function isSignalSensitive(sig) {
  return (
    sig.stage !== "authenticated" ||
    sig.sheet === "safety-number" ||
    sig.companionLink.reviewOpen
  );
}

function syncSignalBadge(S) {
  if (!S.badges || !S.signal) return;
  if (S.signal.stage === "authenticated" && S.scenario !== "empty" && S.scenario !== "signed-out") {
    const unread = S.signal.chats
      .filter((c) => !c.archived && !c.muted && c.requestState === "accepted")
      .reduce((sum, c) => sum + (c.unread || 0), 0);
    S.badges.Signal = unread > 0 ? { count: unread, said: `${unread} unread` } : null;
  } else {
    S.badges.Signal = null;
  }
}

function renderTick(status) {
  if (status === "sent") {
    return `<span class="sig-tick" aria-label="Sent">${icon("check", "sig-tick")}</span>`;
  }
  if (status === "delivered") {
    return `<span class="sig-tick" aria-label="Delivered">${icon("checkCheck", "sig-tick")}</span>`;
  }
  if (status === "read") {
    return `<span class="sig-tick sig-tick-read" aria-label="Read">${icon("checkCheck", "sig-tick")}</span>`;
  }
  return "";
}

function renderProposalCard(proposal, opts = {}) {
  const compact = Boolean(opts.compact);
  const settled = proposal.status !== "pending";
  const actionLabel =
    proposal.kind === "timer"
      ? "Apply timer"
      : proposal.kind === "link-device"
        ? "Open review"
        : compact || proposal.kind === "screen-draft" ? "Approve" : "Approve & Send";
  return `<div class="sig-proposal-card" data-proto-id="${esc(opts.protoId || `signal-proposal-${proposal.id}`)}" style="${compact ? "margin:8px 0 0" : ""}">
    <div class="sig-proposal-eyebrow">
      <span style="display:inline-flex;align-items:center;gap:5px">${icon("sparkles", "ico-sm")} Alpha proposal · ${esc(proposal.title)}</span>
      ${settled ? `<span class="sig-badge-pill ${proposal.status === "approved" ? "ok" : ""}">${esc(proposal.status === "approved" ? "Approved" : "Declined")}</span>` : `<span class="sig-badge-pill">Pending</span>`}
    </div>
    <div class="sig-proposal-body">${esc(proposal.text)}</div>
    ${settled
      ? ""
      : `<div class="sig-proposal-actions">
          <button type="button" class="btn btn-primary" data-act="sig-proposal-approve" data-id="${esc(proposal.id)}" data-proto-id="signal-proposal-approve-${esc(proposal.id)}">${esc(actionLabel)}</button>
          ${proposal.kind === "send" ? `<button type="button" class="btn btn-secondary" data-act="sig-proposal-edit" data-id="${esc(proposal.id)}" data-proto-id="signal-proposal-edit-${esc(proposal.id)}">Edit</button>` : ""}
          <button type="button" class="btn btn-ghost" data-act="sig-proposal-decline" data-id="${esc(proposal.id)}" data-proto-id="signal-proposal-decline-${esc(proposal.id)}">Decline</button>
        </div>`}
  </div>`;
}

// ── 1. Onboarding Hub ────────────────────────────────────────────────────────
function renderOnboarding() {
  return `<div class="sig-shell" data-proto-id="signal-onboarding" data-alpha-sensitive="true">
    <header class="sig-header sig-header-bare">
      <button type="button" class="icon-btn" data-act="back" aria-label="Back to Home" data-proto-id="signal-onboarding-back">${icon("chevronLeft")}</button>
      <span style="flex:1"></span>
      <button type="button" class="btn btn-sm btn-ghost" data-act="sig-jump-demo" data-proto-id="signal-onboarding-demo-jump">Demo chats</button>
    </header>
    <div class="sig-onboard-wrap">
      <div style="display:flex;flex-direction:column;gap:14px;padding-top:18px">
        <span class="sig-mark-hero" aria-hidden="true">${icon("signal", "ico-lg")}</span>
        <h1 class="display-font" style="margin:0;font-size:2.35rem;line-height:1.06">Signal</h1>
        <p style="margin:0;font-size:15px;line-height:1.5;color:var(--muted-foreground)">Private end-to-end encrypted messaging with Alpha on-device assistance.</p>
        <div style="display:flex;gap:8px;flex-wrap:wrap;padding-top:4px">
          <span class="sig-badge-pill">${icon("lock", "ico-sm")} PQXDH</span>
          <span class="sig-badge-pill">${icon("shieldCheck", "ico-sm")} Safety numbers</span>
          <span class="sig-badge-pill">${icon("sparkles", "ico-sm")} Ask Alpha</span>
        </div>
      </div>
      <div style="display:flex;flex-direction:column;gap:10px">
        <button type="button" class="btn btn-primary btn-full" data-act="sig-start-register" data-proto-id="signal-onboarding-create">${icon("smartphone", "ico-sm")} Create new account</button>
        <button type="button" class="btn btn-secondary btn-full" data-act="sig-start-link" data-proto-id="signal-onboarding-link">${icon("qrCode", "ico-sm")} Link existing account</button>
        <button type="button" class="btn btn-outline btn-full" data-act="sig-start-migrate" data-proto-id="signal-onboarding-migrate">${icon("transfer", "ico-sm")} Transfer or restore account</button>
      </div>
    </div>
  </div>`;
}

// ── 2. Create New Account Wizard ─────────────────────────────────────────────
function renderRegister(S) {
  const reg = S.signal.reg;
  const totalSteps = 4;
  let stepBody = "";

  if (reg.step === 1) {
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-phone">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Phone number</h2>
      <input class="field mono" type="tel" placeholder="+14155550199" value="${esc(reg.phone)}" data-input="sig-reg-phone" data-proto-id="signal-reg-phone-input" aria-label="Phone number E.164" />
      <div class="tabs-list" role="tablist" aria-label="Verification method" data-proto-id="signal-reg-transport">
        <button type="button" class="tab-trigger ${reg.transport === "sms" ? "active" : ""}" data-act="sig-reg-transport" data-val="sms">SMS code</button>
        <button type="button" class="tab-trigger ${reg.transport === "voice" ? "active" : ""}" data-act="sig-reg-transport" data-val="voice">Voice call</button>
      </div>
      <div class="list-group">
        <div class="list-row">
          <span class="list-row-body"><span class="list-row-title">CAPTCHA challenge step</span><span class="list-row-sub">Preview manual signalcaptcha:// handoff</span></span>
          <button type="button" class="sig-switch" role="switch" aria-checked="${reg.requireCaptcha}" aria-label="Simulate CAPTCHA challenge" data-act="sig-reg-toggle-captcha" data-proto-id="signal-reg-captcha-toggle"></button>
        </div>
      </div>
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" data-act="sig-reg-next-1" data-proto-id="signal-reg-phone-submit">Continue</button>
    </div>`;
  } else if (reg.step === 2) {
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-captcha">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Verify humanity</h2>
      <div class="card" style="display:flex;flex-direction:column;gap:10px">
        <div style="display:flex;align-items:center;gap:10px">
          <span class="list-row-icon">${icon("shield", "ico-sm")}</span>
          <div style="min-width:0">
            <div style="font-size:14px;font-weight:600">Signal CAPTCHA handoff</div>
            <div style="font-size:12.5px;color:var(--muted-foreground)">Complete in browser, then paste returned token.</div>
          </div>
        </div>
        <button type="button" class="btn btn-secondary btn-full" data-act="sig-reg-open-captcha" data-proto-id="signal-reg-open-captcha">${icon("external", "ico-sm")} Open Signal CAPTCHA</button>
      </div>
      <input class="field mono" placeholder="signalcaptcha://signal-hcaptcha..." value="${esc(reg.captchaToken)}" data-input="sig-reg-captcha" data-proto-id="signal-reg-captcha-input" aria-label="Signal CAPTCHA token" />
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-reg-fill-captcha" data-proto-id="signal-reg-fill-captcha">Paste sample</button>
        <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-reg-next-2" data-proto-id="signal-reg-captcha-submit">Continue</button>
      </div>
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
    </div>`;
  } else if (reg.step === 3) {
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-verify">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Verification code</h2>
      <div style="font-size:14px;color:var(--muted-foreground)">Sent via ${reg.transport === "voice" ? "voice call" : "SMS"} to <span class="mono">${esc(reg.phone)}</span></div>
      <input class="field sig-otp-input" maxlength="6" inputmode="numeric" placeholder="000000" value="${esc(reg.code)}" data-input="sig-reg-code" data-proto-id="signal-reg-code-input" aria-label="6-digit verification code" />
      <div style="display:flex;justify-content:space-between;align-items:center;gap:8px">
        <button type="button" class="btn btn-sm btn-ghost" ${reg.resendSec > 0 ? "disabled" : ""} data-act="sig-reg-resend" data-proto-id="signal-reg-resend">${reg.resendSec > 0 ? `Resend in ${reg.resendSec}s` : "Resend code"}</button>
        <button type="button" class="btn btn-sm btn-secondary" data-act="sig-reg-call-fallback" data-proto-id="signal-reg-voice-fallback">${icon("phone", "ico-sm")} Call me instead</button>
      </div>
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-secondary" data-act="sig-reg-fill-code" data-proto-id="signal-reg-fill-code">Fill 482910</button>
        <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-reg-next-3" data-proto-id="signal-reg-verify-submit">Verify code</button>
      </div>
    </div>`;
  } else {
    const initials = (reg.displayName || "AR").trim().split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase() || "AR";
    stepBody = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-register-step-profile">
      <h2 class="display-font" style="margin:0;font-size:1.75rem">Profile &amp; PIN</h2>
      <div style="display:flex;align-items:center;gap:14px">
        <span class="sig-avatar sig-avatar-lg note">${esc(initials)}</span>
        <div style="flex:1;min-width:0;display:flex;flex-direction:column;gap:6px">
          <input class="field" placeholder="Display name" value="${esc(reg.displayName)}" data-input="sig-reg-name" data-proto-id="signal-reg-name-input" aria-label="Display name" />
        </div>
      </div>
      <input class="field mono" type="password" inputmode="numeric" placeholder="Signal PIN (4+ digits)" value="${esc(reg.pin)}" data-input="sig-reg-pin" data-proto-id="signal-reg-pin-input" aria-label="Signal PIN" />
      <div class="list-group">
        <div class="list-row">
          <span class="list-row-body"><span class="list-row-title">Registration Lock</span><span class="list-row-sub">Require PIN to re-register this number</span></span>
          <button type="button" class="sig-switch" role="switch" aria-checked="${reg.regLock}" aria-label="Registration Lock" data-act="sig-reg-toggle-lock" data-proto-id="signal-reg-lock-toggle"></button>
        </div>
      </div>
      ${reg.error ? `<div class="sig-banner destructive">${esc(reg.error)}</div>` : ""}
      <button type="button" class="btn btn-primary btn-full" data-act="sig-reg-finish" data-proto-id="signal-reg-finish">Complete registration</button>
    </div>`;
  }

  return `<div class="sig-shell" data-proto-id="signal-register" data-alpha-sensitive="true">
    <header class="sig-header sig-header-bare">
      <button type="button" class="icon-btn" data-act="sig-reg-back" aria-label="Back" data-proto-id="signal-reg-back">${icon("chevronLeft")}</button>
      <span style="flex:1;font-size:13px;font-weight:600;color:var(--muted-foreground)">Step ${reg.step} of ${totalSteps}</span>
      <span class="sig-badge-pill">${icon("lock", "ico-sm")} Primary</span>
    </header>
    <div class="sig-step-dots" aria-hidden="true">
      ${[1, 2, 3, 4].map((n) => `<span class="sig-step-dot ${n <= reg.step ? "done" : ""}"></span>`).join("")}
    </div>
    <div class="screen-scroll no-dock-pad" style="padding:12px 20px 28px">
      ${stepBody}
    </div>
  </div>`;
}

// ── 3. Link Existing Account (Secondary Device QR) ───────────────────────────
function renderLinkSecondary(S) {
  const ls = S.signal.linkSecondary;
  const expired = ls.expiresSec <= 0;

  return `<div class="sig-shell" data-proto-id="signal-link-secondary" data-alpha-sensitive="true">
    <header class="sig-header sig-header-bare">
      <button type="button" class="icon-btn" data-act="sig-go-onboarding" aria-label="Back" data-proto-id="signal-link-back">${icon("chevronLeft")}</button>
      <h1 class="sig-header-title" style="font-size:1.5rem">Link device</h1>
      <span class="sig-badge-pill">${icon("smartphone", "ico-sm")} Linked</span>
    </header>
    <div class="screen-scroll no-dock-pad" style="padding:10px 20px 28px;display:flex;flex-direction:column;gap:14px">
      ${ls.substep === "qr"
        ? `<div class="sig-qr-frame" data-proto-id="signal-link-qr-card">
            <div style="display:flex;align-items:center;justify-content:space-between;width:100%">
              <span style="font-size:13px;font-weight:600">Scan from primary phone</span>
              <span class="sig-badge-pill ${expired ? "warn" : "ok"} tabular" data-proto-id="signal-link-expiry">${expired ? "Expired" : fmtCountdown(ls.expiresSec)}</span>
            </div>
            <div style="opacity:${expired ? "0.28" : "1"};padding:6px">${signalQrSvg(ls.uri, 192)}</div>
            <div class="sig-uri-box" data-proto-id="signal-link-uri">${esc(ls.uri)}</div>
            <div style="display:flex;gap:8px;width:100%">
              <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-link-refresh" data-proto-id="signal-link-refresh">${icon("refresh", "ico-sm")} Refresh QR</button>
              <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-link-copy" data-proto-id="signal-link-copy">${icon("copy", "ico-sm")} Copy URI</button>
            </div>
          </div>
          <button type="button" class="btn btn-primary btn-full" ${expired ? "disabled" : ""} data-act="sig-link-simulate-scan" data-proto-id="signal-link-simulate-scan">${icon("qrCode", "ico-sm")} Simulate primary scan</button>`
        : `<div class="card" style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-link-naming">
            <span class="sig-badge-pill ok" style="align-self:flex-start">${icon("check", "ico-sm")} Provisioning envelope decrypted</span>
            <h2 class="display-font" style="margin:0;font-size:1.6rem">Name this device</h2>
            <input class="field" value="${esc(ls.deviceName)}" placeholder="Device name" data-input="sig-link-device-name" data-proto-id="signal-link-name-input" aria-label="Device name" />
            <button type="button" class="btn btn-primary btn-full" data-act="sig-link-finish" data-proto-id="signal-link-finish">Finish linking</button>
          </div>`}
    </div>
  </div>`;
}

// ── 4. Transfer / Migrate Flow ───────────────────────────────────────────────
function renderMigrate(S) {
  const m = S.signal.migrate;
  let body = "";

  if (m.tab === "pin") {
    body = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-pin">
      <div style="display:flex;align-items:center;justify-content:space-between;gap:8px">
        <strong style="font-size:15px">Signal PIN (SVR2)</strong>
        <span class="sig-badge-pill ${m.pinTriesLeft <= 3 ? "warn" : ""}" data-proto-id="signal-migrate-pin-tries">${m.pinTriesLeft} attempts left</span>
      </div>
      <input class="field mono" value="${esc(m.phone)}" placeholder="+14155550199" data-input="sig-mig-phone" data-proto-id="signal-migrate-phone-input" aria-label="Phone number" />
      <input class="field mono" type="password" inputmode="numeric" placeholder="Enter Signal PIN (demo: 1234)" value="${esc(m.pin)}" ${m.pinLocked ? "disabled" : ""} data-input="sig-mig-pin" data-proto-id="signal-migrate-pin-input" aria-label="Signal PIN" />
      ${m.pinError ? `<div class="sig-banner ${m.pinLocked ? "destructive" : "warn"}" data-proto-id="signal-migrate-pin-error">${esc(m.pinError)}</div>` : ""}
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-secondary" ${m.pinLocked ? "disabled" : ""} data-act="sig-mig-pin-wrong" data-proto-id="signal-migrate-pin-wrong">Test wrong PIN</button>
        <button type="button" class="btn btn-primary" style="flex:1" ${m.pinLocked ? "disabled" : ""} data-act="sig-mig-pin-submit" data-proto-id="signal-migrate-pin-submit">Restore account</button>
      </div>
      <button type="button" class="btn btn-ghost btn-full" data-act="sig-mig-pin-demo" data-proto-id="signal-migrate-pin-demo">Demo restore (PIN 1234)</button>
    </div>`;
  } else if (m.tab === "transfer") {
    body = m.transferStep === "qr"
      ? `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-transfer">
          <div class="sig-qr-frame">
            <span style="font-size:13px;font-weight:600">Scan from previous phone</span>
            ${signalQrSvg(m.transferUri, 180)}
            <div class="sig-uri-box">${esc(m.transferUri)}</div>
          </div>
          ${m.transferError ? `<div class="sig-banner warn">${esc(m.transferError)}</div>` : ""}
          <button type="button" class="btn btn-primary btn-full" data-act="sig-mig-transfer-connect" data-proto-id="signal-migrate-transfer-connect">${icon("transfer", "ico-sm")} Simulate peer connected</button>
        </div>`
      : `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-transfer-sas">
          <div class="sig-sas-card">
            <span class="sig-badge-pill">${icon("shieldCheck", "ico-sm")} Verify 6-digit SAS code</span>
            <div class="sig-sas-digits" data-proto-id="signal-migrate-sas-code">${esc(m.sasCode)}</div>
            <span style="font-size:13px;color:var(--muted-foreground)">Confirm both devices display this exact code.</span>
          </div>
          <div style="display:flex;gap:8px">
            <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-mig-sas-cancel" data-proto-id="signal-migrate-sas-cancel">Cancel</button>
            <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-mig-sas-match" data-proto-id="signal-migrate-sas-match">Codes match</button>
          </div>
        </div>`;
  } else {
    body = `<div style="display:flex;flex-direction:column;gap:14px" data-proto-id="signal-migrate-backup">
      <div class="list-group">
        <div class="list-row">
          <span class="list-row-icon">${icon("fileText", "ico-sm")}</span>
          <span class="list-row-body"><span class="list-row-title">${esc(m.backupFile)}</span><span class="list-row-sub">${esc(m.backupSize)} · AEAD encrypted</span></span>
          <span class="sig-badge-pill ok">Ready</span>
        </div>
      </div>
      <textarea class="field mono" rows="3" placeholder="30-digit backup passphrase (6 groups of 5)" data-input="sig-mig-backup-pass" data-proto-id="signal-migrate-backup-input" aria-label="30-digit backup passphrase">${esc(m.backupPassphrase)}</textarea>
      ${m.backupError ? `<div class="sig-banner destructive">${esc(m.backupError)}</div>` : ""}
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-secondary" data-act="sig-mig-backup-fill" data-proto-id="signal-migrate-backup-fill">Fill 30 digits</button>
        <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-mig-backup-import" data-proto-id="signal-migrate-backup-import">${icon("upload", "ico-sm")} Import backup</button>
      </div>
    </div>`;
  }

  return `<div class="sig-shell" data-proto-id="signal-migrate" data-alpha-sensitive="true">
    <header class="sig-header sig-header-bare">
      <button type="button" class="icon-btn" data-act="sig-go-onboarding" aria-label="Back" data-proto-id="signal-migrate-back">${icon("chevronLeft")}</button>
      <h1 class="sig-header-title" style="font-size:1.5rem">Transfer &amp; restore</h1>
    </header>
    <div style="padding:4px 16px 10px">
      <div class="tabs-list" role="tablist" aria-label="Restore method" data-proto-id="signal-migrate-tabs">
        <button type="button" class="tab-trigger ${m.tab === "pin" ? "active" : ""}" data-act="sig-mig-tab" data-tab="pin" data-proto-id="signal-migrate-tab-pin">PIN</button>
        <button type="button" class="tab-trigger ${m.tab === "transfer" ? "active" : ""}" data-act="sig-mig-tab" data-tab="transfer" data-proto-id="signal-migrate-tab-transfer">Transfer</button>
        <button type="button" class="tab-trigger ${m.tab === "backup" ? "active" : ""}" data-act="sig-mig-tab" data-tab="backup" data-proto-id="signal-migrate-tab-backup">Backup</button>
      </div>
    </div>
    <div class="screen-scroll no-dock-pad" style="padding:6px 20px 28px">${body}</div>
  </div>`;
}

// ── 5. Signal Chats List ─────────────────────────────────────────────────────
function renderChatsList(S) {
  const sig = S.signal;
  const reqCount = sig.chats.filter((c) => c.requestState === "pending").length;
  const unreadTotal = sig.chats.filter((c) => !c.archived && c.requestState === "accepted").reduce((sum, c) => sum + c.unread, 0);
  const q = sig.searchQuery.trim().toLowerCase();

  const filtered = (S.scenario === "empty" ? [] : sig.chats).filter((c) => {
    if (sig.filter === "requests") return c.requestState === "pending";
    if (sig.filter === "archived") return c.archived && c.requestState !== "pending";
    if (c.requestState === "pending" || c.archived) return false;
    if (sig.filter === "unread" && c.unread === 0) return false;
    if (sig.filter === "groups" && c.kind !== "group") return false;
    return true;
  }).filter((c) => {
    if (!q) return true;
    return (
      c.title.toLowerCase().includes(q) ||
      c.messages.some((m) => m.text.toLowerCase().includes(q))
    );
  }).sort((a, b) => Number(b.pinned) - Number(a.pinned));

  const pendingProposal = S.scenario === "empty" ? null : sig.proposals.find((p) => p.status === "pending");
  const filterTabs = [
    ["all", "All", 0],
    ["unread", "Unread", unreadTotal],
    ["groups", "Groups", 0],
    ["requests", "Requests", reqCount],
    ["archived", "Archived", 0],
  ];

  const rowsHtml = filtered.length === 0
    ? `<div class="empty-state" data-proto-id="signal-chats-empty">${icon("signal", "ico-xl")}<strong style="color:var(--foreground)">No conversations</strong><span>${q ? "Try another name or keyword." : "Nothing in this view."}</span></div>`
    : filtered.map((c) => {
        const last = c.messages[c.messages.length - 1];
        const previewPrefix = last && last.from === "me" ? "" : c.kind === "group" && last ? `${last.senderName.split(" ")[0]}: ` : "";
        const snippetText = c.typing ? "Typing…" : last ? (last.deleted ? "Message deleted" : `${previewPrefix}${last.text}`) : "No messages yet";
        return `<button type="button" class="sig-chat-row ${c.unread > 0 ? "unread" : ""}" data-act="sig-open-chat" data-id="${esc(c.id)}" data-proto-id="signal-chat-row-${esc(c.id)}">
          <span class="sig-avatar sig-avatar-md ${c.kind === "note" ? "note" : c.kind === "group" ? "group" : ""}">
            ${c.kind === "note" ? icon("pencil", "ico-sm") : esc(c.initials)}
          </span>
          <span class="sig-chat-row-body">
            <span class="sig-chat-row-top">
              <span class="sig-chat-row-name">
                <span class="sig-chat-row-name-text">${esc(c.title)}</span>
                ${c.safetyState === "verified" ? `<span class="sig-glyph-ok" aria-label="Verified">${icon("shieldCheck", "ico-sm")}</span>` : ""}
                ${c.safetyState === "changed" ? `<span class="sig-glyph-warn" aria-label="Safety number changed">${icon("shieldAlert", "ico-sm")}</span>` : ""}
                ${c.muted ? `<span style="color:var(--muted-foreground)" aria-label="Muted">${icon("bellOff", "ico-sm")}</span>` : ""}
              </span>
              <span class="sig-chat-row-time">${esc(c.lastTime)}</span>
            </span>
            <span class="sig-chat-row-bottom">
              <span class="sig-chat-row-snippet">
                ${last && last.from === "me" && !c.typing ? renderTick(last.status) : ""}
                <span style="overflow:hidden;text-overflow:ellipsis">${esc(snippetText)}</span>
              </span>
              <span class="sig-chat-row-meta">
                ${c.disappearingSec ? `<span style="display:inline-flex;align-items:center;gap:2px;font-size:11px" aria-label="Disappearing ${fmtTimerShort(c.disappearingSec)}">${icon("timer", "ico-sm")}</span>` : ""}
                ${c.pinned && !c.archived ? `<span aria-label="Pinned">${icon("pin", "ico-sm")}</span>` : ""}
                ${c.unread > 0 ? `<span class="sig-count-pill" aria-label="${c.unread} unread">${c.unread}</span>` : ""}
              </span>
            </span>
          </span>
        </button>`;
      }).join("");

  return `<div class="sig-shell" data-proto-id="signal-chats">
    <header class="sig-header" data-proto-id="signal-chats-header">
      <button type="button" class="sig-avatar-btn" data-act="sig-open-sheet" data-sheet="settings" aria-label="Signal settings" data-proto-id="signal-owner-avatar">
        <span class="sig-avatar note">${esc(sig.profile.initials)}</span>
      </button>
      <h1 class="sig-header-title">Signal</h1>
      <button type="button" class="icon-btn" data-act="sig-toggle-search" aria-label="Search Signal" data-proto-id="signal-search-toggle">${icon("search")}</button>
      <button type="button" class="sig-alpha-trigger" data-act="sig-alpha-open" aria-label="Ask Alpha in Signal" data-proto-id="signal-chats-alpha-btn">
        <span class="sig-alpha-badge">${alphaMark()}</span>
      </button>
      <button type="button" class="icon-btn" data-act="sig-toggle-overflow" aria-label="More options" data-proto-id="signal-overflow-btn">${icon("more")}</button>
      ${sig.overflowOpen ? `<div class="sig-overflow-menu" role="menu" data-proto-id="signal-overflow-menu">
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-open-sheet" data-sheet="new-group" data-proto-id="signal-menu-new-group">${icon("users", "ico-sm")} New group</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-open-sheet" data-sheet="linked-devices" data-proto-id="signal-menu-linked-devices">${icon("laptop", "ico-sm")} Linked devices</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-mark-all-read" data-proto-id="signal-menu-mark-read">${icon("checkCheck", "ico-sm")} Mark all read</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-open-sheet" data-sheet="settings" data-proto-id="signal-menu-settings">${icon("settings", "ico-sm")} Settings</button>
        <button type="button" class="sig-overflow-item" role="menuitem" data-act="sig-go-onboarding" data-proto-id="signal-menu-onboarding">${icon("transfer", "ico-sm")} Onboarding hub</button>
      </div>` : ""}
    </header>

    ${sig.searchOpen ? `<div class="search-wrap" style="margin:8px 14px 4px"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Search Signal" aria-label="Search Signal" value="${esc(sig.searchQuery)}" data-input="sig-search" data-proto-id="signal-search-input" /></div>` : ""}

    <div class="sig-filter-bar" role="tablist" aria-label="Filter Signal chats" data-proto-id="signal-filter-tabs">
      ${filterTabs.map(([k, label, count]) => `<button type="button" class="sig-filter-tab ${sig.filter === k ? "active" : ""}" role="tab" aria-selected="${sig.filter === k}" data-act="sig-filter" data-filter="${k}" data-proto-id="signal-filter-${k}">
        ${esc(label)}${count > 0 ? `<span class="sig-count-pill">${count}</span>` : ""}
      </button>`).join("")}
    </div>

    ${S.scenario === "offline" ? `<div style="padding:4px 14px"><div class="sig-banner warn"><span>Offline · queued messages send when connected</span></div></div>` : ""}
    ${pendingProposal ? renderProposalCard(pendingProposal, { protoId: "signal-chats-proposal" }) : ""}

    <div class="sig-chat-list" data-proto-id="signal-chat-list">${rowsHtml}</div>

    <button type="button" class="sig-fab" data-act="sig-open-sheet" data-sheet="new-chat" aria-label="New chat" data-proto-id="signal-compose-fab">${icon("squarePen")}</button>

    <div class="sig-chats-dock" data-proto-id="signal-chats-dock">
      <button type="button" class="sig-chats-dock-btn" data-act="sig-alpha-open" data-proto-id="signal-chats-dock-trigger">
        <span class="sig-alpha-badge" style="width:36px;height:36px">${alphaMark()}</span>
        <span style="flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap">Ask Alpha · Summarize, draft, or manage Signal</span>
        ${icon("sparkles", "ico-sm")}
      </button>
    </div>
  </div>`;
}

// ── 6. Signal Conversation Thread ────────────────────────────────────────────
function renderThread(S, chat) {
  const sig = S.signal;
  const q = sig.inChatSearchQuery.trim().toLowerCase();
  const visibleMsgs = q ? chat.messages.filter((m) => m.text.toLowerCase().includes(q)) : chat.messages;
  const pendingProp = sig.proposals.find((p) => p.status === "pending" && p.chatId === chat.id);
  const composerLockedReason =
    chat.requestState === "pending"
      ? "request"
      : chat.requestState === "blocked"
        ? "blocked"
        : chat.safetyState === "changed"
          ? "safety"
          : null;

  const replyTarget = sig.replyToMsgId ? chat.messages.find((m) => m.id === sig.replyToMsgId) : null;
  const editTarget = sig.editingMsgId ? chat.messages.find((m) => m.id === sig.editingMsgId) : null;
  const staged = sig.stagedDraft && sig.stagedDraft.chatId === chat.id ? sig.stagedDraft : null;

  const subParts = [];
  if (chat.kind === "group") subParts.push(`${chat.members.length} members`);
  else if (chat.kind === "note") subParts.push("Private notes");
  else if (chat.typing) subParts.push("Typing…");
  if (chat.disappearingSec) subParts.push(`${fmtTimerShort(chat.disappearingSec)}`);

  const msgsHtml = visibleMsgs.map((m, idx) => {
    const prev = visibleMsgs[idx - 1];
    const next = visibleMsgs[idx + 1];
    const samePrev = prev && prev.from === m.from && prev.senderName === m.senderName;
    const sameNext = next && next.from === m.from && next.senderName === m.senderName;
    const posClass = !sameNext ? "tail" : samePrev ? "mid" : "";
    return `<div class="sig-msg-wrap ${m.from} ${!samePrev ? "group-start" : ""}" data-proto-id="signal-msg-${esc(m.id)}">
      ${chat.kind === "group" && m.from === "them" && !samePrev ? `<span class="sig-msg-sender">${esc(m.senderName)}</span>` : ""}
      <button type="button" class="sig-bubble ${m.from} ${posClass} ${m.deleted ? "deleted" : ""}" data-act="sig-msg-actions" data-id="${esc(m.id)}" aria-label="Message options">
        ${m.quote && !m.deleted ? `<div class="sig-quote"><div class="sig-quote-sender">${esc(m.quote.sender)}</div><div class="sig-quote-text">${esc(m.quote.text)}</div></div>` : ""}
        ${m.attachment && !m.deleted ? `<div class="sig-attach-card">${icon("fileText", "ico-sm")}<span style="min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap"><strong>${esc(m.attachment.name)}</strong> · ${esc(m.attachment.size)}</span></div>` : ""}
        <div>${esc(m.deleted ? "You deleted this message." : m.text)}</div>
        <span class="sig-bubble-meta">
          ${m.edited && !m.deleted ? `<span>Edited</span>` : ""}
          <span>${esc(m.time)}</span>
          ${m.from === "me" && !m.deleted ? renderTick(m.status) : ""}
        </span>
      </button>
      ${m.reactions && m.reactions.length && !m.deleted ? `<div class="sig-reactions">${m.reactions.map((em) => `<button type="button" class="sig-reaction-pill" data-act="sig-toggle-react" data-id="${esc(m.id)}" data-emoji="${esc(em)}" aria-label="Toggle ${esc(em)}">${esc(em)}</button>`).join("")}</div>` : ""}
    </div>`;
  }).join("");

  return `<div class="sig-shell" data-proto-id="signal-thread">
    <header class="sig-header" data-proto-id="signal-thread-header">
      <button type="button" class="icon-btn" data-act="sig-close-chat" aria-label="Back to chats" data-proto-id="signal-thread-back">${icon("chevronLeft")}</button>
      <button type="button" class="sig-thread-head-info" data-act="sig-open-sheet" data-sheet="chat-info" data-proto-id="signal-thread-info-trigger">
        <span class="sig-avatar ${chat.kind === "note" ? "note" : chat.kind === "group" ? "group" : ""}">${chat.kind === "note" ? icon("pencil", "ico-sm") : esc(chat.initials)}</span>
        <span style="min-width:0;display:flex;flex-direction:column">
          <span class="sig-thread-title">${esc(chat.title)}</span>
          <span class="sig-thread-sub">
            ${chat.safetyState === "verified" ? `<span class="sig-glyph-ok">${icon("shieldCheck", "ico-sm")}</span>` : ""}
            ${chat.safetyState === "changed" ? `<span class="sig-glyph-warn">${icon("shieldAlert", "ico-sm")}</span>` : ""}
            ${chat.disappearingSec ? icon("timer", "ico-sm") : ""}
            <span>${esc(subParts.join(" · ") || "Encrypted")}</span>
          </span>
        </span>
      </button>
      <button type="button" class="icon-btn" data-act="sig-thread-search-toggle" aria-label="Search in chat" data-proto-id="signal-thread-search-btn">${icon("search", "ico-sm")}</button>
      <button type="button" class="sig-alpha-trigger" data-act="sig-alpha-open" aria-label="Ask Alpha about this chat" data-proto-id="signal-thread-alpha-btn">
        <span class="sig-alpha-badge">${alphaMark()}</span>
      </button>
      <button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="chat-info" aria-label="Chat info" data-proto-id="signal-thread-info-btn">${icon("info", "ico-sm")}</button>
    </header>

    ${sig.inChatSearchOpen ? `<div class="search-wrap" style="margin:8px 12px 4px"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Search messages in chat" aria-label="Search messages in chat" value="${esc(sig.inChatSearchQuery)}" data-input="sig-inchat-search" data-proto-id="signal-inchat-search-input" /></div>` : ""}

    ${chat.requestState === "pending" ? `<div class="sig-context-banner" data-proto-id="signal-request-banner">
      <div class="sig-context-banner-row">
        <span>${icon("shield", "ico-sm")}</span>
        <div><strong>Message request</strong> · ${esc(chat.phone || chat.title)} wants to message you. Read receipts stay off until accepted.</div>
      </div>
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-req-accept" data-proto-id="signal-req-accept">Accept</button>
        <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-req-delete" data-proto-id="signal-req-delete">Delete</button>
        <button type="button" class="btn btn-destructive" style="flex:1" data-act="sig-req-block" data-proto-id="signal-req-block">Block</button>
      </div>
    </div>` : ""}

    ${chat.safetyState === "changed" ? `<div class="sig-context-banner warn" data-proto-id="signal-safety-changed-banner">
      <div class="sig-context-banner-row">
        <span class="sig-glyph-warn">${icon("shieldAlert")}</span>
        <div><strong>Safety number changed</strong> with ${esc(chat.title)}. Sending is paused until you verify.</div>
      </div>
      <div style="display:flex;gap:8px">
        <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-open-sheet" data-sheet="safety-number" data-proto-id="signal-safety-verify-cta">Verify safety number</button>
      </div>
    </div>` : ""}

    ${pendingProp && !sig.alphaPanelOpen ? renderProposalCard(pendingProp, { protoId: "signal-thread-proposal" }) : ""}

    <div class="sig-thread-scroll" data-proto-id="signal-thread-timeline">
      <div class="sig-date-divider">Today</div>
      ${msgsHtml}
      ${chat.typing && chat.requestState === "accepted" ? `<div class="sig-typing-bubble" aria-label="${esc(chat.title)} is typing" data-proto-id="signal-typing-indicator"><span></span><span></span><span></span></div>` : ""}
    </div>

    <div class="sig-composer-wrap" data-proto-id="signal-composer">
      ${composerLockedReason === "request"
        ? `<div class="sig-composer-locked" data-proto-id="signal-composer-locked-request"><span>Accept this message request to reply.</span></div>`
        : composerLockedReason === "blocked"
          ? `<div class="sig-composer-locked" data-proto-id="signal-composer-locked-blocked"><span>Contact blocked</span><button type="button" class="btn btn-sm btn-secondary" data-act="sig-unblock-chat">Unblock</button></div>`
          : composerLockedReason === "safety"
            ? `<div class="sig-composer-locked" data-proto-id="signal-composer-locked-safety"><span>Verify changed safety number to send.</span><button type="button" class="btn btn-sm btn-primary" data-act="sig-open-sheet" data-sheet="safety-number">Verify</button></div>`
            : `${staged ? `<div class="sig-staged-bar" data-proto-id="signal-staged-draft">
                <div class="sig-proposal-eyebrow"><span>${icon("sparkles", "ico-sm")} Staged Alpha draft</span></div>
                <div style="font-size:13.5px;line-height:1.4">${esc(staged.text)}</div>
                <div style="display:flex;gap:6px">
                  <button type="button" class="btn btn-sm btn-primary" style="min-height:44px;flex:1" data-act="sig-staged-send" data-proto-id="signal-staged-send">Send</button>
                  <button type="button" class="btn btn-sm btn-secondary" style="min-height:44px" data-act="sig-staged-load" data-proto-id="signal-staged-edit">Edit</button>
                  <button type="button" class="btn btn-sm btn-ghost" style="min-height:44px" data-act="sig-staged-dismiss" data-proto-id="signal-staged-dismiss">Dismiss</button>
                </div>
              </div>` : ""}
              ${replyTarget ? `<div class="sig-composer-strip" data-proto-id="signal-reply-strip">
                <div style="min-width:0;overflow:hidden"><div style="font-weight:600;color:var(--primary)">Replying to ${esc(replyTarget.senderName)}</div><div style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--muted-foreground)">${esc(replyTarget.text)}</div></div>
                <button type="button" class="icon-btn" data-act="sig-clear-compose-ctx" aria-label="Cancel reply">${icon("x", "ico-sm")}</button>
              </div>` : ""}
              ${editTarget ? `<div class="sig-composer-strip" data-proto-id="signal-edit-strip">
                <div style="min-width:0;overflow:hidden"><div style="font-weight:600;color:var(--primary)">Editing message</div><div style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--muted-foreground)">${esc(editTarget.text)}</div></div>
                <button type="button" class="icon-btn" data-act="sig-clear-compose-ctx" aria-label="Cancel edit">${icon("x", "ico-sm")}</button>
              </div>` : ""}
              <div class="sig-composer-bar ${sig.composerMode === "alpha" ? "alpha-mode" : ""}">
                <button type="button" class="sig-mode-toggle ${sig.composerMode === "alpha" ? "alpha" : ""}" data-act="sig-composer-swap" aria-label="Switch composer between Signal and Ask Alpha" data-proto-id="signal-composer-mode">
                  ${sig.composerMode === "alpha"
                    ? `<span style="width:18px;height:18px;display:inline-flex">${alphaMark()}</span><span>Alpha</span>`
                    : `${icon("messages", "ico-sm")}<span>Chat</span>`}
                </button>
                ${sig.composerMode === "chat" ? `<button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="attach" aria-label="Attach media" data-proto-id="signal-composer-attach">${icon("plus")}</button>` : ""}
                <input class="sig-composer-input" placeholder="${sig.composerMode === "alpha" ? `Ask Alpha about ${chat.title}…` : "Signal message"}" value="${esc(sig.composerText)}" data-input="sig-composer" data-enter="sig-composer-send" data-proto-id="signal-composer-input" />
                ${sig.composerText.trim()
                  ? `<button type="button" class="icon-btn primary" data-act="sig-composer-send" aria-label="${sig.composerMode === "alpha" ? "Ask Alpha" : "Send"}" data-proto-id="signal-composer-send">${icon("arrowUp")}</button>`
                  : `<button type="button" class="icon-btn" data-act="toast-msg" data-text="Voice note recording (prototype)" aria-label="Voice message" data-proto-id="signal-composer-mic">${icon("mic")}</button>`}
              </div>`}
    </div>
  </div>`;
}

// ── 7. Signal Sheets & Dialogs ───────────────────────────────────────────────
function renderSignalSheets(S) {
  const sig = S.signal;
  const chat = getActiveChat(sig);
  const parts = [];

  if (sig.actionMsgId && chat) {
    const msg = chat.messages.find((m) => m.id === sig.actionMsgId);
    if (msg) {
      parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-msg-actions" data-proto-id="signal-msg-actions-scrim">
        <div class="modal-sheet" data-stop="1" data-proto-id="signal-msg-actions">
          <div class="sig-emoji-bar" data-proto-id="signal-emoji-picker">
            ${["❤️", "👍", "😂", "😮", "🔥", "✅"].map((em) => `<button type="button" class="sig-emoji-btn" data-act="sig-react-msg" data-id="${esc(msg.id)}" data-emoji="${em}">${em}</button>`).join("")}
          </div>
          <div class="list-group">
            <button type="button" class="list-row pressable" data-act="sig-reply-msg" data-id="${esc(msg.id)}" data-proto-id="signal-action-reply"><span class="list-row-icon">${icon("reply", "ico-sm")}</span><span class="list-row-title">Reply</span></button>
            <button type="button" class="list-row pressable" data-act="sig-copy-msg" data-id="${esc(msg.id)}" data-proto-id="signal-action-copy"><span class="list-row-icon">${icon("copy", "ico-sm")}</span><span class="list-row-title">Copy text</span></button>
            ${msg.from === "me" && !msg.deleted ? `<button type="button" class="list-row pressable" data-act="sig-edit-msg" data-id="${esc(msg.id)}" data-proto-id="signal-action-edit"><span class="list-row-icon">${icon("pencil", "ico-sm")}</span><span class="list-row-title">Edit message</span></button>` : ""}
            <button type="button" class="list-row pressable" data-act="sig-del-me" data-id="${esc(msg.id)}" data-proto-id="signal-action-del-me"><span class="list-row-icon">${icon("trash", "ico-sm")}</span><span class="list-row-title">Delete for me</span></button>
            ${msg.from === "me" && !msg.deleted ? `<button type="button" class="list-row pressable" data-act="sig-ask-del-all" data-id="${esc(msg.id)}" data-proto-id="signal-action-del-all"><span class="list-row-icon" style="color:var(--destructive)">${icon("trash", "ico-sm")}</span><span class="list-row-title" style="color:var(--destructive)">Delete for everyone</span></button>` : ""}
          </div>
        </div>
      </div>`);
    }
  }

  if (sig.deleteConfirm) {
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-delete-confirm-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Delete for everyone?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Removes this message for all participants in this chat.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-sm btn-secondary" style="min-height:44px" data-act="sig-cancel-del-all">Cancel</button>
          <button type="button" class="btn btn-sm btn-destructive" style="min-height:44px" data-act="sig-confirm-del-all" data-proto-id="signal-confirm-del-all">Delete</button>
        </div>
      </div>
    </div>`);
  }

  if (sig.sheet === "attach" && chat) {
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-attach-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Send attachment</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="list-group">
          <button type="button" class="list-row pressable" data-act="sig-send-attach" data-name="alpha-pvt-photo.jpg" data-size="3.1 MB"><span class="list-row-icon">${icon("photos", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Photo · alpha-pvt-photo.jpg</span><span class="list-row-sub">3.1 MB · End-to-end encrypted</span></span></button>
          <button type="button" class="list-row pressable" data-act="sig-send-attach" data-name="thermal-bench-v4.pdf" data-size="2.4 MB"><span class="list-row-icon">${icon("fileText", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">File · thermal-bench-v4.pdf</span><span class="list-row-sub">2.4 MB · From Files</span></span></button>
        </div>
      </div>
    </div>`);
  }

  if (sig.sheet === "new-chat") {
    const q = sig.newChatQuery.trim().toLowerCase();
    const rawContacts = (S.comms && Array.isArray(S.comms.contacts) && S.comms.contacts.length)
      ? S.comms.contacts.map((c) => ({
          id: c.id,
          name: c.name,
          initials: c.initials || String(c.name || "?").split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase(),
          phones: c.phones || (c.phone ? [c.phone] : []),
        }))
      : DEFAULT_SIGNAL_CONTACTS;
    const contacts = rawContacts.filter((c) => !q || c.name.toLowerCase().includes(q) || c.phones.some((p) => p.includes(q)));
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-new-chat">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">New message</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="search-wrap" style="margin:0"><span class="search-ico" aria-hidden="true">${icon("search", "ico-sm")}</span><input class="search-input" type="search" placeholder="Name, phone, or @username" value="${esc(sig.newChatQuery)}" data-input="sig-newchat-query" data-proto-id="signal-new-chat-search" /></div>
        <div class="list-group">
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="new-group" data-proto-id="signal-new-chat-group-btn"><span class="list-row-icon">${icon("users", "ico-sm")}</span><span class="list-row-title">New group</span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
          <button type="button" class="list-row pressable" data-act="sig-open-chat" data-id="sig-note" data-proto-id="signal-new-chat-note"><span class="list-row-icon" style="background:var(--alpha);color:var(--alpha-foreground)">${icon("pencil", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Note to Self</span><span class="list-row-sub">Encrypted scratchpad</span></span></button>
        </div>
        <div class="list-group">
          ${contacts.map((c) => `<button type="button" class="list-row pressable" data-act="sig-start-contact-chat" data-name="${esc(c.name)}" data-phone="${esc(c.phones[0] || "")}" data-initials="${esc(c.initials)}">
            <span class="sig-avatar">${esc(c.initials)}</span>
            <span class="list-row-body"><span class="list-row-title">${esc(c.name)}</span><span class="list-row-sub">${esc(c.phones[0] || "")}</span></span>
          </button>`).join("")}
        </div>
      </div>
    </div>`);
  }

  if (sig.sheet === "new-group") {
    const g = sig.newGroupDraft;
    const candidates = ["Maya Chen", "Elena Rostova", "Marcus Vance", "Daniel Park"];
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-new-group">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">New group</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <input class="field" placeholder="Group name" value="${esc(g.name)}" data-input="sig-newgroup-name" data-proto-id="signal-new-group-name" />
        <div class="list-group">
          ${candidates.map((name) => {
            const picked = g.members.includes(name);
            return `<button type="button" class="list-row pressable" data-act="sig-newgroup-toggle" data-name="${esc(name)}">
              <span class="list-row-icon" style="${picked ? "background:var(--alpha);color:var(--alpha-foreground)" : ""}">${picked ? icon("check", "ico-sm") : icon("userPlus", "ico-sm")}</span>
              <span class="list-row-title">${esc(name)}</span>
            </button>`;
          }).join("")}
        </div>
        <div style="display:flex;gap:6px;flex-wrap:wrap">
          ${[[0, "Timer Off"], [86400, "24h"], [604800, "1w"]].map(([sec, lbl]) => `<button type="button" class="sig-filter-tab ${g.timer === sec ? "active" : ""}" data-act="sig-newgroup-timer" data-sec="${sec}">${lbl}</button>`).join("")}
        </div>
        <button type="button" class="btn btn-primary btn-full" data-act="sig-create-group" data-proto-id="signal-create-group-btn">Create group (${g.members.length})</button>
      </div>
    </div>`);
  }

  if (sig.sheet === "chat-info" && chat) {
    const timerLabel = (TIMER_OPTIONS.find(([s]) => s === chat.disappearingSec) || [0, "Off"])[1];
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-chat-info">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">${chat.kind === "group" ? "Group info" : "Chat info"}</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div style="display:flex;flex-direction:column;align-items:center;gap:8px;text-align:center">
          <span class="sig-avatar sig-avatar-lg ${chat.kind === "note" ? "note" : chat.kind === "group" ? "group" : ""}">${chat.kind === "note" ? icon("pencil") : esc(chat.initials)}</span>
          <strong style="font-size:18px">${esc(chat.title)}</strong>
          ${chat.phone ? `<span class="mono" style="font-size:13px;color:var(--muted-foreground)">${esc(chat.phone)}</span>` : ""}
          <span class="sig-badge-pill ${chat.safetyState === "verified" ? "ok" : chat.safetyState === "changed" ? "warn" : ""}">
            ${icon(chat.safetyState === "changed" ? "shieldAlert" : "shieldCheck", "ico-sm")}
            ${chat.safetyState === "verified" ? "Safety number verified" : chat.safetyState === "changed" ? "Safety number changed" : "Unverified"}
          </span>
        </div>
        <div class="list-group">
          <div class="list-row">
            <span class="list-row-icon">${icon("bellOff", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Mute notifications</span></span>
            <button type="button" class="sig-switch" role="switch" aria-checked="${chat.muted}" aria-label="Mute notifications" data-act="sig-chat-toggle" data-prop="muted"></button>
          </div>
          <div class="list-row">
            <span class="list-row-icon">${icon("pin", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Pin conversation</span></span>
            <button type="button" class="sig-switch" role="switch" aria-checked="${chat.pinned}" aria-label="Pin conversation" data-act="sig-chat-toggle" data-prop="pinned"></button>
          </div>
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="disappearing" data-proto-id="signal-info-timer-row">
            <span class="list-row-icon">${icon("timer", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">Disappearing messages</span><span class="list-row-sub">${esc(timerLabel)}</span></span>
            <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
          </button>
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="safety-number" data-proto-id="signal-info-safety-row">
            <span class="list-row-icon">${icon("shieldCheck", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">View safety number</span><span class="list-row-sub">60-digit fingerprint &amp; QR</span></span>
            <span class="list-row-end">${icon("chevronRight", "ico-sm")}</span>
          </button>
          <button type="button" class="list-row pressable" data-act="sig-chat-archive" data-proto-id="signal-info-archive-row">
            <span class="list-row-icon">${icon("archive", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">${chat.archived ? "Unarchive chat" : "Archive chat"}</span></span>
          </button>
        </div>
        ${chat.kind === "group" && chat.members ? `<div class="list-group" data-proto-id="signal-group-members">
          ${chat.members.map((mem) => `<div class="list-row">
            <span class="list-row-body"><span class="list-row-title">${esc(mem.name)}</span><span class="list-row-sub">${esc(mem.role)}</span></span>
          </div>`).join("")}
        </div>` : ""}
        ${chat.kind === "direct" ? `<button type="button" class="btn btn-outline btn-full" style="color:var(--destructive);border-color:var(--destructive)" data-act="sig-block-toggle" data-proto-id="signal-info-block-btn">${icon("ban", "ico-sm")} ${chat.requestState === "blocked" ? "Unblock contact" : "Block contact"}</button>` : ""}
      </div>
    </div>`);
  }

  if (sig.sheet === "disappearing" && chat) {
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-open-sheet" data-sheet="chat-info">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-disappearing-sheet">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Disappearing timer</h2>
          <button type="button" class="icon-btn" data-act="sig-open-sheet" data-sheet="chat-info" aria-label="Back">${icon("x")}</button>
        </div>
        <div class="list-group">
          ${TIMER_OPTIONS.map(([sec, label]) => `<button type="button" class="list-row pressable" data-act="sig-set-timer" data-sec="${sec}" data-proto-id="signal-timer-opt-${sec}">
            <span class="list-row-title">${esc(label)}</span>
            <span class="list-row-end">${chat.disappearingSec === sec ? `<span style="color:var(--primary)">${icon("check", "ico-sm")}</span>` : ""}</span>
          </button>`).join("")}
        </div>
      </div>
    </div>`);
  }

  if (sig.sheet === "safety-number" && chat) {
    const groups = chat.safetyNumber.split(" ");
    const verified = chat.safetyState === "verified";
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-safety-number" data-alpha-sensitive="true">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Safety number</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div style="display:flex;align-items:center;justify-content:space-between">
          <span style="font-size:14px;font-weight:600">${esc(chat.title)}</span>
          <span class="sig-badge-pill ${verified ? "ok" : chat.safetyState === "changed" ? "warn" : ""}" data-proto-id="signal-safety-status">${verified ? "Verified" : chat.safetyState === "changed" ? "Changed" : "Unverified"}</span>
        </div>
        <div class="sig-qr-frame" style="padding:12px">
          ${signalQrSvg(chat.safetyNumber, 148)}
        </div>
        <div class="sig-safety-grid" aria-label="60-digit safety number" data-proto-id="signal-safety-digits">
          ${groups.map((g) => `<span>${esc(g)}</span>`).join("")}
        </div>
        <button type="button" class="btn ${verified ? "btn-secondary" : "btn-primary"} btn-full" data-act="sig-toggle-verify" data-proto-id="signal-safety-verify-btn">
          ${icon("shieldCheck", "ico-sm")} ${verified ? "Clear verification" : "Mark as verified"}
        </button>
      </div>
    </div>`);
  }

  if (sig.sheet === "linked-devices") {
    const isPrimary = sig.accountMode === "primary";
    const cl = sig.companionLink;
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-linked-devices">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Linked devices</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div style="display:flex;align-items:center;gap:8px">
          <span class="sig-badge-pill ${isPrimary ? "primary" : ""}" data-proto-id="signal-device-mode-badge">${isPrimary ? "Primary device" : "Linked device"}</span>
          <span style="font-size:13px;color:var(--muted-foreground)">${sig.devices.length} active</span>
        </div>
        <div class="list-group" data-proto-id="signal-devices-list">
          ${sig.devices.map((d) => `<div class="list-row">
            <span class="list-row-icon">${icon(d.kind === "primary" ? "smartphone" : "laptop", "ico-sm")}</span>
            <span class="list-row-body"><span class="list-row-title">${esc(d.name)}</span><span class="list-row-sub">${esc(d.lastSeen)} · ${d.kind === "primary" ? "Primary" : `Device #${d.id}`}</span></span>
            ${d.kind === "linked" && isPrimary ? `<button type="button" class="btn btn-sm btn-ghost" style="min-height:44px;color:var(--destructive)" data-act="sig-ask-unlink" data-id="${d.id}" data-proto-id="signal-unlink-btn-${d.id}">Unlink</button>` : ""}
          </div>`).join("")}
        </div>
        ${isPrimary
          ? cl.reviewOpen
            ? `<div class="card" style="display:flex;flex-direction:column;gap:10px;border-color:var(--alpha)" data-proto-id="signal-companion-review" data-alpha-sensitive="true">
                <strong style="font-size:14px">Review companion key fingerprint</strong>
                <div class="sig-uri-box">${esc(cl.fingerprint)}</div>
                <div style="display:flex;gap:8px">
                  <button type="button" class="btn btn-secondary" style="flex:1" data-act="sig-companion-cancel">Cancel</button>
                  <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-companion-confirm" data-proto-id="signal-companion-confirm">Approve link</button>
                </div>
              </div>`
            : `<div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="signal-link-companion-box">
                <strong style="font-size:14px">Link new companion device</strong>
                <input class="field mono" placeholder="sgnl://linkdevice?uuid=...&pub_key=..." value="${esc(cl.uri)}" data-input="sig-companion-uri" data-proto-id="signal-companion-uri-input" />
                ${cl.error ? `<div class="sig-banner destructive">${esc(cl.error)}</div>` : ""}
                <div style="display:flex;gap:8px">
                  <button type="button" class="btn btn-secondary" data-act="sig-companion-sample" data-proto-id="signal-companion-sample">Sample URI</button>
                  <button type="button" class="btn btn-primary" style="flex:1" data-act="sig-companion-stage" data-proto-id="signal-companion-stage">Link device</button>
                </div>
              </div>`
          : `<div class="sig-banner info" data-proto-id="signal-linked-restriction"><span>Linking new devices requires your primary Signal phone.</span></div>`}
      </div>
    </div>`);
  }

  if (sig.unlinkConfirmId != null) {
    const dev = sig.devices.find((d) => d.id === sig.unlinkConfirmId);
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-unlink-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Unlink ${esc(dev ? dev.name : "device")}?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">This device will no longer send or receive Signal messages.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-sm btn-secondary" style="min-height:44px" data-act="sig-cancel-unlink">Cancel</button>
          <button type="button" class="btn btn-sm btn-destructive" style="min-height:44px" data-act="sig-confirm-unlink" data-proto-id="signal-confirm-unlink">Unlink</button>
        </div>
      </div>
    </div>`);
  }

  if (sig.sheet === "settings") {
    const st = sig.settings;
    parts.push(`<div class="modal-scrim above-dock" data-act="sig-close-sheet">
      <div class="modal-sheet" data-stop="1" data-proto-id="signal-settings">
        <div style="display:flex;align-items:center;justify-content:space-between">
          <h2 class="display-font" style="margin:0;font-size:1.5rem">Signal settings</h2>
          <button type="button" class="icon-btn" data-act="sig-close-sheet" aria-label="Close">${icon("x")}</button>
        </div>
        <div class="card" style="display:flex;align-items:center;gap:12px">
          <span class="sig-avatar sig-avatar-md note">${esc(sig.profile.initials)}</span>
          <div style="flex:1;min-width:0">
            <div style="font-weight:600;font-size:15px">${esc(sig.profile.name)}</div>
            <div class="mono" style="font-size:12.5px;color:var(--muted-foreground)">${esc(sig.profile.phone)} · @${esc(sig.profile.username)}</div>
          </div>
          <span class="sig-badge-pill">${sig.accountMode === "primary" ? "Primary" : "Linked"}</span>
        </div>

        <div class="card" style="display:flex;flex-direction:column;gap:10px" data-proto-id="signal-settings-agent">
          <div style="display:flex;align-items:center;justify-content:space-between">
            <strong style="font-size:14px;display:inline-flex;align-items:center;gap:6px">${icon("sliders", "ico-sm")} Alpha Agent Controls</strong>
            <span class="sig-badge-pill primary">${st.agentPolicy === "proposal-only" ? "Proposal-Only" : "Auto-Allowlist"}</span>
          </div>
          <div class="tabs-list" data-proto-id="signal-agent-policy-tabs">
            <button type="button" class="tab-trigger ${st.agentPolicy === "proposal-only" ? "active" : ""}" data-act="sig-set-policy" data-policy="proposal-only" data-proto-id="signal-policy-proposal">Proposal-Only</button>
            <button type="button" class="tab-trigger ${st.agentPolicy === "auto-allowlist" ? "active" : ""}" data-act="sig-set-policy" data-policy="auto-allowlist" data-proto-id="signal-policy-allowlist">Auto-Reply Allowlist</button>
          </div>
          ${st.agentPolicy === "auto-allowlist" ? `<div class="list-group" data-proto-id="signal-allowlist-chats">
            ${sig.chats.filter((c) => c.requestState === "accepted" && !c.archived).slice(0, 4).map((c) => {
              const allowed = st.autoChats.includes(c.id);
              return `<div class="list-row">
                <span class="list-row-body"><span class="list-row-title">${esc(c.title)}</span><span class="list-row-sub">${allowed ? "Same-chat auto-reply allowed" : "Requires owner approval"}</span></span>
                <button type="button" class="sig-switch" role="switch" aria-checked="${allowed}" aria-label="Allow auto-reply in ${esc(c.title)}" data-act="sig-toggle-autochat" data-id="${esc(c.id)}"></button>
              </div>`;
            }).join("")}
          </div>` : ""}
          <div style="display:flex;align-items:center;justify-content:space-between;gap:8px">
            <span style="font-size:13px;color:var(--muted-foreground)">Undo window</span>
            <div style="display:flex;gap:4px">
              ${[5, 10, 30].map((sec) => `<button type="button" class="sig-filter-tab ${st.undoWindowSec === sec ? "active" : ""}" style="min-height:36px;padding:0 11px" data-act="sig-set-undo" data-sec="${sec}">${sec}s</button>`).join("")}
            </div>
          </div>
        </div>

        <div class="list-group">
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Signal PIN &amp; Registration Lock</span><span class="list-row-sub">Protected via SVR2</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.regLock}" aria-label="Registration Lock" data-act="sig-setting-toggle" data-key="regLock"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Read receipts</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.readReceipts}" aria-label="Read receipts" data-act="sig-setting-toggle" data-key="readReceipts"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Typing indicators</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.typingIndicators}" aria-label="Typing indicators" data-act="sig-setting-toggle" data-key="typingIndicators"></button></div>
          <div class="list-row"><span class="list-row-body"><span class="list-row-title">Sealed sender</span></span><button type="button" class="sig-switch" role="switch" aria-checked="${st.sealedSender}" aria-label="Sealed sender" data-act="sig-setting-toggle" data-key="sealedSender"></button></div>
          <button type="button" class="list-row pressable" data-act="sig-open-sheet" data-sheet="linked-devices"><span class="list-row-icon">${icon("laptop", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Linked devices</span><span class="list-row-sub">${sig.devices.length} devices</span></span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
          <button type="button" class="list-row pressable" data-act="sig-start-migrate"><span class="list-row-icon">${icon("transfer", "ico-sm")}</span><span class="list-row-body"><span class="list-row-title">Export or transfer account</span></span><span class="list-row-end">${icon("chevronRight", "ico-sm")}</span></button>
        </div>
        <button type="button" class="btn btn-destructive btn-full" data-act="sig-ask-signout" data-proto-id="signal-settings-signout">${icon("logOut", "ico-sm")} Sign out &amp; wipe</button>
      </div>
    </div>`);
  }

  if (sig.signOutConfirm) {
    parts.push(`<div class="dialog-scrim" data-proto-id="signal-signout-dialog">
      <div class="dialog-box">
        <strong style="font-size:17px">Sign out of Signal?</strong>
        <span style="font-size:14px;color:var(--muted-foreground)">Wipes local Signal keys and session state on this device.</span>
        <div style="display:flex;gap:8px;justify-content:flex-end">
          <button type="button" class="btn btn-sm btn-secondary" style="min-height:44px" data-act="sig-cancel-signout">Cancel</button>
          <button type="button" class="btn btn-sm btn-destructive" style="min-height:44px" data-act="sig-confirm-signout" data-proto-id="signal-confirm-signout">Sign out</button>
        </div>
      </div>
    </div>`);
  }

  return parts.join("");
}

// ── 8. Integrated Ask Alpha Agentic Chat Drawer ──────────────────────────────
function renderSignalAlphaPanel(S) {
  const sig = S.signal;
  if (!sig.alphaPanelOpen) return "";
  const chat = getActiveChat(sig);
  const sensitive = isSignalSensitive(sig);
  const contextLabel = sensitive
    ? "Private · Withheld"
    : chat
      ? `Signal · ${chat.title}`
      : "Signal · Chats";

  const quickChips = [
    ["Describe screen", "Describe the screen"],
    ["Summarize unread", "Summarize unread Signal messages"],
    ["Draft reply", chat ? `Draft reply to ${chat.title}` : "Draft reply to Maya Chen"],
    ["Search messages", "Search Signal for Studio B"],
    ["Set 24h timer", chat ? `Set 24h disappearing timer in ${chat.title}` : "Set 24h timer for Alpha Hardware Pilot"],
    ["Link device", "Link a companion device"],
  ];

  return `<button type="button" class="sig-alpha-scrim" data-act="sig-alpha-close" aria-label="Close Ask Alpha" data-proto-id="signal-alpha-scrim"></button>
  <section class="sig-alpha-drawer" role="dialog" aria-label="Ask Alpha in Signal" data-proto-id="signal-alpha-panel">
    <header class="sig-assistant-header">
      <div style="display:flex;align-items:center;gap:8px;min-width:0">
        <span class="sig-alpha-badge" style="width:32px;height:32px">${alphaMark()}</span>
        <span class="sig-context-chip ${sensitive ? "sensitive" : ""}" data-proto-id="signal-alpha-context">${sensitive ? icon("lock", "ico-sm") : ""}${esc(contextLabel)}</span>
      </div>
      <span class="sig-grabber"></span>
      <div style="display:flex;justify-content:flex-end">
        <button type="button" class="icon-btn" data-act="sig-alpha-close" aria-label="Close Ask Alpha" data-proto-id="signal-alpha-close">${icon("chevronDown")}</button>
      </div>
    </header>

    <div class="sig-alpha-chips" data-proto-id="signal-alpha-chips">
      ${quickChips.map(([label, prompt], i) => `<button type="button" class="sig-alpha-chip" data-act="sig-alpha-quick" data-prompt="${esc(prompt)}" data-proto-id="signal-alpha-chip-${i}">${icon("sparkles", "ico-sm")} ${esc(label)}</button>`).join("")}
    </div>

    <div class="assistant-transcript" data-proto-id="signal-alpha-transcript">
      ${sig.alphaMessages.map((m) => {
        if (m.role === "user") return `<div class="sig-chat-bubble-user">${esc(m.text)}</div>`;
        const prop = m.proposalId ? sig.proposals.find((p) => p.id === m.proposalId) : null;
        return `<div class="sig-chat-bubble-assistant">
          <div>${esc(m.text)}</div>
          ${prop ? renderProposalCard(prop, { compact: true, protoId: `signal-alpha-proposal-${prop.id}` }) : ""}
        </div>`;
      }).join("")}
    </div>

    <div class="sig-assistant-foot">
      <div class="sig-sheet-composer" data-proto-id="signal-alpha-composer">
        <input class="sig-composer-input" placeholder="Ask Alpha to read, draft, or manage Signal" value="${esc(sig.alphaDraft)}" data-input="sig-alpha-draft" data-enter="sig-alpha-send" data-proto-id="signal-alpha-input" />
        <button type="button" class="icon-btn primary" data-act="sig-alpha-send" aria-label="Send to Alpha" data-proto-id="signal-alpha-send">${icon("arrowUp")}</button>
      </div>
    </div>
  </section>`;
}

// ── Root Signal Renderer ─────────────────────────────────────────────────────
function renderSignalView(S) {
  syncSignalBadge(S);
  const sig = S.signal;
  let main = "";
  if (sig.stage === "onboarding") main = renderOnboarding(S);
  else if (sig.stage === "register") main = renderRegister(S);
  else if (sig.stage === "link-secondary") main = renderLinkSecondary(S);
  else if (sig.stage === "migrate") main = renderMigrate(S);
  else {
    const active = getActiveChat(sig);
    main = active ? renderThread(S, active) : renderChatsList(S);
  }
  return `<div class="view-layer sig-shell" data-proto-id="view-signal">
    ${main}
    ${renderSignalSheets(S)}
    ${renderSignalAlphaPanel(S)}
  </div>`;
}

// ── Home Card, Assistant Slot & Toolbar Extra Slot ───────────────────────────
function renderHomeSignalCard(S) {
  syncSignalBadge(S);
  const sig = S.signal;
  if (S.scenario === "empty" || S.scenario === "signed-out" || sig.stage !== "authenticated") return "";
  const accepted = sig.chats.filter((c) => !c.archived && c.requestState === "accepted");
  const unread = accepted.filter((c) => !c.muted).reduce((sum, c) => sum + (c.unread || 0), 0);
  if (unread <= 0) return "";
  const top = accepted.filter((c) => c.unread > 0).concat(accepted.filter((c) => !c.unread)).slice(0, 2);
  if (!top.length) return "";
  const lines = top.map((c) => {
    const last = c.messages[c.messages.length - 1];
    return { title: c.title, detail: last ? last.text : "" };
  });
  const foot = S.scenario === "offline" ? "Not up to date" : "";
  return ui.homeCard({
    iconLabel: `Signal, ${unread} unread`,
    iconHtml: icon("signal", "home-card-ico"),
    count: unread,
    act: "nav",
    attrs: { "data-view": "Signal" },
    id: "home-card-signal",
    body: ui.homeCardLines({ lines }) + ui.homeCardFoot(foot),
  });
}

function renderAssistantSignalSlot(S) {
  if (S.scenario === "empty") return "";
  const pending = S.signal.proposals.find((p) => p.status === "pending");
  if (!pending) return "";
  return `<div style="margin-top:0.5rem" data-proto-id="assistant-signal-draft">${renderProposalCard(pending, { compact: true, protoId: `asst-signal-proposal-${pending.id}` })}</div>`;
}

function renderSignalToolbarSlot(S) {
  if (S.view !== "Signal") return "";
  const sig = S.signal;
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
  const current = sig.alphaPanelOpen ? "alpha"
    : sig.sheet === "linked-devices" ? "devices"
    : sig.sheet === "settings" ? "settings"
    : sig.stage === "onboarding" ? "onboarding"
    : sig.stage === "register" ? "register"
    : sig.stage === "link-secondary" ? "link-secondary"
    : sig.stage === "migrate" ? "migrate"
    : sig.activeChatId === "sig-elena" ? "thread-safety"
    : sig.activeChatId === "sig-req-sam" ? "thread-request"
    : sig.activeChatId ? "thread-maya"
    : "chats";
  return `<label class="sr-only" for="proto-signal-flow">Signal screen</label>
    <select id="proto-signal-flow" class="proto-select" data-change="jump-signal-flow" data-proto-id="signal-flow-select" aria-label="Signal screen">
      ${sigFlowOptions.map(([k, label]) => `<option value="${k}"${current === k ? " selected" : ""}>${esc(label)}</option>`).join("")}
    </select>`;
}

// ── Signal Agentic Prompt Helper ─────────────────────────────────────────────
function signalScreenAvailable(sig, reviewId) {
  return !isSignalSensitive(sig) && !sig.sheet && !sig.actionMsgId && !sig.deleteConfirm && !sig.signOutConfirm
    && !sig.proposals.some((proposal) => proposal.id !== reviewId && proposal.status === "pending");
}

function retireSignalScreenReviews(sig) {
  for (const proposal of sig.proposals) {
    if (proposal.kind === "screen-draft" && proposal.status === "pending") proposal.status = "declined";
  }
}

function signalScreenReply(sig, chat, prompt) {
  const command = /^(describe the screen|press (.+)|fill (.+?) with ([\s\S]+))$/iu.exec(prompt);
  if (!command) return null;
  if (!signalScreenAvailable(sig)) return { text: "I couldn’t see the active Signal screen." };
  const [, , button, field, value] = command;
  const conversation = chat && chat.requestState === "accepted";
  const canDraft = conversation && sig.composerMode === "chat" && !sig.editingMsgId;
  const labels = conversation
    ? ["Back to chats", "Search in chat", ...(sig.inChatSearchOpen ? ["Search messages in chat"] : []),
      ...(canDraft ? ["Signal message"] : [])]
    : chat ? [] : ["Search Signal"];
  const name = (button ?? field)?.toLowerCase();
  if (!name) return { text: labels.length ? `Visible controls include ${labels.join(", ")}.` : "I couldn’t see the active Signal screen." };
  if (button && !chat && name === "search signal") {
    sig.searchOpen = !sig.searchOpen;
    if (!sig.searchOpen) sig.searchQuery = "";
  } else if (button && conversation && name === "search in chat") {
    sig.inChatSearchOpen = !sig.inChatSearchOpen;
    if (!sig.inChatSearchOpen) sig.inChatSearchQuery = "";
  } else if (field && !chat && sig.searchOpen && name === "search signal") {
    sig.searchQuery = value;
  } else if (field && conversation && sig.inChatSearchOpen && name === "search messages in chat") {
    sig.inChatSearchQuery = value;
  } else if ((field && canDraft && name === "signal message") || (button && conversation && name === "back to chats")) {
    const id = `screen-${sig.alphaMessages.length}`;
    const back = Boolean(button);
    sig.proposals.unshift({
      id, kind: "screen-draft", chatId: chat.id, originalDraft: sig.composerText, back,
      title: back ? "Return to chats" : "Fill Signal message",
      text: back ? "Going back can discard the current unsent draft." : value,
      status: "pending",
    });
    return { text: "Review this screen action.", proposalId: id };
  } else {
    return { text: "I couldn’t find that available control on the current Signal screen." };
  }
  return { text: "Done." };
}

function runSignalAlphaPrompt(S, rawPrompt, ctx) {
  const sig = S.signal;
  const prompt = String(rawPrompt || "").trim();
  if (!prompt) return;
  const chat = getActiveChat(sig);
  const lower = prompt.toLowerCase();

  sig.alphaMessages.push({ id: `sau-${Date.now()}`, role: "user", text: prompt });
  sig.alphaDraft = "";

  const screenReply = signalScreenReply(sig, chat, prompt);
  if (screenReply) {
    sig.alphaMessages.push({ id: `saa-${sig.alphaMessages.length}`, role: "assistant", ...screenReply });
    return;
  }

  if (lower.includes("summarize") || lower.includes("unread")) {
    const unread = sig.chats.filter((c) => c.unread > 0 && c.requestState === "accepted");
    const reqs = sig.chats.filter((c) => c.requestState === "pending").length;
    const summary = unread.length
      ? unread.map((c) => `${c.title} (${c.unread}): ${c.messages[c.messages.length - 1]?.text || ""}`).join(" · ")
      : "No unread accepted chats.";
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: `Read-only summary — ${summary}${reqs ? ` Plus ${reqs} pending message request.` : ""}`,
    });
    return;
  }

  if (lower.includes("search")) {
    const term = prompt.replace(/^search(?:\s+signal)?(?:\s+for)?\s*/i, "").trim() || "Studio B";
    const hits = [];
    for (const c of sig.chats) {
      for (const m of c.messages) {
        if (m.text.toLowerCase().includes(term.toLowerCase())) hits.push(`${c.title}: “${m.text}”`);
      }
    }
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: hits.length ? `Found ${hits.length} match(es) for “${term}”: ${hits.slice(0, 2).join(" · ")}` : `No Signal messages matched “${term}”.`,
    });
    return;
  }

  if (lower.includes("timer") || lower.includes("24h") || lower.includes("disappear")) {
    const target = chat || sig.chats.find((c) => c.id === "sig-group-hw") || sig.chats[0];
    const pid = `sp-${Date.now()}`;
    sig.proposals.unshift({
      id: pid,
      revision: 1,
      kind: "timer",
      timerSec: 86400,
      chatId: target.id,
      chatTitle: target.title,
      title: `Set 24h timer in ${target.title}`,
      text: `Update disappearing messages timer to 24 hours for ${target.title}.`,
      status: "pending",
    });
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: `Staged a disappearing timer update for ${target.title}. Confirm below to apply.`,
      proposalId: pid,
    });
    return;
  }

  if (lower.includes("link") && lower.includes("device")) {
    const pid = `sp-${Date.now()}`;
    sig.proposals.unshift({
      id: pid,
      revision: 1,
      kind: "link-device",
      chatId: null,
      chatTitle: "Linked Devices",
      title: "Link companion device",
      text: "Device linking always requires owner review of the companion key fingerprint.",
      status: "pending",
    });
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: "Companion device linking is owner-gated. Open Linked Devices to review and approve a pairing URI.",
      proposalId: pid,
    });
    return;
  }

  const target = chat && chat.requestState === "accepted" && chat.safetyState !== "changed"
    ? chat
    : sig.chats.find((c) => c.id === "sig-maya") || sig.chats[0];

  const draftText = lower.includes("draft") || lower.includes("reply")
    ? `Sounds good — let's meet in Studio B at 2:00 PM Thursday. Bringing the thermal logs.`
    : prompt.replace(/^(send|tell|message|reply)\s+/i, "");

  if (sig.settings.agentPolicy === "auto-allowlist" && sig.settings.autoChats.includes(target.id) && target.safetyState !== "changed") {
    const newMsg = { id: `sm-${Date.now()}`, from: "me", senderName: "You", text: draftText, time: "Just now", status: "sent" };
    target.messages.push(newMsg);
    target.lastTime = "Just now";
    sig.alphaMessages.push({
      id: `saa-${Date.now() + 1}`,
      role: "assistant",
      text: `Sent to ${target.title} via Auto-Reply Allowlist: “${draftText}”`,
    });
    ctx.showToast(`Sent to ${target.title}`, "Undo", () => {
      target.messages = target.messages.filter((x) => x.id !== newMsg.id);
    });
    return;
  }

  const pid = `sp-${Date.now()}`;
  sig.proposals.unshift({
    id: pid,
    revision: 1,
    kind: "send",
    chatId: target.id,
    chatTitle: target.title,
    title: `Send to ${target.title}`,
    text: draftText,
    status: "pending",
  });
  sig.alphaMessages.push({
    id: `saa-${Date.now() + 1}`,
    role: "assistant",
    text: `I drafted a Signal message for ${target.title}. Review and approve to send.`,
    proposalId: pid,
  });
}

// ── Domain Registration ──────────────────────────────────────────────────────
P.registerDomain("signal", {
  state: () => ({ signal: createInitialSignalState() }),

  views: {
    Signal: renderSignalView,
  },

  slots: {
    "home/card:SignalCard": renderHomeSignalCard,
    "assistant/messaging": renderAssistantSignalSlot,
    "toolbar/extra": renderSignalToolbarSlot,
  },

  actions: {
    "sig-go-onboarding": (S) => {
      S.signal.stage = "onboarding";
      S.signal.overflowOpen = false;
      S.signal.sheet = null;
      S.signal.alphaPanelOpen = false;
      syncSignalBadge(S);
    },
    "sig-jump-demo": (S) => {
      S.signal.stage = "authenticated";
      S.signal.activeChatId = null;
      syncSignalBadge(S);
    },
    "sig-start-register": (S) => {
      S.signal.stage = "register";
      S.signal.reg.step = 1;
      S.signal.reg.error = null;
    },
    "sig-start-link": (S) => {
      S.signal.stage = "link-secondary";
      S.signal.linkSecondary.substep = "qr";
      S.signal.linkSecondary.expiresSec = 294;
    },
    "sig-start-migrate": (S) => {
      S.signal.stage = "migrate";
      S.signal.sheet = null;
    },

    // Registration wizard
    "sig-reg-back": (S) => {
      const reg = S.signal.reg;
      if (reg.step === 1) S.signal.stage = "onboarding";
      else if (reg.step === 3 && !reg.requireCaptcha) reg.step = 1;
      else reg.step -= 1;
      reg.error = null;
    },
    "sig-reg-transport": (S, el) => { S.signal.reg.transport = el.dataset.val; },
    "sig-reg-toggle-captcha": (S) => { S.signal.reg.requireCaptcha = !S.signal.reg.requireCaptcha; },
    "sig-reg-next-1": (S) => {
      const reg = S.signal.reg;
      if (!/^\+[1-9]\d{7,14}$/.test(reg.phone.replace(/[\s()-]/g, ""))) {
        reg.error = "Enter a valid E.164 phone number (e.g. +14155550199).";
      } else {
        reg.error = null;
        reg.step = reg.requireCaptcha ? 2 : 3;
        reg.resendSec = 42;
      }
    },
    "sig-reg-open-captcha": (_S, _el, ctx) => { ctx.showToast("Opened Signal CAPTCHA in browser"); return false; },
    "sig-reg-fill-captcha": (S) => {
      S.signal.reg.captchaToken = "signalcaptcha://signal-hcaptcha.5fad97ac.demo-token-9f31";
      S.signal.reg.error = null;
    },
    "sig-reg-next-2": (S) => {
      const reg = S.signal.reg;
      if (!reg.captchaToken.trim().startsWith("signalcaptcha://")) {
        reg.error = "Paste a token starting with signalcaptcha://";
      } else {
        reg.error = null;
        reg.step = 3;
        reg.resendSec = 42;
      }
    },
    "sig-reg-resend": (S, _el, ctx) => { S.signal.reg.resendSec = 45; ctx.showToast("Verification code resent"); },
    "sig-reg-call-fallback": (S, _el, ctx) => {
      S.signal.reg.transport = "voice";
      S.signal.reg.resendSec = 45;
      ctx.showToast("Voice verification call requested");
    },
    "sig-reg-fill-code": (S) => { S.signal.reg.code = "482910"; S.signal.reg.error = null; },
    "sig-reg-next-3": (S) => {
      if (!/^\d{6}$/.test(S.signal.reg.code.trim())) {
        S.signal.reg.error = "Enter the 6-digit verification code.";
      } else {
        S.signal.reg.error = null;
        S.signal.reg.step = 4;
      }
    },
    "sig-reg-toggle-lock": (S) => { S.signal.reg.regLock = !S.signal.reg.regLock; },
    "sig-reg-finish": (S, _el, ctx) => {
      const sig = S.signal;
      if (!sig.reg.displayName.trim()) { sig.reg.error = "Enter a display name."; return; }
      sig.profile.name = sig.reg.displayName.trim();
      sig.profile.initials = sig.profile.name.split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase() || "AR";
      sig.profile.phone = sig.reg.phone.trim();
      sig.settings.regLock = sig.reg.regLock;
      sig.accountMode = "primary";
      sig.stage = "authenticated";
      sig.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast("Signal Primary account ready");
    },

    // Secondary linking
    "sig-link-refresh": (S, _el, ctx) => {
      const ls = S.signal.linkSecondary;
      ls.nonce += 1;
      const n = ls.nonce;
      ls.uri = `sgnl://linkdevice?uuid=8d4c2a19-6f3b-42e1-b9a0-3c7f1e8b4d2${n}&pub_key=BXi7K2q9vL3nR8pT4wM1cF6yH5jD0sA2eG9uQ3zV7xN${n}`;
      ls.expiresSec = 300;
      ctx.showToast("QR code refreshed");
    },
    "sig-link-copy": (_S, _el, ctx) => { ctx.showToast("Copied sgnl://linkdevice URI"); return false; },
    "sig-link-simulate-scan": (S) => { S.signal.linkSecondary.substep = "naming"; },
    "sig-link-finish": (S, _el, ctx) => {
      S.signal.accountMode = "linked";
      S.signal.stage = "authenticated";
      S.signal.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast(`Linked as ${S.signal.linkSecondary.deviceName || "Alpha Phone"}`);
    },

    // Migrate / Restore
    "sig-mig-tab": (S, el) => { S.signal.migrate.tab = el.dataset.tab; },
    "sig-mig-pin-wrong": (S) => {
      const m = S.signal.migrate;
      if (m.pinTriesLeft > 0) {
        m.pinTriesLeft -= 1;
        if (m.pinTriesLeft === 0) {
          m.pinLocked = true;
          m.pinError = "PIN recovery locked (0 attempts left). Wait 7 days or use transfer/backup.";
        } else {
          m.pinError = `Incorrect Signal PIN. ${m.pinTriesLeft} attempts remaining.`;
        }
      }
    },
    "sig-mig-pin-submit": (S, _el, ctx) => {
      const m = S.signal.migrate;
      if (m.pin.trim() === "1234" || m.pin.trim().length >= 4) {
        m.pinError = null;
        S.signal.stage = "authenticated";
        S.signal.accountMode = "primary";
        S.signal.activeChatId = null;
        syncSignalBadge(S);
        ctx.showToast("Restored profile, contacts & groups via SVR2");
      } else {
        m.pinTriesLeft = Math.max(0, m.pinTriesLeft - 1);
        m.pinLocked = m.pinTriesLeft === 0;
        m.pinError = m.pinLocked ? "PIN recovery locked." : "PIN mismatch — enter 1234 for demo restore.";
      }
    },
    "sig-mig-pin-demo": (S, _el, ctx) => {
      const m = S.signal.migrate;
      m.pin = "1234";
      m.pinError = null;
      m.pinLocked = false;
      m.pinTriesLeft = 10;
      S.signal.stage = "authenticated";
      S.signal.accountMode = "primary";
      S.signal.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast("Account restored from Signal PIN");
    },
    "sig-mig-transfer-connect": (S) => { S.signal.migrate.transferStep = "sas"; S.signal.migrate.transferError = null; },
    "sig-mig-sas-cancel": (S) => {
      S.signal.migrate.transferStep = "qr";
      S.signal.migrate.transferError = "Transfer cancelled — local store untouched.";
    },
    "sig-mig-sas-match": (S, _el, ctx) => {
      S.signal.migrate.transferStep = "qr";
      S.signal.stage = "authenticated";
      S.signal.accountMode = "primary";
      S.signal.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast("Direct device transfer complete");
    },
    "sig-mig-backup-fill": (S) => {
      S.signal.migrate.backupPassphrase = "48291 03847 65120 99482 17364 50819";
      S.signal.migrate.backupError = null;
    },
    "sig-mig-backup-import": (S, _el, ctx) => {
      const digits = S.signal.migrate.backupPassphrase.replace(/\D/g, "");
      if (digits.length < 30) {
        S.signal.migrate.backupError = `Enter all 30 digits (${digits.length}/30).`;
      } else {
        S.signal.migrate.backupError = null;
        S.signal.stage = "authenticated";
        S.signal.accountMode = "primary";
        S.signal.activeChatId = null;
        syncSignalBadge(S);
        ctx.showToast("Encrypted backup verified & restored");
      }
    },

    // Chats list & thread navigation
    "sig-filter": (S, el) => { S.signal.filter = el.dataset.filter; S.signal.overflowOpen = false; },
    "sig-toggle-search": (S) => {
      S.signal.searchOpen = !S.signal.searchOpen;
      if (!S.signal.searchOpen) S.signal.searchQuery = "";
      S.signal.overflowOpen = false;
    },
    "sig-toggle-overflow": (S) => { S.signal.overflowOpen = !S.signal.overflowOpen; },
    "sig-mark-all-read": (S, _el, ctx) => {
      S.signal.chats.forEach((c) => { if (c.requestState === "accepted") c.unread = 0; });
      S.signal.overflowOpen = false;
      syncSignalBadge(S);
      ctx.showToast("All Signal chats marked read");
    },
    "sig-open-chat": (S, el) => {
      const targetChat = S.signal.chats.find((c) => c.id === el.dataset.id);
      if (!targetChat) return;
      S.signal.activeChatId = targetChat.id;
      if (targetChat.requestState === "accepted") targetChat.unread = 0;
      S.signal.overflowOpen = false;
      S.signal.sheet = null;
      S.signal.inChatSearchOpen = false;
      S.signal.inChatSearchQuery = "";
      S.signal.replyToMsgId = null;
      S.signal.editingMsgId = null;
      syncSignalBadge(S);
    },
    "sig-close-chat": (S) => {
      S.signal.activeChatId = null;
      S.signal.inChatSearchOpen = false;
      S.signal.replyToMsgId = null;
      S.signal.editingMsgId = null;
    },
    "sig-thread-search-toggle": (S) => {
      S.signal.inChatSearchOpen = !S.signal.inChatSearchOpen;
      if (!S.signal.inChatSearchOpen) S.signal.inChatSearchQuery = "";
    },

    // Requests & Safety
    "sig-req-accept": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.requestState = "accepted";
      chat.unread = 0;
      syncSignalBadge(S);
      ctx.showToast(`Accepted ${chat.title}`);
    },
    "sig-req-delete": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      S.signal.chats = S.signal.chats.filter((c) => c.id !== chat.id);
      S.signal.activeChatId = null;
      ctx.showToast("Message request deleted");
    },
    "sig-req-block": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.requestState = "blocked";
      ctx.showToast(`Blocked ${chat.title}`);
    },
    "sig-unblock-chat": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.requestState = "accepted";
      ctx.showToast(`Unblocked ${chat.title}`);
    },
    "sig-block-toggle": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.requestState = chat.requestState === "blocked" ? "accepted" : "blocked";
      S.signal.sheet = null;
      ctx.showToast(chat.requestState === "blocked" ? `Blocked ${chat.title}` : `Unblocked ${chat.title}`);
    },
    "sig-toggle-verify": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.safetyState = chat.safetyState === "verified" ? "unverified" : "verified";
      ctx.showToast(chat.safetyState === "verified" ? `Verified ${chat.title}` : "Verification cleared");
    },

    // Composer & Message Actions
    "sig-composer-swap": (S) => {
      S.signal.composerMode = S.signal.composerMode === "chat" ? "alpha" : "chat";
    },
    "sig-clear-compose-ctx": (S) => {
      S.signal.replyToMsgId = null;
      S.signal.editingMsgId = null;
      S.signal.composerText = "";
    },
    "sig-composer-send": (S, _el, ctx) => {
      const sig = S.signal;
      const chat = getActiveChat(sig);
      const text = sig.composerText.trim();
      if (!text || !chat) return;
      if (sig.composerMode === "alpha") {
        sig.composerText = "";
        retireSignalScreenReviews(sig);
        sig.alphaPanelOpen = true;
        runSignalAlphaPrompt(S, text, ctx);
        return;
      }
      if (sig.editingMsgId) {
        const msg = chat.messages.find((m) => m.id === sig.editingMsgId);
        if (msg) { msg.text = text; msg.edited = true; }
        sig.editingMsgId = null;
        sig.composerText = "";
        ctx.showToast("Message edited");
      } else {
        const replyMsg = sig.replyToMsgId ? chat.messages.find((m) => m.id === sig.replyToMsgId) : null;
        chat.messages.push({
          id: `sm-${Date.now()}`,
          from: "me",
          senderName: "You",
          text,
          time: "Just now",
          status: "delivered",
          quote: replyMsg ? { sender: replyMsg.senderName, text: replyMsg.text } : undefined,
        });
        chat.lastTime = "Just now";
        sig.replyToMsgId = null;
        sig.composerText = "";
      }
    },
    "sig-send-attach": (S, el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.messages.push({
        id: `sm-${Date.now()}`,
        from: "me",
        senderName: "You",
        text: el.dataset.name,
        time: "Just now",
        status: "delivered",
        attachment: { name: el.dataset.name, size: el.dataset.size || "1.2 MB" },
      });
      chat.lastTime = "Just now";
      S.signal.sheet = null;
      ctx.showToast(`Sent ${el.dataset.name}`);
    },
    "sig-msg-actions": (S, el) => { S.signal.actionMsgId = el.dataset.id; },
    "sig-close-msg-actions": (S) => { S.signal.actionMsgId = null; },
    "sig-react-msg": (S, el) => {
      const chat = getActiveChat(S.signal);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      const em = el.dataset.emoji;
      if (msg && em) {
        msg.reactions = msg.reactions || [];
        msg.reactions = msg.reactions.includes(em) ? msg.reactions.filter((x) => x !== em) : [...msg.reactions, em];
      }
      S.signal.actionMsgId = null;
    },
    "sig-toggle-react": (S, el) => {
      const chat = getActiveChat(S.signal);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      const em = el.dataset.emoji;
      if (msg && em) {
        msg.reactions = msg.reactions || [];
        msg.reactions = msg.reactions.includes(em) ? msg.reactions.filter((x) => x !== em) : [...msg.reactions, em];
      }
    },
    "sig-reply-msg": (S, el) => {
      S.signal.replyToMsgId = el.dataset.id;
      S.signal.editingMsgId = null;
      S.signal.composerMode = "chat";
      S.signal.actionMsgId = null;
    },
    "sig-copy-msg": (S, _el, ctx) => { S.signal.actionMsgId = null; ctx.showToast("Message copied"); },
    "sig-edit-msg": (S, el) => {
      const chat = getActiveChat(S.signal);
      const msg = chat && chat.messages.find((m) => m.id === el.dataset.id);
      if (msg) {
        S.signal.editingMsgId = msg.id;
        S.signal.replyToMsgId = null;
        S.signal.composerMode = "chat";
        S.signal.composerText = msg.text;
      }
      S.signal.actionMsgId = null;
    },
    "sig-del-me": (S, el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (chat) chat.messages = chat.messages.filter((m) => m.id !== el.dataset.id);
      S.signal.actionMsgId = null;
      ctx.showToast("Deleted for you");
    },
    "sig-ask-del-all": (S, el) => {
      const chat = getActiveChat(S.signal);
      if (chat) S.signal.deleteConfirm = { chatId: chat.id, msgId: el.dataset.id, forEveryone: true };
      S.signal.actionMsgId = null;
    },
    "sig-cancel-del-all": (S) => { S.signal.deleteConfirm = null; },
    "sig-confirm-del-all": (S, _el, ctx) => {
      const dc = S.signal.deleteConfirm;
      if (dc) {
        const tc = S.signal.chats.find((c) => c.id === dc.chatId);
        const msg = tc && tc.messages.find((m) => m.id === dc.msgId);
        if (msg) msg.deleted = true;
        S.signal.deleteConfirm = null;
        ctx.showToast("Deleted for everyone");
      }
    },

    // Proposals & Staged Drafts
    "sig-proposal-approve": (S, el, ctx) => {
      const sig = S.signal;
      const prop = sig.proposals.find((p) => p.id === el.dataset.id);
      if (!prop || prop.status !== "pending") return;
      if (prop.kind === "screen-draft") {
        const chat = getActiveChat(sig);
        if (S.view !== "Signal" || !sig.alphaPanelOpen || !signalScreenAvailable(sig, prop.id)
            || chat?.id !== prop.chatId || chat.requestState !== "accepted"
            || sig.composerMode !== "chat" || sig.composerText !== prop.originalDraft || sig.editingMsgId) {
          prop.status = "declined";
          ctx.showToast("The Signal screen changed");
          return;
        }
        if (prop.back) {
          sig.activeChatId = null;
          sig.inChatSearchOpen = false;
          sig.inChatSearchQuery = "";
          sig.replyToMsgId = null;
          sig.composerText = "";
        } else {
          sig.composerText = prop.text;
        }
        prop.status = "approved";
        return;
      }
      prop.status = "approved";
      if (prop.kind === "send") {
        const tc = sig.chats.find((c) => c.id === prop.chatId);
        if (tc) {
          const newMsg = { id: `sm-${Date.now()}`, from: "me", senderName: "You", text: prop.text, time: "Just now", status: "delivered" };
          tc.messages.push(newMsg);
          tc.lastTime = "Just now";
          ctx.showToast(`Sent to ${tc.title}`, "Undo", () => {
            tc.messages = tc.messages.filter((x) => x.id !== newMsg.id);
          });
        }
      } else if (prop.kind === "timer") {
        const tc = sig.chats.find((c) => c.id === prop.chatId);
        if (tc) {
          tc.disappearingSec = prop.timerSec || 86400;
          ctx.showToast(`Disappearing timer set to 24h in ${tc.title}`);
        }
      } else if (prop.kind === "link-device") {
        sig.alphaPanelOpen = false;
        sig.sheet = "linked-devices";
      }
    },
    "sig-proposal-edit": (S, el) => {
      const prop = S.signal.proposals.find((p) => p.id === el.dataset.id);
      if (prop && prop.chatId) {
        S.signal.activeChatId = prop.chatId;
        S.signal.stagedDraft = { chatId: prop.chatId, text: prop.text, proposalId: prop.id };
        S.signal.alphaPanelOpen = false;
      }
    },
    "sig-proposal-decline": (S, el, ctx) => {
      const prop = S.signal.proposals.find((p) => p.id === el.dataset.id);
      if (prop) prop.status = "declined";
      ctx.showToast("Proposal declined");
    },
    "sig-staged-send": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      const sd = S.signal.stagedDraft;
      if (!sd || !chat) return;
      const prop = S.signal.proposals.find((p) => p.id === sd.proposalId);
      if (prop) prop.status = "approved";
      chat.messages.push({ id: `sm-${Date.now()}`, from: "me", senderName: "You", text: sd.text, time: "Just now", status: "delivered" });
      chat.lastTime = "Just now";
      S.signal.stagedDraft = null;
      ctx.showToast(`Sent to ${chat.title}`);
    },
    "sig-staged-load": (S) => {
      if (!S.signal.stagedDraft) return;
      S.signal.composerMode = "chat";
      S.signal.composerText = S.signal.stagedDraft.text;
      S.signal.stagedDraft = null;
    },
    "sig-staged-dismiss": (S) => { S.signal.stagedDraft = null; },

    // Sheets
    "sig-open-sheet": (S, el) => { S.signal.sheet = el.dataset.sheet; S.signal.overflowOpen = false; },
    "sig-close-sheet": (S) => { S.signal.sheet = null; },
    "sig-start-contact-chat": (S, el) => {
      const sig = S.signal;
      const name = el.dataset.name;
      const existing = sig.chats.find((c) => c.title === name);
      if (existing) {
        sig.activeChatId = existing.id;
      } else {
        const cid = `sig-c-${Date.now()}`;
        sig.chats.unshift({
          id: cid,
          kind: "direct",
          title: name,
          initials: el.dataset.initials || "NC",
          phone: el.dataset.phone || "",
          pinned: false,
          muted: false,
          archived: false,
          requestState: "accepted",
          safetyState: "unverified",
          safetyNumber: "10293 84756 56473 82910 29384 75610 48576 92013 64758 19203 84756 10293",
          disappearingSec: sig.settings.defaultTimer,
          unread: 0,
          typing: false,
          lastTime: "Now",
          messages: [],
        });
        sig.activeChatId = cid;
      }
      sig.sheet = null;
    },
    "sig-newgroup-toggle": (S, el) => {
      const name = el.dataset.name;
      const arr = S.signal.newGroupDraft.members;
      S.signal.newGroupDraft.members = arr.includes(name) ? arr.filter((x) => x !== name) : [...arr, name];
    },
    "sig-newgroup-timer": (S, el) => { S.signal.newGroupDraft.timer = Number(el.dataset.sec) || 0; },
    "sig-create-group": (S, _el, ctx) => {
      const sig = S.signal;
      const name = sig.newGroupDraft.name.trim() || "New Signal Group";
      const cid = `sig-grp-${Date.now()}`;
      sig.chats.unshift({
        id: cid,
        kind: "group",
        title: name,
        initials: name.split(/\s+/).map((w) => w[0] || "").join("").slice(0, 2).toUpperCase() || "SG",
        members: [{ name: `${sig.profile.name} (You)`, role: "Admin" }, ...sig.newGroupDraft.members.map((m) => ({ name: m, role: "Member" }))],
        isAdmin: true,
        pinned: false,
        muted: false,
        archived: false,
        requestState: "accepted",
        safetyState: "verified",
        safetyNumber: "71829 30495 61728 39405 18273 64590 29384 75612 90817 26354 48596 10293",
        disappearingSec: sig.newGroupDraft.timer,
        unread: 0,
        typing: false,
        lastTime: "Just now",
        messages: [{ id: `sm-${Date.now()}`, from: "me", senderName: "You", text: `Created group “${name}”.`, time: "Just now", status: "delivered" }],
      });
      sig.newGroupDraft.name = "";
      sig.activeChatId = cid;
      sig.sheet = null;
      ctx.showToast(`Created group “${name}”`);
    },
    "sig-chat-toggle": (S, el) => {
      const chat = getActiveChat(S.signal);
      if (chat && (el.dataset.prop === "muted" || el.dataset.prop === "pinned")) {
        chat[el.dataset.prop] = !chat[el.dataset.prop];
        syncSignalBadge(S);
      }
    },
    "sig-chat-archive": (S, _el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.archived = !chat.archived;
      S.signal.sheet = null;
      S.signal.activeChatId = null;
      syncSignalBadge(S);
      ctx.showToast(chat.archived ? "Chat archived" : "Chat unarchived", "Undo", () => {
        chat.archived = !chat.archived;
        syncSignalBadge(S);
      });
    },
    "sig-set-timer": (S, el, ctx) => {
      const chat = getActiveChat(S.signal);
      if (!chat) return;
      chat.disappearingSec = Number(el.dataset.sec) || 0;
      S.signal.sheet = "chat-info";
      ctx.showToast(chat.disappearingSec ? `Disappearing timer: ${fmtTimerShort(chat.disappearingSec)}` : "Disappearing timer off");
    },

    // Companion device linking & unlinking
    "sig-companion-sample": (S) => {
      S.signal.companionLink.uri = "sgnl://linkdevice?uuid=5e9b7a21-3d10-4c98-8f2a-91d4c3e2a701&pub_key=BMk4P9rW2xT8qL1vN6cF3yH0jA5sD7eG2uQ8zV4xM9";
      S.signal.companionLink.error = null;
    },
    "sig-companion-stage": (S) => {
      const cl = S.signal.companionLink;
      const uri = cl.uri.trim();
      if (!uri.startsWith("sgnl://linkdevice?") || !uri.includes("uuid=") || !uri.includes("pub_key=")) {
        cl.error = "Invalid URI — must be sgnl://linkdevice?uuid=...&pub_key=...";
      } else {
        cl.error = null;
        cl.fingerprint = "X25519 · 8F2A:91D4:C3E2:A701:BMk4:P9rW";
        cl.reviewOpen = true;
      }
    },
    "sig-companion-cancel": (S) => { S.signal.companionLink.reviewOpen = false; },
    "sig-companion-confirm": (S, _el, ctx) => {
      const nextId = Math.max(1, ...S.signal.devices.map((d) => d.id)) + 1;
      S.signal.devices.push({ id: nextId, name: `Linux Desktop #${nextId}`, kind: "linked", lastSeen: "Just now", created: "Today" });
      S.signal.companionLink = { uri: "", fingerprint: null, reviewOpen: false, error: null };
      ctx.showToast("Companion device linked");
    },
    "sig-ask-unlink": (S, el) => { S.signal.unlinkConfirmId = Number(el.dataset.id); },
    "sig-cancel-unlink": (S) => { S.signal.unlinkConfirmId = null; },
    "sig-confirm-unlink": (S, _el, ctx) => {
      S.signal.devices = S.signal.devices.filter((d) => d.id !== S.signal.unlinkConfirmId);
      S.signal.unlinkConfirmId = null;
      ctx.showToast("Device unlinked");
    },

    // Settings
    "sig-setting-toggle": (S, el) => {
      const k = el.dataset.key;
      if (k in S.signal.settings) S.signal.settings[k] = !S.signal.settings[k];
    },
    "sig-set-policy": (S, el) => { S.signal.settings.agentPolicy = el.dataset.policy; },
    "sig-toggle-autochat": (S, el) => {
      const id = el.dataset.id;
      const list = S.signal.settings.autoChats;
      S.signal.settings.autoChats = list.includes(id) ? list.filter((x) => x !== id) : [...list, id];
    },
    "sig-set-undo": (S, el) => { S.signal.settings.undoWindowSec = Number(el.dataset.sec) || 5; },
    "sig-ask-signout": (S) => { S.signal.signOutConfirm = true; },
    "sig-cancel-signout": (S) => { S.signal.signOutConfirm = false; },
    "sig-confirm-signout": (S, _el, ctx) => {
      S.signal.signOutConfirm = false;
      S.signal.sheet = null;
      S.signal.activeChatId = null;
      S.signal.alphaPanelOpen = false;
      S.signal.stage = "onboarding";
      syncSignalBadge(S);
      ctx.showToast("Signal session wiped");
    },

    // Integrated Ask Alpha Panel
    "sig-alpha-open": (S) => {
      retireSignalScreenReviews(S.signal);
      S.signal.alphaPanelOpen = true;
      S.signal.overflowOpen = false;
    },
    "sig-alpha-close": (S) => {
      retireSignalScreenReviews(S.signal);
      S.signal.alphaPanelOpen = false;
    },
    "sig-alpha-quick": (S, el, ctx) => { runSignalAlphaPrompt(S, el.dataset.prompt, ctx); },
    "sig-alpha-send": (S, _el, ctx) => { runSignalAlphaPrompt(S, S.signal.alphaDraft, ctx); },
  },

  inputs: {
    "sig-reg-phone": (S, el) => { S.signal.reg.phone = el.value; return false; },
    "sig-reg-captcha": (S, el) => { S.signal.reg.captchaToken = el.value; return false; },
    "sig-reg-code": (S, el) => { S.signal.reg.code = el.value; return false; },
    "sig-reg-name": (S, el) => { S.signal.reg.displayName = el.value; return true; },
    "sig-reg-pin": (S, el) => { S.signal.reg.pin = el.value; return false; },
    "sig-link-device-name": (S, el) => { S.signal.linkSecondary.deviceName = el.value; return false; },
    "sig-mig-phone": (S, el) => { S.signal.migrate.phone = el.value; return false; },
    "sig-mig-pin": (S, el) => { S.signal.migrate.pin = el.value; return false; },
    "sig-mig-backup-pass": (S, el) => { S.signal.migrate.backupPassphrase = el.value; return false; },
    "sig-search": (S, el) => { S.signal.searchQuery = el.value; return true; },
    "sig-inchat-search": (S, el) => { S.signal.inChatSearchQuery = el.value; return true; },
    "sig-composer": (S, el) => { S.signal.composerText = el.value; return true; },
    "sig-newchat-query": (S, el) => { S.signal.newChatQuery = el.value; return true; },
    "sig-newgroup-name": (S, el) => { S.signal.newGroupDraft.name = el.value; return false; },
    "sig-companion-uri": (S, el) => { S.signal.companionLink.uri = el.value; return false; },
    "sig-alpha-draft": (S, el) => { S.signal.alphaDraft = el.value; return false; },
  },

  changes: {
    "jump-signal-flow": (S, el) => {
      const f = el.value;
      retireSignalScreenReviews(S.signal);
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
      syncSignalBadge(S);
    },
  },

  scenarios: {
    "*": (S, name) => {
      const sig = S.signal;
      sig.sheet = null;
      sig.overflowOpen = false;
      sig.alphaPanelOpen = false;
      sig.actionMsgId = null;
      if (name === "signed-out") {
        sig.stage = "onboarding";
        sig.activeChatId = null;
      } else {
        sig.stage = "authenticated";
      }
      syncSignalBadge(S);
    },
  },

  onNavigate: (S, view, opts) => {
    if (view === "Signal" && opts && opts.signalStage) {
      S.signal.stage = opts.signalStage;
      S.signal.sheet = opts.signalSheet || null;
      S.signal.alphaPanelOpen = Boolean(opts.signalAlpha);
      if ("signalChat" in opts) S.signal.activeChatId = opts.signalChat;
      syncSignalBadge(S);
    }
  },

  onBack: (S) => {
    if (S.view !== "Signal") return false;
    const sig = S.signal;
    if (sig.signOutConfirm) { sig.signOutConfirm = false; return true; }
    if (sig.unlinkConfirmId != null) { sig.unlinkConfirmId = null; return true; }
    if (sig.deleteConfirm) { sig.deleteConfirm = null; return true; }
    if (sig.actionMsgId) { sig.actionMsgId = null; return true; }
    if (sig.alphaPanelOpen) { sig.alphaPanelOpen = false; return true; }
    if (sig.sheet) { sig.sheet = null; return true; }
    if (sig.overflowOpen) { sig.overflowOpen = false; return true; }
    if (sig.stage === "authenticated" && sig.activeChatId) { sig.activeChatId = null; return true; }
    if (sig.stage !== "authenticated" && sig.stage !== "onboarding") { sig.stage = "onboarding"; return true; }
    return false;
  },

  tick: (S) => {
    if (S.view !== "Signal") return false;
    const sig = S.signal;
    let dirty = false;
    if (sig.stage === "link-secondary" && sig.linkSecondary.substep === "qr" && sig.linkSecondary.expiresSec > 0) {
      sig.linkSecondary.expiresSec -= 1;
      dirty = true;
    }
    if (sig.stage === "register" && sig.reg.step === 3 && sig.reg.resendSec > 0) {
      sig.reg.resendSec -= 1;
      dirty = true;
    }
    return dirty;
  },

  reply: (S, text) => {
    const q = text.trim();
    if (/^send signal\b/i.test(q)) {
      const body = q.replace(/^send signal\s*/i, "").trim() || "Thursday 2:00 PM in Studio B works.";
      const pid = `sp-${Date.now()}`;
      S.signal.proposals.unshift({
        id: pid,
        revision: 1,
        kind: "send",
        chatId: "sig-maya",
        chatTitle: "Maya Chen",
        title: "Send to Maya Chen",
        text: body,
        status: "pending",
      });
      return "Prepared an encrypted Signal message to Maya Chen for your approval below.";
    }
    return undefined;
  },
});

P.isSignalSensitive = isSignalSensitive;
})();
